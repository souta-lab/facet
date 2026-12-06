/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;
import org.soutalab.facet.vulkan.VulkanDescriptorWrites;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.vulkan.VulkanContext;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.vulkan.VK13.*;

/**
 * Descriptor layouts, pipeline layouts, the pool and per-frame-slot sets for every program of
 * the active pack. Layouts come from the compiler's binding plans (graphics) and named
 * bindings (compute); sets are written by the executor once per frame slot, right before the
 * pass that binds them records, so a set is never rewritten while a submitted frame still
 * references it.
 */
final class PackDescriptorManager implements AutoCloseable {

    /** One layout binding of a program. */
    record LayoutBinding(int binding, DescriptorBindingPlan.Kind kind, int stageMask, int count) {
    }

    /**
     * One resolved descriptor write (R-353: mutable reusable slot so per-frame
     * descriptor resolution allocates zero short-lived records). Exactly one of
     * the buffer / image shapes is used.
     */
    static final class Write {
        private int binding;
        private DescriptorBindingPlan.Kind kind;
        private long buffer;
        private long bufferOffset;
        private long bufferRange;
        private long imageView;
        private long sampler;
        private int imageLayout;

        Write() {
        }

        Write(int binding, DescriptorBindingPlan.Kind kind,
              long buffer, long bufferOffset, long bufferRange,
              long imageView, long sampler, int imageLayout) {
            set(binding, kind, buffer, bufferOffset, bufferRange, imageView, sampler, imageLayout);
        }

        Write set(int binding, DescriptorBindingPlan.Kind kind,
                  long buffer, long bufferOffset, long bufferRange,
                  long imageView, long sampler, int imageLayout) {
            this.binding = binding;
            this.kind = kind;
            this.buffer = buffer;
            this.bufferOffset = bufferOffset;
            this.bufferRange = bufferRange;
            this.imageView = imageView;
            this.sampler = sampler;
            this.imageLayout = imageLayout;
            return this;
        }

        void copyFrom(Write other) {
            set(other.binding, other.kind, other.buffer, other.bufferOffset,
                    other.bufferRange, other.imageView, other.sampler, other.imageLayout);
        }

        boolean matches(Write other) {
            return other != null
                    && this.binding == other.binding
                    && this.kind == other.kind
                    && this.buffer == other.buffer
                    && this.bufferOffset == other.bufferOffset
                    && this.bufferRange == other.bufferRange
                    && this.imageView == other.imageView
                    && this.sampler == other.sampler
                    && this.imageLayout == other.imageLayout;
        }

        int binding() { return binding; }
        DescriptorBindingPlan.Kind kind() { return kind; }
        long buffer() { return buffer; }
        long bufferOffset() { return bufferOffset; }
        long bufferRange() { return bufferRange; }
        long imageView() { return imageView; }
        long sampler() { return sampler; }
        int imageLayout() { return imageLayout; }

        Write setUniformBuffer(int binding, long buffer, long offset, long range) {
            return set(binding, DescriptorBindingPlan.Kind.UNIFORM_BUFFER,
                    buffer, offset, range, 0L, 0L, 0);
        }

        Write setStorageBuffer(int binding, long buffer, long offset, long range) {
            return set(binding, DescriptorBindingPlan.Kind.STORAGE_BUFFER,
                    buffer, offset, range, 0L, 0L, 0);
        }

