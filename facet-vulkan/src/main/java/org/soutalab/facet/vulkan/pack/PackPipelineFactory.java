/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRDriverProperties;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRenderingCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageRequiredSubgroupSizeCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkVertexInputAttributeDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDescription;
import org.soutalab.facet.core.FacetDebugFlags;
import org.soutalab.facet.core.shader.AttachmentBlendSpec;
import org.soutalab.facet.core.shader.BlendFactor;
import org.soutalab.facet.core.shader.BlendOp;
import org.soutalab.facet.core.shader.BlendStateSpec;
import org.soutalab.facet.core.shader.DepthCompareOp;
import org.soutalab.facet.shader.compiler.SpirvAnvOptimizer;
import org.soutalab.facet.vulkan.PipelineCreateCensus;
import org.soutalab.facet.vulkan.VulkanContext;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

import static org.lwjgl.vulkan.VK13.*;

/**
 * Shader modules and pipelines for the active pack, built with dynamic rendering
 * (VkPipelineRenderingCreateInfo) and cached for the pack's lifetime. Vertex input is derived
 * from SPIR-V reflection of the vertex module: attributes in location order, tightly packed -
 * for fullscreen passes that yields exactly the executor's constant quad layout
 * (location 0 vec4 position at offset 0, location 2 vec4 texcoord at offset 16, stride 32).
 */
final class PackPipelineFactory implements AutoCloseable {

    /**
     * The rasterizer front face for every pack graphics pipeline. Pack programs render
     * OpenGL-wound geometry through the game's own matrices - the transform chain flips
     * Y nowhere - into the framebuffer through {@link #bindGraphics}' positive-height
     * viewport, so GL's counter-clockwise front faces are Vulkan's clockwise ones: the
     * mapping {@code VulkanCullState} encodes, verified against real GL,
     * and the same value Lane 1's terrain
     * pipelines declare. Declaring the OpenGL value culls the outward faces of every
     * culled pack draw instead of the back faces.
     */
    static final int FRONT_FACE = VK_FRONT_FACE_CLOCKWISE;

    /** Required subgroup size for heavy fullscreen fragment shaders on AMD RADV (RDNA2 Wave32). */
    static final int RADV_WAVE32_SUBGROUP_SIZE = 32;
    /** Minimum fragment SPIR-V word count before requesting RADV Wave32 subgroup size control. */
    static final int RADV_WAVE32_MIN_FRAGMENT_WORDS = 2_500;
    /** Probe name under {@code -Dfacet.debug.probes} for A/B toggling RADV fragment Wave32 (default on). */
    static final String RADV_WAVE32_PROBE = "facet.pack.radvWave32";

    /** Everything a graphics pipeline is built from; the executor composes the cache key. */
    record GraphicsRequest(
            String cacheKey,
            int[] vertexWords,
            int[] fragmentWords,
            int[] geometryWords,
            long pipelineLayout,
            List<Integer> colorFormats,
            int depthFormat,
            BlendStateSpec blendSpec,
            boolean depthTest,
            boolean depthWrite,
            boolean cullBack,
            int topology,
            DepthCompareOp depthCompareOp,
            boolean fullscreenPass,
            boolean depthBoundsTest,
            float minDepthBounds,
            float maxDepthBounds,
            boolean dynamicFragmentShadingRate,
            float depthBiasConstantFactor,
            float depthBiasSlopeFactor) {

        GraphicsRequest(
                String cacheKey,
                int[] vertexWords,
                int[] fragmentWords,
                int[] geometryWords,
                long pipelineLayout,
                List<Integer> colorFormats,
                int depthFormat,
                BlendStateSpec blendSpec,
                boolean depthTest,
                boolean depthWrite,
                boolean cullBack,
                int topology,
                DepthCompareOp depthCompareOp,
                boolean fullscreenPass,
                boolean depthBoundsTest,
                float minDepthBounds,
                float maxDepthBounds,
                boolean dynamicFragmentShadingRate) {
            this(cacheKey, vertexWords, fragmentWords, geometryWords, pipelineLayout,
                    colorFormats, depthFormat, blendSpec, depthTest, depthWrite, cullBack,
                    topology, depthCompareOp, fullscreenPass, depthBoundsTest,
                    minDepthBounds, maxDepthBounds, dynamicFragmentShadingRate, 0.0f, 0.0f);
        }

        GraphicsRequest(
                String cacheKey,
                int[] vertexWords,
                int[] fragmentWords,
                int[] geometryWords,
                long pipelineLayout,
                List<Integer> colorFormats,
                int depthFormat,
                BlendStateSpec blendSpec,
                boolean depthTest,
                boolean depthWrite,
                boolean cullBack,
                int topology,
                DepthCompareOp depthCompareOp) {
            this(cacheKey, vertexWords, fragmentWords, geometryWords, pipelineLayout,
                    colorFormats, depthFormat, blendSpec, depthTest, depthWrite, cullBack,
                    topology, depthCompareOp, false, false, 0.0f, 1.0f, false, 0.0f, 0.0f);
        }

        GraphicsRequest(
                String cacheKey,
                int[] vertexWords,
                int[] fragmentWords,
                int[] geometryWords,
                long pipelineLayout,
                List<Integer> colorFormats,
                int depthFormat,
                BlendStateSpec blendSpec,
                boolean depthTest,
                boolean depthWrite,
                boolean cullBack,
                int topology,
                DepthCompareOp depthCompareOp,
                boolean fullscreenPass,
                boolean depthBoundsTest,
                float minDepthBounds,
                float maxDepthBounds) {
            this(cacheKey, vertexWords, fragmentWords, geometryWords, pipelineLayout,
                    colorFormats, depthFormat, blendSpec, depthTest, depthWrite, cullBack,
                    topology, depthCompareOp, fullscreenPass, depthBoundsTest,
                    minDepthBounds, maxDepthBounds, false, 0.0f, 0.0f);
        }
    }

    /**
     * Cache key for {@link #shaderModules}: equality compares the complete SPIR-V
     * word sequence, not only a 32-bit hash. Distinct modules can collide in
     * {@link Arrays#hashCode}, and a hash-only key then served one module's
     * {@code VkShaderModule} for another module's code. The constructor clones the
     * words so mutation of the caller's array after keying cannot corrupt the key.
     */
    static final class ShaderModuleKey {
        private final int[] words;
        private final int hash;

