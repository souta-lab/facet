package org.soutalab.facet.vulkan;

import org.lwjgl.system.MemoryStack;
import org.soutalab.facet.vulkan.hal.VulkanDynamicRendering;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkVertexInputAttributeDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDescription;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

/**
 * The colour family's only pipeline form since Stage 5 stage 6: {@code POSITION_COLOR}
 * vertices whose per-group block comes from the draw records.
 *
 * <p>This class is the record-reading twin the family's deleted per-group class grew through
 * its {@code createRecords} factory, separated into its own class when the per-group
 * form was deleted (stage 6 slice S6-b): the records form is no longer a variant of anything
 * - it is the family. The layout declares the records set at set 0 and nothing else; the
 * vertex stage reads the block from the records buffer by {@code gl_InstanceIndex}, and the
 * fragment stage still takes the alpha reference and the current colour from the push range
 * the layout declares for it (208 bytes), which the batch draw sink and the direct fallback
 * push per entry from the record bytes themselves.
 *
 * <p>The line variant is a topology, not a family: {@link #createForLines} builds the same
 * records pipeline with a line-list assembly, the form the selection outline's batches take
 * now that a line group can also be captured or drawn directly through its twin. The point
 * variant ({@link #createForPoints}) is the same shape with a point-list assembly; the
 * family's vertex shaders write the record's supplied point size (the record pad's x) as
 * {@code gl_PointSize}, which is what a point rasterization consumes (the other topologies
 * ignore the value).
 *
 * <p>Threading: render thread only (creation also runs on the pipeline prewarm thread, as
 * every immediate family's does, through {@link ImmediateRecordsPipelines}).
 */
public final class VulkanImmediateColourRecordsPipeline {
    /** {@code POSITION_COLOR}: 3 floats position and 4 unsigned bytes colour. */
    public static final int VERTEX_BYTES = 16;
    // 208 since the fixed-function fog landed: the fragment stage reads the fog block at 128..207 (colour, params and
    // the model view the fog coordinate is computed from), so the pipeline layout's range has to cover it. This is the
    // size the lit ITEM pipeline has required of the device since the lighting block arrived, so it asks for nothing
    // the tree did not already.
    private static final int PUSH_CONSTANT_BYTES = 208;

    private final VulkanContext context;
    private final int colorFormat;
    private final int depthFormat;
    /**
     * How many colour attachments the pass this pipeline is built against attaches. The blend state is
     * replicated once per attachment when the pipeline is created - the mod-program multi-target form,
     * because GL has one blend state for all draw buffers and the per-buffer form is not captured.
     */
    private final int colorAttachments;
    /** The records set layout, owned by {@link InstanceDataStore}; this pipeline only references it. */
    private final long recordsLayout;

    private long pipelineLayout = VK_NULL_HANDLE;
    private long pipeline = VK_NULL_HANDLE;

    private final VulkanColorBlendState colorBlend;
    private final boolean depthTest;
    private final boolean depthWrite;
    private final int cull;
    /** The encoded polygon mode this pipeline baked (#1822); see {@link VulkanPolygonModeState}. */
    private final int polygonMode;
    /** The encoded logic op this pipeline baked (#1822); see {@link VulkanLogicOpState}. */
    private final int logicOp;
    /** Draw line lists instead of triangles: the selection outline and other line batches. */
    private final boolean lines;
    /** Draw point lists instead of triangles: {@code GL_POINTS} batches. */
    private final boolean points;
    /** The Vulkan compare op the mirrored {@code glDepthFunc} mapped to. */
    private final int depthCompareOp;

    private VulkanImmediateColourRecordsPipeline(VulkanContext context, int colorFormat, int depthFormat,
            VulkanColorBlendState colorBlend, boolean depthTest, boolean depthWrite, int cull, int polygonMode, int logicOp,
            boolean lines, boolean points, int depthCompareOp, long recordsSetLayout,
            int colorAttachments) {
        this.context = context;
        this.colorFormat = colorFormat;
        this.depthFormat = depthFormat;
        this.colorBlend = colorBlend;
        this.depthTest = depthTest;
        this.depthWrite = depthWrite;
        this.cull = cull;
        this.polygonMode = polygonMode;
        this.logicOp = logicOp;
        this.lines = lines;
        this.points = points;
        this.depthCompareOp = depthCompareOp;
        this.recordsLayout = recordsSetLayout;
        this.colorAttachments = Math.max(1, colorAttachments);
    }