        Write setCombinedImage(int binding, long imageView, long sampler) {
            return setCombinedImage(binding, imageView, sampler, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }

        Write setCombinedImage(int binding, long imageView, long sampler, int imageLayout) {
            return set(binding, DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER,
                    0L, 0L, 0L, imageView, sampler, imageLayout);
        }

        Write setSampledImage(int binding, long imageView) {
            return setSampledImage(binding, imageView, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }

        Write setSampledImage(int binding, long imageView, int imageLayout) {
            return set(binding, DescriptorBindingPlan.Kind.SAMPLED_IMAGE,
                    0L, 0L, 0L, imageView, 0L, imageLayout);
        }

        Write setSampledImageGeneral(int binding, long imageView) {
            return set(binding, DescriptorBindingPlan.Kind.SAMPLED_IMAGE,
                    0L, 0L, 0L, imageView, 0L, VK_IMAGE_LAYOUT_GENERAL);
        }

        Write setCombinedImageGeneral(int binding, long imageView, long sampler) {
            return set(binding, DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER,
                    0L, 0L, 0L, imageView, sampler, VK_IMAGE_LAYOUT_GENERAL);
        }

        Write setStorageImage(int binding, long imageView) {
            return set(binding, DescriptorBindingPlan.Kind.STORAGE_IMAGE,
                    0L, 0L, 0L, imageView, 0L, VK_IMAGE_LAYOUT_GENERAL);
        }

        Write setSamplerOnly(int binding, long sampler) {
            return set(binding, DescriptorBindingPlan.Kind.SAMPLER,
                    0L, 0L, 0L, 0L, sampler, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }

        static Write uniformBuffer(int binding, long buffer, long offset, long range) {
            return new Write(binding, DescriptorBindingPlan.Kind.UNIFORM_BUFFER,
                    buffer, offset, range, 0L, 0L, 0);
        }

        static Write storageBuffer(int binding, long buffer, long offset, long range) {
            return new Write(binding, DescriptorBindingPlan.Kind.STORAGE_BUFFER,
                    buffer, offset, range, 0L, 0L, 0);
        }

        static Write combinedImage(int binding, long imageView, long sampler) {
            return new Write(binding, DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER,
                    0L, 0L, 0L, imageView, sampler, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }

        static Write sampledImage(int binding, long imageView) {
            return new Write(binding, DescriptorBindingPlan.Kind.SAMPLED_IMAGE,
                    0L, 0L, 0L, imageView, 0L, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }

        /** A sampled write of an image that lives in GENERAL (the pack's custom images). */
        static Write sampledImageGeneral(int binding, long imageView) {
            return new Write(binding, DescriptorBindingPlan.Kind.SAMPLED_IMAGE,
                    0L, 0L, 0L, imageView, 0L, VK_IMAGE_LAYOUT_GENERAL);
        }

        /** A combined write of an image that lives in GENERAL (the pack's custom images). */
        static Write combinedImageGeneral(int binding, long imageView, long sampler) {
            return new Write(binding, DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER,
                    0L, 0L, 0L, imageView, sampler, VK_IMAGE_LAYOUT_GENERAL);
        }

        static Write storageImage(int binding, long imageView) {
            return new Write(binding, DescriptorBindingPlan.Kind.STORAGE_IMAGE,
                    0L, 0L, 0L, imageView, 0L, VK_IMAGE_LAYOUT_GENERAL);
        }

        static Write samplerOnly(int binding, long sampler) {
            return new Write(binding, DescriptorBindingPlan.Kind.SAMPLER,
                    0L, 0L, 0L, 0L, sampler, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }
    }

    private static final class ProgramDescriptors {
        long layout;
        /** The material (set 1) layout of a window program; 0 when it has no material bindings. */
        long materialLayout;
        long pipelineLayout;
        final long[] sets;

        ProgramDescriptors(int slots) {
            this.sets = new long[slots];
        }
    }

    /** The cache key of one material set: the program and the texture it names. */
    private record MaterialKey(String programKey, long imageView, long sampler) {
    }

    private final VulkanContext context;
    private final int slots;
    private final Map<String, ProgramDescriptors> programs = new LinkedHashMap<>();
    private long pool;

    // -- window material sets (Lane2Windows wiring) --------------------------------
    // A window draw's per-draw values ride the draw record (P0-4), not a set;
    // the one descriptor whose value is still per draw is its texture, and it
    // rides the material set: one set per (program, texture) per frame slot,
    // allocated from the slot's window pool and cached for the slot's frame.
    // The pool of a slot is reset when that slot's next frame begins recording -
    // the frames-in-flight discipline the frame sets already follow - so a set is
    // never reset while a submitted frame still references it, and no per-set free
    // is needed. This is the managed lifetime the ruling's prerequisite asks for.

    /** Window-pool set capacity of a quiet frame; the pool grows to the frame's demand. */
    static final int WINDOW_POOL_MIN_SETS = 8192;
    /** Window-pool per-type descriptor floor (the pre-growth budget). */
    static final int WINDOW_POOL_MIN_DESCRIPTORS_PER_TYPE = 65536;
    /** Per-set allowance a grown pool budgets for a type no program needs more of. */
    static final int WINDOW_POOL_DESCRIPTORS_PER_SET_FLOOR = 8;

    private final long[] windowPools;
    private final int[] windowPoolCapacities;
    /**
     * The material sets of each window slot, keyed by program and texture:
     * a slot's cache is cleared when the slot's pool resets at its next
     * frame, the same lifetime discipline as the pool itself - a cached set
     * never outlives the frame slot whose pool allocated it, so it can
     * never name a view the frame has released (the freed-image guard's
     * concern, audit row X8, is exactly the cross-frame cache this refuses
     * to be).
     */
    private final Map<MaterialKey, Long>[] materialSetCaches;
    private int windowSlot = -1;
    private int windowDemand;
    private long windowSetsAllocated;
    /** The largest per-set descriptor count of each kind across the registered programs. */
    private final EnumMap<DescriptorBindingPlan.Kind, Integer> windowMaxPerSetByKind =
            new EnumMap<>(DescriptorBindingPlan.Kind.class);

    @SuppressWarnings("unchecked")
    PackDescriptorManager(VulkanContext context, int slots) {
        this.context = context;
        this.slots = slots;
        this.windowPools = new long[slots];
        this.windowPoolCapacities = new int[slots];
        this.materialSetCaches = new Map[slots];
        for (int i = 0; i < slots; i++) {
            this.materialSetCaches[i] = new LinkedHashMap<>();
        }
    }

    /**
     * Begins one frame slot's window recording: its pool resets for reuse.
     * {@code windowDrawDemand} is the frame's counted window-draw demand (the
     * executor's BH10-4 count of the sealed capture). A pool created below the
     * demand's size is destroyed here - at the same waited seat that makes the
     * reset legal - and recreated at the demand's size by the first allocation,
     * so the pool's set cap is a quiet frame's floor, not a budget the windows
     * can exhaust (R-213: the descriptor-pool remainder of the window-cap
     * family, in the demand-driven form BH10-4 prescribed for it).
     */
    void beginWindowFrame(int slot, int windowDrawDemand) {
        int index = Math.floorMod(slot, slots);
        this.windowSlot = index;
        this.windowDemand = windowDrawDemand;
        materialSetCaches[index].clear();
        if (windowPools[index] != 0L) {
            if (windowPoolCapacities[index] < windowPoolMaxSets(windowDrawDemand)) {
                vkDestroyDescriptorPool(context.device(), windowPools[index], null);
                windowPools[index] = 0L;
                windowPoolCapacities[index] = 0;
            } else {
                vkResetDescriptorPool(context.device(), windowPools[index], 0);
            }
        }
    }

    /** The window pool's set capacity for a frame's counted window-draw demand. */
    static int windowPoolMaxSets(int windowDrawDemand) {
        int sets = WINDOW_POOL_MIN_SETS;
        while (sets < windowDrawDemand) {
            sets <<= 1;
        }
        return sets;
    }

    /**
     * The window pool's descriptor budget of one type: the historical floor,
     * or the set capacity scaled by the largest per-set count of the type any
     * registered program carries, whichever is larger. A pool whose set cap
     * fits the demand but whose type budget does not would exhaust mid-frame
     * in exactly the shape the set cap's growth exists to prevent.
     */
    static int windowPoolDescriptorCount(int maxSets, int maxPerSetOfType) {
        long scaled = (long) maxSets
                * Math.max(WINDOW_POOL_DESCRIPTORS_PER_SET_FLOOR, maxPerSetOfType);
        return (int) Math.min(Integer.MAX_VALUE,
                Math.max(WINDOW_POOL_MIN_DESCRIPTORS_PER_TYPE, scaled));
    }

    /**
     * The material set of one window texture for {@code programKey} in the
     * current window slot: the set naming {@code (imageView, sampler)} under
     * the program's material layout, allocated and written on its first use
     * in the slot and returned from the slot's cache after that (pack
     * conversion audit P0-4: a window draw's only per-draw descriptor is its
     * texture, so draws sharing a texture share its set, and a frame's
     * material allocations are bounded by its distinct textures, never by
     * its draw count). {@code writes} are the executor's resolved material
     * writes for this texture; they are consumed only on a cache miss, where
     * they are exactly the writes the key names. 0 when the allocation
     * itself fails; the caller counts the draw as a staging skip rather than
     * binding another texture's set.
     */
    long materialSet(String programKey, long imageView, long sampler, List<Write> writes) {
        if (windowSlot < 0) {
            return 0L;
        }
        ProgramDescriptors program = programs.get(programKey);
        if (program == null || program.materialLayout == 0L) {
            return 0L;
        }
        MaterialKey key = new MaterialKey(programKey, imageView, sampler);
        Long cached = materialSetCaches[windowSlot].get(key);
        if (cached != null) {
            return cached;
        }
        ensureWindowPool(windowSlot);
        VkDevice device = context.device();
        long set;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetAllocateInfo allocInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                    .descriptorPool(windowPools[windowSlot])
                    .pSetLayouts(stack.longs(program.materialLayout));
            LongBuffer handle = stack.mallocLong(1);
            if (vkAllocateDescriptorSets(device, allocInfo, handle) != VK_SUCCESS) {
                return 0L;
            }
            windowSetsAllocated++;
            set = handle.get(0);
        }
        writeSet(set, writes);
        materialSetCaches[windowSlot].put(key, set);
        return set;
    }

    private void ensureWindowPool(int slot) {
        if (windowPools[slot] != 0L) {
            return;
        }
        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int maxSets = windowPoolMaxSets(windowDemand);
            int[] types = {
                    VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,
                    VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                    VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE,
                    VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                    VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                    VK_DESCRIPTOR_TYPE_SAMPLER};
            DescriptorBindingPlan.Kind[] kinds = {
                    DescriptorBindingPlan.Kind.UNIFORM_BUFFER,
                    DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER,
                    DescriptorBindingPlan.Kind.SAMPLED_IMAGE,
                    DescriptorBindingPlan.Kind.STORAGE_IMAGE,
                    DescriptorBindingPlan.Kind.STORAGE_BUFFER,
                    DescriptorBindingPlan.Kind.SAMPLER};
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(types.length, stack);
            for (int i = 0; i < types.length; i++) {
                sizes.get(i).type(types[i]).descriptorCount(windowPoolDescriptorCount(
                        maxSets, windowMaxPerSetByKind.getOrDefault(kinds[i], 0)));
            }
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .maxSets(maxSets)
                    .pPoolSizes(sizes);
            LongBuffer handle = stack.mallocLong(1);
            if (vkCreateDescriptorPool(device, poolInfo, null, handle) != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateDescriptorPool failed for pack window descriptors");
            }
            windowPools[slot] = handle.get(0);
            windowPoolCapacities[slot] = maxSets;
        }
    }

    static int stageMask(EnumSet<org.soutalab.facet.core.shader.ShaderStage> stages) {
        int mask = 0;
        for (org.soutalab.facet.core.shader.ShaderStage stage : stages) {
            mask |= switch (stage) {
                case VERTEX -> VK_SHADER_STAGE_VERTEX_BIT;
                case FRAGMENT -> VK_SHADER_STAGE_FRAGMENT_BIT;
                case GEOMETRY -> VK_SHADER_STAGE_GEOMETRY_BIT;
                case COMPUTE -> VK_SHADER_STAGE_COMPUTE_BIT;
            };
        }
        return mask;
    }

    static int descriptorType(DescriptorBindingPlan.Kind kind) {
        return switch (kind) {
            case UNIFORM_BUFFER -> VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
            case SAMPLER -> VK_DESCRIPTOR_TYPE_SAMPLER;
            case SAMPLED_IMAGE -> VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE;
            case COMBINED_IMAGE_SAMPLER -> VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
            case STORAGE_IMAGE -> VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
            case STORAGE_BUFFER -> VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        };
    }

    /** Creates the layout + pipeline layout for a program (idempotent per key). */
    void registerProgram(String programKey, List<LayoutBinding> bindings) {
        registerProgram(programKey, bindings, List.of());
    }

    /**
     * As {@link #registerProgram(String, List)}, for a window program: its
     * bindings split into the frame set (set 0: everything whose value is
     * the frame's) and the material set (set 1: the atlas bindings, whose
     * value is the draw's own texture - pack conversion audit P0-4). The
     * pipeline layout carries both set layouts in set order; a window
     * program with no material bindings keeps the one-layout shape.
     */
    /**
     * Stage mask for the single merged push-constant range carried by every pack
     * graphics pipeline layout: offset 0..7 holds the final pass's
     * {@code facet_fragCoordY} (P21) and offset 8..11 holds the window supply's
     * {@code facetDrawIndex} (P0-4). Vulkan forbids two push-constant ranges from
     * sharing a shader stage ({@code VUID-VkPipelineLayoutCreateInfo-pPushConstantRanges-00292}),
     * so both spans live in one range covering {@code [0, 12)} across all graphics stages.
     */
    static final int PACK_PUSH_STAGE_FLAGS = VK_SHADER_STAGE_VERTEX_BIT
            | VK_SHADER_STAGE_FRAGMENT_BIT | VK_SHADER_STAGE_GEOMETRY_BIT;
    static final int PACK_PUSH_SIZE_BYTES =
            org.soutalab.facet.core.shader.PackDrawData.PUSH_OFFSET_BYTES + Integer.BYTES;

    void registerProgram(String programKey, List<LayoutBinding> bindings,
                         List<LayoutBinding> materialBindings) {
        if (programs.containsKey(programKey)) {
            return;
        }
        VkDevice device = context.device();
        ProgramDescriptors program = new ProgramDescriptors(slots);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            program.layout = createSetLayout(device, stack, bindings, programKey);
            if (!materialBindings.isEmpty()) {
                program.materialLayout = createSetLayout(device, stack, materialBindings,
                        programKey);
            }

            // Single merged push-constant range [0, 12) covering both the final pass's
            // facet_fragCoordY (offset 0, 8 B) and the window supply's facetDrawIndex
            // (offset 8, 4 B). Keeping one range per stage avoids VUID-00292 / VUID-10069.
            VkPushConstantRange.Buffer pushRanges = VkPushConstantRange.calloc(1, stack);
            pushRanges.get(0)
                    .stageFlags(PACK_PUSH_STAGE_FLAGS)
                    .offset(0)
                    .size(PACK_PUSH_SIZE_BYTES);
            VkPipelineLayoutCreateInfo pipelineLayoutInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                    .pPushConstantRanges(pushRanges);
            if (program.materialLayout != 0L) {
                pipelineLayoutInfo.pSetLayouts(
                        stack.longs(program.layout, program.materialLayout));
            } else {
                pipelineLayoutInfo.pSetLayouts(stack.longs(program.layout));
            }
            LongBuffer handle = stack.mallocLong(1);
            if (vkCreatePipelineLayout(device, pipelineLayoutInfo, null, handle) != VK_SUCCESS) {
                throw new IllegalStateException("vkCreatePipelineLayout failed for " + programKey);
            }
            program.pipelineLayout = handle.get(0);
        }
        // The window pool budgets each type by the largest per-set count any
        // program carries; registrations precede window allocation (they
        // happen at pack compile), so the maxima are complete when a pool is
        // created and are recomputed into a pool recreated for a larger demand.
        EnumMap<DescriptorBindingPlan.Kind, Integer> perSet =
                new EnumMap<>(DescriptorBindingPlan.Kind.class);
        for (LayoutBinding binding : bindings) {
            perSet.merge(binding.kind(), Math.max(binding.count(), 1), Integer::sum);
        }
        for (LayoutBinding binding : materialBindings) {
            perSet.merge(binding.kind(), Math.max(binding.count(), 1), Integer::sum);
        }
        perSet.forEach((kind, count) -> windowMaxPerSetByKind.merge(kind, count, Math::max));
        programs.put(programKey, program);
    }

    /** Creates one descriptor set layout from a binding list. */
    private long createSetLayout(VkDevice device, MemoryStack stack,
                                 List<LayoutBinding> bindings, String programKey) {
        VkDescriptorSetLayoutBinding.Buffer layoutBindings =
                VkDescriptorSetLayoutBinding.calloc(bindings.size(), stack);
        for (int i = 0; i < bindings.size(); i++) {
            LayoutBinding binding = bindings.get(i);
            layoutBindings.get(i)
                    .binding(binding.binding())
                    .descriptorType(descriptorType(binding.kind()))
                    .descriptorCount(Math.max(binding.count(), 1))
                    .stageFlags(binding.stageMask());
        }
        VkDescriptorSetLayoutCreateInfo layoutInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                .pBindings(layoutBindings);
        LongBuffer handle = stack.mallocLong(1);
        if (vkCreateDescriptorSetLayout(device, layoutInfo, null, handle) != VK_SUCCESS) {
            throw new IllegalStateException("vkCreateDescriptorSetLayout failed for " + programKey);
        }
        return handle.get(0);
    }

    boolean registered(String programKey) {
        return programs.containsKey(programKey);
    }

    long pipelineLayout(String programKey) {
        return programs.get(programKey).pipelineLayout;
    }

    /** The descriptor set of a program for one frame slot, allocated on first use. */
    long set(String programKey, int slot) {
        ProgramDescriptors program = programs.get(programKey);
        int index = Math.floorMod(slot, slots);
        if (program.sets[index] == 0L) {
            ensurePool();
            VkDevice device = context.device();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkDescriptorSetAllocateInfo allocInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                        .descriptorPool(pool)
                        .pSetLayouts(stack.longs(program.layout));
                LongBuffer handle = stack.mallocLong(1);
                if (vkAllocateDescriptorSets(device, allocInfo, handle) != VK_SUCCESS) {
                    throw new IllegalStateException("vkAllocateDescriptorSets failed for " + programKey);
                }
                program.sets[index] = handle.get(0);
            }
        }
        return program.sets[index];
    }

    private void ensurePool() {
        if (pool != 0L) {
            return;
        }
        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int[] types = {
                    VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,
                    VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                    VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE,
                    VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                    VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                    VK_DESCRIPTOR_TYPE_SAMPLER};
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(types.length, stack);
            for (int i = 0; i < types.length; i++) {
                sizes.get(i).type(types[i]).descriptorCount(4096);
            }
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .maxSets(1024)
                    .pPoolSizes(sizes);
            LongBuffer handle = stack.mallocLong(1);
            if (vkCreateDescriptorPool(device, poolInfo, null, handle) != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateDescriptorPool failed for pack descriptors");
            }
            pool = handle.get(0);
        }
    }

