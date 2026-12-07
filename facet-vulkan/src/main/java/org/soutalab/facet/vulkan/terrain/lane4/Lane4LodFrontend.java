package org.soutalab.facet.vulkan.terrain.lane4;

import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkClearAttachment;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkClearRect;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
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
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkViewport;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.core.FacetDebugFlags;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.frame.VulkanCommandStream;
import org.soutalab.facet.core.lod.LodBudgetLimits;
import org.soutalab.facet.core.lod.LodPassKind;
import org.soutalab.facet.core.lod.LodTileDesc;
import org.soutalab.facet.core.lod.PackLodDriver;
import org.soutalab.facet.vulkan.FrameSubmissionScheduler;
import org.soutalab.facet.vulkan.PresentFlip;
import org.soutalab.facet.vulkan.VulkanContext;
import org.soutalab.facet.vulkan.VulkanHostBuffer;
import org.soutalab.facet.vulkan.hal.TransientAttachmentSlab;
import org.soutalab.facet.vulkan.hal.VulkanDynamicRendering;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;
import org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend;
import org.soutalab.facet.vulkan.terrain.lane1.VulkanSlabSpace;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.HashMap;
import java.util.Map;

/**
 * Lane 4 Vulkan 1.3 frontend (DESIGN-LANE4 §1.2, §2.3, §3.1, §3.2, D-L4-1..6):
 * owns the single independent {@link VulkanSlabSpace} (1 BO: 32–64 MiB), {@link LodTileStore},
 * per-frame-slot descriptor/indirect buffers, vanilla Option A pipelines, and Pack ON Tier 1
 * dynamic-rendering compose pipelines + transient {@code lodDepth} attachment.
 */
public final class Lane4LodFrontend implements PackLodDriver, AutoCloseable {

    public static final int PUSH_BYTES = 128;
    /** Disables Option A (Pack OFF) Bayer 4x4 boundary fade discard for flicker discrimination (q-0479). */
    public static final String DISABLE_BAYER_FADE_PROPERTY = "facet.debug.lane4DisableBayerFade";
    /** Disables Option A (Pack OFF) nearOverlapMask16 CPU cull and fragment discard for flicker discrimination (q-0479). */
    public static final String DISABLE_OVERLAP_DISCARD_PROPERTY = "facet.debug.lane4DisableOverlapDiscard";
    private static final int FRAME_SLOTS = FrameSubmissionScheduler.FRAME_SLOTS;
    private static final int MAX_INDIRECT_COMMANDS = 2048;
    private static final long INDIRECT_BYTES = (long) MAX_INDIRECT_COMMANDS * LodDrawStage.COMMAND_STRIDE;

    private final VulkanContext context;
    private final LodBudgetLimits budget;
    private final VulkanSlabSpace slabSpace;
    private final LodTileStore store;

    private final LodTileDesc[] cpuDescs;
    private final VulkanHostBuffer[] frameDescs = new VulkanHostBuffer[FRAME_SLOTS];
    private final long[] uploadedDescVersions = new long[FRAME_SLOTS];
    private final VulkanHostBuffer[] indirectBuffers = new VulkanHostBuffer[FRAME_SLOTS];
    private final LodCullStage.VisibleSet visibleSet = new LodCullStage.VisibleSet();
    private int snapshotTileCount;

    private final long setLayout;
    private final long pipelineLayout;
    private final long descriptorPool;
    private final long[] descriptorSets = new long[FRAME_SLOTS];
    private final long lightmapSampler;
    private final long[] boundLightmapViews = new long[FRAME_SLOTS];
    private final long[] boundDepthViews = new long[FRAME_SLOTS];
    private final long[] boundDepthSamplers = new long[FRAME_SLOTS];

    // The renderer's current lightmap view, noted by the adapter ahead of every pack
    // frame (and by recordOptionAPrePass on the vanilla path). The lightmap mirror is
    // recreated on resize / resource reload, so a view recorded into boundLightmapViews
    // by an earlier Option A frame can name an already-destroyed VkImageView; the pack
    // compose pass must bind the view that is current at bind time, never the recorded
    // one. 0 until the first note.
    private volatile long currentLightmapView;

    // Seat #4 fallback: 1x1 white dummy lightmap, used only until a real Minecraft lightmap
    // view is supplied through the Option A path. Cleared white and transitioned to
    // SHADER_READ_ONLY_OPTIMAL inside the first pack compose pass that binds it.
    private long dummyLightmapImage;
    private long dummyLightmapMemory;
    private long dummyLightmapView;
    private boolean dummyLightmapReady;

    private final long vertModule;
    private final long fragVanillaModule;
    private final long fragPackModule;
    private final boolean disableBayerFade;
    private final boolean disableOverlapDiscard;

    private record VanillaPipelineKey(int colorFormat, int depthFormat, boolean translucent) {}
    private record PackPipelineKey(int colorFormat, boolean translucent) {}
    private final Map<VanillaPipelineKey, Long> vanillaPipelines = new HashMap<>();
    private final Map<PackPipelineKey, Long> packPipelines = new HashMap<>();

    // Pack ON transient lodDepth (0 MB when packs are OFF; §3.2 / §4.2)
    private TransientAttachmentSlab lodDepthSlab;
    private TransientAttachmentSlab.Allocation lodDepthAlloc;
    private long lodDepthImage;
    private long lodDepthView;
    private int lodDepthWidth;
    private int lodDepthHeight;

    // Frame state
    private volatile boolean enabled;
    private volatile int lodDistanceChunks = 32;
    private volatile boolean undergroundOccluded;
    private CameraPose lastCamera = new CameraPose(0, 0, 0, 0, 0);
    private FrustumPlanes lastFrustum;
    private int lastRenderDistanceChunks = 12;
    private long lastDrawFrameId = -1L;
    private long framesDrawn;
    private long lastVisibleTiles;
    private long lastVisibleQuads;
    private long lastTestedTiles;
    private long lastCulledByFarPlane;
    private long lastVisibleTilesL1;
    private long lastVisibleTilesL2;
    private long lastVisibleTilesL3;
    private long lastOpaqueQuads;
    private long lastTranslucentQuads;
    private boolean lastBoundLightmapIsReal;
    /** noteVisibleSet calls so far; drives the FACET_LANE4_CENSUS print cadence. */
    private long censusCalls;

    private final Matrix4f tmpProj = new Matrix4f();
    private final Matrix4f tmpMv = new Matrix4f();
    private final Matrix4f tmpMvp = new Matrix4f();
    private final float[] mvpFloats = new float[16];