    /**
     * Creates the triangle form for one drawing state: the blend factors, blend equations and
     * colour write mask the batch was captured under (BH-07, BH-10), the depth test and its
     * write mask, and face culling, read from the draw records at draw time.
     */
    public static VulkanImmediateColourRecordsPipeline create(VulkanContext context, int colorFormat, int depthFormat,
            VulkanColorBlendState colorBlend, boolean depthTest, boolean depthWrite, int cull, int polygonMode, int logicOp,
            int depthCompareOp, long recordsSetLayout, int colorAttachments) {
        return build(new VulkanImmediateColourRecordsPipeline(context, colorFormat, depthFormat, colorBlend,
                depthTest, depthWrite, cull, polygonMode, logicOp, false, false, depthCompareOp, recordsSetLayout,
                colorAttachments));
    }

    /**
     * The line-list variant.
     * <p>
     * Minecraft draws the block-selection outline with {@code GL_LINE_STRIP}, and a line batch
     * expanded to a line list cannot be drawn by a triangle pipeline. Whether the width OpenGL
     * was asked for can be honoured is decided by the caller from the device's {@code wideLines}
     * and line-width range before this is built at all, so this factory simply builds the
     * variant it is told to. The honoured width itself is not a build input (R-155): the line
     * variant declares it dynamic, and the caller sets each group's captured width with
     * {@code vkCmdSetLineWidth} before the group's draw.
     */
    public static VulkanImmediateColourRecordsPipeline createForLines(VulkanContext context, int colorFormat, int depthFormat,
            VulkanColorBlendState colorBlend, boolean depthTest, boolean depthWrite, int cull, int polygonMode, int logicOp,
            int depthCompareOp, long recordsSetLayout, int colorAttachments) {
        return build(new VulkanImmediateColourRecordsPipeline(context, colorFormat, depthFormat, colorBlend,
                depthTest, depthWrite, cull, polygonMode, logicOp, true, false, depthCompareOp, recordsSetLayout,
                colorAttachments));
    }

    /**
     * The point-list variant.
     * <p>
     * A {@code GL_POINTS} batch expanded to one vertex per point cannot be drawn by a triangle
     * pipeline. The size is not a pipeline property here: it travels per group in the draw
     * record's pad, the family's vertex shaders write it as {@code gl_PointSize}, and the
     * accept path counts the batches whose ask the device's effective range still clamps
     * (pointBatchesNarrowed), on the line width's terms.
     */
    public static VulkanImmediateColourRecordsPipeline createForPoints(VulkanContext context, int colorFormat, int depthFormat,
            VulkanColorBlendState colorBlend, boolean depthTest, boolean depthWrite, int cull, int polygonMode, int logicOp,
            int depthCompareOp, long recordsSetLayout, int colorAttachments) {
        return build(new VulkanImmediateColourRecordsPipeline(context, colorFormat, depthFormat, colorBlend,
                depthTest, depthWrite, cull, polygonMode, logicOp, false, true, depthCompareOp, recordsSetLayout,
                colorAttachments));
    }