    /**
     * {@return whether an image-shaped write names the handles its kind consumes}.
     * <p>
     * The freed-image guard (audit row X8) at this seat: every source the executor resolves
     * (pack attachments, pack textures, the sampler cache, window-draw textures) is live by
     * construction today, but the write itself is the last place a released handle can be
     * stopped before it reaches a descriptor - a zero view written here is a destroyed image
     * named at the draw, which is the device-lost shape the guard exists for. Buffer writes
     * are not this predicate's concern and always answer true.
     */
    static boolean imageWriteIsLive(Write write) {
        return switch (write.kind()) {
            case COMBINED_IMAGE_SAMPLER -> write.imageView() != 0L && write.sampler() != 0L;
            case SAMPLED_IMAGE, STORAGE_IMAGE -> write.imageView() != 0L;
            case SAMPLER -> write.sampler() != 0L;
            case UNIFORM_BUFFER, STORAGE_BUFFER -> true;
        };
    }

    /** Applies resolved writes to one set. Called during recording, before the set is bound. */
    void writeSet(long set, List<Write> writes) {
        if (writes.isEmpty()) {
            return;
        }
        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkWriteDescriptorSet.Buffer vkWrites = VkWriteDescriptorSet.calloc(writes.size(), stack);
            // The info structs are stack-allocated; the arrays only keep their
            // references alive until vkUpdateDescriptorSets returns (DS PERF P-8:
            // no per-call lists on this seat).
            VkDescriptorBufferInfo.Buffer[] bufferInfos =
                    new VkDescriptorBufferInfo.Buffer[writes.size()];
            VkDescriptorImageInfo.Buffer[] imageInfos =
                    new VkDescriptorImageInfo.Buffer[writes.size()];
            int bufferInfoCount = 0;
            int imageInfoCount = 0;
            for (int i = 0; i < writes.size(); i++) {
                Write write = writes.get(i);
                VkWriteDescriptorSet vkWrite = vkWrites.get(i)
                        .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                        .dstSet(set)
                        .dstBinding(write.binding())
                        .dstArrayElement(0)
                        .descriptorCount(1)
                        .descriptorType(descriptorType(write.kind()));
                if (write.kind() == DescriptorBindingPlan.Kind.UNIFORM_BUFFER
                        || write.kind() == DescriptorBindingPlan.Kind.STORAGE_BUFFER) {
                    VkDescriptorBufferInfo.Buffer info = VkDescriptorBufferInfo.calloc(1, stack);
                    info.get(0).buffer(write.buffer()).offset(write.bufferOffset())
                            .range(write.bufferRange());
                    bufferInfos[bufferInfoCount++] = info;
                    vkWrite.pBufferInfo(info);
                } else {
                    if (!imageWriteIsLive(write)) {
                        // Refused by name at the write seat rather than written: a descriptor
                        // naming a released view or sampler is the freed-image fault (row X8),
                        // and failing the recording here names the binding that disagreed.
                        throw new IllegalStateException("pack descriptor write for binding "
                                + write.binding() + " (" + write.kind() + ") names a released"
                                + " image view or sampler (view=" + write.imageView()
                                + ", sampler=" + write.sampler() + "); refused rather than"
                                + " writing a freed image into the set");
                    }
                    VkDescriptorImageInfo.Buffer info = VkDescriptorImageInfo.calloc(1, stack);
                    info.get(0).imageView(write.imageView()).sampler(write.sampler())
                            .imageLayout(write.imageLayout());
                    imageInfos[imageInfoCount++] = info;
                    vkWrite.pImageInfo(info);
                }
            }
            VulkanDescriptorWrites.noteFrameImage(vkWrites, "PackDescriptorManager");
            vkUpdateDescriptorSets(device, vkWrites, null);
        }
    }

    @Override
    public void close() {
        VkDevice device = context.device();
        if (pool != 0L) {
            vkDestroyDescriptorPool(device, pool, null);
            pool = 0L;
        }
        for (int i = 0; i < windowPools.length; i++) {
            if (windowPools[i] != 0L) {
                vkDestroyDescriptorPool(device, windowPools[i], null);
                windowPools[i] = 0L;
            }
        }
        for (ProgramDescriptors program : programs.values()) {
            if (program.pipelineLayout != 0L) {
                vkDestroyPipelineLayout(device, program.pipelineLayout, null);
            }
            if (program.materialLayout != 0L) {
                vkDestroyDescriptorSetLayout(device, program.materialLayout, null);
            }
            if (program.layout != 0L) {
                vkDestroyDescriptorSetLayout(device, program.layout, null);
            }
        }
        programs.clear();
    }
}
