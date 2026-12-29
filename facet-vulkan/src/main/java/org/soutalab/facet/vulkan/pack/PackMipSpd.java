/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import it.unimi.dsi.fastutil.ints.Int2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.soutalab.facet.vulkan.PipelineCreateCensus;
import org.soutalab.facet.vulkan.VulkanContext;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.vulkan.VK13.*;

/**
 * Single-Pass Downsampler (Compute SPD) for shader-pack colour mipmap chains (C-1b).
 * <p>
 * Replaces the 10-stage serial {@code vkCmdBlitImage} loop in {@link PackAttachments}
 * (which on Intel ANV UHD 630 lowers to 10 separate BLORP 3D graphics render passes plus
 * 10 pipeline barriers per dirty mipmapped target) with 4-mip-per-dispatch LDS box-filter
 * compute passes (2-3 dispatches + 2-3 barriers for 1280x720..3840x2160).
 * <p>
 * Uses format-qualified {@code writeonly image2D} variants compiled on demand per
 * {@code VkFormat} (core Vulkan 1.0, zero optional storage-image-without-format feature),
 * gated by {@code VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT}. Depth targets and unsupported
 * formats automatically fall back to {@code vkCmdBlitImage}.
 * <p>
 * Descriptor sets are baked once per {@code (TargetImage, passIndex)} when target images
 * are created and released on resize/close, incurring zero per-frame descriptor writes.
 */
final class PackMipSpd implements AutoCloseable {

    static final int MIPS_PER_PASS = 4;
    static final int FLAG_USE_BILINEAR = 1 << 8;
    private static final int PUSH_BYTES = 3 * Integer.BYTES;

    private final VulkanContext context;
    private long descriptorSetLayout;
    private long pipelineLayout;
    private long sampler;
    private long descriptorPool;
    private int descriptorPoolCapacity;
    private int descriptorPoolUsed;
    private final List<Long> retiredPools = new ArrayList<>();
    // Primitive tables: recordPass reads both on every SPD pass of every dirty
    // mipmapped target, and the boxed maps boxed the VkFormat key (and unboxed
    // the Long/Boolean answer) on each of those reads. The pipeline table's
    // absent sentinel is -1, never a handle, so even a recorded VK_NULL_HANDLE
    // would answer exactly as the boxed table answered it.
    private final Int2LongOpenHashMap pipelinesByFormat = newPipelineTable();
    private final Int2BooleanOpenHashMap linearFilterByFormat = new Int2BooleanOpenHashMap();

    private static Int2LongOpenHashMap newPipelineTable() {
        Int2LongOpenHashMap table = new Int2LongOpenHashMap();
        table.defaultReturnValue(-1L);
        return table;
    }

    PackMipSpd(VulkanContext context) {
        this.context = context;
    }

    /**
     * Maps a colour {@code VkFormat} to its core GLSL 450 storage-image layout qualifier,
     * or {@code null} when the format should use the {@code vkCmdBlitImage} fallback.
     */
    static String glslFormatQualifier(int vkFormat) {
        return switch (vkFormat) {
            case VK_FORMAT_R8G8B8A8_UNORM -> "rgba8";
            case VK_FORMAT_B10G11R11_UFLOAT_PACK32 -> "r11f_g11f_b10f";
            case VK_FORMAT_R16G16B16A16_UNORM -> "rgba16";
            case VK_FORMAT_R16G16B16A16_SFLOAT -> "rgba16f";
            case VK_FORMAT_R32G32B32A32_SFLOAT -> "rgba32f";
            case VK_FORMAT_R16G16_UNORM -> "rg16";
            case VK_FORMAT_R16G16_SFLOAT -> "rg16f";
            case VK_FORMAT_R32G32_SFLOAT -> "rg32f";
            case VK_FORMAT_R8_UNORM -> "r8";
            case VK_FORMAT_R16_SFLOAT -> "r16f";
            case VK_FORMAT_R32_SFLOAT -> "r32f";
            default -> null;
        };
    }

    /** Returns how many SPD dispatches are required to generate mip levels {@code 1..mipLevels-1}. */
    static int passCountFor(int mipLevels) {
        if (mipLevels <= 1) {
            return 0;
        }
        return (mipLevels - 1 + MIPS_PER_PASS - 1) / MIPS_PER_PASS;
    }