    private static VulkanImmediateColourRecordsPipeline build(VulkanImmediateColourRecordsPipeline result) {
        if (result.context == null || result.colorFormat == VK_FORMAT_UNDEFINED) {
            throw new IllegalArgumentException("context and color format must be set");
        }
        if (result.colorBlend == null) {
            throw new IllegalArgumentException("colorBlend must be set");
        }
        if (result.recordsLayout == VK_NULL_HANDLE) {
            throw new IllegalStateException("the records pipeline needs the records set layout");
        }
        // BH-20: the two stages are one transaction. createPipeline() can throw after the layout exists - a shader
        // module that will not compile, a vkCreateGraphicsPipelines refusal - and the layout handles then had no owner
        // left to release them, because the object is never returned and its delete() is therefore never called. The
        // rollback releases exactly what the stages created (delete() null-checks each handle), which is what makes
        // "created equals destroyed" true when a native constructor fails partway.
        try {
            result.createPipelineLayout();
            result.createPipeline();
        } catch (RuntimeException | LinkageError error) {
            VulkanImmediateTextureRecordsPipeline.BUILD_ROLLBACKS.incrementAndGet();
            result.delete();
            throw error;
        }
        return result;
    }

    /** {@return whether this pipeline writes depth} - an opaque group can be reordered only when the answer is yes. */
    int facet$colorFormat() {
        return this.colorFormat;
    }

    public boolean facet$depthWrites() {
        return this.depthWrite;
    }

    /** {@return whether this pipeline tests depth} - reordering opaque groups is only equivalent when it does. */
    public boolean facet$depthTests() {
        return this.depthTest;
    }

    /** {@return whether this pipeline blends} - a blended group keeps its arrival order. */
    public boolean facet$blends() {
        return this.colorBlend != null && this.colorBlend.facet$blends();
    }

    /** {@return the blend state this pipeline was built with}. */
    public VulkanColorBlendState facet$colorBlend() {
        return this.colorBlend;
    }

    /**
     * {@return this pipeline's Vulkan handle, or 0 when it has none}.
     * <p>
     * A silent draw for a zero handle is the failure this accessor exists to rule out: a probe
     * that rewrites a group's vertices and still sees nothing in the picture has to be able to
     * rule out "the draw never happened" before it accuses the fragment stage.
     */
    public long facet$handle() {
        return this.pipeline;
    }

    /**
     * The front face this pipeline's rasterizer baked, from its captured cull state. The pipeline
     * declares VK_DYNAMIC_STATE_FRONT_FACE (P21), so the value is only the base: the recorder's
     * issuer inverts it while the draw target is the borrowed present image.
     */
    public int facet$frontFace() {
        return VulkanCullState.vkFrontFace(this.cull);
    }

    /** {@return this pipeline's layout handle} (the batch draw sink binds the records set against it). */
    public long facet$pipelineLayout() {
        return this.pipelineLayout;
    }

    /**
     * {@return the push-constant block size this family's fragment stage declares}: zero in the narrow form,
     * whose fragment stage declares no push block at all - its alpha reference and fog arrive as flat varyings
     * off the record (see {@code immediate_color_fallback.frag}) - so its entries push nothing either.
     */
    private boolean facet$usesZeroPushShader() {
        return this.context.facet$pushConstantFallback()
                || (Lane2ImmediateRecorder.BATCH_MDI_ENABLED
                    && this.context.multiDrawIndirectEnabled()
                    && this.context.drawIndirectFirstInstanceEnabled());
    }

    public int facet$pushConstantBytes() {
        if (facet$usesZeroPushShader()) {
            return 0;
        }
        return this.context.facet$pushConstantFallback() ? 0 : PUSH_CONSTANT_BYTES;
    }

    /** {@return whether face culling is on}. */
    public boolean facet$culls() {
        return VulkanCullState.culls(this.cull);
    }

    /** {@return the encoded cull state (enable, face and winding) this pipeline was built with}. */
    public int facet$cullState() {
        return this.cull;
    }

    /** {@return the depth compare op this pipeline was built with}. */
    public int facet$depthCompareOp() {
        return this.depthCompareOp;
    }

    /** {@return how many colour attachments this pipeline's blend state was replicated for}. */
    public int facet$colorAttachments() {
        return this.colorAttachments;
    }

    /** {@return whether this is the line-list variant}. */
    public boolean facet$lines() {
        return this.lines;
    }

    /** {@return whether this is the point-list variant}. */
    public boolean facet$points() {
        return this.points;
    }

    public int vertexBytes() {
        return VERTEX_BYTES;
    }