    public Lane4LodFrontend(VulkanContext context, int lodDistanceChunks) {
        this.context = context;
        this.lodDistanceChunks = Math.max(16, Math.min(256, lodDistanceChunks));
        boolean integrated = context.deviceType() == VK10.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU;
        this.budget = LodBudgetLimits.forDevice(integrated, this.lodDistanceChunks,
                Runtime.getRuntime().availableProcessors());
        this.slabSpace = new VulkanSlabSpace(context, budget.gpuSlabBytes());
        this.store = new LodTileStore(slabSpace, LodBudgetLimits.MAX_TILES_HARD_CAP);
        this.cpuDescs = new LodTileDesc[LodBudgetLimits.MAX_TILES_HARD_CAP];

        long descBytes = (long) LodBudgetLimits.MAX_TILES_HARD_CAP * LodTileDesc.BYTE_SIZE;
        for (int s = 0; s < FRAME_SLOTS; s++) {
            this.frameDescs[s] = new VulkanHostBuffer(context, descBytes,
                    VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
            this.indirectBuffers[s] = new VulkanHostBuffer(context, INDIRECT_BYTES,
                    VK10.VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT);
            this.uploadedDescVersions[s] = -1L;
        }

        this.lightmapSampler = createLinearClampSampler();
        createDummyLightmap();
        this.setLayout = createDescriptorSetLayout();
        this.pipelineLayout = createPipelineLayout(setLayout);
        this.descriptorPool = createDescriptorPool();
        allocateDescriptorSets();
        writeStaticBufferDescriptors();

        this.disableBayerFade = isBayerFadeDisabled();
        this.disableOverlapDiscard = isOverlapDiscardDisabled();
        if (this.disableBayerFade || this.disableOverlapDiscard) {
            System.out.println(debugKnobsLine(this.disableBayerFade, this.disableOverlapDiscard));
        }

        this.vertModule = createShaderModule(ModShaderCompiler.compile(Lane4Shaders.LOD_VERTEX, true));
        this.fragVanillaModule = createShaderModule(ModShaderCompiler.compile(
                Lane4Shaders.vanillaFragmentSource(this.disableOverlapDiscard), false));
        this.fragPackModule = createShaderModule(ModShaderCompiler.compile(Lane4Shaders.LOD_FRAGMENT_PACK, false));
    }

    static boolean isBayerFadeDisabled() {
        return DebugProps.bool(DISABLE_BAYER_FADE_PROPERTY)
                || FacetDebugFlags.probeBool(DISABLE_BAYER_FADE_PROPERTY);
    }

    static boolean isOverlapDiscardDisabled() {
        return DebugProps.bool(DISABLE_OVERLAP_DISCARD_PROPERTY)
                || FacetDebugFlags.probeBool(DISABLE_OVERLAP_DISCARD_PROPERTY);
    }

    static float effectiveNearFade(float nearFadeRadius, boolean disableBayerFade) {
        return disableBayerFade ? 0.0f : nearFadeRadius;
    }

    static String debugKnobsLine(boolean disableBayerFade, boolean disableOverlapDiscard) {
        return "[Facet] FACET_LANE4_DEBUG_KNOBS disableBayerFade=" + disableBayerFade
                + " disableOverlapDiscard=" + disableOverlapDiscard;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public void setLodDistanceChunks(int chunks) {
        this.lodDistanceChunks = Math.max(16, Math.min(256, chunks));
    }

    public void setUndergroundOccluded(boolean occluded) {
        this.undergroundOccluded = occluded;
    }

    public boolean uploadTile(LodTileGeometryRaw raw, long releaseTimeline) {
        return store.uploadTile(raw, releaseTimeline);
    }

    public boolean updateNearOverlapMask(int lodLevel, int tileX, int tileZ, int mask16) {
        return store.updateNearOverlapMask(lodLevel, tileX, tileZ, mask16);
    }

    public boolean removeTile(int lodLevel, int tileX, int tileZ, long releaseTimeline) {
        return store.removeTile(lodLevel, tileX, tileZ, releaseTimeline);
    }

    public void clearWorld(long releaseTimeline) {
        store.clear(releaseTimeline);
        snapshotTileCount = 0;
    }

    public void collectCompleted(long completedTimeline) {
        store.collectCompleted(completedTimeline);
    }

    /** Notes the renderer's current lightmap view (see {@link #currentLightmapView}). */
    public void noteCurrentLightmapView(long lightmapView) {
        this.currentLightmapView = lightmapView;
    }

    public LodBudgetLimits budget() {
        return budget;
    }

    public LodTileStore store() {
        return store;
    }

    @Override
    public boolean isLodActive() {
        return enabled && !undergroundOccluded && store.tileCount() > 0;
    }

    @Override
    public void prepareMainView(CameraPose cam, FrustumPlanes frustum, int renderDistanceChunks, long frameId) {
        this.lastCamera = cam;
        this.lastFrustum = frustum;
        this.lastRenderDistanceChunks = Math.max(2, renderDistanceChunks);
    }

    /**
     * Option A (Pack OFF, D-L4-4). The caller owns an already-active dynamic rendering scope
     * over the main color and depth attachments and has set the viewport and scissor.
     * The formats and extent must match that scope. After Sky and before Lane 1 SOLID, this
     * records Lane 4 Opaque and Translucent and clears the shared depth to 1.0 inline.
     */
    public boolean recordOptionAPrePass(
            VkCommandBuffer cmd,
            int colorTargetFormat,
            int depthTargetFormat,
            int frameSlot,
            int width,
            int height,
            long lightmapView,
            float[] projection,
            float[] modelView,
            double cameraX,
            double cameraY,
            double cameraZ,
            int renderDistanceChunks,
            float fogR, float fogG, float fogB,
            float fogStart, float fogEnd, float fogDensity, int fogMode,
            boolean presentFlip,
            long frameId) {
        if (!isLodActive() || lightmapView == 0L || width <= 0 || height <= 0) {
            return false;
        }
        if (this.lastDrawFrameId == frameId) {
            return false;
        }
        noteCurrentLightmapView(lightmapView);
        this.lastDrawFrameId = frameId;
        this.lastRenderDistanceChunks = Math.max(2, renderDistanceChunks);
        this.lastCamera = new CameraPose(cameraX, cameraY, cameraZ, 0f, 0f);

        int slot = Math.floorMod(frameSlot, FRAME_SLOTS);
        syncSlotDescriptors(slot, lightmapView, lightmapView, lightmapSampler);
        this.lastBoundLightmapIsReal = true;
        buildFarMvp(projection, modelView, renderDistanceChunks, lodDistanceChunks, false,
                mvpFloats, tmpProj, tmpMv);
        // Derive frustum planes from the current Option A far MVP (never stale pack frustum);
        // LodCullStage tests planes 0..4 (LEFT..NEAR) and intentionally ignores FAR.
        FrustumPlanes optionAFrustum = extractFarFrustum(mvpFloats);
        LodCullStage.cull(cpuDescs, snapshotTileCount, lastCamera, optionAFrustum, visibleSet,
                !disableOverlapDiscard);
        noteVisibleSet();
        if (visibleSet.opaqueCount == 0 && visibleSet.translucentCount == 0) {
            return false;
        }
        float nearFadeRadius = Math.max(16.0f, renderDistanceChunks * 16.0f);
        float nearFade = effectiveNearFade(nearFadeRadius, disableBayerFade);
        float farEnd = Math.max(nearFadeRadius + 64.0f, lodDistanceChunks * 16.0f);
        // q-0292: the fog terminal point and attenuation track the LOD view
        // distance (proportional stretch for linear, density rescale for
        // EXP/EXP2, synthesized horizon blend when fog is off).
        LodFogCurve.Effective effFog = LodFogCurve.extend(fogMode, fogStart, fogEnd, fogDensity, farEnd);
        float effFogStart = effFog.start();
        float effFogEnd = effFog.end();
        float effFogDensity = effFog.density();
        int effFogMode = effFog.mode();

        int frontFace = PresentFlip.frontFace(Lane1TerrainFrontend.FRONT_FACE, presentFlip);
        int cmdCursor = 0;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            pushConstants(cmd, stack, mvpFloats, (float) cameraX, (float) cameraY, (float) cameraZ, nearFade,
                    fogR, fogG, fogB, (float) effFogMode,
                    effFogStart, effFogEnd, effFogDensity, (float) width,
                    0.0f, 1.0f, 0.0f, (float) height);

            LongBuffer pSet = stack.longs(descriptorSets[slot]);
            VK10.vkCmdBindDescriptorSets(cmd, VK10.VK_PIPELINE_BIND_POINT_GRAPHICS,
                    pipelineLayout, 0, pSet, null);
            VK13.vkCmdSetFrontFace(cmd, frontFace);

            if (visibleSet.opaqueCount > 0) {
                long pipe = vanillaPipelineFor(colorTargetFormat, depthTargetFormat, false);
                VK10.vkCmdBindPipeline(cmd, VK10.VK_PIPELINE_BIND_POINT_GRAPHICS, pipe);
                cmdCursor += LodDrawStage.recordPass(cmd, indirectBuffers[slot], cmdCursor,
                        MAX_INDIRECT_COMMANDS, cpuDescs, visibleSet, LodPassKind.OPAQUE);
            }
            if (visibleSet.translucentCount > 0) {
                long pipe = vanillaPipelineFor(colorTargetFormat, depthTargetFormat, true);
                VK10.vkCmdBindPipeline(cmd, VK10.VK_PIPELINE_BIND_POINT_GRAPHICS, pipe);
                LodDrawStage.recordPass(cmd, indirectBuffers[slot], cmdCursor,
                        MAX_INDIRECT_COMMANDS, cpuDescs, visibleSet, LodPassKind.TRANSLUCENT);
            }

            // Clear the depth used by both Lane 4 and Lane 1 inside their shared rendering scope.
            VkClearAttachment.Buffer clearAtt = VkClearAttachment.calloc(1, stack);
            clearAtt.aspectMask(VK10.VK_IMAGE_ASPECT_DEPTH_BIT);
            clearAtt.clearValue().depthStencil().depth(1.0f).stencil(0);

            VkClearRect.Buffer clearRect = VkClearRect.calloc(1, stack);
            clearRect.rect().offset().set(0, 0);
            clearRect.rect().extent().set(width, height);
            clearRect.baseArrayLayer(0).layerCount(1);

            VK10.vkCmdClearAttachments(cmd, clearAtt, clearRect);
        }

        this.framesDrawn++;
        return true;
    }

    @Override
    public void recordPackComposePass(
            VulkanCommandStream cmdStream,
            int frameSlot,
            ActiveRenderTargets targets,
            long colorTargetView,
            int colorTargetFormat,
            long depthtex1View,
            long depthtex1Sampler,
            int width,
            int height,
            float[] modelView,
            float[] projection,
            float sunDirX,
            float sunDirY,
            float sunDirZ,
            float fogR,
            float fogG,
            float fogB,
            float fogStart,
            float fogEnd) {
        if (!isLodActive() || colorTargetView == 0L || depthtex1View == 0L || width <= 0 || height <= 0) {
            return;
        }
        VkCommandBuffer cmd = new VkCommandBuffer(cmdStream.nativeCommandBuffer(), context.device());
        int slot = Math.floorMod(frameSlot, FRAME_SLOTS);
        // Seat #4: the lightmap binding must never fall back to depthtex1View (a depth image
        // sampled as light). Bind the lightmap view that is current at bind time
        // (currentLightmapView, noted ahead of every pack frame): the view an earlier
        // Option A frame recorded into boundLightmapViews[slot] may already be destroyed
        // if the lightmap mirror was recreated by a resize or resource reload since.
        // Until a real lightmap view is noted, bind the 1x1 white dummy instead.
        long currentLm = currentLightmapView;
        boolean realLm = currentLm != 0L;
        long lmView = realLm ? currentLm : dummyLightmapView;
        this.lastBoundLightmapIsReal = realLm;
        long dSampler = depthtex1Sampler != 0L ? depthtex1Sampler : lightmapSampler;

        syncSlotDescriptors(slot, lmView, depthtex1View, dSampler);
        // Pack ON uses per-pixel depthtex1 masking, so do not wholesale-skip 0xFFFF-overlap L1 tiles.
        LodCullStage.cull(cpuDescs, snapshotTileCount, lastCamera, lastFrustum, visibleSet, false);
        noteVisibleSet();
        if (visibleSet.opaqueCount == 0 && visibleSet.translucentCount == 0) {
            return;
        }

        ensureTransientLodDepth(width, height);
        buildFarMvp(projection, modelView, lastRenderDistanceChunks, lodDistanceChunks, true,
                mvpFloats, tmpProj, tmpMv);
        float nearFade = Math.max(16.0f, lastRenderDistanceChunks * 16.0f);
        float farEnd = Math.max(nearFade + 64.0f, lodDistanceChunks * 16.0f);
        // q-0292: same LOD fog extension as the vanilla path — the pack fog
        // curve is stretched proportionally so its terminal point reaches the
        // LOD far edge instead of being clamped at a fixed 0.55 fraction.
        LodFogCurve.Effective effFog = LodFogCurve.extend(1, fogStart, fogEnd, 0.0f, farEnd);
        float effFogStart = effFog.start();
        float effFogEnd = effFog.end();

        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (lmView == dummyLightmapView) {
                prepareDummyLightmap(cmd, stack);
            }
            // Transition transient lodDepth to DEPTH_STENCIL_ATTACHMENT_OPTIMAL
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            barrier.sType$Default()
                    .srcAccessMask(0)
                    .dstAccessMask(VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
                    .oldLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED)
                    .newLayout(VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL)
                    .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .image(lodDepthImage);
            barrier.subresourceRange()
                    .aspectMask(VK10.VK_IMAGE_ASPECT_DEPTH_BIT)
                    .baseMipLevel(0).levelCount(1)
                    .baseArrayLayer(0).layerCount(1);
            VK10.vkCmdPipelineBarrier(cmd,
                    VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                    VK10.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT,
                    0, null, null, barrier);
            org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();

            VkRenderingAttachmentInfo.Buffer colorAtt = VkRenderingAttachmentInfo.calloc(1, stack);
            colorAtt.sType$Default()
                    .imageView(colorTargetView)
                    .imageLayout(VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .loadOp(VK10.VK_ATTACHMENT_LOAD_OP_LOAD)
                    .storeOp(VK10.VK_ATTACHMENT_STORE_OP_STORE);

            VkClearValue depthClear = VkClearValue.calloc(stack);
            depthClear.depthStencil().depth(1.0f).stencil(0);

            VkRenderingAttachmentInfo depthAtt = VkRenderingAttachmentInfo.calloc(stack)
                    .sType$Default()
                    .imageView(lodDepthView)
                    .imageLayout(VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL)
                    .loadOp(VK10.VK_ATTACHMENT_LOAD_OP_CLEAR)
                    .storeOp(VK10.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                    .clearValue(depthClear);

            VkRect2D renderArea = VkRect2D.calloc(stack);
            renderArea.offset().set(0, 0);
            renderArea.extent().set(width, height);

            VkRenderingInfo renderingInfo = VkRenderingInfo.calloc(stack)
                    .sType$Default()
                    .renderArea(renderArea)
                    .layerCount(1)
                    .pColorAttachments(colorAtt)
                    .pDepthAttachment(depthAtt);

            VK13.vkCmdBeginRendering(cmd, renderingInfo);
            try {
                VkViewport.Buffer vp = VkViewport.calloc(1, stack)
                        .x(0f).y(0f).width(width).height(height).minDepth(0f).maxDepth(1f);
                VK10.vkCmdSetViewport(cmd, 0, vp);
                VkRect2D.Buffer sc = VkRect2D.calloc(1, stack);
                sc.offset().set(0, 0);
                sc.extent().set(width, height);
                VK10.vkCmdSetScissor(cmd, 0, sc);
                VK13.vkCmdSetFrontFace(cmd, Lane1TerrainFrontend.FRONT_FACE);

                pushConstants(cmd, stack, mvpFloats,
                        (float) lastCamera.x(), (float) lastCamera.y(), (float) lastCamera.z(), nearFade,
                        fogR, fogG, fogB, 1.0f,
                        effFogStart, effFogEnd, 0.0f, (float) width,
                        sunDirX, sunDirY, sunDirZ, (float) height);

                LongBuffer pSet = stack.longs(descriptorSets[slot]);
                VK10.vkCmdBindDescriptorSets(cmd, VK10.VK_PIPELINE_BIND_POINT_GRAPHICS,
                        pipelineLayout, 0, pSet, null);

                int cmdCursor = 0;
                if (visibleSet.opaqueCount > 0) {
                    long pipe = packPipelineFor(colorTargetFormat, false);
                    VK10.vkCmdBindPipeline(cmd, VK10.VK_PIPELINE_BIND_POINT_GRAPHICS, pipe);
                    cmdCursor += LodDrawStage.recordPass(cmd, indirectBuffers[slot], cmdCursor,
                            MAX_INDIRECT_COMMANDS, cpuDescs, visibleSet, LodPassKind.OPAQUE);
                }
                if (visibleSet.translucentCount > 0) {
                    long pipe = packPipelineFor(colorTargetFormat, true);
                    VK10.vkCmdBindPipeline(cmd, VK10.VK_PIPELINE_BIND_POINT_GRAPHICS, pipe);
                    LodDrawStage.recordPass(cmd, indirectBuffers[slot], cmdCursor,
                            MAX_INDIRECT_COMMANDS, cpuDescs, visibleSet, LodPassKind.TRANSLUCENT);
                }
            } finally {
                VK13.vkCmdEndRendering(cmd);
            }
        }

        this.framesDrawn++;
    }

    /**
     * Builds the independent far-distance projection*modelView matrix for Lane 4 (§3.1):
     * preserves FOV/aspect from the game's projection while mapping {@code [near_lod..far_lod]}
     * cleanly onto Vulkan's {@code [0, 1]} depth range.
     */
    static void buildFarMvp(float[] projection, float[] modelView,
                            int renderDistanceChunks, int lodDistanceChunks, float[] outMvp) {
        buildFarMvp(projection, modelView, renderDistanceChunks, lodDistanceChunks, false, outMvp);
    }

    static void buildFarMvp(float[] projection, float[] modelView,
                            int renderDistanceChunks, int lodDistanceChunks,
                            boolean packCompose, float[] outMvp) {
        buildFarMvp(projection, modelView, renderDistanceChunks, lodDistanceChunks, packCompose,
                outMvp, new Matrix4f(), new Matrix4f());
    }

    private static void buildFarMvp(float[] projection, float[] modelView,
                                    int renderDistanceChunks, int lodDistanceChunks,
                                    boolean packCompose, float[] outMvp,
                                    Matrix4f proj, Matrix4f mv) {
        // Pack ON renders into its own D32_SFLOAT transient depth with per-pixel depthtex1
        // masking, so keep the near plane at 8m to avoid clipping any near-edge/midband gap.
        float nearLod = packCompose
                ? 8.0f
                : Math.max(16.0f, renderDistanceChunks * 16.0f - 48.0f);
        float farLod = Math.max(nearLod + 128.0f, lodDistanceChunks * 16.0f * 1.15f);

        proj.set(
                projection[0], projection[1], projection[2], projection[3],
                projection[4], projection[5], projection[6], projection[7],
                projection[8], projection[9], projection[10], projection[11],
                projection[12], projection[13], projection[14], projection[15]);
        // Replace Z row for Vulkan [0, 1] right-handed clip space
        proj.m22(-farLod / (farLod - nearLod));
        proj.m32(-(farLod * nearLod) / (farLod - nearLod));
        proj.m23(-1.0f);
        proj.m33(0.0f);

        mv.set(
                modelView[0], modelView[1], modelView[2], modelView[3],
                modelView[4], modelView[5], modelView[6], modelView[7],
                modelView[8], modelView[9], modelView[10], modelView[11],
                0.0f, 0.0f, 0.0f, modelView[15]);
        proj.mul(mv);
        outMvp[0] = proj.m00(); outMvp[1] = proj.m01(); outMvp[2] = proj.m02(); outMvp[3] = proj.m03();
        outMvp[4] = proj.m10(); outMvp[5] = proj.m11(); outMvp[6] = proj.m12(); outMvp[7] = proj.m13();
        outMvp[8] = proj.m20(); outMvp[9] = proj.m21(); outMvp[10] = proj.m22(); outMvp[11] = proj.m23();
        outMvp[12] = proj.m30(); outMvp[13] = proj.m31(); outMvp[14] = proj.m32(); outMvp[15] = proj.m33();
    }

    /** Extracts camera-relative Vulkan [0, 1] frustum planes from a column-major far MVP. */
    static FrustumPlanes extractFarFrustum(float[] mvp) {
        float[] planes = new float[FrustumPlanes.FLOAT_COUNT];
        for (int col = 0; col < 4; col++) {
            int off = col * 4;
            float r0 = mvp[off];
            float r1 = mvp[off + 1];
            float r2 = mvp[off + 2];
            float r3 = mvp[off + 3];
            planes[FrustumPlanes.LEFT * 4 + col] = r3 + r0;
            planes[FrustumPlanes.RIGHT * 4 + col] = r3 - r0;
            planes[FrustumPlanes.BOTTOM * 4 + col] = r3 + r1;
            planes[FrustumPlanes.TOP * 4 + col] = r3 - r1;
            planes[FrustumPlanes.NEAR * 4 + col] = r2;
            planes[FrustumPlanes.FAR * 4 + col] = r3 - r2;
        }
        return FrustumPlanes.of(planes);
    }

    private void noteVisibleSet() {
        this.lastVisibleTiles = visibleSet.visibleTiles;
        this.lastVisibleQuads = (long) visibleSet.opaqueQuads + visibleSet.translucentQuads;
        this.lastTestedTiles = visibleSet.testedTiles;
        this.lastCulledByFarPlane = visibleSet.culledByFarPlane;
        this.lastVisibleTilesL1 = visibleSet.visibleTilesL1;
        this.lastVisibleTilesL2 = visibleSet.visibleTilesL2;
        this.lastVisibleTilesL3 = visibleSet.visibleTilesL3;
        this.lastOpaqueQuads = visibleSet.opaqueQuads;
        this.lastTranslucentQuads = visibleSet.translucentQuads;
        long call = ++this.censusCalls;
        if (censusDue(call)) {
            System.out.println(censusLine(enabled, framesDrawn, store.tileCount(),
                    store.tileCountForLevel(1), store.tileCountForLevel(2),
                    store.tileCountForLevel(3),
                    lastVisibleTiles, lastVisibleTilesL1, lastVisibleTilesL2, lastVisibleTilesL3,
                    lastOpaqueQuads, lastTranslucentQuads, lastTestedTiles, lastCulledByFarPlane,
                    lastBoundLightmapIsReal));
        }
    }

    /** Calls between FACET_LANE4_CENSUS prints after the first one. */
    static final long CENSUS_INTERVAL_CALLS = 600L;

    /**
     * Whether the {@code callIndex}-th (1-based) visible-set note prints the census line:
     * the first call (the startup reading) and every {@link #CENSUS_INTERVAL_CALLS} calls
     * after that (the periodic summary). Package-private and static so the cadence is pinned
     * by a contract test without a device.
     */
    static boolean censusDue(long callIndex) {
        return callIndex == 1L || callIndex % CENSUS_INTERVAL_CALLS == 0L;
    }

    /**
     * The permanent Lane 4 census line (q-facet-v041-0070): the same readings
     * {@link #diagnosticsSummary()} formats for the F3 panel, in the key=value shape a leg
     * reads from the log. Before this promotion the values existed only on the F3 overlay,
     * which the harness never opens, so acceptance legs could not read them at all
     * (LEG-LANE4-HOLEFIX-ACCEPT-2026-12-04 section 5 reservation).
     */
    static String censusLine(boolean enabled, long framesDrawn, int tiles,
                             int tilesL1, int tilesL2, int tilesL3,
                             long visibleTiles, long visibleTilesL1, long visibleTilesL2,
                             long visibleTilesL3, long opaqueQuads, long translucentQuads,
                             long testedTiles, long culledByFarPlane,
                             boolean boundLightmapIsReal) {
        return String.format(java.util.Locale.ROOT,
                "[Facet] FACET_LANE4_CENSUS enabled=%b frames=%d tiles=%d"
                        + " tilesL1=%d tilesL2=%d tilesL3=%d visibleTiles=%d"
                        + " visibleTilesL1=%d visibleTilesL2=%d visibleTilesL3=%d"
                        + " opaqueQuads=%d translucentQuads=%d testedTiles=%d"
                        + " culledByFarPlane=%d boundLightmapIsReal=%b",
                enabled, framesDrawn, tiles, tilesL1, tilesL2, tilesL3,
                visibleTiles, visibleTilesL1, visibleTilesL2,
                visibleTilesL3, opaqueQuads, translucentQuads, testedTiles, culledByFarPlane,
                boundLightmapIsReal);
    }

    @Override
    public String diagnosticsSummary() {
        double usedMiB = store.usedBytes() / (1024.0 * 1024.0);
        double capMiB = store.capacityBytes() / (1024.0 * 1024.0);
        return String.format(java.util.Locale.ROOT,
                "Lane 4: %s RD=%d tiles=%d (vis=%d) quads=%dk slab=%.1f/%.0fMiB (1BO) frames=%d"
                        + " testedTiles=%d culledByFarPlane=%d visibleTilesL1=%d visibleTilesL2=%d"
                        + " visibleTilesL3=%d opaqueQuads=%d translucentQuads=%d boundLightmapIsReal=%b",
                enabled ? "ON" : "OFF",
                lodDistanceChunks,
                store.tileCount(),
                lastVisibleTiles,
                lastVisibleQuads / 1000L,
                usedMiB,
                capMiB,
                framesDrawn,
                lastTestedTiles,
                lastCulledByFarPlane,
                lastVisibleTilesL1,
                lastVisibleTilesL2,
                lastVisibleTilesL3,
                lastOpaqueQuads,
                lastTranslucentQuads,
                lastBoundLightmapIsReal);
    }

    private void syncSlotDescriptors(int slot, long lightmapView, long depthView, long depthSampler) {
        long gen = store.generation();
        if (uploadedDescVersions[slot] != gen) {
            MemorySegment dst = MemorySegment.ofAddress(frameDescs[slot].mappedAddress())
                    .reinterpret(frameDescs[slot].size());
            snapshotTileCount = store.snapshotDescriptors(dst, cpuDescs);
            uploadedDescVersions[slot] = gen;
        }
        if (boundLightmapViews[slot] != lightmapView
                || boundDepthViews[slot] != depthView
                || boundDepthSamplers[slot] != depthSampler) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkDescriptorImageInfo.Buffer lmInfo = VkDescriptorImageInfo.calloc(1, stack)
                        .imageLayout(VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                        .imageView(lightmapView)
                        .sampler(lightmapSampler);
                VkDescriptorImageInfo.Buffer dInfo = VkDescriptorImageInfo.calloc(1, stack)
                        .imageLayout(VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                        .imageView(depthView)
                        .sampler(depthSampler);

                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(2, stack);
                writes.get(0).sType$Default()
                        .dstSet(descriptorSets[slot])
                        .dstBinding(2)
                        .descriptorCount(1)
                        .descriptorType(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .pImageInfo(lmInfo);
                writes.get(1).sType$Default()
                        .dstSet(descriptorSets[slot])
                        .dstBinding(3)
                        .descriptorCount(1)
                        .descriptorType(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .pImageInfo(dInfo);
                VK10.vkUpdateDescriptorSets(context.device(), writes, null);
            }
            boundLightmapViews[slot] = lightmapView;
            boundDepthViews[slot] = depthView;
            boundDepthSamplers[slot] = depthSampler;
        }
    }

    private void pushConstants(VkCommandBuffer cmd, MemoryStack stack, float[] mvp,
                               float cx, float cy, float cz, float nearFade,
                               float fr, float fg, float fb, float fogMode,
                               float fStart, float fEnd, float fDens, float vpW,
                               float sx, float sy, float sz, float vpH) {
        FloatBuffer fbPush = stack.mallocFloat(32);
        fbPush.put(mvp, 0, 16);
        fbPush.put(cx).put(cy).put(cz).put(nearFade);
        fbPush.put(fr).put(fg).put(fb).put(fogMode);
        fbPush.put(fStart).put(fEnd).put(fDens).put(vpW);
        fbPush.put(sx).put(sy).put(sz).put(vpH);
        fbPush.flip();
        VK10.vkCmdPushConstants(cmd, pipelineLayout,
                VK10.VK_SHADER_STAGE_VERTEX_BIT | VK10.VK_SHADER_STAGE_FRAGMENT_BIT, 0, fbPush);
    }

    private void ensureTransientLodDepth(int width, int height) {
        if (lodDepthImage != 0L && lodDepthWidth == width && lodDepthHeight == height) {
            return;
        }
        retireTransientLodDepth();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imgInfo = VkImageCreateInfo.calloc(stack)
                    .sType$Default()
                    .imageType(VK10.VK_IMAGE_TYPE_2D)
                    .format(VK10.VK_FORMAT_D32_SFLOAT)
                    .mipLevels(1)
                    .arrayLayers(1)
                    .samples(VK10.VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK10.VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK10.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT)
                    .sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED);
            imgInfo.extent().set(width, height, 1);

            LongBuffer pImg = stack.longs(0L);
            check(VK10.vkCreateImage(context.device(), imgInfo, null, pImg), "vkCreateImage(lodDepth)");
            lodDepthImage = pImg.get(0);

            VkMemoryRequirements req = VkMemoryRequirements.calloc(stack);
            VK10.vkGetImageMemoryRequirements(context.device(), lodDepthImage, req);
            int memType = context.memoryTypeIndex(req.memoryTypeBits(), VK10.VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT,
                    "lane4 lodDepth");
            if (lodDepthSlab == null) {
                lodDepthSlab = new TransientAttachmentSlab(context.device(), memType);
            }
            lodDepthAlloc = lodDepthSlab.acquire(req.size(), req.alignment());
            check(VK10.vkBindImageMemory(context.device(), lodDepthImage, lodDepthAlloc.memory(), lodDepthAlloc.offset()),
                    "vkBindImageMemory(lodDepth)");

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType$Default()
                    .image(lodDepthImage)
                    .viewType(VK10.VK_IMAGE_VIEW_TYPE_2D)
                    .format(VK10.VK_FORMAT_D32_SFLOAT);
            viewInfo.subresourceRange()
                    .aspectMask(VK10.VK_IMAGE_ASPECT_DEPTH_BIT)
                    .baseMipLevel(0).levelCount(1)
                    .baseArrayLayer(0).layerCount(1);
            LongBuffer pView = stack.longs(0L);
            check(VK10.vkCreateImageView(context.device(), viewInfo, null, pView), "vkCreateImageView(lodDepth)");
            lodDepthView = pView.get(0);
            lodDepthWidth = width;
            lodDepthHeight = height;
        }
    }

    private void retireTransientLodDepth() {
        long oldView = lodDepthView;
        long oldImage = lodDepthImage;
        TransientAttachmentSlab.Allocation oldAlloc = lodDepthAlloc;
        TransientAttachmentSlab slab = lodDepthSlab;
        lodDepthView = 0L;
        lodDepthImage = 0L;
        lodDepthAlloc = null;
        lodDepthWidth = 0;
        lodDepthHeight = 0;
        if (oldView == 0L && oldImage == 0L && oldAlloc == null) {
            return;
        }
        context.facet$retireCleanup("lane4.lodDepth", () -> {
            if (oldView != 0L) {
                VK10.vkDestroyImageView(context.device(), oldView, null);
            }
            if (oldImage != 0L) {
                VK10.vkDestroyImage(context.device(), oldImage, null);
            }
            if (oldAlloc != null && slab != null) {
                slab.release(oldAlloc);
            }
        });
    }

    private void destroyTransientLodDepth() {
        if (lodDepthView != 0L) {
            VK10.vkDestroyImageView(context.device(), lodDepthView, null);
            lodDepthView = 0L;
        }
        if (lodDepthImage != 0L) {
            VK10.vkDestroyImage(context.device(), lodDepthImage, null);
            lodDepthImage = 0L;
        }
        if (lodDepthAlloc != null && lodDepthSlab != null) {
            lodDepthSlab.release(lodDepthAlloc);
            lodDepthAlloc = null;
        }
        lodDepthWidth = 0;
        lodDepthHeight = 0;
    }

    private long vanillaPipelineFor(int colorFormat, int depthFormat, boolean translucent) {
        return vanillaPipelines.computeIfAbsent(new VanillaPipelineKey(colorFormat, depthFormat, translucent),
                k -> createGraphicsPipeline(k.colorFormat(), k.depthFormat(), fragVanillaModule, k.translucent(), false));
    }

    private long packPipelineFor(int colorFormat, boolean translucent) {
        return packPipelines.computeIfAbsent(new PackPipelineKey(colorFormat, translucent),
                k -> createGraphicsPipeline(k.colorFormat(), VK10.VK_FORMAT_D32_SFLOAT,
                        fragPackModule, k.translucent(), true));
    }

    private long createGraphicsPipeline(int colorFormat, int depthFormat,
                                        long fragMod, boolean translucent, boolean packCompose) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer entryName = stack.UTF8("main");
            VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
            stages.get(0).sType$Default()
                    .stage(VK10.VK_SHADER_STAGE_VERTEX_BIT).module(vertModule).pName(entryName);
            stages.get(1).sType$Default()
                    .stage(VK10.VK_SHADER_STAGE_FRAGMENT_BIT).module(fragMod).pName(entryName);

            VkPipelineVertexInputStateCreateInfo vertexInput = VkPipelineVertexInputStateCreateInfo.calloc(stack)
                    .sType$Default();
            VkPipelineInputAssemblyStateCreateInfo inputAssembly = VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                    .sType$Default()
                    .topology(VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
            VkPipelineViewportStateCreateInfo viewportState = VkPipelineViewportStateCreateInfo.calloc(stack)
                    .sType$Default().viewportCount(1).scissorCount(1);
            VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo.calloc(stack)
                    .sType$Default()
                    .polygonMode(VK10.VK_POLYGON_MODE_FILL)
                    .cullMode(translucent ? VK10.VK_CULL_MODE_NONE : VK10.VK_CULL_MODE_BACK_BIT)
                    .frontFace(Lane1TerrainFrontend.FRONT_FACE)
                    .lineWidth(1.0f);
            VkPipelineMultisampleStateCreateInfo msaa = VkPipelineMultisampleStateCreateInfo.calloc(stack)
                    .sType$Default().rasterizationSamples(VK10.VK_SAMPLE_COUNT_1_BIT);
            VkPipelineDepthStencilStateCreateInfo depth = VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                    .sType$Default()
                    .depthTestEnable(true)
                    .depthWriteEnable(!translucent)
                    .depthCompareOp(VK10.VK_COMPARE_OP_LESS_OR_EQUAL);

            boolean enableBlend = translucent || packCompose;
            VkPipelineColorBlendAttachmentState.Buffer blendAtt = VkPipelineColorBlendAttachmentState.calloc(1, stack);
            blendAtt.colorWriteMask(VK10.VK_COLOR_COMPONENT_R_BIT | VK10.VK_COLOR_COMPONENT_G_BIT
                    | VK10.VK_COLOR_COMPONENT_B_BIT | VK10.VK_COLOR_COMPONENT_A_BIT)
                    .blendEnable(enableBlend)
                    .srcColorBlendFactor(VK10.VK_BLEND_FACTOR_SRC_ALPHA)
                    .dstColorBlendFactor(VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
                    .colorBlendOp(VK10.VK_BLEND_OP_ADD)
                    .srcAlphaBlendFactor(VK10.VK_BLEND_FACTOR_ONE)
                    .dstAlphaBlendFactor(VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA)
                    .alphaBlendOp(VK10.VK_BLEND_OP_ADD);
            VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo.calloc(stack)
                    .sType$Default().pAttachments(blendAtt);

            IntBuffer dynStates = stack.ints(
                    VK10.VK_DYNAMIC_STATE_VIEWPORT,
                    VK10.VK_DYNAMIC_STATE_SCISSOR,
                    VK13.VK_DYNAMIC_STATE_FRONT_FACE);
            VkPipelineDynamicStateCreateInfo dynamic = VkPipelineDynamicStateCreateInfo.calloc(stack)
                    .sType$Default().pDynamicStates(dynStates);

            VkPipelineRenderingCreateInfo rendering =
                    VulkanDynamicRendering.pipelineRenderingInfo(stack, colorFormat, 1, depthFormat);
            VkGraphicsPipelineCreateInfo.Buffer info = VkGraphicsPipelineCreateInfo.calloc(1, stack);
            info.sType$Default()
                    .pNext(rendering.address())
                    .pStages(stages)
                    .pVertexInputState(vertexInput)
                    .pInputAssemblyState(inputAssembly)
                    .pViewportState(viewportState)
                    .pRasterizationState(raster)
                    .pMultisampleState(msaa)
                    .pDepthStencilState(depth)
                    .pColorBlendState(blend)
                    .pDynamicState(dynamic)
                    .layout(pipelineLayout);

            LongBuffer pPipe = stack.longs(0L);
            check(VK10.vkCreateGraphicsPipelines(context.device(), VK10.VK_NULL_HANDLE, info, null, pPipe),
                    "vkCreateGraphicsPipelines(Lane4)");
            return pPipe.get(0);
        }
    }

    private long createDescriptorSetLayout() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer b = VkDescriptorSetLayoutBinding.calloc(4, stack);
            b.get(0).binding(0).descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(1).stageFlags(VK10.VK_SHADER_STAGE_VERTEX_BIT);
            b.get(1).binding(1).descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(1).stageFlags(VK10.VK_SHADER_STAGE_VERTEX_BIT);
            b.get(2).binding(2).descriptorType(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).stageFlags(VK10.VK_SHADER_STAGE_FRAGMENT_BIT);
            b.get(3).binding(3).descriptorType(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).stageFlags(VK10.VK_SHADER_STAGE_FRAGMENT_BIT);

            VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType$Default().pBindings(b);
            LongBuffer pLayout = stack.longs(0L);
            check(VK10.vkCreateDescriptorSetLayout(context.device(), info, null, pLayout),
                    "vkCreateDescriptorSetLayout(Lane4)");
            return pLayout.get(0);
        }
    }