    /** Whether a target format supports Compute SPD storage writes on this physical device. */
    boolean supportsFormat(int vkFormat) {
        if (glslFormatQualifier(vkFormat) == null) {
            return false;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFormatProperties props = VkFormatProperties.calloc(stack);
            vkGetPhysicalDeviceFormatProperties(context.physicalDevice(), vkFormat, props);
            return (props.optimalTilingFeatures() & VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT) != 0;
        }
    }

    /** Generates the GLSL 450 compute shader source for one storage-image format qualifier. */
    static String shaderSource(String formatQualifier) {
        return "#version 450\n"
                + "layout(local_size_x = 16, local_size_y = 16) in;\n"
                + "layout(set = 0, binding = 0) uniform sampler2D uSrc;\n"
                + "layout(" + formatQualifier + ", set = 0, binding = 1) writeonly uniform image2D uDst0;\n"
                + "layout(" + formatQualifier + ", set = 0, binding = 2) writeonly uniform image2D uDst1;\n"
                + "layout(" + formatQualifier + ", set = 0, binding = 3) writeonly uniform image2D uDst2;\n"
                + "layout(" + formatQualifier + ", set = 0, binding = 4) writeonly uniform image2D uDst3;\n"
                + "layout(push_constant) uniform PackMipSpdPush {\n"
                + "    int srcWidth;\n"
                + "    int srcHeight;\n"
                + "    int mipCountAndFlags;\n"
                + "} pc;\n"
                + "shared vec4 s_c[16][16];\n"
                + "void main() {\n"
                + "    uvec2 lid = gl_LocalInvocationID.xy;\n"
                + "    ivec2 p1 = ivec2(gl_GlobalInvocationID.xy);\n"
                + "    int w1 = max(1, pc.srcWidth >> 1);\n"
                + "    int h1 = max(1, pc.srcHeight >> 1);\n"
                + "    int mipCount = pc.mipCountAndFlags & 0xFF;\n"
                + "    bool useBilinear = (pc.mipCountAndFlags & 256) != 0\n"
                + "            && ((pc.srcWidth | pc.srcHeight) & 1) == 0\n"
                + "            && pc.srcWidth >= 2 && pc.srcHeight >= 2;\n"
                + "    vec4 v1 = vec4(0.0);\n"
                + "    if (p1.x < w1 && p1.y < h1) {\n"
                + "        if (useBilinear) {\n"
                + "            vec2 uv = (vec2(p1) * 2.0 + 1.0) / vec2(pc.srcWidth, pc.srcHeight);\n"
                + "            v1 = textureLod(uSrc, uv, 0.0);\n"
                + "        } else {\n"
                + "            ivec2 maxSrc = ivec2(pc.srcWidth - 1, pc.srcHeight - 1);\n"
                + "            ivec2 b = p1 * 2;\n"
                + "            vec4 c00 = texelFetch(uSrc, min(b, maxSrc), 0);\n"
                + "            vec4 c10 = texelFetch(uSrc, min(b + ivec2(1, 0), maxSrc), 0);\n"
                + "            vec4 c01 = texelFetch(uSrc, min(b + ivec2(0, 1), maxSrc), 0);\n"
                + "            vec4 c11 = texelFetch(uSrc, min(b + ivec2(1, 1), maxSrc), 0);\n"
                + "            v1 = (c00 + c10 + c01 + c11) * 0.25;\n"
                + "        }\n"
                + "        imageStore(uDst0, p1, v1);\n"
                + "    }\n"
                + "    if (mipCount <= 1) return;\n"
                + "    s_c[lid.y][lid.x] = v1;\n"
                + "    barrier();\n"
                + "    int w2 = max(1, w1 >> 1);\n"
                + "    int h2 = max(1, h1 >> 1);\n"
                + "    if ((lid.x & 1u) == 0u && (lid.y & 1u) == 0u) {\n"
                + "        ivec2 p2 = p1 >> 1;\n"
                + "        uint ox = (p1.x + 1 < w1) ? 1u : 0u;\n"
                + "        uint oy = (p1.y + 1 < h1) ? 1u : 0u;\n"
                + "        vec4 v2 = (s_c[lid.y][lid.x] + s_c[lid.y][lid.x + ox]\n"
                + "                 + s_c[lid.y + oy][lid.x] + s_c[lid.y + oy][lid.x + ox]) * 0.25;\n"
                + "        if (p2.x < w2 && p2.y < h2) {\n"
                + "            imageStore(uDst1, p2, v2);\n"
                + "        }\n"
                + "        s_c[lid.y][lid.x] = v2;\n"
                + "    }\n"
                + "    if (mipCount <= 2) return;\n"
                + "    barrier();\n"
                + "    int w3 = max(1, w2 >> 1);\n"
                + "    int h3 = max(1, h2 >> 1);\n"
                + "    if ((lid.x & 3u) == 0u && (lid.y & 3u) == 0u) {\n"
                + "        ivec2 p3 = p1 >> 2;\n"
                + "        uint ox = ((p1.x >> 1) + 1 < w2) ? 2u : 0u;\n"
                + "        uint oy = ((p1.y >> 1) + 1 < h2) ? 2u : 0u;\n"
                + "        vec4 v3 = (s_c[lid.y][lid.x] + s_c[lid.y][lid.x + ox]\n"
                + "                 + s_c[lid.y + oy][lid.x] + s_c[lid.y + oy][lid.x + ox]) * 0.25;\n"
                + "        if (p3.x < w3 && p3.y < h3) {\n"
                + "            imageStore(uDst2, p3, v3);\n"
                + "        }\n"
                + "        s_c[lid.y][lid.x] = v3;\n"
                + "    }\n"
                + "    if (mipCount <= 3) return;\n"
                + "    barrier();\n"
                + "    int w4 = max(1, w3 >> 1);\n"
                + "    int h4 = max(1, h3 >> 1);\n"
                + "    if ((lid.x & 7u) == 0u && (lid.y & 7u) == 0u) {\n"
                + "        ivec2 p4 = p1 >> 3;\n"
                + "        uint ox = ((p1.x >> 2) + 1 < w3) ? 4u : 0u;\n"
                + "        uint oy = ((p1.y >> 2) + 1 < h3) ? 4u : 0u;\n"
                + "        vec4 v4 = (s_c[lid.y][lid.x] + s_c[lid.y][lid.x + ox]\n"
                + "                 + s_c[lid.y + oy][lid.x] + s_c[lid.y + oy][lid.x + ox]) * 0.25;\n"
                + "        if (p4.x < w4 && p4.y < h4) {\n"
                + "            imageStore(uDst3, p4, v4);\n"
                + "        }\n"
                + "    }\n"
                + "}\n";
    }