    public void delete() {
        // Capture: a deferred teardown must destroy these handles, not whatever this object is rebuilt into later.
        long pipelineToDestroy = this.pipeline;
        long pipelineLayoutToDestroy = this.pipelineLayout;
        this.pipeline = VK_NULL_HANDLE;
        this.pipelineLayout = VK_NULL_HANDLE;
        if (this.context.facet$mayBeInUse()) {
            // The open recording can have bound this pipeline; destroying it invalidates the recording. Deferred to
            // the frame boundary, where the frame's recording has been ended and submitted.
            this.context.facet$retireCleanup("immediate.delete", () -> {
                if (pipelineToDestroy != VK_NULL_HANDLE) {
                    vkDestroyPipeline(this.context.device(), pipelineToDestroy, null);
                }
                if (pipelineLayoutToDestroy != VK_NULL_HANDLE) {
                    vkDestroyPipelineLayout(this.context.device(), pipelineLayoutToDestroy, null);
                }
            });
            return;
        }
        if (pipelineToDestroy != VK_NULL_HANDLE) {
            vkDestroyPipeline(this.context.device(), pipelineToDestroy, null);
        }
        if (pipelineLayoutToDestroy != VK_NULL_HANDLE) {
            vkDestroyPipelineLayout(this.context.device(), pipelineLayoutToDestroy, null);
        }
    }