    private long createPipelineLayout(long setLayoutHandle) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPushConstantRange.Buffer pc = VkPushConstantRange.calloc(1, stack)
                    .stageFlags(VK10.VK_SHADER_STAGE_VERTEX_BIT | VK10.VK_SHADER_STAGE_FRAGMENT_BIT)
                    .offset(0).size(PUSH_BYTES);
            VkPipelineLayoutCreateInfo info = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType$Default()
                    .pSetLayouts(stack.longs(setLayoutHandle))
                    .pPushConstantRanges(pc);
            LongBuffer pLayout = stack.longs(0L);
            check(VK10.vkCreatePipelineLayout(context.device(), info, null, pLayout),
                    "vkCreatePipelineLayout(Lane4)");
            return pLayout.get(0);
        }
    }

    private long createDescriptorPool() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(2, stack);
            sizes.get(0).type(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(FRAME_SLOTS * 2);
            sizes.get(1).type(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(FRAME_SLOTS * 2);
            VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType$Default().maxSets(FRAME_SLOTS).pPoolSizes(sizes);
            LongBuffer pPool = stack.longs(0L);
            check(VK10.vkCreateDescriptorPool(context.device(), info, null, pPool),
                    "vkCreateDescriptorPool(Lane4)");
            return pPool.get(0);
        }
    }

    private void allocateDescriptorSets() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer layouts = stack.mallocLong(FRAME_SLOTS);
            for (int i = 0; i < FRAME_SLOTS; i++) {
                layouts.put(i, setLayout);
            }
            VkDescriptorSetAllocateInfo info = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType$Default().descriptorPool(descriptorPool).pSetLayouts(layouts);
            LongBuffer setsOut = stack.mallocLong(FRAME_SLOTS);
            check(VK10.vkAllocateDescriptorSets(context.device(), info, setsOut),
                    "vkAllocateDescriptorSets(Lane4)");
            for (int i = 0; i < FRAME_SLOTS; i++) {
                descriptorSets[i] = setsOut.get(i);
            }
        }
    }

    private void writeStaticBufferDescriptors() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (int s = 0; s < FRAME_SLOTS; s++) {
                VkDescriptorBufferInfo.Buffer slabInfo = VkDescriptorBufferInfo.calloc(1, stack)
                        .buffer(slabSpace.bufferHandle()).offset(0L).range(slabSpace.capacity());
                VkDescriptorBufferInfo.Buffer descInfo = VkDescriptorBufferInfo.calloc(1, stack)
                        .buffer(frameDescs[s].buffer()).offset(0L).range(frameDescs[s].size());
                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(2, stack);
                writes.get(0).sType$Default()
                        .dstSet(descriptorSets[s]).dstBinding(0)
                        .descriptorCount(1)
                        .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(slabInfo);
                writes.get(1).sType$Default()
                        .dstSet(descriptorSets[s]).dstBinding(1)
                        .descriptorCount(1)
                        .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(descInfo);
                VK10.vkUpdateDescriptorSets(context.device(), writes, null);
            }
        }
    }

    private void createDummyLightmap() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imgInfo = VkImageCreateInfo.calloc(stack)
                    .sType$Default()
                    .imageType(VK10.VK_IMAGE_TYPE_2D)
                    .format(VK10.VK_FORMAT_R8G8B8A8_UNORM)
                    .mipLevels(1)
                    .arrayLayers(1)
                    .samples(VK10.VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK10.VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK10.VK_IMAGE_USAGE_SAMPLED_BIT | VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED);
            imgInfo.extent().set(1, 1, 1);
            LongBuffer pImg = stack.longs(0L);
            check(VK10.vkCreateImage(context.device(), imgInfo, null, pImg), "vkCreateImage(dummyLightmap)");
            dummyLightmapImage = pImg.get(0);

            VkMemoryRequirements req = VkMemoryRequirements.calloc(stack);
            VK10.vkGetImageMemoryRequirements(context.device(), dummyLightmapImage, req);
            int memType = context.memoryTypeIndex(req.memoryTypeBits(),
                    VK10.VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, "lane4 dummyLightmap");
            VkMemoryAllocateInfo allocInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType$Default()
                    .allocationSize(req.size())
                    .memoryTypeIndex(memType);
            LongBuffer pMem = stack.longs(0L);
            check(VK10.vkAllocateMemory(context.device(), allocInfo, null, pMem),
                    "vkAllocateMemory(dummyLightmap)");
            dummyLightmapMemory = pMem.get(0);
            check(VK10.vkBindImageMemory(context.device(), dummyLightmapImage, dummyLightmapMemory, 0L),
                    "vkBindImageMemory(dummyLightmap)");

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType$Default()
                    .image(dummyLightmapImage)
                    .viewType(VK10.VK_IMAGE_VIEW_TYPE_2D)
                    .format(VK10.VK_FORMAT_R8G8B8A8_UNORM);
            viewInfo.subresourceRange()
                    .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(1)
                    .baseArrayLayer(0).layerCount(1);
            LongBuffer pView = stack.longs(0L);
            check(VK10.vkCreateImageView(context.device(), viewInfo, null, pView),
                    "vkCreateImageView(dummyLightmap)");
            dummyLightmapView = pView.get(0);
        }
    }

    /** First-use fill: clear the dummy to white and move it to SHADER_READ_ONLY_OPTIMAL. */
    private void prepareDummyLightmap(VkCommandBuffer cmd, MemoryStack stack) {
        if (dummyLightmapReady || dummyLightmapImage == 0L) {
            return;
        }
        VkImageSubresourceRange.Buffer range = VkImageSubresourceRange.calloc(1, stack);
        range.aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                .baseMipLevel(0).levelCount(1)
                .baseArrayLayer(0).layerCount(1);

        VkImageMemoryBarrier.Buffer toTransfer = VkImageMemoryBarrier.calloc(1, stack);
        toTransfer.sType$Default()
                .srcAccessMask(0)
                .dstAccessMask(VK10.VK_ACCESS_TRANSFER_WRITE_BIT)
                .oldLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED)
                .newLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                .image(dummyLightmapImage)
                .subresourceRange(range.get(0));
        VK10.vkCmdPipelineBarrier(cmd,
                VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                0, null, null, toTransfer);
        org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();

        VkClearColorValue white = VkClearColorValue.calloc(stack);
        white.float32(0, 1.0f).float32(1, 1.0f).float32(2, 1.0f).float32(3, 1.0f);
        VK10.vkCmdClearColorImage(cmd, dummyLightmapImage,
                VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, white, range);

        VkImageMemoryBarrier.Buffer toSampled = VkImageMemoryBarrier.calloc(1, stack);
        toSampled.sType$Default()
                .srcAccessMask(VK10.VK_ACCESS_TRANSFER_WRITE_BIT)
                .dstAccessMask(VK10.VK_ACCESS_SHADER_READ_BIT)
                .oldLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                .newLayout(VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                .image(dummyLightmapImage)
                .subresourceRange(range.get(0));
        VK10.vkCmdPipelineBarrier(cmd,
                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                0, null, null, toSampled);
        org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
        dummyLightmapReady = true;
    }

    private void destroyDummyLightmap() {
        if (dummyLightmapView != 0L) {
            VK10.vkDestroyImageView(context.device(), dummyLightmapView, null);
            dummyLightmapView = 0L;
        }
        if (dummyLightmapImage != 0L) {
            VK10.vkDestroyImage(context.device(), dummyLightmapImage, null);
            dummyLightmapImage = 0L;
        }
        if (dummyLightmapMemory != 0L) {
            VK10.vkFreeMemory(context.device(), dummyLightmapMemory, null);
            dummyLightmapMemory = 0L;
        }
        dummyLightmapReady = false;
    }

    private long createLinearClampSampler() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack)
                    .sType$Default()
                    .magFilter(VK10.VK_FILTER_LINEAR)
                    .minFilter(VK10.VK_FILTER_LINEAR)
                    .mipmapMode(VK10.VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .minLod(0f).maxLod(0f);
            LongBuffer pSampler = stack.longs(0L);
            check(VK10.vkCreateSampler(context.device(), info, null, pSampler), "vkCreateSampler(Lane4)");
            return pSampler.get(0);
        }
    }

    private long createShaderModule(byte[] spirv) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer buf = stack.malloc(spirv.length);
            buf.put(spirv).flip();
            VkShaderModuleCreateInfo info = VkShaderModuleCreateInfo.calloc(stack)
                    .sType$Default().pCode(buf);
            LongBuffer pMod = stack.longs(0L);
            check(VK10.vkCreateShaderModule(context.device(), info, null, pMod),
                    "vkCreateShaderModule(Lane4)");
            return pMod.get(0);
        }
    }

    private static void check(int result, String op) {
        if (result != VK10.VK_SUCCESS) {
            throw new IllegalStateException(op + " failed with VkResult=" + result);
        }
    }

    @Override
    public void close() {
        destroyDummyLightmap();
        destroyTransientLodDepth();
        if (lodDepthSlab != null) {
            lodDepthSlab.close();
            lodDepthSlab = null;
        }
        for (Long p : vanillaPipelines.values()) {
            VK10.vkDestroyPipeline(context.device(), p, null);
        }
        vanillaPipelines.clear();
        for (Long p : packPipelines.values()) {
            VK10.vkDestroyPipeline(context.device(), p, null);
        }
        packPipelines.clear();
        VK10.vkDestroyShaderModule(context.device(), vertModule, null);
        VK10.vkDestroyShaderModule(context.device(), fragVanillaModule, null);
        VK10.vkDestroyShaderModule(context.device(), fragPackModule, null);
        VK10.vkDestroySampler(context.device(), lightmapSampler, null);
        VK10.vkDestroyDescriptorPool(context.device(), descriptorPool, null);
        VK10.vkDestroyPipelineLayout(context.device(), pipelineLayout, null);
        VK10.vkDestroyDescriptorSetLayout(context.device(), setLayout, null);
        for (int s = 0; s < FRAME_SLOTS; s++) {
            frameDescs[s].delete();
            indirectBuffers[s].delete();
        }
        slabSpace.close();
    }
}