    /** Allocates and writes static descriptor sets for one image's mip chain (called on image build). */
    long[] allocatePassSets(long[] mipViews) {
        int passes = passCountFor(mipViews.length);
        if (passes == 0) {
            return null;
        }
        ensureSharedObjects();
        ensureDescriptorPoolCapacity(passes);
        VkDevice device = context.device();
        long[] sets = new long[passes];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer layouts = stack.mallocLong(passes);
            for (int p = 0; p < passes; p++) {
                layouts.put(p, descriptorSetLayout);
            }
            VkDescriptorSetAllocateInfo allocInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                    .descriptorPool(descriptorPool)
                    .pSetLayouts(layouts);
            LongBuffer outSets = stack.mallocLong(passes);
            int res = vkAllocateDescriptorSets(device, allocInfo, outSets);
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkAllocateDescriptorSets(PackMipSpd) failed: " + res);
            }
            descriptorPoolUsed += passes;
            for (int p = 0; p < passes; p++) {
                sets[p] = outSets.get(p);
                int srcLevel = p * MIPS_PER_PASS;
                int lastAvailable = mipViews.length - 1;
                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(5, stack);
                VkDescriptorImageInfo.Buffer infos = VkDescriptorImageInfo.calloc(5, stack);
                infos.get(0)
                        .sampler(sampler)
                        .imageView(mipViews[srcLevel])
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                writes.get(0)
                        .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                        .dstSet(sets[p])
                        .dstBinding(0)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .pImageInfo(VkDescriptorImageInfo.create(infos.get(0).address(), 1));
                for (int i = 0; i < MIPS_PER_PASS; i++) {
                    int dstLevel = Math.min(srcLevel + 1 + i, lastAvailable);
                    infos.get(1 + i)
                            .sampler(VK_NULL_HANDLE)
                            .imageView(mipViews[dstLevel])
                            .imageLayout(VK_IMAGE_LAYOUT_GENERAL);
                    writes.get(1 + i)
                            .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                            .dstSet(sets[p])
                            .dstBinding(1 + i)
                            .descriptorCount(1)
                            .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                            .pImageInfo(VkDescriptorImageInfo.create(infos.get(1 + i).address(), 1));
                }
                vkUpdateDescriptorSets(device, writes, null);
            }
        }
        return sets;
    }

    /** Records one SPD compute pass (up to 4 mip levels). */
    void recordPass(VkCommandBuffer cmd, int vkFormat, long descriptorSet,
                    int srcWidth, int srcHeight, int mipCount) {
        recordPass(cmd, vkFormat, descriptorSet, srcWidth, srcHeight, mipCount, true);
    }

    /** Records one SPD compute pass, optionally skipping redundant pipeline rebinds in a chain. */
    void recordPass(VkCommandBuffer cmd, int vkFormat, long descriptorSet,
                    int srcWidth, int srcHeight, int mipCount, boolean bindPipeline) {
        long pipeline = pipelineForFormat(vkFormat);
        int w1 = Math.max(1, srcWidth >> 1);
        int h1 = Math.max(1, srcHeight >> 1);
        int packedMipCount = mipCount | (supportsLinearFilter(vkFormat) ? FLAG_USE_BILINEAR : 0);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (bindPipeline) {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
            }
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout,
                    0, stack.longs(descriptorSet), null);
            IntBuffer pc = stack.ints(srcWidth, srcHeight, packedMipCount);
            vkCmdPushConstants(cmd, pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, pc);
            vkCmdDispatch(cmd, (w1 + 15) / 16, (h1 + 15) / 16, 1);
        }
    }

    private boolean supportsLinearFilter(int vkFormat) {
        // containsKey separates "not yet probed" from a probed false, exactly
        // as the boxed table's null did.
        if (linearFilterByFormat.containsKey(vkFormat)) {
            return linearFilterByFormat.get(vkFormat);
        }
        boolean supported;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFormatProperties props = VkFormatProperties.calloc(stack);
            vkGetPhysicalDeviceFormatProperties(context.physicalDevice(), vkFormat, props);
            supported = (props.optimalTilingFeatures() & VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT) != 0;
        }
        linearFilterByFormat.put(vkFormat, supported);
        return supported;
    }

    /** Resets the static descriptor pools when {@link PackAttachments} destroys and rebuilds target images. */
    void resetDescriptorSets() {
        VkDevice device = context.device();
        for (long oldPool : retiredPools) {
            if (oldPool != VK_NULL_HANDLE) {
                vkDestroyDescriptorPool(device, oldPool, null);
            }
        }
        retiredPools.clear();
        if (descriptorPool != VK_NULL_HANDLE) {
            vkResetDescriptorPool(device, descriptorPool, 0);
            descriptorPoolUsed = 0;
        }
    }

    private void ensureSharedObjects() {
        if (descriptorSetLayout != VK_NULL_HANDLE) {
            return;
        }
        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(5, stack);
            bindings.get(0)
                    .binding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            for (int i = 0; i < MIPS_PER_PASS; i++) {
                bindings.get(1 + i)
                        .binding(1 + i)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                        .descriptorCount(1)
                        .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            VkDescriptorSetLayoutCreateInfo layoutInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                    .pBindings(bindings);
            LongBuffer handle = stack.mallocLong(1);
            int res = vkCreateDescriptorSetLayout(device, layoutInfo, null, handle);
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateDescriptorSetLayout(PackMipSpd) failed: " + res);
            }
            descriptorSetLayout = handle.get(0);

            VkPushConstantRange.Buffer pushRanges = VkPushConstantRange.calloc(1, stack);
            pushRanges.get(0)
                    .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT)
                    .offset(0)
                    .size(PUSH_BYTES);
            VkPipelineLayoutCreateInfo plInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                    .pSetLayouts(stack.longs(descriptorSetLayout))
                    .pPushConstantRanges(pushRanges);
            res = vkCreatePipelineLayout(device, plInfo, null, handle);
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkCreatePipelineLayout(PackMipSpd) failed: " + res);
            }
            pipelineLayout = handle.get(0);

            VkSamplerCreateInfo samplerInfo = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_LINEAR)
                    .minFilter(VK_FILTER_LINEAR)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .minLod(0.0f)
                    .maxLod(0.0f);
            res = vkCreateSampler(device, samplerInfo, null, handle);
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateSampler(PackMipSpd) failed: " + res);
            }
            sampler = handle.get(0);
        }
    }

    private void ensureDescriptorPoolCapacity(int additionalSets) {
        if (descriptorPool != VK_NULL_HANDLE && descriptorPoolUsed + additionalSets <= descriptorPoolCapacity) {
            return;
        }
        VkDevice device = context.device();
        if (descriptorPool != VK_NULL_HANDLE) {
            // Keep previously allocated sets valid until resetDescriptorSets() / close().
            retiredPools.add(descriptorPool);
            descriptorPool = VK_NULL_HANDLE;
        }
        int newCap = Math.max(128, additionalSets * 4);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(2, stack);
            sizes.get(0)
                    .type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(newCap);
            sizes.get(1)
                    .type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                    .descriptorCount(newCap * MIPS_PER_PASS);
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .maxSets(newCap)
                    .pPoolSizes(sizes);
            LongBuffer handle = stack.mallocLong(1);
            int res = vkCreateDescriptorPool(device, poolInfo, null, handle);
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateDescriptorPool(PackMipSpd) failed: " + res);
            }
            descriptorPool = handle.get(0);
            descriptorPoolCapacity = newCap;
            descriptorPoolUsed = 0;
        }
    }

    private long pipelineForFormat(int vkFormat) {
        long cached = pipelinesByFormat.get(vkFormat);
        if (cached != -1L) {
            return cached;
        }
        ensureSharedObjects();
        String qualifier = glslFormatQualifier(vkFormat);
        if (qualifier == null) {
            throw new IllegalArgumentException("Unsupported PackMipSpd format: " + vkFormat);
        }
        byte[] spirv = ModShaderCompiler.compileCompute(shaderSource(qualifier));
        VkDevice device = context.device();
        ByteBuffer code = MemoryUtil.memAlloc(spirv.length);
        long module = VK_NULL_HANDLE;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            code.put(spirv).flip();
            VkShaderModuleCreateInfo moduleInfo = VkShaderModuleCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO)
                    .pCode(code);
            LongBuffer handle = stack.mallocLong(1);
            int res = vkCreateShaderModule(device, moduleInfo, null, handle);
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateShaderModule(PackMipSpd) failed: " + res);
            }
            module = handle.get(0);

            VkComputePipelineCreateInfo.Buffer pipeInfo = VkComputePipelineCreateInfo.calloc(1, stack);
            pipeInfo.get(0)
                    .sType(VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO)
                    .layout(pipelineLayout)
                    .stage(VkPipelineShaderStageCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                            .stage(VK_SHADER_STAGE_COMPUTE_BIT)
                            .module(module)
                            .pName(stack.UTF8("main")));
            res = PipelineCreateCensus.createComputeUncached(device, pipeInfo, handle, "pack-mipspd");
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateComputePipelines(PackMipSpd) failed: " + res);
            }
            long pipeline = handle.get(0);
            pipelinesByFormat.put(vkFormat, pipeline);
            return pipeline;
        } finally {
            if (module != VK_NULL_HANDLE) {
                vkDestroyShaderModule(device, module, null);
            }
            MemoryUtil.memFree(code);
        }
    }

    @Override
    public void close() {
        VkDevice device = context.device();
        for (long pipeline : pipelinesByFormat.values()) {
            if (pipeline != VK_NULL_HANDLE) {
                vkDestroyPipeline(device, pipeline, null);
            }
        }
        pipelinesByFormat.clear();
        for (long oldPool : retiredPools) {
            if (oldPool != VK_NULL_HANDLE) {
                vkDestroyDescriptorPool(device, oldPool, null);
            }
        }
        retiredPools.clear();
        if (descriptorPool != VK_NULL_HANDLE) {
            vkDestroyDescriptorPool(device, descriptorPool, null);
            descriptorPool = VK_NULL_HANDLE;
            descriptorPoolCapacity = 0;
            descriptorPoolUsed = 0;
        }
        if (sampler != VK_NULL_HANDLE) {
            vkDestroySampler(device, sampler, null);
            sampler = VK_NULL_HANDLE;
        }
        if (pipelineLayout != VK_NULL_HANDLE) {
            vkDestroyPipelineLayout(device, pipelineLayout, null);
            pipelineLayout = VK_NULL_HANDLE;
        }
        if (descriptorSetLayout != VK_NULL_HANDLE) {
            vkDestroyDescriptorSetLayout(device, descriptorSetLayout, null);
            descriptorSetLayout = VK_NULL_HANDLE;
        }
    }
}