        ShaderModuleKey(int[] words) {
            this.words = words.clone();
            this.hash = Arrays.hashCode(this.words);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof ShaderModuleKey key)) {
                return false;
            }
            return this.hash == key.hash && Arrays.equals(this.words, key.words);
        }

        @Override
        public int hashCode() {
            return this.hash;
        }
    }

    /**
     * The depth bias the destroy-progress overlay carries in vanilla: the break
     * overlay's bracket enables {@code glPolygonOffset(-3, -3)} (factor, units), and
     * the GL-to-Vulkan mapping the Lane 2 immediate path already uses
     * ({@code facet$issueGroupDepthBias}) sends units to the constant factor and
     * factor to the slope factor - both are -3 here, so the pair is unambiguous.
     * The pack path bakes it into the {@code gbuffers_damagedblock} pipeline
     * statically: the DESTROY window is single-program by construction, so no
     * per-group propagation is needed (item 25 residual, q-facet-v040-1051).
     */
    static final float DESTROY_DEPTH_BIAS_CONSTANT_FACTOR = -3.0f;
    static final float DESTROY_DEPTH_BIAS_SLOPE_FACTOR = -3.0f;

    /**
     * The request's colour formats as the primitive array
     * {@code VkPipelineRenderingCreateInfo} takes, in declaration order - the
     * attachment order the blend state and the fragment outputs are composed
     * against, so it must not be sorted or deduplicated. A plain loop: this
     * runs on every graphics pipeline creation (cache miss, including the
     * prewarm pool), where a stream pipeline only adds allocation.
     */
    static int[] colorFormatArray(List<Integer> colorFormats) {
        int[] formats = new int[colorFormats.size()];
        for (int i = 0; i < formats.length; i++) {
            formats[i] = colorFormats.get(i);
        }
        return formats;
    }

    /** Whether a request's bias pair turns pipeline depth bias on at all. */
    static boolean depthBiasEnabled(float constantFactor, float slopeFactor) {
        return constantFactor != 0.0f || slopeFactor != 0.0f;
    }

    /**
     * Pure-function gate for chaining {@code VkPipelineShaderStageRequiredSubgroupSizeCreateInfo}
     * with {@code requiredSubgroupSize = 32} on a fragment stage.
     *
     * <p>Strictly restricted to AMD RADV ({@code VK_DRIVER_ID_MESA_RADV_KHR}) with Vulkan 1.3
     * {@code subgroupSizeControl} enabled, {@code VK_SHADER_STAGE_FRAGMENT_BIT} present in
     * {@code requiredSubgroupSizeStages} (VUID-VkPipelineShaderStageCreateInfo-pNext-02756),
     * {@code minSubgroupSize <= 32 <= maxSubgroupSize}, and heavy fullscreen fragment shaders
     * ({@code fragmentWords.length >= 2500}). Never fires on Intel or other drivers.
     */
    static boolean shouldRequestRadvFragmentWave32(
            int driverId,
            boolean subgroupSizeControlEnabled,
            int requiredSubgroupSizeStages,
            int minSubgroupSize,
            int maxSubgroupSize,
            boolean fullscreenPass,
            int[] fragmentWords,
            boolean probeEnabled) {
        if (!probeEnabled || !fullscreenPass || fragmentWords == null) {
            return false;
        }
        if (driverId != KHRDriverProperties.VK_DRIVER_ID_MESA_RADV_KHR) {
            return false;
        }
        if (!subgroupSizeControlEnabled) {
            return false;
        }
        if ((requiredSubgroupSizeStages & VK_SHADER_STAGE_FRAGMENT_BIT) == 0) {
            return false;
        }
        if (minSubgroupSize <= 0 || minSubgroupSize > RADV_WAVE32_SUBGROUP_SIZE
                || maxSubgroupSize < RADV_WAVE32_SUBGROUP_SIZE) {
            return false;
        }
        return fragmentWords.length >= RADV_WAVE32_MIN_FRAGMENT_WORDS;
    }

    private final VulkanContext context;
    private final Map<ShaderModuleKey, Long> shaderModules =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Long> pipelines = new java.util.concurrent.ConcurrentHashMap<>();
    /**
     * Per-key creation locks (q-facet-v040-1697): pipeline creation used to be
     * render-thread-only, so the caches could stay plain maps. The prewarm pool
     * below creates on background threads, so a creation for one cache key is
     * serialised on the key's own lock - the synchronous path and a prewarm of
     * the same key can never create (and leak) the same pipeline twice, while
     * distinct keys still compile in parallel.
     */
    private final Map<String, Object> creationLocks = new java.util.concurrent.ConcurrentHashMap<>();
    /** Serialises shader-module creation, which the prewarm threads share with the frame path. */
    private final Object shaderModuleLock = new Object();
    /**
     * Background pack pipeline prewarm (q-facet-v040-1697, seat: issue #1654).
     * The G4 tail leg measured lazy {@code graphics:pack} creations spread over
     * the whole run (69 of 173 census creations, single creation up to 148 ms,
     * 356 ms cumulative in one run), each paid synchronously on the client
     * thread inside the frame that first needed the pipeline. The executor now
     * hands the factory the fullscreen passes' base requests at the head of
     * the frame's pass loop ({@link #prewarmGraphicsPipeline}), so the driver
     * compile overlaps the shadow/gbuffer recording that precedes those passes
     * instead of stalling the pass itself. Creation goes through the exact
     * same {@link #graphicsPipeline} path, so a warmed pipeline is identical
     * to one the frame path would have built; a prewarm that loses the race or
     * fails leaves the synchronous path untouched (it re-validates and creates
     * on demand, surfacing the real error there).
     */
    private volatile java.util.concurrent.ExecutorService prewarmPool;
    private final java.util.Set<String> prewarmInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.atomic.AtomicLong prewarmSubmitted = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong prewarmCompleted = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong prewarmFailed = new java.util.concurrent.atomic.AtomicLong();
    /** The frame the executor is recording, for the creation record's frame field. */
    private volatile long frameId = -1L;
    /** The active pack's name, for the creation record's pack field. */
    private volatile String packId = "";

    PackPipelineFactory(VulkanContext context) {
        this.context = context;
    }

    /** {@return whether {@code format} is one of the Vulkan depth/stencil formats} */
    static boolean isDepthStencilFormat(int format) {
        return switch (format) {
            case VK_FORMAT_D16_UNORM,
                 VK_FORMAT_X8_D24_UNORM_PACK32,
                 VK_FORMAT_D32_SFLOAT,
                 VK_FORMAT_S8_UINT,
                 VK_FORMAT_D16_UNORM_S8_UINT,
                 VK_FORMAT_D24_UNORM_S8_UINT,
                 VK_FORMAT_D32_SFLOAT_S8_UINT -> true;
            default -> false;
        };
    }

    /**
     * The generation-input gate: a graphics request must be internally consistent before
     * any of it is handed to the driver. Three shapes are rejected, each naming the
     * request and the offending values:
     *
     * <ul>
     *   <li>a depth/stencil format among the colour formats (the shadow pass's demoted
     *       {@code shadowtex1} put VK_FORMAT_D32_SFLOAT at colour index 0; validation
     *       answered VUID 06582 and ANV segfaulted inside vkCreateGraphicsPipelines -
     *       PACK-CONFIRM-LEG-VERDICTS-2026-11-29),</li>
     *   <li>a non-depth format as the depth format,</li>
     *   <li>a blend spec covering fewer attachments than the request declares colours
     *       (the caller composes the spec to the scope - see
     *       {@link BlendStateSpec#covering(int)}; a short spec reaching this point is a
     *       composition error, and reading past its end was BSL's form of the same
     *       shadow-generation death).</li>
     * </ul>
     *
     * Failing here keeps a bad composition a Java-side frame failure with a readable
     * cause, never driver input.
     */
    static void validateGraphicsRequest(GraphicsRequest request) {
        List<Integer> colorFormats = request.colorFormats();
        for (int i = 0; i < colorFormats.size(); i++) {
            int format = colorFormats.get(i);
            if (isDepthStencilFormat(format)) {
                throw new IllegalArgumentException("pack pipeline request '" + request.cacheKey()
                        + "' names depth/stencil format " + format + " as colour attachment " + i
                        + " of " + colorFormats + "; a depth target belongs in the depth slot,"
                        + " never in the colour list");
            }
        }
        int depthFormat = request.depthFormat();
        if (depthFormat != VK_FORMAT_UNDEFINED && !isDepthStencilFormat(depthFormat)) {
            throw new IllegalArgumentException("pack pipeline request '" + request.cacheKey()
                    + "' names non-depth format " + depthFormat + " as its depth format");
        }
        BlendStateSpec blendSpec = request.blendSpec();
        if (blendSpec != null && blendSpec.attachmentCount() < colorFormats.size()) {
            throw new IllegalArgumentException("pack pipeline request '" + request.cacheKey()
                    + "' declares " + colorFormats.size() + " colour attachments " + colorFormats
                    + " but its blend spec covers " + blendSpec.attachmentCount()
                    + "; the spec must cover every colour attachment (see BlendStateSpec.covering)");
        }
        if (request.depthCompareOp() == null) {
            throw new IllegalArgumentException("pack pipeline request '" + request.cacheKey()
                    + "' carries no depth comparison; the comparison is spec-carried"
                    + " (DepthCompareOp.DEFAULT where a program resolves no other value)"
                    + " and a missing one must fail here, not at the driver");
        }
        if (request.depthBoundsTest()) {
            if (depthFormat == VK_FORMAT_UNDEFINED) {
                throw new IllegalArgumentException("pack pipeline request '" + request.cacheKey()
                        + "' enables depthBoundsTest without a depth attachment format");
            }
            if (request.depthWrite()) {
                throw new IllegalArgumentException("pack pipeline request '" + request.cacheKey()
                        + "' enables depthBoundsTest with depthWrite=true; read-only Early-Z"
                        + " requires depthWrite=false");
            }
            if (request.minDepthBounds() < 0.0f || request.maxDepthBounds() > 1.0f
                    || request.minDepthBounds() > request.maxDepthBounds()) {
                throw new IllegalArgumentException("pack pipeline request '" + request.cacheKey()
                        + "' carries invalid depth bounds [" + request.minDepthBounds()
                        + ", " + request.maxDepthBounds() + "]");
            }
        }
    }

    /**
     * The clip/cull gate, the same doctrine as {@link #validateGraphicsRequest}:
     * a request whose vertex-processing stages (vertex, plus geometry when the
     * program carries one) declare clip/cull distances the device cannot serve
     * is refused here, in Java, naming the request and the actual values -
     * never handed to the driver. Four shapes are rejected:
     *
     * <ul>
     *   <li>the ClipDistance capability is used while the device was created
     *       without {@code shaderClipDistance} enabled, and the CullDistance
     *       mirror (a module created against a disabled feature is
     *       VUID-VkShaderModuleCreateInfo-pCode-08740's shape; pipeline
     *       creation on it is undefined behaviour, and ANV answered it with a
     *       SIGSEGV inside vkCreateGraphicsPipelines at the same address in
     *       two consecutive legs - PACK-CONFIRM3-LEG-VERDICTS-2026-11-29),</li>
     *   <li>the declared clip size past {@code maxClipDistances},</li>
     *   <li>the declared cull size past {@code maxCullDistances},</li>
     *   <li>clip + cull past {@code maxCombinedClipAndCullDistances}
     *       (VUID-VkGraphicsPipelineCreateInfo-pStages-00710's shape).</li>
     * </ul>
     *
     * The declared size of the pair is the largest declaration among the
     * vertex-processing stages: the geometry stage redeclares the same
     * gl_PerVertex interface the vertex stage writes, so the stages state one
     * interface, not additive ones. The device facts arrive as parameters -
     * this gate touches no device, so it is unit-testable as it stands.
     * Failing here rides the executor's existing frame-failure path; the
     * process does not die.
     */
    static void validateClipCullUsage(GraphicsRequest request,
            boolean clipDistanceEnabled, boolean cullDistanceEnabled,
            int maxClipDistances, int maxCullDistances, int maxCombinedClipAndCullDistances) {
        SpirvReflection.ClipCullUsage vertex = SpirvReflection.clipCullUsage(request.vertexWords());
        SpirvReflection.ClipCullUsage geometry = request.geometryWords() != null
                ? SpirvReflection.clipCullUsage(request.geometryWords())
                : null;
        boolean usesClip = vertex.usesClipDistance() || (geometry != null && geometry.usesClipDistance());
        boolean usesCull = vertex.usesCullDistance() || (geometry != null && geometry.usesCullDistance());
        int clip = Math.max(vertex.clipDistances(), geometry == null ? 0 : geometry.clipDistances());
        int cull = Math.max(vertex.cullDistances(), geometry == null ? 0 : geometry.cullDistances());
        if (usesClip && !clipDistanceEnabled) {
            throw new IllegalStateException("pack pipeline request '" + request.cacheKey()
                    + "' declares the ClipDistance capability (clipDistances=" + clip
                    + ") but the device was created without shaderClipDistance enabled;"
                    + " creating the module would hand the driver a capability its device"
                    + " does not serve (VUID 08740 shape)");
        }
        if (usesCull && !cullDistanceEnabled) {
            throw new IllegalStateException("pack pipeline request '" + request.cacheKey()
                    + "' declares the CullDistance capability (cullDistances=" + cull
                    + ") but the device was created without shaderCullDistance enabled;"
                    + " creating the module would hand the driver a capability its device"
                    + " does not serve (VUID 08740 shape)");
        }
        if (clip > maxClipDistances) {
            throw new IllegalStateException("pack pipeline request '" + request.cacheKey()
                    + "' declares clipDistances=" + clip
                    + " past the device limit maxClipDistances=" + maxClipDistances);
        }
        if (cull > maxCullDistances) {
            throw new IllegalStateException("pack pipeline request '" + request.cacheKey()
                    + "' declares cullDistances=" + cull
                    + " past the device limit maxCullDistances=" + maxCullDistances);
        }
        if (clip + cull > maxCombinedClipAndCullDistances) {
            throw new IllegalStateException("pack pipeline request '" + request.cacheKey()
                    + "' declares clipDistances=" + clip + " + cullDistances=" + cull
                    + " = " + (clip + cull)
                    + " past the device limit maxCombinedClipAndCullDistances="
                    + maxCombinedClipAndCullDistances + " (VUID 00710 shape)");
        }
    }

    /**
     * The vertex-storage gate, the same doctrine as
     * {@link #validateClipCullUsage}: a request whose vertex-processing
     * stages (vertex, plus geometry when the program carries one) declare a
     * writable storage image or buffer - a storage descriptor without the
     * {@code NonWritable} decoration - is refused here, in Java, when the
     * device was created without {@code vertexPipelineStoresAndAtomics}
     * enabled. Serving it anyway hands the driver a module its device does
     * not serve: the validation layer answers
     * VUID-RuntimeSpirv-NonWritable-06341 (four hits per fixture GPU in the
     * Run 4-2 chain, Complementary's {@code voxel_img} / {@code puddle_img}
     * vertex stores), and the unvalidated path is the device-lost family the
     * same chain measured. The device fact arrives as a parameter - this
     * gate touches no device, so it is unit-testable as it stands. Failing
     * here rides the executor's existing program-fallback path; the process
     * does not die.
     */
    static void validateVertexStorageWrites(GraphicsRequest request,
            boolean vertexPipelineStoresAndAtomicsEnabled) {
        if (vertexPipelineStoresAndAtomicsEnabled) {
            return;
        }
        boolean writable = SpirvReflection.declaresWritableStorage(request.vertexWords())
                || (request.geometryWords() != null
                        && SpirvReflection.declaresWritableStorage(request.geometryWords()));
        if (writable) {
            throw new IllegalStateException("pack pipeline request '" + request.cacheKey()
                    + "' declares a writable storage image or buffer in a vertex-processing"
                    + " stage but the device was created without"
                    + " vertexPipelineStoresAndAtomics enabled; creating the pipeline"
                    + " would hand the driver a module its device does not serve"
                    + " (VUID 06341 shape)");
        }
    }

    /**
     * The blend spec a pipeline may actually be created with: the request's own
     * spec when the device was created with {@code independentBlend} enabled (or
     * the spec is already uniform across its attachments), and the spec
     * flattened to its first declared state when it was not. (The declared state,
     * not raw attachment 0: a stage-shared program's spec is scattered over the
     * stage union, so attachment 0 may carry another program's no-write padding -
     * see {@link BlendStateSpec#flattenedToFirstDeclared()}.) Differing per-attachment blend
     * states on a device without the feature are
     * VUID-VkPipelineColorBlendStateCreateInfo-pAttachments-00605 (measured in
     * PACK-CONFIRM7, 10 hits per GPU on both fixture GPUs). The pack format
     * genuinely declares differing states - a program-wide blend with
     * per-buffer overrides ({@code blend.gbuffers_water} blends while its
     * {@code colortex4} / {@code colortex8} are off in Complementary) - so on a
     * device that reports the feature they are served exactly as declared, and
     * flattening is only the no-feature fallback, the one shared state GL had
     * before per-buffer blending. The device fact arrives as a parameter, in
     * the shape of {@link #validateClipCullUsage}: this touches no device, so
     * it is unit-testable as it stands.
     */
    static BlendStateSpec effectiveBlendSpec(BlendStateSpec spec, boolean independentBlendEnabled) {
        if (spec == null || independentBlendEnabled || spec.uniformAcrossAttachments()) {
            return spec;
        }
        return spec.flattenedToFirstDeclared();
    }

    /** Notes the frame subsequent creations belong to (called at every frame entry). */
    void noteFrame(long frameId) {
        this.frameId = frameId;
    }

    /** Notes the active pack's name (called by the runtime before each frame). */
    void notePack(String packId) {
        this.packId = packId == null ? "" : packId;
    }

    long shaderModule(int[] words) {
        synchronized (shaderModuleLock) {
            return shaderModuleLocked(words);
        }
    }

    private long shaderModuleLocked(int[] words) {
        return cachedShaderModule(this.shaderModules, words, () -> createShaderModule(words));
    }

    /**
     * Cache hit/miss core of {@link #shaderModule(int[])}: looks the words up by
     * their full-content key, creates only on a miss, and stores the created
     * handle only after creation succeeds. Package-private so the cache contract
     * is testable without a Vulkan device; callers serialise on
     * {@link #shaderModuleLock}.
     */
    static long cachedShaderModule(Map<ShaderModuleKey, Long> cache, int[] words,
            LongSupplier creator) {
        ShaderModuleKey key = new ShaderModuleKey(words);
        Long existing = cache.get(key);
        if (existing != null) {
            return existing;
        }
        long module = creator.getAsLong();
        cache.put(key, module);
        return module;
    }

    private long createShaderModule(int[] words) {
        VkDevice device = this.context.device();
        // The code buffer lives on the heap, not the MemoryStack: a real pack's
        // module can be far larger than the stack (Complementary's
        // gbuffers_entities fragment is 55,496 words = 222 KB against a 64 KiB
        // default stack), and an overflowing stack allocation writes the words
        // into adjacent heap memory instead of failing.
        java.nio.ByteBuffer code = org.lwjgl.system.MemoryUtil.memAlloc(words.length * 4);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            code.asIntBuffer().put(words);
            VkShaderModuleCreateInfo moduleInfo = VkShaderModuleCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO)
                    .pCode(code);
            LongBuffer handle = stack.mallocLong(1);
            if (vkCreateShaderModule(device, moduleInfo, null, handle) != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateShaderModule failed");
            }
            return handle.get(0);
        } finally {
            org.lwjgl.system.MemoryUtil.memFree(code);
        }
    }

    long graphicsPipeline(GraphicsRequest request) {
        Long existing = pipelines.get(request.cacheKey());
        if (existing != null) {
            return existing;
        }
        Object lock = creationLocks.computeIfAbsent(request.cacheKey(), k -> new Object());
        synchronized (lock) {
            return createGraphicsPipeline(request);
        }
    }

    /**
     * Asks the background pool to create the pipeline for {@code request}
     * ahead of the frame that will bind it. {@return true when a compile was
     * actually submitted} - false when the pipeline is already cached or a
     * prewarm of the same key is already in flight. Never throws: a failed
     * prewarm is counted and logged, and the frame path keeps its synchronous
     * creation (and its error) exactly as before.
     */
    boolean prewarmGraphicsPipeline(GraphicsRequest request) {
        String cacheKey = request.cacheKey();
        if (pipelines.containsKey(cacheKey) || !prewarmInFlight.add(cacheKey)) {
            return false;
        }
        try {
            prewarmPool().execute(() -> {
                try {
                    graphicsPipeline(request);
                    prewarmCompleted.incrementAndGet();
                } catch (RuntimeException | Error failure) {
                    prewarmFailed.incrementAndGet();
                    System.out.println("[Facet] FACET_PACK_PREWARM_FAILED key=" + cacheKey
                            + " cause=" + failure);
                } finally {
                    prewarmInFlight.remove(cacheKey);
                }
            });
            prewarmSubmitted.incrementAndGet();
            return true;
        } catch (java.util.concurrent.RejectedExecutionException rejected) {
            prewarmInFlight.remove(cacheKey);
            return false;
        }
    }

    /** {@return whether a pipeline for {@code cacheKey} is already created} */
    boolean isGraphicsPipelineCached(String cacheKey) {
        return pipelines.containsKey(cacheKey);
    }

    /** {@return the prewarm census, in the summary style of the other backend counters}. */
    String prewarmSummary() {
        return "packPrewarmSubmitted=" + prewarmSubmitted.get()
                + " packPrewarmCompleted=" + prewarmCompleted.get()
                + " packPrewarmFailed=" + prewarmFailed.get()
                + " packPrewarmInFlight=" + prewarmInFlight.size();
    }

    private java.util.concurrent.ExecutorService prewarmPool() {
        java.util.concurrent.ExecutorService pool = prewarmPool;
        if (pool == null) {
            synchronized (this) {
                pool = prewarmPool;
                if (pool == null) {
                    pool = java.util.concurrent.Executors.newFixedThreadPool(2, runnable -> {
                        Thread thread = new Thread(runnable, "facet-pack-pipeline-prewarm");
                        thread.setDaemon(true);
                        return thread;
                    });
                    prewarmPool = pool;
                }
            }
        }
        return pool;
    }

    private long createGraphicsPipeline(GraphicsRequest request) {
        validateGraphicsRequest(request);
        validateClipCullUsage(request,
                context.shaderClipDistanceEnabled(), context.shaderCullDistanceEnabled(),
                context.maxClipDistances(), context.maxCullDistances(),
                context.maxCombinedClipAndCullDistances());
        validateVertexStorageWrites(request,
                context.vertexPipelineStoresAndAtomicsEnabled());
        Long existing = pipelines.get(request.cacheKey());
        if (existing != null) {
            return existing;
        }
        VkDevice device = context.device();
        long vertexModule = shaderModule(request.vertexWords());
        boolean hasFragment = request.fragmentWords() != null;
        boolean hasGeometry = request.geometryWords() != null;
        boolean anvOptAllowed = hasFragment && !FacetDebugFlags.probeBool("facet.pack.noAnvOpt", false);
        int[] effectiveFragmentWords = request.fragmentWords();
        if (anvOptAllowed && context.isIntelGpu()) {
            effectiveFragmentWords = SpirvAnvOptimizer.applyDontUnrollForHeavyLoops(
                    effectiveFragmentWords, SpirvAnvOptimizer.HEAVY_LOOP_THRESHOLD);
        }
        long fragmentModule = hasFragment ? shaderModule(effectiveFragmentWords) : 0L;
        boolean requestFragSimd16 = anvOptAllowed && context.intelFragmentSimd16Preferred()
                && SpirvAnvOptimizer.shouldRequestSimd16(effectiveFragmentWords);
        SpirvReflection.ModuleInfo vertexInfo = SpirvReflection.reflect(request.vertexWords());

        try (MemoryStack stack = MemoryStack.stackPush()) {
            int stageCount = 1 + (hasFragment ? 1 : 0) + (hasGeometry ? 1 : 0);
            VkPipelineShaderStageCreateInfo.Buffer stages =
                    VkPipelineShaderStageCreateInfo.calloc(stageCount, stack);
            int stageIdx = 0;
            stages.get(stageIdx++)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_VERTEX_BIT)
                    .module(vertexModule)
                    .pName(stack.UTF8("main"));
            if (hasFragment) {
                VkPipelineShaderStageCreateInfo fragStage = stages.get(stageIdx++)
                        .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                        .stage(VK_SHADER_STAGE_FRAGMENT_BIT)
                        .module(fragmentModule)
                        .pName(stack.UTF8("main"));
                if (requestFragSimd16) {
                    VkPipelineShaderStageRequiredSubgroupSizeCreateInfo reqSubgroup =
                            VkPipelineShaderStageRequiredSubgroupSizeCreateInfo.calloc(stack)
                                    .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_REQUIRED_SUBGROUP_SIZE_CREATE_INFO)
                                    .requiredSubgroupSize(16);
                    fragStage.pNext(reqSubgroup.address());
                } else if (shouldRequestRadvFragmentWave32(
                        VulkanContext.driverId(),
                        context.subgroupSizeControlEnabled(),
                        context.requiredSubgroupSizeStages(),
                        context.minSubgroupSize(),
                        context.maxSubgroupSize(),
                        request.fullscreenPass(),
                        request.fragmentWords(),
                        FacetDebugFlags.probeBool(RADV_WAVE32_PROBE, true))) {
                    VkPipelineShaderStageRequiredSubgroupSizeCreateInfo reqSubgroupSize =
                            VkPipelineShaderStageRequiredSubgroupSizeCreateInfo.calloc(stack)
                                    .sType$Default()
                                    .requiredSubgroupSize(RADV_WAVE32_SUBGROUP_SIZE);
                    fragStage.pNext(reqSubgroupSize.address());
                }
            }
            if (hasGeometry) {
                stages.get(stageIdx)
                        .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                        .stage(VK_SHADER_STAGE_GEOMETRY_BIT)
                        .module(shaderModule(request.geometryWords()))
                        .pName(stack.UTF8("main"));
            }

            // Vertex input from reflection: attributes in location order, tightly packed.
            List<SpirvReflection.InterfaceVariable> attributes = vertexInfo.inputs();
            VkVertexInputAttributeDescription.Buffer attributeDescriptions =
                    VkVertexInputAttributeDescription.calloc(attributes.size(), stack);
            List<String> inputFields = new ArrayList<>(attributes.size());
            Map<Integer, SpirvReflection.InputDetail> detailsByLocation = new LinkedHashMap<>();
            for (SpirvReflection.InputDetail detail : SpirvReflection.inputDetails(request.vertexWords())) {
                detailsByLocation.put(detail.location(), detail);
            }
            int stride = 0;
            for (int i = 0; i < attributes.size(); i++) {
                SpirvReflection.InterfaceVariable attribute = attributes.get(i);
                int format = vertexFormat(attribute);
                attributeDescriptions.get(i)
                        .location(attribute.location())
                        .binding(0)
                        .format(format)
                        .offset(stride);
                SpirvReflection.InputDetail detail = detailsByLocation.get(attribute.location());
                inputFields.add("loc" + attribute.location()
                        + ":" + (detail == null || detail.name().isEmpty() ? "-" : detail.name())
                        + ":" + (detail == null ? "?"
                                : "" + detail.scalarKind() + detail.bitWidth() + "x" + detail.vectorWidth())
                        + ":fmt" + format + ":off" + stride);
                stride += formatSize(format);
            }
            // A program whose vertex stage declares no inputs (the Method A terrain
            // fetch programs: every value is pulled from storage buffers) gets an empty
            // vertex input state - declaring the binding-0 vertex buffer anyway would
            // make every draw require a bound vertex buffer nobody has (diagnosis T0-2).
            VkVertexInputBindingDescription.Buffer bindingDescriptions = null;
            if (!attributes.isEmpty()) {
                bindingDescriptions = VkVertexInputBindingDescription.calloc(1, stack);
                bindingDescriptions.get(0)
                        .binding(0)
                        .stride(Math.max(stride, 4))
                        .inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
            }
            VkPipelineVertexInputStateCreateInfo vertexInput = VkPipelineVertexInputStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO)
                    .pVertexBindingDescriptions(bindingDescriptions)
                    .pVertexAttributeDescriptions(attributeDescriptions);

            VkPipelineInputAssemblyStateCreateInfo inputAssembly =
                    VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO)
                            .topology(request.topology())
                            .primitiveRestartEnable(false);

            VkPipelineViewportStateCreateInfo viewportState = VkPipelineViewportStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO)
                    .viewportCount(1)
                    .scissorCount(1);

            VkPipelineRasterizationStateCreateInfo rasterization =
                    VkPipelineRasterizationStateCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO)
                            .depthClampEnable(false)
                            .rasterizerDiscardEnable(false)
                            .polygonMode(VK_POLYGON_MODE_FILL)
                            .lineWidth(1.0f)
                            .cullMode(request.cullBack() ? VK_CULL_MODE_BACK_BIT : VK_CULL_MODE_NONE)
                            .frontFace(FRONT_FACE)
                            .depthBiasEnable(depthBiasEnabled(
                                    request.depthBiasConstantFactor(),
                                    request.depthBiasSlopeFactor()))
                            .depthBiasConstantFactor(request.depthBiasConstantFactor())
                            .depthBiasSlopeFactor(request.depthBiasSlopeFactor())
                            .depthBiasClamp(0.0f);

            VkPipelineMultisampleStateCreateInfo multisample = VkPipelineMultisampleStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO)
                    .sampleShadingEnable(false)
                    .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);

            boolean useDepthBounds = request.depthBoundsTest() && context.depthBoundsEnabled();
            VkPipelineDepthStencilStateCreateInfo depthStencil =
                    VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO)
                            .depthTestEnable(request.depthTest())
                            .depthWriteEnable(request.depthWrite())
                            .depthCompareOp(depthCompareOp(request.depthCompareOp()))
                            .depthBoundsTestEnable(useDepthBounds)
                            .minDepthBounds(useDepthBounds ? request.minDepthBounds() : 0.0f)
                            .maxDepthBounds(useDepthBounds ? request.maxDepthBounds() : 1.0f)
                            .stencilTestEnable(false);

            int colorCount = request.colorFormats().size();
            // The blend attachment count must equal the rendering color attachment
            // count exactly: padding it to 1 for a colorless (shadow) pipeline makes
            // the create info self-contradictory, and the Intel driver segfaults on
            // it intermittently. The DirectGl sink's dynamic-rendering precedent
            // keeps the two counts equal, including zero.
            BlendStateSpec blendSpec = effectiveBlendSpec(
                    request.blendSpec(), context.independentBlendEnabled());
            VkPipelineColorBlendAttachmentState.Buffer blendAttachments =
                    VkPipelineColorBlendAttachmentState.calloc(colorCount, stack);
            for (int i = 0; i < colorCount; i++) {
                if (!hasFragment) {
                    // Depth-only prepass pipeline: disable all colour writes while keeping
                    // colorAttachmentCount aligned with VkPipelineRenderingCreateInfo.
                    blendAttachments.get(i)
                            .blendEnable(false)
                            .colorWriteMask(0);
                    continue;
                }
                AttachmentBlendSpec spec = blendSpec != null
                        ? blendSpec.forAttachment(i)
                        : AttachmentBlendSpec.opaque();
                blendAttachments.get(i)
                        .blendEnable(spec.blendEnabled())
                        .srcColorBlendFactor(blendFactor(spec.srcColorFactor()))
                        .dstColorBlendFactor(blendFactor(spec.dstColorFactor()))
                        .colorBlendOp(blendOp(spec.colorOp()))
                        .srcAlphaBlendFactor(blendFactor(spec.srcAlphaFactor()))
                        .dstAlphaBlendFactor(blendFactor(spec.dstAlphaFactor()))
                        .alphaBlendOp(blendOp(spec.alphaOp()))
                        .colorWriteMask(spec.colorWriteMask());
            }
            VkPipelineColorBlendStateCreateInfo colorBlend = VkPipelineColorBlendStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO)
                    .logicOpEnable(false)
                    .pAttachments(blendAttachments);

            boolean useDynamicVrs = request.dynamicFragmentShadingRate()
                    && context.pipelineFragmentShadingRateSupported();
            VkPipelineDynamicStateCreateInfo dynamicState = VkPipelineDynamicStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO)
                    .pDynamicStates(useDynamicVrs
                            ? stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR,
                                    VK_DYNAMIC_STATE_FRONT_FACE,
                                    org.lwjgl.vulkan.KHRFragmentShadingRate.VK_DYNAMIC_STATE_FRAGMENT_SHADING_RATE_KHR)
                            : stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR,
                                    VK_DYNAMIC_STATE_FRONT_FACE));

            VkPipelineRenderingCreateInfo rendering = VkPipelineRenderingCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO)
                    .colorAttachmentCount(colorCount)
                    .depthAttachmentFormat(request.depthFormat())
                    .stencilAttachmentFormat(0);
            if (colorCount > 0) {
                rendering.pColorAttachmentFormats(stack.ints(
                        colorFormatArray(request.colorFormats())));
            }

            VkGraphicsPipelineCreateInfo.Buffer pipelineInfos =
                    VkGraphicsPipelineCreateInfo.calloc(1, stack);
            pipelineInfos.get(0)
                    .sType(VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO)
                    .pNext(rendering)
                    .pStages(stages)
                    .pVertexInputState(vertexInput)
                    .pInputAssemblyState(inputAssembly)
                    .pViewportState(viewportState)
                    .pRasterizationState(rasterization)
                    .pMultisampleState(multisample)
                    .pDepthStencilState(depthStencil)
                    .pColorBlendState(colorBlend)
                    .pDynamicState(dynamicState)
                    .layout(request.pipelineLayout());

            LongBuffer handle = stack.mallocLong(1);
            long generation = PackPipelineCreationLog.nextGeneration();
            long createStart = System.nanoTime();
            if (PackPipelineCreationLog.ENABLED) {
                PackPipelineCreationLog.entry(graphicsEntryLine(generation, request, inputFields));
            }
            int result = VulkanContext.createGraphicsPipelines(device, pipelineInfos, handle, "pack");
            if (PackPipelineCreationLog.ENABLED) {
                PackPipelineCreationLog.returned("[Facet] FACET_PACK_PIPELINE_RETURN generation="
                        + generation + " kind=graphics result=" + result
                        + " pipeline=0x" + Long.toHexString(handle.get(0))
                        + " ms=" + (System.nanoTime() - createStart) / 1_000_000L);
            }
            if (result != VK_SUCCESS || handle.get(0) == 0L) {
                throw new IllegalStateException("vkCreateGraphicsPipelines failed for "
                        + request.cacheKey() + ": " + result);
            }
            pipelines.put(request.cacheKey(), handle.get(0));
            return handle.get(0);
        }
    }

    /**
     * The pre-downcall record line for one graphics creation (Q9-5): everything the
     * un-returned call would have to be matched by - generation, thread, frame, pack,
     * program, per-stage SPIR-V hashes and entry points, the vertex inputs with full
     * scalar types and chosen formats, the layout, and the dynamic-rendering
     * attachment formats. Entry points are the literal {@code "main"} the stage
     * create infos above declare.
     */
    private String graphicsEntryLine(long generation, GraphicsRequest request, List<String> inputFields) {
        StringBuilder line = new StringBuilder(384);
        line.append("[Facet] FACET_PACK_PIPELINE_ENTRY generation=").append(generation)
                .append(" kind=graphics thread=").append(Thread.currentThread().getName())
                .append(" frame=").append(frameId)
                .append(" pack=").append(packId)
                .append(" program=").append(request.cacheKey())
                .append(" device=[").append(PackPipelineCreationLog.deviceHeader(context)).append(']')
                .append(" stages=[vs{hash=").append(PackPipelineCreationLog.spirvHash(request.vertexWords()))
                .append(" words=").append(request.vertexWords().length).append(" entry=main}");
        if (request.fragmentWords() != null) {
            line.append(" fs{hash=").append(PackPipelineCreationLog.spirvHash(request.fragmentWords()))
                    .append(" words=").append(request.fragmentWords().length).append(" entry=main}");
        } else {
            line.append(" fs{none}");
        }
        if (request.geometryWords() != null) {
            line.append(" gs{hash=").append(PackPipelineCreationLog.spirvHash(request.geometryWords()))
                    .append(" words=").append(request.geometryWords().length).append(" entry=main}");
        }
        line.append("] inputs=[").append(String.join(" ", inputFields)).append(']')
                .append(" layout=0x").append(Long.toHexString(request.pipelineLayout()))
                .append(" colors=").append(request.colorFormats())
                .append(" depth=").append(request.depthFormat())
                .append(" topology=").append(request.topology())
                .append(" rendering=dynamic");
        return line.toString();
    }

    long computePipeline(String cacheKey, int[] words, long pipelineLayout) {
        Long existing = pipelines.get(cacheKey);
        if (existing != null) {
            return existing;
        }
        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // The create call takes the Buffer form: passing the single struct trips a
            // javac Flow NPE (tree.sym null) on this toolchain instead of a clean error.
            VkComputePipelineCreateInfo.Buffer pipelineInfos = VkComputePipelineCreateInfo.calloc(1, stack);
            VkComputePipelineCreateInfo pipelineInfo = pipelineInfos.get(0);
            pipelineInfo.sType(VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO);
            pipelineInfo.layout(pipelineLayout);
            org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo stage = pipelineInfo.stage();
            stage.sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_COMPUTE_BIT)
                    .module(shaderModule(words))
                    .pName(stack.UTF8("main"));
            LongBuffer handle = stack.mallocLong(1);
            long generation = PackPipelineCreationLog.nextGeneration();
            long createStart = System.nanoTime();
            if (PackPipelineCreationLog.ENABLED) {
                PackPipelineCreationLog.entry("[Facet] FACET_PACK_PIPELINE_ENTRY generation="
                        + generation + " kind=compute thread=" + Thread.currentThread().getName()
                        + " frame=" + frameId + " pack=" + packId + " program=" + cacheKey
                        + " device=[" + PackPipelineCreationLog.deviceHeader(context) + "]"
                        + " stages=[cs{hash=" + PackPipelineCreationLog.spirvHash(words)
                        + " words=" + words.length + " entry=main}]"
                        + " layout=0x" + Long.toHexString(pipelineLayout));
            }
            int result = PipelineCreateCensus.createComputeUncached(device, pipelineInfos, handle, "pack-compute");
            if (PackPipelineCreationLog.ENABLED) {
                PackPipelineCreationLog.returned("[Facet] FACET_PACK_PIPELINE_RETURN generation="
                        + generation + " kind=compute result=" + result
                        + " pipeline=0x" + Long.toHexString(handle.get(0))
                        + " ms=" + (System.nanoTime() - createStart) / 1_000_000L);
            }
            if (result != VK_SUCCESS || handle.get(0) == 0L) {
                throw new IllegalStateException("vkCreateComputePipelines failed for "
                        + cacheKey + ": " + result);
            }
            pipelines.put(cacheKey, handle.get(0));
            return handle.get(0);
        }
    }

    /** Binds a pipeline and the dynamic viewport/scissor for an extent. */
    static void bindGraphics(VkCommandBuffer cmd, MemoryStack stack, long pipeline,
                             float vpX, float vpY, float vpW, float vpH,
                             float minDepth, float maxDepth,
                             int scissorWidth, int scissorHeight) {
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
        // Every pipeline this factory creates declares VK_DYNAMIC_STATE_FRONT_FACE, so the
        // bind seat issues the baked base: a draw whose command buffer never saw the call
        // reads an undefined face and is VUID-*-07841 (measured by leg-104-accept). The one
        // pass with a different truth - the final, whose face follows the present borrow -
        // re-issues it in PackFrameExecutor.applyFinalPresentFlip after this bind.
        vkCmdSetFrontFace(cmd, FRONT_FACE);
        org.lwjgl.vulkan.VkViewport.Buffer viewport = org.lwjgl.vulkan.VkViewport.calloc(1, stack);
        org.lwjgl.vulkan.VkViewport viewport0 = viewport.get(0);
        viewport0.x(vpX).y(vpY).width(vpW).height(vpH).minDepth(minDepth).maxDepth(maxDepth);
        vkCmdSetViewport(cmd, 0, viewport);
        org.lwjgl.vulkan.VkRect2D.Buffer scissor = org.lwjgl.vulkan.VkRect2D.calloc(1, stack);
        org.lwjgl.vulkan.VkRect2D scissor0 = scissor.get(0);
        scissor0.offset().set(0, 0);
        scissor0.extent().set(scissorWidth, scissorHeight);
        vkCmdSetScissor(cmd, 0, scissor);
    }

    static void bindGraphics(VkCommandBuffer cmd, long pipeline, int width, int height) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            bindGraphics(cmd, stack, pipeline, 0f, 0f, width, height, 0f, 1f, width, height);
        }
    }

    static int vertexFormat(SpirvReflection.InterfaceVariable attribute) {
        int width = Math.max(1, Math.min(attribute.vectorWidth(), 4));
        // The format's scalar class must match the shader input's declared type:
        // an unsigned integer input assembled as SINT is exactly the mismatch
        // VUID-08733 reports (Location 6, Q9-4). Anything that is neither float
        // nor a reflected unsigned int keeps the historical signed reading.
        return switch (attribute.scalarKind()) {
            case FLOAT -> switch (width) {
                case 1 -> VK_FORMAT_R32_SFLOAT;
                case 2 -> VK_FORMAT_R32G32_SFLOAT;
                case 3 -> VK_FORMAT_R32G32B32_SFLOAT;
                default -> VK_FORMAT_R32G32B32A32_SFLOAT;
            };
            case UNSIGNED_INT -> switch (width) {
                case 1 -> VK_FORMAT_R32_UINT;
                case 2 -> VK_FORMAT_R32G32_UINT;
                case 3 -> VK_FORMAT_R32G32B32_UINT;
                default -> VK_FORMAT_R32G32B32A32_UINT;
            };
            case SIGNED_INT, OTHER -> switch (width) {
                case 1 -> VK_FORMAT_R32_SINT;
                case 2 -> VK_FORMAT_R32G32_SINT;
                case 3 -> VK_FORMAT_R32G32B32_SINT;
                default -> VK_FORMAT_R32G32B32A32_SINT;
            };
        };
    }

    private static int formatSize(int format) {
        return switch (format) {
            case VK_FORMAT_R32_SFLOAT, VK_FORMAT_R32_SINT, VK_FORMAT_R32_UINT -> 4;
            case VK_FORMAT_R32G32_SFLOAT, VK_FORMAT_R32G32_SINT, VK_FORMAT_R32G32_UINT -> 8;
            case VK_FORMAT_R32G32B32_SFLOAT, VK_FORMAT_R32G32B32_SINT, VK_FORMAT_R32G32B32_UINT -> 12;
            default -> 16;
        };
    }

    static int blendFactor(BlendFactor factor) {
        return switch (factor) {
            case ZERO -> VK_BLEND_FACTOR_ZERO;
            case ONE -> VK_BLEND_FACTOR_ONE;
            case SRC_COLOR -> VK_BLEND_FACTOR_SRC_COLOR;
            case ONE_MINUS_SRC_COLOR -> VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR;
            case DST_COLOR -> VK_BLEND_FACTOR_DST_COLOR;
            case ONE_MINUS_DST_COLOR -> VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR;
            case SRC_ALPHA -> VK_BLEND_FACTOR_SRC_ALPHA;
            case ONE_MINUS_SRC_ALPHA -> VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
            case DST_ALPHA -> VK_BLEND_FACTOR_DST_ALPHA;
            case ONE_MINUS_DST_ALPHA -> VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA;
            case CONSTANT_COLOR -> VK_BLEND_FACTOR_CONSTANT_COLOR;
            case ONE_MINUS_CONSTANT_COLOR -> VK_BLEND_FACTOR_ONE_MINUS_CONSTANT_COLOR;
            case CONSTANT_ALPHA -> VK_BLEND_FACTOR_CONSTANT_ALPHA;
            case ONE_MINUS_CONSTANT_ALPHA -> VK_BLEND_FACTOR_ONE_MINUS_CONSTANT_ALPHA;
            case SRC_ALPHA_SATURATE -> VK_BLEND_FACTOR_SRC_ALPHA_SATURATE;
            case SRC1_COLOR -> VK_BLEND_FACTOR_SRC1_COLOR;
            case ONE_MINUS_SRC1_COLOR -> VK_BLEND_FACTOR_ONE_MINUS_SRC1_COLOR;
            case SRC1_ALPHA -> VK_BLEND_FACTOR_SRC1_ALPHA;
            case ONE_MINUS_SRC1_ALPHA -> VK_BLEND_FACTOR_ONE_MINUS_SRC1_ALPHA;
        };
    }

    static int blendOp(BlendOp op) {
        return switch (op) {
            case ADD -> VK_BLEND_OP_ADD;
            case SUBTRACT -> VK_BLEND_OP_SUBTRACT;
            case REVERSE_SUBTRACT -> VK_BLEND_OP_REVERSE_SUBTRACT;
            case MIN -> VK_BLEND_OP_MIN;
            case MAX -> VK_BLEND_OP_MAX;
        };
    }

    static int depthCompareOp(DepthCompareOp op) {
        return switch (op) {
            case NEVER -> VK_COMPARE_OP_NEVER;
            case LESS -> VK_COMPARE_OP_LESS;
            case EQUAL -> VK_COMPARE_OP_EQUAL;
            case LESS_OR_EQUAL -> VK_COMPARE_OP_LESS_OR_EQUAL;
            case GREATER -> VK_COMPARE_OP_GREATER;
            case NOT_EQUAL -> VK_COMPARE_OP_NOT_EQUAL;
            case GREATER_OR_EQUAL -> VK_COMPARE_OP_GREATER_OR_EQUAL;
            case ALWAYS -> VK_COMPARE_OP_ALWAYS;
        };
    }

    @Override
    public void close() {
        java.util.concurrent.ExecutorService pool = prewarmPool;
        if (pool != null) {
            // The pool creates into the caches below; it must be fully stopped
            // before any pipeline or module is destroyed.
            pool.shutdown();
            try {
                if (!pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)) {
                    pool.shutdownNow();
                }
            } catch (InterruptedException interrupted) {
                pool.shutdownNow();
                Thread.currentThread().interrupt();
            }
            prewarmPool = null;
        }
        VkDevice device = context.device();
        for (long pipeline : pipelines.values()) {
            vkDestroyPipeline(device, pipeline, null);
        }
        pipelines.clear();
        for (long module : shaderModules.values()) {
            vkDestroyShaderModule(device, module, null);
        }
        shaderModules.clear();
    }
}
