package org.soutalab.facet.vulkan.pack;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRenderingCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkViewport;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.vulkan.DirectGlFrameBridge;
import org.soutalab.facet.vulkan.VulkanContext;
import org.soutalab.facet.vulkan.VulkanDepthFormat;
import org.soutalab.facet.vulkan.hal.VulkanDynamicRendering;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.VK_COMPARE_OP_ALWAYS;
import static org.lwjgl.vulkan.VK10.VK_CULL_MODE_NONE;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
import static org.lwjgl.vulkan.VK10.VK_DYNAMIC_STATE_SCISSOR;
import static org.lwjgl.vulkan.VK10.VK_DYNAMIC_STATE_VIEWPORT;
import static org.lwjgl.vulkan.VK10.VK_FILTER_NEAREST;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_FRONT_FACE_COUNTER_CLOCKWISE;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_BIND_POINT_GRAPHICS;
import static org.lwjgl.vulkan.VK10.VK_POLYGON_MODE_FILL;
import static org.lwjgl.vulkan.VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
import static org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_1_BIT;
import static org.lwjgl.vulkan.VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
import static org.lwjgl.vulkan.VK10.VK_SAMPLER_MIPMAP_MODE_NEAREST;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkCmdBindDescriptorSets;
import static org.lwjgl.vulkan.VK10.vkCmdBindPipeline;
import static org.lwjgl.vulkan.VK10.vkCmdDraw;
import static org.lwjgl.vulkan.VK10.vkCmdPushConstants;
import static org.lwjgl.vulkan.VK10.vkCmdSetScissor;
import static org.lwjgl.vulkan.VK10.vkCmdSetViewport;
import static org.lwjgl.vulkan.VK10.vkCreateDescriptorPool;
import static org.lwjgl.vulkan.VK10.vkCreateDescriptorSetLayout;
import static org.lwjgl.vulkan.VK10.vkCreateGraphicsPipelines;
import static org.lwjgl.vulkan.VK10.vkCreatePipelineLayout;
import static org.lwjgl.vulkan.VK10.vkCreateSampler;
import static org.lwjgl.vulkan.VK10.vkCreateShaderModule;
import static org.lwjgl.vulkan.VK10.vkDestroyDescriptorPool;
import static org.lwjgl.vulkan.VK10.vkDestroyDescriptorSetLayout;
import static org.lwjgl.vulkan.VK10.vkDestroyPipeline;
import static org.lwjgl.vulkan.VK10.vkDestroyPipelineLayout;
import static org.lwjgl.vulkan.VK10.vkDestroySampler;
import static org.lwjgl.vulkan.VK10.vkDestroyShaderModule;
import static org.lwjgl.vulkan.VK10.vkAllocateDescriptorSets;
import static org.lwjgl.vulkan.VK10.vkUpdateDescriptorSets;
import static org.lwjgl.vulkan.VK13.VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO;

/**
 * Seeds the main target's depth attachment from the shader pack's hand-free opaque world depth
 * ({@code depthtex2} / {@code depthtex1} / {@code depthtex0}) after {@code FinalPass}, so held
 * Lane 3 DirectGL world draws (e.g. GVCR2 / Flan's Mod vehicles) depth-test against pack world
 * geometry (tree leaves, terrain) instead of an untouched cleared main depth buffer (#1542).
 *
 * <p>Uses a depth-only fullscreen triangle pass so it works across any pack/main depth format
 * combination (e.g. {@code D32_SFLOAT} to {@code D32_SFLOAT_S8_UINT}) and respects
 * {@link org.soutalab.facet.vulkan.PresentFlip} Y-orientation matching {@code FinalPass}.
 */
final class PackMainDepthSeed implements AutoCloseable {

    private static final int DESCRIPTOR_SLOTS = 4;

    static final String VERT_GLSL = """
            #version 450
            layout(location = 0) out vec2 vUv;
            void main() {
                vec2 p = vec2((gl_VertexIndex & 1) * 2, (gl_VertexIndex & 2));
                vUv = p;
                gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
            }
            """;

    static final String FRAG_GLSL = """
            #version 450
            layout(set = 0, binding = 0) uniform sampler2D uDepth;
            layout(push_constant) uniform PC { int flipY; } pc;
            layout(location = 0) in vec2 vUv;
            void main() {
                vec2 uv = pc.flipY != 0 ? vec2(vUv.x, 1.0 - vUv.y) : vUv;
                gl_FragDepth = texture(uDepth, uv).r;
            }
            """;