    private void createPipelineLayout() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineLayoutCreateInfo create = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default();
            create.pSetLayouts(stack.longs(this.recordsLayout));
            if (!facet$usesZeroPushShader()) {
                // The narrow form's fragment stage declares no push block, so its layout declares no range: a
                // 208-byte range is exactly what a 128-byte device cannot host.
                VkPushConstantRange.Buffer fragmentRange = VkPushConstantRange.calloc(1, stack);
                fragmentRange.get(0).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT).offset(0).size(PUSH_CONSTANT_BYTES);
                create.pPushConstantRanges(fragmentRange);
            }
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreatePipelineLayout(this.context.device(), create, null, handle),
                    "vkCreatePipelineLayout(immediate colour records)");
            this.pipelineLayout = handle.get(0);
        }
    }

    private void createPipeline() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            boolean pushFallback = facet$usesZeroPushShader();
            ByteBuffer vertexCode = SpirvShaders.load(pushFallback
                    ? SpirvShaders.IMMEDIATE_COLOR_FALLBACK_VERTEX : SpirvShaders.IMMEDIATE_COLOR_RECORDS_VERTEX);
            ByteBuffer fragmentCode = SpirvShaders.load(pushFallback
                    ? SpirvShaders.IMMEDIATE_COLOR_FALLBACK_FRAGMENT : SpirvShaders.IMMEDIATE_COLOR_FRAGMENT);
            long vertexModule = VK_NULL_HANDLE;
            long fragmentModule = VK_NULL_HANDLE;
            try {
                VkShaderModuleCreateInfo moduleInfo = VkShaderModuleCreateInfo.calloc(stack).sType$Default();
                LongBuffer handle = stack.mallocLong(1);
                moduleInfo.pCode(vertexCode);
                check(vkCreateShaderModule(this.context.device(), moduleInfo, null, handle),
                        "vkCreateShaderModule(immediate vertex)");
                vertexModule = handle.get(0);
                moduleInfo.pCode(fragmentCode);
                check(vkCreateShaderModule(this.context.device(), moduleInfo, null, handle),
                        "vkCreateShaderModule(immediate fragment)");
                fragmentModule = handle.get(0);

                VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
                stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vertexModule)
                        .pName(stack.UTF8("main"));
                stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fragmentModule)
                        .pName(stack.UTF8("main"));

                VkVertexInputBindingDescription.Buffer binding = VkVertexInputBindingDescription.calloc(1, stack);
                binding.get(0).binding(0).stride(VERTEX_BYTES).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
                VkVertexInputAttributeDescription.Buffer attributes =
                        VkVertexInputAttributeDescription.calloc(2, stack);
                attributes.get(0).location(0).binding(0).format(VK_FORMAT_R32G32B32_SFLOAT).offset(0);
                attributes.get(1).location(1).binding(0).format(VK_FORMAT_R8G8B8A8_UNORM).offset(12);
                VkPipelineVertexInputStateCreateInfo vertexInput =
                        VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                                .pVertexBindingDescriptions(binding)
                                .pVertexAttributeDescriptions(attributes);

                VkPipelineInputAssemblyStateCreateInfo assembly =
                        VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default()
                                .topology(this.points ? VK_PRIMITIVE_TOPOLOGY_POINT_LIST
                                        : this.lines ? VK_PRIMITIVE_TOPOLOGY_LINE_LIST
                                        : VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
                VkPipelineViewportStateCreateInfo viewport =
                        VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default()
                                .viewportCount(1).scissorCount(1);
                VkPipelineRasterizationStateCreateInfo raster =
                        VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
                                .polygonMode(VulkanPolygonModeState.vkPolygonMode(this.polygonMode,
                                        this.context.fillModeNonSolidEnabled()))
                                // BH-11: the depth bias is command state (vkCmdSetDepthBias) so one pipeline serves every
                                // polygon offset the game sets; the enable bit is what has to be declared here, and it is a
                                // rasterization field - the multisample state next door has no such member.
                                .depthBiasEnable(true)
                                // The enable, the face and the winding are one encoded state (VulkanCullState): a
                                // mod's glCullFace(GL_FRONT) or glFrontFace(GL_CW) selects its own pipeline here
                                // instead of being drawn with GL's default pair.
                                .cullMode(VulkanCullState.vkCullMode(this.cull))
                                .frontFace(VulkanCullState.vkFrontFace(this.cull))
                                // R-155: for the line variant the width is command state too (declared dynamic
                                // below), so this baked value never applies there - the recorder sets each line
                                // group's captured width with vkCmdSetLineWidth before its draw. The triangle and
                                // point variants keep the baked 1.0, which their rasterization never reads.
                                .lineWidth(1.0f);
                VkPipelineMultisampleStateCreateInfo multisample =
                        VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
                                .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
                VkPipelineDepthStencilStateCreateInfo depth =
                        VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
                                .depthTestEnable(this.depthTest)
                                .depthWriteEnable(this.depthWrite)
                                .depthCompareOp(this.depthCompareOp);
                // #1822: GL's stencil defaults baked, the stencil states declared dynamic below.
                Lane2StencilState.bakeGlDefaults(depth);
                // One blend state per colour attachment of the pass this pipeline is built against: GL
                // has one blend state for all draw buffers unless a mod sets the per-buffer form, which
                // the capture does not hold, so the batch's state is replicated - the same form
                // VulkanModProgramPipeline's multi-target build uses. A one-colour pass keeps exactly
                // the single state this always built.
                int blendCount = Math.max(1, this.colorAttachments);
                VkPipelineColorBlendAttachmentState.Buffer blendAttachment =
                        VkPipelineColorBlendAttachmentState.calloc(blendCount, stack);
                for (int i = 0; i < blendCount; i++) {
                    blendAttachment.get(i)
                            .blendEnable(this.colorBlend.blend())
                            .srcColorBlendFactor(this.colorBlend.srcColor())
                            .dstColorBlendFactor(this.colorBlend.dstColor())
                            .colorBlendOp(this.colorBlend.colorOp())
                            .srcAlphaBlendFactor(this.colorBlend.srcAlpha())
                            .dstAlphaBlendFactor(this.colorBlend.dstAlpha())
                            .alphaBlendOp(this.colorBlend.alphaOp())
                            .colorWriteMask(this.colorBlend.writeMask());
                }
                VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo.calloc(stack)
                        .sType$Default().logicOpEnable(VulkanLogicOpState.vkLogicOpEnable(this.logicOp,
                                this.context.logicOpEnabled()))
                        .logicOp(VulkanLogicOpState.vkLogicOp(this.logicOp)).pAttachments(blendAttachment);
                VkPipelineDynamicStateCreateInfo dynamic = VkPipelineDynamicStateCreateInfo.calloc(stack)
                        .sType$Default()
                        // R-155: the line variant also declares VK_DYNAMIC_STATE_LINE_WIDTH - one pipeline
                        // per drawing state then serves every width the device honours, and the width rides
                        // the group instead of the pipeline cache key (a per-width cache would multiply
                        // pipelines by a continuous value). Only the line variant declares it: the width is
                        // meaningless to the other topologies, and a state no draw may need stays undeclared.
                        // P21: every variant declares VK_DYNAMIC_STATE_FRONT_FACE - the issuer sets the
                        // baked face (possibly flipped for the borrowed target) at every bind.
                        // #1822: every variant declares the five stencil states too - the draw seats
                        // issue each group's GL stencil state (Lane2StencilState).
                        .pDynamicStates(this.lines
                                ? stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR,
                                        VK_DYNAMIC_STATE_BLEND_CONSTANTS,
                                        org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_FRONT_FACE,
                                        org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_CULL_MODE,
                                        org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_DEPTH_TEST_ENABLE,
                                        org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_DEPTH_WRITE_ENABLE,
                                        org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_DEPTH_COMPARE_OP,
                                        org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_STENCIL_TEST_ENABLE,
                                        org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_STENCIL_OP,
                                        VK_DYNAMIC_STATE_STENCIL_COMPARE_MASK, VK_DYNAMIC_STATE_STENCIL_WRITE_MASK,
                                        VK_DYNAMIC_STATE_STENCIL_REFERENCE,
                                        VK_DYNAMIC_STATE_DEPTH_BIAS, VK_DYNAMIC_STATE_LINE_WIDTH)
                                : stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR,
                                        VK_DYNAMIC_STATE_BLEND_CONSTANTS,
                                        org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_FRONT_FACE,
                                        org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_CULL_MODE,
                                        org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_DEPTH_TEST_ENABLE,
                                        org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_DEPTH_WRITE_ENABLE,
                                        org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_DEPTH_COMPARE_OP,
                                        org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_STENCIL_TEST_ENABLE,
                                        org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_STENCIL_OP,
                                        VK_DYNAMIC_STATE_STENCIL_COMPARE_MASK, VK_DYNAMIC_STATE_STENCIL_WRITE_MASK,
                                        VK_DYNAMIC_STATE_STENCIL_REFERENCE,
                                        VK_DYNAMIC_STATE_DEPTH_BIAS));

                VkGraphicsPipelineCreateInfo.Buffer create = VkGraphicsPipelineCreateInfo.calloc(1, stack);
                create.get(0).sType$Default()
                        .pStages(stages)
                        .pVertexInputState(vertexInput)
                        .pInputAssemblyState(assembly)
                        .pViewportState(viewport)
                        .pRasterizationState(raster)
                        .pMultisampleState(multisample)
                        .pDepthStencilState(depth)
                        .pColorBlendState(blend)
                        .pDynamicState(dynamic)
                        .layout(this.pipelineLayout)
                        .pNext(VulkanDynamicRendering.pipelineRenderingInfo(stack,
                                this.colorFormat, blendCount, this.depthFormat).address());
                LongBuffer pipelineHandle = stack.mallocLong(1);
                check(VulkanContext.createGraphicsPipelines(this.context.device(), create, pipelineHandle,
                        "immediate-colour-records"), "vkCreateGraphicsPipelines(immediate colour records)");
                this.pipeline = pipelineHandle.get(0);
            } finally {
                if (vertexModule != VK_NULL_HANDLE) {
                    vkDestroyShaderModule(this.context.device(), vertexModule, null);
                }
                if (fragmentModule != VK_NULL_HANDLE) {
                    vkDestroyShaderModule(this.context.device(), fragmentModule, null);
                }
                MemoryUtil.memFree(vertexCode);
                MemoryUtil.memFree(fragmentCode);
            }
        }
    }

    private static void check(int result, String what) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(what + " failed with VkResult " + result);
        }
    }
}