    private final VulkanContext context;
    private boolean initialized;
    private boolean disabled;
    private long sampler = VK_NULL_HANDLE;
    private long descriptorSetLayout = VK_NULL_HANDLE;
    private long pipelineLayout = VK_NULL_HANDLE;
    private long descriptorPool = VK_NULL_HANDLE;
    private long[] descriptorSets = new long[0];
    private long vertModule = VK_NULL_HANDLE;
    private long fragModule = VK_NULL_HANDLE;
    private final Map<Integer, Long> pipelinesByDepthFormat = new HashMap<>();

    PackMainDepthSeed(VulkanContext context) {
        this.context = context;
    }

    /**
     * Selects the best hand-free world depth attachment for both Pack Hi-Z reduction and
     * main-target Lane 3 depth seeding (#1542):
     * <ol>
     *   <li>{@code depthtex2} when allocated and in a valid layout (opaque-only, never touched by HandPass).</li>
     *   <li>{@code depthtex1} when {@code !hasDistinctDepthtex2} (HandPass does not echo into it) and valid.</li>
     *   <li>{@code depthtex0} fallback when neither opaque snapshot exists.</li>
     * </ol>
     */
    static String selectWorldDepthTarget(boolean hasDistinctDepthtex2,
                                         long depthtex2Img, int depthtex2Layout,
                                         long depthtex1Img, int depthtex1Layout,
                                         long depthtex0Img, int depthtex0Layout) {
        if (depthtex2Img != VK_NULL_HANDLE && depthtex2Layout != VK_IMAGE_LAYOUT_UNDEFINED) {
            return "depthtex2";
        }
        if (!hasDistinctDepthtex2 && depthtex1Img != VK_NULL_HANDLE
                && depthtex1Layout != VK_IMAGE_LAYOUT_UNDEFINED) {
            return "depthtex1";
        }
        if (depthtex0Img != VK_NULL_HANDLE && depthtex0Layout != VK_IMAGE_LAYOUT_UNDEFINED) {
            return "depthtex0";
        }
        return null;
    }

    boolean record(VkCommandBuffer cmd, int slot, long srcDepthView,
                   ActiveRenderTargets main, DirectGlFrameBridge.MainImages mainImgs,
                   boolean flipY) {
        if (disabled || context == null || cmd == null || srcDepthView == VK_NULL_HANDLE
                || main == null || main.depthAttachment() == null
                || mainImgs == null || mainImgs.depthImage() == VK_NULL_HANDLE
                || main.width() <= 0 || main.height() <= 0) {
            return false;
        }
        if (!ensureInitialized()) {
            return false;
        }
        int depthFormat = main.depthAttachment().format();
        long pipeline = pipelineFor(depthFormat);
        if (pipeline == VK_NULL_HANDLE) {
            return false;
        }
        long descriptorSet = descriptorSets[Math.floorMod(slot, descriptorSets.length)];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorImageInfo.Buffer imgInfo = VkDescriptorImageInfo.calloc(1, stack);
            imgInfo.get(0)
                    .sampler(sampler)
                    .imageView(srcDepthView)
                    .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

            VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
            write.get(0)
                    .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(descriptorSet)
                    .dstBinding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .pImageInfo(imgInfo);
            vkUpdateDescriptorSets(context.device(), write, null);

            ActiveRenderTargets.RenderTargetView depthOnly = new ActiveRenderTargets.RenderTargetView(
                    main.depthAttachment().imageViewHandle(),
                    depthFormat,
                    ActiveRenderTargets.LoadOp.DONT_CARE,
                    ActiveRenderTargets.StoreOp.STORE);
            ActiveRenderTargets depthTargets = new ActiveRenderTargets(
                    List.of(), depthOnly, main.width(), main.height());
            VulkanDynamicRendering.beginRendering(cmd, stack, depthTargets, null, 1.0f, 0,
                    mainImgs.colorLayout(), mainImgs.depthLayout(), mainImgs.stencilAttached());
            try {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
                VkViewport.Buffer vp = VkViewport.calloc(1, stack);
                vp.get(0).x(0f).y(0f).width(main.width()).height(main.height()).minDepth(0f).maxDepth(1f);
                vkCmdSetViewport(cmd, 0, vp);

                VkRect2D.Buffer sc = VkRect2D.calloc(1, stack);
                sc.get(0).offset().set(0, 0);
                sc.get(0).extent().set(main.width(), main.height());
                vkCmdSetScissor(cmd, 0, sc);

                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelineLayout,
                        0, stack.longs(descriptorSet), null);
                vkCmdPushConstants(cmd, pipelineLayout, VK_SHADER_STAGE_FRAGMENT_BIT, 0,
                        stack.ints(flipY ? 1 : 0));
                vkCmdDraw(cmd, 3, 1, 0, 0);
            } finally {
                VulkanDynamicRendering.endRendering(cmd);
            }
        }
        return true;
    }

    private boolean ensureInitialized() {
        if (initialized) {
            return true;
        }
        if (disabled) {
            return false;
        }
        VkDevice device = context.device();
        if (device == null) {
            disabled = true;
            return false;
        }
        byte[] vertSpv = ModShaderCompiler.compile(VERT_GLSL, true);
        byte[] fragSpv = ModShaderCompiler.compile(FRAG_GLSL, false);
        if (vertSpv == null || fragSpv == null) {
            disabled = true;
            return false;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vertModule = createShaderModule(device, stack, vertSpv);
            fragModule = createShaderModule(device, stack, fragSpv);
            if (vertModule == VK_NULL_HANDLE || fragModule == VK_NULL_HANDLE) {
                close();
                disabled = true;
                return false;
            }

            VkSamplerCreateInfo samplerInfo = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_NEAREST)
                    .minFilter(VK_FILTER_NEAREST)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .maxLod(0f);
            LongBuffer pSampler = stack.mallocLong(1);
            if (vkCreateSampler(device, samplerInfo, null, pSampler) != VK_SUCCESS) {
                close();
                disabled = true;
                return false;
            }
            sampler = pSampler.get(0);

            VkDescriptorSetLayoutBinding.Buffer binding = VkDescriptorSetLayoutBinding.calloc(1, stack);
            binding.get(0)
                    .binding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            VkDescriptorSetLayoutCreateInfo dslInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                    .pBindings(binding);
            LongBuffer pDsl = stack.mallocLong(1);
            if (vkCreateDescriptorSetLayout(device, dslInfo, null, pDsl) != VK_SUCCESS) {
                close();
                disabled = true;
                return false;
            }
            descriptorSetLayout = pDsl.get(0);

            VkPushConstantRange.Buffer pcRange = VkPushConstantRange.calloc(1, stack);
            pcRange.get(0)
                    .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT)
                    .offset(0)
                    .size(4);
            VkPipelineLayoutCreateInfo plInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                    .pSetLayouts(stack.longs(descriptorSetLayout))
                    .pPushConstantRanges(pcRange);
            LongBuffer pPl = stack.mallocLong(1);
            if (vkCreatePipelineLayout(device, plInfo, null, pPl) != VK_SUCCESS) {
                close();
                disabled = true;
                return false;
            }
            pipelineLayout = pPl.get(0);

            VkDescriptorPoolSize.Buffer poolSize = VkDescriptorPoolSize.calloc(1, stack);
            poolSize.get(0)
                    .type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(DESCRIPTOR_SLOTS);
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .maxSets(DESCRIPTOR_SLOTS)
                    .pPoolSizes(poolSize);
            LongBuffer pPool = stack.mallocLong(1);
            if (vkCreateDescriptorPool(device, poolInfo, null, pPool) != VK_SUCCESS) {
                close();
                disabled = true;
                return false;
            }
            descriptorPool = pPool.get(0);

            LongBuffer layouts = stack.mallocLong(DESCRIPTOR_SLOTS);
            for (int i = 0; i < DESCRIPTOR_SLOTS; i++) {
                layouts.put(i, descriptorSetLayout);
            }
            VkDescriptorSetAllocateInfo allocInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                    .descriptorPool(descriptorPool)
                    .pSetLayouts(layouts);
            LongBuffer pSets = stack.mallocLong(DESCRIPTOR_SLOTS);
            if (vkAllocateDescriptorSets(device, allocInfo, pSets) != VK_SUCCESS) {
                close();
                disabled = true;
                return false;
            }
            descriptorSets = new long[DESCRIPTOR_SLOTS];
            for (int i = 0; i < DESCRIPTOR_SLOTS; i++) {
                descriptorSets[i] = pSets.get(i);
            }
            initialized = true;
            return true;
        }
    }

    private long pipelineFor(int depthFormat) {
        Long cached = pipelinesByDepthFormat.get(depthFormat);
        if (cached != null) {
            return cached;
        }
        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
            stages.get(0)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_VERTEX_BIT)
                    .module(vertModule)
                    .pName(stack.UTF8("main"));
            stages.get(1)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_FRAGMENT_BIT)
                    .module(fragModule)
                    .pName(stack.UTF8("main"));

            VkPipelineVertexInputStateCreateInfo vertexInput = VkPipelineVertexInputStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO);
            VkPipelineInputAssemblyStateCreateInfo inputAssembly = VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO)
                    .topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
            VkPipelineViewportStateCreateInfo viewportState = VkPipelineViewportStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO)
                    .viewportCount(1)
                    .scissorCount(1);
            VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO)
                    .polygonMode(VK_POLYGON_MODE_FILL)
                    .cullMode(VK_CULL_MODE_NONE)
                    .frontFace(VK_FRONT_FACE_COUNTER_CLOCKWISE)
                    .lineWidth(1.0f);
            VkPipelineMultisampleStateCreateInfo msaa = VkPipelineMultisampleStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO)
                    .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
            VkPipelineDepthStencilStateCreateInfo depthStencil = VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO)
                    .depthTestEnable(true)
                    .depthWriteEnable(true)
                    .depthCompareOp(VK_COMPARE_OP_ALWAYS);
            VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO)
                    .attachmentCount(0);
            VkPipelineDynamicStateCreateInfo dynamicState = VkPipelineDynamicStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO)
                    .pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));

            VkPipelineRenderingCreateInfo rendering = VkPipelineRenderingCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO)
                    .colorAttachmentCount(0)
                    .depthAttachmentFormat(depthFormat)
                    .stencilAttachmentFormat(VulkanDepthFormat.hasStencil(depthFormat)
                            ? depthFormat : VK_FORMAT_UNDEFINED);

            VkGraphicsPipelineCreateInfo.Buffer gpci = VkGraphicsPipelineCreateInfo.calloc(1, stack);
            gpci.get(0)
                    .sType(VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO)
                    .pNext(rendering.address())
                    .pStages(stages)
                    .pVertexInputState(vertexInput)
                    .pInputAssemblyState(inputAssembly)
                    .pViewportState(viewportState)
                    .pRasterizationState(raster)
                    .pMultisampleState(msaa)
                    .pDepthStencilState(depthStencil)
                    .pColorBlendState(blend)
                    .pDynamicState(dynamicState)
                    .layout(pipelineLayout);

            LongBuffer pPipeline = stack.mallocLong(1);
            if (vkCreateGraphicsPipelines(device, VK_NULL_HANDLE, gpci, null, pPipeline) != VK_SUCCESS) {
                return VK_NULL_HANDLE;
            }
            long handle = pPipeline.get(0);
            pipelinesByDepthFormat.put(depthFormat, handle);
            return handle;
        }
    }

    private static long createShaderModule(VkDevice device, MemoryStack stack, byte[] spv) {
        ByteBuffer code = stack.malloc(spv.length);
        code.put(spv).flip();
        VkShaderModuleCreateInfo info = VkShaderModuleCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO)
                .pCode(code);
        LongBuffer pModule = stack.mallocLong(1);
        return vkCreateShaderModule(device, info, null, pModule) == VK_SUCCESS
                ? pModule.get(0) : VK_NULL_HANDLE;
    }

    @Override
    public void close() {
        VkDevice device = context == null ? null : context.device();
        if (device != null) {
            for (long pipeline : pipelinesByDepthFormat.values()) {
                if (pipeline != VK_NULL_HANDLE) {
                    vkDestroyPipeline(device, pipeline, null);
                }
            }
            if (descriptorPool != VK_NULL_HANDLE) {
                vkDestroyDescriptorPool(device, descriptorPool, null);
            }
            if (pipelineLayout != VK_NULL_HANDLE) {
                vkDestroyPipelineLayout(device, pipelineLayout, null);
            }
            if (descriptorSetLayout != VK_NULL_HANDLE) {
                vkDestroyDescriptorSetLayout(device, descriptorSetLayout, null);
            }
            if (sampler != VK_NULL_HANDLE) {
                vkDestroySampler(device, sampler, null);
            }
            if (vertModule != VK_NULL_HANDLE) {
                vkDestroyShaderModule(device, vertModule, null);
            }
            if (fragModule != VK_NULL_HANDLE) {
                vkDestroyShaderModule(device, fragModule, null);
            }
        }
        pipelinesByDepthFormat.clear();
        descriptorPool = VK_NULL_HANDLE;
        descriptorSets = new long[0];
        pipelineLayout = VK_NULL_HANDLE;
        descriptorSetLayout = VK_NULL_HANDLE;
        sampler = VK_NULL_HANDLE;
        vertModule = VK_NULL_HANDLE;
        fragModule = VK_NULL_HANDLE;
        initialized = false;
    }
}
