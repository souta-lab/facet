/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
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
import org.soutalab.facet.core.shader.PackExecutionPlan.UpsampleMode;
import org.soutalab.facet.vulkan.PipelineCreateCensus;
import org.soutalab.facet.vulkan.VulkanContext;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.vulkan.VK13.*;

/**
 * Vulkan 1.3 Dynamic Rendering graphics upsampler for half-resolution shader-pack fullscreen passes.
 *
 * <p>Deliberately uses a graphics fullscreen triangle ({@code vkCmdDraw(cmd, 3, 1, 0, 0)}) writing
 * directly to {@code COLOR_ATTACHMENT_OPTIMAL} with {@code LOAD_OP_DONT_CARE} instead of a compute
 * storage-image write so pack render targets never acquire {@code VK_IMAGE_USAGE_STORAGE_BIT},
 * preserving Intel ANV CCS_E and AMD RADV DCC lossless compression.
 *
 * <p>Supports three modes matching {@link UpsampleMode}:
 * <ul>
 *   <li>{@link UpsampleMode#BILINEAR}: single hardware bilinear tap (bloom tile atlases).</li>
 *   <li>{@link UpsampleMode#DEPTH_BILATERAL}: 2x2 depth-guided joint bilateral upsample using
 *       full-res {@code depthtex0} (SSAO, volumetric light, cloud depth).</li>
 *   <li>{@link UpsampleMode#DEPTH_COLOR_GUIDED}: 3x3 depth-weighted local-linear guided filter
 *       using full-res {@code depthtex0} and pre-pass {@code colortex0} (reconstructs native
 *       full-res texture sharpness while upsampling low-frequency volumetric/fog lighting).</li>
 * </ul>
 */
final class PackBilateralUpsampler implements AutoCloseable {

    private static final int PUSH_FLOAT_COUNT = 6;
    private static final int PUSH_BYTES = PUSH_FLOAT_COUNT * Float.BYTES;
    private static final int SETS_PER_SLOT = 32;

    private final VulkanContext context;
    private final int framesInFlight;

    private long descriptorSetLayout;
    private long pipelineLayout;
    private long linearSampler;
    private long nearestSampler;
    private long vertexModule;
    private final Map<UpsampleMode, Long> fragmentModules = new EnumMap<>(UpsampleMode.class);
    private final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap pipelinesByModeFormat =
            new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
    private long fusedGuidedBilateralModule;
    private final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap fusedPipelinesByFormatPair =
            new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
    private long fusedGuided2BilateralModule;
    private final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap fused3PipelinesByFormats =
            new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();

    private long[] slotPools;
    private long[][] slotSets;
    private long[][] slotWrittenViews;
    private int[] slotCursor;
    private long[] slotFrameIds;
    private int lastSlotIndex;
    private int lastSetIndex;
    private int cachedFullWidth = -1;
    private int cachedFullHeight = -1;

    PackBilateralUpsampler(VulkanContext context, int framesInFlight) {
        this.context = context;
        this.framesInFlight = Math.max(1, framesInFlight);
    }

    /** Fullscreen triangle vertex shader (VBO-less, gl_VertexIndex 0..2). */
    static String vertexShaderSource() {
        return """
                #version 450
                layout(location = 0) out vec2 vUv;
                void main() {
                    vec2 pos = vec2((gl_VertexIndex == 1) ? 3.0 : -1.0,
                                    (gl_VertexIndex == 2) ? 3.0 : -1.0);
                    vUv = pos * 0.5 + 0.5;
                    gl_Position = vec4(pos, 0.0, 1.0);
                }
                """;
    }

    /** Fragment shader source for one {@link UpsampleMode}. */
    static String fragmentShaderSource(UpsampleMode mode) {
        return switch (mode) {
            case BILINEAR -> """
                    #version 450
                    layout(location = 0) in vec2 vUv;
                    layout(location = 0) out vec4 oColor;
                    layout(set = 0, binding = 0) uniform sampler2D uHalfColor;
                    void main() {
                        oColor = texture(uHalfColor, vUv);
                    }
                    """;
            case DEPTH_BILATERAL -> """
                    #version 450
                    layout(location = 0) in vec2 vUv;
                    layout(location = 0) out vec4 oColor;
                    layout(set = 0, binding = 0) uniform sampler2D uHalfColor;
                    layout(set = 0, binding = 1) uniform sampler2D uFullDepth;
                    layout(push_constant) uniform UpsamplePush {
                        vec2 halfSize;
                        vec2 fullSize;
                        float nearPlane;
                        float farPlane;
                    } pc;
                    void main() {
                        ivec2 fullMax = ivec2(pc.fullSize) - ivec2(1);
                        ivec2 halfMax = ivec2(pc.halfSize) - ivec2(1);
                        ivec2 p = clamp(ivec2(gl_FragCoord.xy), ivec2(0), fullMax);
                        float dFull = texelFetch(uFullDepth, p, 0).r;
                        float nearPlusFar = pc.farPlane + pc.nearPlane;
                        float farMinusNear = pc.farPlane - pc.nearPlane;
                        // Algebraic identity: z(d) = 2nf/D(d) => |z0-z1|/z0 = |D1-D0|/D1, so
                        // 1 / (1 + 64 * relDiff^2) = D1^2 / (D1^2 + 64 * (D1 - D0)^2),
                        // cutting 3 divisions per tap down to 1 (exact when z0 >= 0.05).
                        float d0 = max(nearPlusFar - dFull * farMinusNear, 1e-4);
                        bool skyFull = dFull >= 0.99999;

                        // p is a nonnegative integer pixel. Even pixels have fraction 3/4,
                        // odd pixels 1/4, including the clamped edge at p = 0.
                        ivec2 q0 = (p - ivec2(1)) >> 1;
                        vec2 f = vec2(0.75) - vec2(p & ivec2(1)) * 0.5;

                        vec4 accum = vec4(0.0);
                        float weightSum = 0.0;
                        vec4 bestColor = vec4(0.0);
                        float bestDepthW = -1.0;

                        for (int dy = 0; dy <= 1; dy++) {
                            float wy = (dy == 0) ? (1.0 - f.y) : f.y;
                            int qy = clamp(q0.y + dy, 0, halfMax.y);
                            int qFullY = min(qy * 2 + 1, fullMax.y);
                            for (int dx = 0; dx <= 1; dx++) {
                                float wx = (dx == 0) ? (1.0 - f.x) : f.x;
                                int qx = clamp(q0.x + dx, 0, halfMax.x);
                                ivec2 q = ivec2(qx, qy);
                                ivec2 qFull = ivec2(min(qx * 2 + 1, fullMax.x), qFullY);
                                float dSample = texelFetch(uFullDepth, qFull, 0).r;
                                vec4 cSample = texelFetch(uHalfColor, q, 0);

                                float d1 = max(nearPlusFar - dSample * farMinusNear, 1e-4);
                                float dDiff = d1 - d0;
                                float d1Sq = d1 * d1;
                                bool skyMismatch = skyFull != (dSample >= 0.99999);
                                float depthW = skyMismatch ? 1e-5 : d1Sq / (d1Sq + 64.0 * dDiff * dDiff);
                                float w = wx * wy * depthW; // Minimum spatial weight is 1/16.
                                accum += cSample * w;
                                weightSum += w;
                                bestColor = mix(bestColor, cSample, bvec4(depthW > bestDepthW));
                                bestDepthW = max(bestDepthW, depthW);
                            }
                        }
                        oColor = (weightSum > 1e-4) ? (accum / weightSum) : bestColor;
                    }
                    """;
            case DEPTH_COLOR_GUIDED -> """
                    #version 450
                    layout(location = 0) in vec2 vUv;
                    layout(location = 0) out vec4 oColor;
                    layout(set = 0, binding = 0) uniform sampler2D uHalfColor;
                    layout(set = 0, binding = 1) uniform sampler2D uFullDepth;
                    layout(set = 0, binding = 2) uniform sampler2D uFullGuide;
                    layout(push_constant) uniform UpsamplePush {
                        vec2 halfSize;
                        vec2 fullSize;
                        float nearPlane;
                        float farPlane;
                    } pc;
                    void main() {
                        ivec2 fullMax = ivec2(pc.fullSize) - ivec2(1);
                        ivec2 halfMax = ivec2(pc.halfSize) - ivec2(1);
                        ivec2 p = clamp(ivec2(gl_FragCoord.xy), ivec2(0), fullMax);
                        float dFull = texelFetch(uFullDepth, p, 0).r;
                        float nearPlusFar = pc.farPlane + pc.nearPlane;
                        float farMinusNear = pc.farPlane - pc.nearPlane;
                        float d0 = max(nearPlusFar - dFull * farMinusNear, 1e-4);
                        bool skyFull = dFull >= 0.99999;
                        vec3 guideCenter = texelFetch(uFullGuide, p, 0).rgb;

                        ivec2 qCenter = clamp(p >> 1, ivec2(0), halfMax);

                        vec3 sumI = vec3(0.0);
                        vec3 sumO = vec3(0.0);
                        vec3 sumII = vec3(0.0);
                        vec3 sumIO = vec3(0.0);
                        float sumAlpha = 0.0;
                        float weightSum = 0.0;
                        vec4 bestColor = vec4(0.0);
                        float bestDepthW = -1.0;

                        // 5-tap cross guided filter: 44% fewer texture fetches than 3x3 while
                        // preserving full 2D horizontal+vertical luminance/color slope estimation.
                        const ivec2 offsets[5] = ivec2[5](
                            ivec2( 0,  0),
                            ivec2(-1,  0),
                            ivec2( 1,  0),
                            ivec2( 0, -1),
                            ivec2( 0,  1)
                        );
                        const float spatialWeights[5] = float[5](1.0, 0.5, 0.5, 0.5, 0.5);

                        for (int k = 0; k < 5; k++) {
                            ivec2 q = clamp(qCenter + offsets[k], ivec2(0), halfMax);
                            ivec2 qFull = min(q * 2 + ivec2(1), fullMax);
                            float dSample = texelFetch(uFullDepth, qFull, 0).r;
                            vec4 oSample = texelFetch(uHalfColor, q, 0);
                            vec3 iSample = texelFetch(uFullGuide, qFull, 0).rgb;

                            float d1 = max(nearPlusFar - dSample * farMinusNear, 1e-4);
                            float dDiff = d1 - d0;
                            float d1Sq = d1 * d1;
                            bool skyMismatch = skyFull != (dSample >= 0.99999);
                            float depthW = skyMismatch ? 1e-5 : d1Sq / (d1Sq + 64.0 * dDiff * dDiff);
                            float w = spatialWeights[k] * depthW;
                            vec3 iw = iSample * w;

                            sumI += iw;
                            sumO += oSample.rgb * w;
                            sumII += iw * iSample;
                            sumIO += iw * oSample.rgb;
                            sumAlpha += oSample.a * w;
                            weightSum += w;

                            bestColor = mix(bestColor, oSample, bvec4(depthW > bestDepthW));
                            bestDepthW = max(bestDepthW, depthW);
                        }

                        if (weightSum <= 1e-4) {
                            oColor = bestColor;
                            return;
                        }
                        float invW = 1.0 / weightSum;
                        vec3 meanI = sumI * invW;
                        vec3 meanO = sumO * invW;
                        vec3 varI = max(vec3(0.0), sumII * invW - meanI * meanI);
                        vec3 covIO = sumIO * invW - meanI * meanO;
                        vec3 a = clamp(covIO / (varI + vec3(0.0025)), vec3(0.0), vec3(4.0));
                        vec3 b = meanO - a * meanI;
                        vec3 reconstructed = max(vec3(0.0), a * guideCenter + b);
                        oColor = vec4(reconstructed, sumAlpha * invW);
                    }
                    """;
        };
    }
    /**
     * Fused 2-MRT fragment shader for Tier 2 half-res passes that write both a
     * {@link UpsampleMode#DEPTH_COLOR_GUIDED} primary target ({@code oColor}) and a
     * {@link UpsampleMode#DEPTH_BILATERAL} auxiliary target ({@code oAux}). Shares the
     * full-res depth fetch and all 4 bilateral depth weights across both outputs in a
     * single render pass.
     */
    static String fusedGuidedBilateralFragmentShaderSource() {
        return """
                #version 450
                layout(location = 0) in vec2 vUv;
                layout(location = 0) out vec4 oColor;
                layout(location = 1) out vec4 oAux;
                layout(set = 0, binding = 0) uniform sampler2D uHalfColor;
                layout(set = 0, binding = 1) uniform sampler2D uFullDepth;
                layout(set = 0, binding = 2) uniform sampler2D uFullGuide;
                layout(set = 0, binding = 3) uniform sampler2D uHalfAux;
                layout(push_constant) uniform UpsamplePush {
                    vec2 halfSize;
                    vec2 fullSize;
                    float nearPlane;
                    float farPlane;
                } pc;
                void main() {
                    ivec2 fullMax = ivec2(pc.fullSize) - ivec2(1);
                    ivec2 halfMax = ivec2(pc.halfSize) - ivec2(1);
                    ivec2 p = clamp(ivec2(gl_FragCoord.xy), ivec2(0), fullMax);
                    float dFull = texelFetch(uFullDepth, p, 0).r;
                    float nearPlusFar = pc.farPlane + pc.nearPlane;
                    float farMinusNear = pc.farPlane - pc.nearPlane;
                    bool skyFull = dFull >= 0.99999;

                    vec2 scale = pc.halfSize / pc.fullSize;
                    vec2 invScale = pc.fullSize / pc.halfSize;
                    vec2 halfCoord = (vec2(p) + 0.5) * scale - 0.5;
                    ivec2 q0 = ivec2(floor(halfCoord));
                    int q0x = clamp(q0.x, 0, halfMax.x);
                    int q1x = clamp(q0.x + 1, 0, halfMax.x);
                    int q0y = clamp(q0.y, 0, halfMax.y);
                    int q1y = clamp(q0.y + 1, 0, halfMax.y);
                    int fx0 = min(int((float(q0x) + 0.5) * invScale.x), fullMax.x);
                    int fx1 = min(int((float(q1x) + 0.5) * invScale.x), fullMax.x);
                    int fy0 = min(int((float(q0y) + 0.5) * invScale.y), fullMax.y);
                    int fy1 = min(int((float(q1y) + 0.5) * invScale.y), fullMax.y);
                    float d00 = texelFetch(uFullDepth, ivec2(fx0, fy0), 0).r;
                    float d10 = texelFetch(uFullDepth, ivec2(fx1, fy0), 0).r;
                    float d01 = texelFetch(uFullDepth, ivec2(fx0, fy1), 0).r;
                    float d11 = texelFetch(uFullDepth, ivec2(fx1, fy1), 0).r;
                    float minD = min(min(d00, d10), min(d01, d11));
                    if (skyFull && minD >= 0.99999) {
                        oColor = texture(uHalfColor, vUv);
                        oAux = texture(uHalfAux, vUv);
                        return;
                    }
                    float maxD = max(max(d00, d10), max(d01, d11));
                    float d0 = max(nearPlusFar - dFull * farMinusNear, 1e-4);
                    vec3 guideCenter = texelFetch(uFullGuide, p, 0).rgb;
                    vec2 f = clamp(halfCoord - vec2(q0), 0.0, 1.0);
                    ivec2 qArr[4] = ivec2[4](ivec2(q0x, q0y), ivec2(q1x, q0y), ivec2(q0x, q1y), ivec2(q1x, q1y));
                    ivec2 fArr[4] = ivec2[4](ivec2(fx0, fy0), ivec2(fx1, fy0), ivec2(fx0, fy1), ivec2(fx1, fy1));
                    float wArr[4] = float[4]((1.0 - f.x) * (1.0 - f.y), f.x * (1.0 - f.y),
                                             (1.0 - f.x) * f.y, f.x * f.y);

                    if (!skyFull && maxD < 0.99999
                            && (max(maxD, dFull) - min(minD, dFull)) * farMinusNear <= 0.015 * d0) {
                        vec4 meanO = texture(uHalfColor, vUv);
                        vec2 boxUv = (floor(vUv * pc.halfSize) + 0.5) / pc.halfSize;
                        vec3 guideLow = texture(uFullGuide, boxUv).rgb;
                        vec3 gain = clamp(meanO.rgb / max(guideLow, vec3(0.05)), vec3(0.0), vec3(2.0));
                        oColor = vec4(max(vec3(0.0), meanO.rgb + gain * (guideCenter - guideLow)), meanO.a);
                        oAux = texture(uHalfAux, vUv);
                        return;
                    }

                    float dArr[4] = float[4](d00, d10, d01, d11);
                    vec3 sumI = vec3(0.0);
                    vec3 sumO = vec3(0.0);
                    vec3 sumII = vec3(0.0);
                    vec3 sumIO = vec3(0.0);
                    float sumAlpha = 0.0;
                    vec4 sumAux = vec4(0.0);
                    float weightSum = 0.0;
                    vec4 bestColor = vec4(0.0);
                    vec4 bestAux = vec4(0.0);
                    float bestDepthW = -1.0;

                    for (int k = 0; k < 4; k++) {
                        float dSample = dArr[k];
                        vec4 oSample = texelFetch(uHalfColor, qArr[k], 0);
                        vec3 iSample = texelFetch(uFullGuide, fArr[k], 0).rgb;
                        vec4 aSample = texelFetch(uHalfAux, qArr[k], 0);
                        float d1 = max(nearPlusFar - dSample * farMinusNear, 1e-4);
                        float dDiff = d1 - d0;
                        float d1Sq = d1 * d1;
                        bool skyMismatch = skyFull != (dSample >= 0.99999);
                        float depthW = skyMismatch ? 1e-5 : d1Sq / (d1Sq + 64.0 * dDiff * dDiff);
                        float w = max(wArr[k], 0.01) * depthW;
                        vec3 iw = iSample * w;
                        sumI += iw;
                        sumO += oSample.rgb * w;
                        sumII += iw * iSample;
                        sumIO += iw * oSample.rgb;
                        sumAlpha += oSample.a * w;
                        sumAux += aSample * w;
                        weightSum += w;
                        if (depthW > bestDepthW) {
                            bestDepthW = depthW;
                            bestColor = oSample;
                            bestAux = aSample;
                        }
                    }

                    if (weightSum <= 1e-4) {
                        oColor = bestColor;
                        oAux = bestAux;
                        return;
                    }
                    float invW = 1.0 / weightSum;
                    vec3 meanI = sumI * invW;
                    vec3 meanO = sumO * invW;
                    vec3 varI = max(vec3(0.0), sumII * invW - meanI * meanI);
                    vec3 covIO = sumIO * invW - meanI * meanO;
                    vec3 a = clamp(covIO / (varI + vec3(0.0025)), vec3(0.0), vec3(4.0));
                    vec3 b = meanO - a * meanI;
                    vec3 reconstructed = max(vec3(0.0), a * guideCenter + b);
                    oColor = vec4(reconstructed, sumAlpha * invW);
                    oAux = sumAux * invW;
                }
                """;
    }

    /**
     * Fused 3-MRT fragment shader for Tier 2 half-res passes (e.g. BSL/Complementary
     * {@code deferred1}) that write one {@link UpsampleMode#DEPTH_COLOR_GUIDED} primary target
     * ({@code oColor}) and two {@link UpsampleMode#DEPTH_BILATERAL} auxiliary targets
     * ({@code oAux0}, {@code oAux1}). Shares the full-res depth fetch and all 4 bilateral
     * depth weights across all 3 outputs in a single render pass.
     */
    static String fusedGuided2BilateralFragmentShaderSource() {
        return """
                #version 450
                layout(location = 0) in vec2 vUv;
                layout(location = 0) out vec4 oColor;
                layout(location = 1) out vec4 oAux0;
                layout(location = 2) out vec4 oAux1;
                layout(set = 0, binding = 0) uniform sampler2D uHalfColor;
                layout(set = 0, binding = 1) uniform sampler2D uFullDepth;
                layout(set = 0, binding = 2) uniform sampler2D uFullGuide;
                layout(set = 0, binding = 3) uniform sampler2D uHalfAux0;
                layout(set = 0, binding = 4) uniform sampler2D uHalfAux1;
                layout(push_constant) uniform UpsamplePush {
                    vec2 halfSize;
                    vec2 fullSize;
                    float nearPlane;
                    float farPlane;
                } pc;
                void main() {
                    ivec2 fullMax = ivec2(pc.fullSize) - ivec2(1);
                    ivec2 halfMax = ivec2(pc.halfSize) - ivec2(1);
                    ivec2 p = clamp(ivec2(gl_FragCoord.xy), ivec2(0), fullMax);
                    float dFull = texelFetch(uFullDepth, p, 0).r;
                    float nearPlusFar = pc.farPlane + pc.nearPlane;
                    float farMinusNear = pc.farPlane - pc.nearPlane;
                    bool skyFull = dFull >= 0.99999;

                    vec2 scale = pc.halfSize / pc.fullSize;
                    vec2 invScale = pc.fullSize / pc.halfSize;
                    vec2 halfCoord = (vec2(p) + 0.5) * scale - 0.5;
                    ivec2 q0 = ivec2(floor(halfCoord));
                    int q0x = clamp(q0.x, 0, halfMax.x);
                    int q1x = clamp(q0.x + 1, 0, halfMax.x);
                    int q0y = clamp(q0.y, 0, halfMax.y);
                    int q1y = clamp(q0.y + 1, 0, halfMax.y);
                    int fx0 = min(int((float(q0x) + 0.5) * invScale.x), fullMax.x);
                    int fx1 = min(int((float(q1x) + 0.5) * invScale.x), fullMax.x);
                    int fy0 = min(int((float(q0y) + 0.5) * invScale.y), fullMax.y);
                    int fy1 = min(int((float(q1y) + 0.5) * invScale.y), fullMax.y);
                    float d00 = texelFetch(uFullDepth, ivec2(fx0, fy0), 0).r;
                    float d10 = texelFetch(uFullDepth, ivec2(fx1, fy0), 0).r;
                    float d01 = texelFetch(uFullDepth, ivec2(fx0, fy1), 0).r;
                    float d11 = texelFetch(uFullDepth, ivec2(fx1, fy1), 0).r;
                    float minD = min(min(d00, d10), min(d01, d11));
                    if (skyFull && minD >= 0.99999) {
                        oColor = texture(uHalfColor, vUv);
                        oAux0 = texture(uHalfAux0, vUv);
                        oAux1 = texture(uHalfAux1, vUv);
                        return;
                    }
                    float maxD = max(max(d00, d10), max(d01, d11));
                    float d0 = max(nearPlusFar - dFull * farMinusNear, 1e-4);
                    vec3 guideCenter = texelFetch(uFullGuide, p, 0).rgb;
                    vec2 f = clamp(halfCoord - vec2(q0), 0.0, 1.0);
                    ivec2 qArr[4] = ivec2[4](ivec2(q0x, q0y), ivec2(q1x, q0y), ivec2(q0x, q1y), ivec2(q1x, q1y));
                    ivec2 fArr[4] = ivec2[4](ivec2(fx0, fy0), ivec2(fx1, fy0), ivec2(fx0, fy1), ivec2(fx1, fy1));
                    float wArr[4] = float[4]((1.0 - f.x) * (1.0 - f.y), f.x * (1.0 - f.y),
                                             (1.0 - f.x) * f.y, f.x * f.y);

                    if (!skyFull && maxD < 0.99999
                            && (max(maxD, dFull) - min(minD, dFull)) * farMinusNear <= 0.015 * d0) {
                        vec4 meanO = texture(uHalfColor, vUv);
                        vec2 boxUv = (floor(vUv * pc.halfSize) + 0.5) / pc.halfSize;
                        vec3 guideLow = texture(uFullGuide, boxUv).rgb;
                        vec3 gain = clamp(meanO.rgb / max(guideLow, vec3(0.05)), vec3(0.0), vec3(2.0));
                        oColor = vec4(max(vec3(0.0), meanO.rgb + gain * (guideCenter - guideLow)), meanO.a);
                        oAux0 = texture(uHalfAux0, vUv);
                        oAux1 = texture(uHalfAux1, vUv);
                        return;
                    }

                    float dArr[4] = float[4](d00, d10, d01, d11);
                    vec3 sumI = vec3(0.0);
                    vec3 sumO = vec3(0.0);
                    vec3 sumII = vec3(0.0);
                    vec3 sumIO = vec3(0.0);
                    float sumAlpha = 0.0;
                    vec4 sumAux0 = vec4(0.0);
                    vec4 sumAux1 = vec4(0.0);
                    float weightSum = 0.0;
                    vec4 bestColor = vec4(0.0);
                    vec4 bestAux0 = vec4(0.0);
                    vec4 bestAux1 = vec4(0.0);
                    float bestDepthW = -1.0;

                    for (int k = 0; k < 4; k++) {
                        float dSample = dArr[k];
                        vec4 oSample = texelFetch(uHalfColor, qArr[k], 0);
                        vec3 iSample = texelFetch(uFullGuide, fArr[k], 0).rgb;
                        vec4 a0Sample = texelFetch(uHalfAux0, qArr[k], 0);
                        vec4 a1Sample = texelFetch(uHalfAux1, qArr[k], 0);
                        float d1 = max(nearPlusFar - dSample * farMinusNear, 1e-4);
                        float dDiff = d1 - d0;
                        float d1Sq = d1 * d1;
                        bool skyMismatch = skyFull != (dSample >= 0.99999);
                        float depthW = skyMismatch ? 1e-5 : d1Sq / (d1Sq + 64.0 * dDiff * dDiff);
                        float w = max(wArr[k], 0.01) * depthW;
                        vec3 iw = iSample * w;
                        sumI += iw;
                        sumO += oSample.rgb * w;
                        sumII += iw * iSample;
                        sumIO += iw * oSample.rgb;
                        sumAlpha += oSample.a * w;
                        sumAux0 += a0Sample * w;
                        sumAux1 += a1Sample * w;
                        weightSum += w;
                        if (depthW > bestDepthW) {
                            bestDepthW = depthW;
                            bestColor = oSample;
                            bestAux0 = a0Sample;
                            bestAux1 = a1Sample;
                        }
                    }

                    if (weightSum <= 1e-4) {
                        oColor = bestColor;
                        oAux0 = bestAux0;
                        oAux1 = bestAux1;
                        return;
                    }
                    float invW = 1.0 / weightSum;
                    vec3 meanI = sumI * invW;
                    vec3 meanO = sumO * invW;
                    vec3 varI = max(vec3(0.0), sumII * invW - meanI * meanI);
                    vec3 covIO = sumIO * invW - meanI * meanO;
                    vec3 a = clamp(covIO / (varI + vec3(0.0025)), vec3(0.0), vec3(4.0));
                    vec3 b = meanO - a * meanI;
                    vec3 reconstructed = max(vec3(0.0), a * guideCenter + b);
                    oColor = vec4(reconstructed, sumAlpha * invW);
                    oAux0 = sumAux0 * invW;
                    oAux1 = sumAux1 * invW;
                }
                """;
    }

    /**
     * Records a Dynamic Rendering fullscreen triangle pass upsampling {@code halfColorView} into
     * the full-resolution {@code dstAttachmentView}.
     */
    void recordUpsample(
            VkCommandBuffer cmd,
            int slot,
            long frameId,
            UpsampleMode mode,
            int dstFormat,
            long dstAttachmentView,
            long halfColorView,
            long fullDepthView,
            long fullGuideView,
            int halfWidth,
            int halfHeight,
            int fullWidth,
            int fullHeight,
            float nearPlane,
            float farPlane) {
        ensureSharedObjects();
        long pipeline = pipelineFor(mode, dstFormat);
        long set = nextDescriptorSet(slot, frameId, fullWidth, fullHeight);

        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long colorSampler = linearSampler;
            long depthView = fullDepthView != VK_NULL_HANDLE ? fullDepthView : halfColorView;
            long guideView = fullGuideView != VK_NULL_HANDLE ? fullGuideView : halfColorView;

            if (needsDescriptorUpdate(halfColorView, depthView, guideView, 0L, 0L)) {
                VkDescriptorImageInfo.Buffer infos = VkDescriptorImageInfo.calloc(3, stack);
                infos.get(0).sampler(colorSampler).imageView(halfColorView)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                infos.get(1).sampler(nearestSampler).imageView(depthView)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                infos.get(2).sampler(nearestSampler).imageView(guideView)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(3, stack);
                for (int i = 0; i < 3; i++) {
                    writes.get(i)
                            .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                            .dstSet(set)
                            .dstBinding(i)
                            .descriptorCount(1)
                            .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                            .pImageInfo(VkDescriptorImageInfo.create(infos.get(i).address(), 1));
                }
                vkUpdateDescriptorSets(device, writes, null);
                recordDescriptorUpdate(halfColorView, depthView, guideView, 0L, 0L);
            }

            VkRenderingAttachmentInfo.Buffer colorAtt = VkRenderingAttachmentInfo.calloc(1, stack);
            colorAtt.get(0)
                    .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO)
                    .imageView(dstAttachmentView)
                    .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE);

            VkRenderingInfo renderInfo = VkRenderingInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDERING_INFO)
                    .layerCount(1)
                    .pColorAttachments(colorAtt);
            renderInfo.renderArea().offset().set(0, 0);
            renderInfo.renderArea().extent().set(fullWidth, fullHeight);

            vkCmdBeginRendering(cmd, renderInfo);
            try {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
                VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
                viewport.get(0).x(0f).y(0f).width(fullWidth).height(fullHeight)
                        .minDepth(0f).maxDepth(1f);
                vkCmdSetViewport(cmd, 0, viewport);
                VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
                scissor.get(0).offset().set(0, 0);
                scissor.get(0).extent().set(fullWidth, fullHeight);
                vkCmdSetScissor(cmd, 0, scissor);
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelineLayout,
                        0, stack.longs(set), null);
                FloatBuffer pc = stack.floats(
                        (float) halfWidth, (float) halfHeight,
                        (float) fullWidth, (float) fullHeight,
                        Math.max(0.01f, nearPlane), Math.max(1.0f, farPlane));
                vkCmdPushConstants(cmd, pipelineLayout, VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
                vkCmdDraw(cmd, 3, 1, 0, 0);
            } finally {
                vkCmdEndRendering(cmd);
            }
        }
    }

    /**
     * Records a single 2-MRT Dynamic Rendering fullscreen pass upsampling both a
     * {@link UpsampleMode#DEPTH_COLOR_GUIDED} primary target and a
     * {@link UpsampleMode#DEPTH_BILATERAL} auxiliary target while sharing all depth fetches.
     */
    void recordFusedGuidedBilateralUpsample(
            VkCommandBuffer cmd,
            int slot,
            long frameId,
            int guidedDstFormat,
            long guidedDstView,
            int auxDstFormat,
            long auxDstView,
            long halfGuidedView,
            long halfAuxView,
            long fullDepthView,
            long fullGuideView,
            int halfWidth,
            int halfHeight,
            int fullWidth,
            int fullHeight,
            float nearPlane,
            float farPlane) {
        ensureSharedObjects();
        long pipeline = fusedPipelineFor(guidedDstFormat, auxDstFormat);
        long set = nextDescriptorSet(slot, frameId, fullWidth, fullHeight);

        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (needsDescriptorUpdate(halfGuidedView, fullDepthView, fullGuideView, halfAuxView, 0L)) {
                VkDescriptorImageInfo.Buffer infos = VkDescriptorImageInfo.calloc(4, stack);
                infos.get(0).sampler(linearSampler).imageView(halfGuidedView)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                infos.get(1).sampler(nearestSampler).imageView(fullDepthView)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                infos.get(2).sampler(nearestSampler).imageView(fullGuideView)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                infos.get(3).sampler(linearSampler).imageView(halfAuxView)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(4, stack);
                for (int i = 0; i < 4; i++) {
                    writes.get(i)
                            .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                            .dstSet(set)
                            .dstBinding(i)
                            .descriptorCount(1)
                            .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                            .pImageInfo(VkDescriptorImageInfo.create(infos.get(i).address(), 1));
                }
                vkUpdateDescriptorSets(device, writes, null);
                recordDescriptorUpdate(halfGuidedView, fullDepthView, fullGuideView, halfAuxView, 0L);
            }

            VkRenderingAttachmentInfo.Buffer colorAtt = VkRenderingAttachmentInfo.calloc(2, stack);
            colorAtt.get(0)
                    .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO)
                    .imageView(guidedDstView)
                    .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            colorAtt.get(1)
                    .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO)
                    .imageView(auxDstView)
                    .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE);

            VkRenderingInfo renderInfo = VkRenderingInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDERING_INFO)
                    .layerCount(1)
                    .pColorAttachments(colorAtt);
            renderInfo.renderArea().offset().set(0, 0);
            renderInfo.renderArea().extent().set(fullWidth, fullHeight);

            vkCmdBeginRendering(cmd, renderInfo);
            try {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
                VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
                viewport.get(0).x(0f).y(0f).width(fullWidth).height(fullHeight)
                        .minDepth(0f).maxDepth(1f);
                vkCmdSetViewport(cmd, 0, viewport);
                VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
                scissor.get(0).offset().set(0, 0);
                scissor.get(0).extent().set(fullWidth, fullHeight);
                vkCmdSetScissor(cmd, 0, scissor);
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelineLayout,
                        0, stack.longs(set), null);
                FloatBuffer pc = stack.floats(
                        (float) halfWidth, (float) halfHeight,
                        (float) fullWidth, (float) fullHeight,
                        Math.max(0.01f, nearPlane), Math.max(1.0f, farPlane));
                vkCmdPushConstants(cmd, pipelineLayout, VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
                vkCmdDraw(cmd, 3, 1, 0, 0);
            } finally {
                vkCmdEndRendering(cmd);
            }
        }
    }

    /**
     * Records a single 3-MRT Dynamic Rendering fullscreen pass upsampling one
     * {@link UpsampleMode#DEPTH_COLOR_GUIDED} primary target and two
     * {@link UpsampleMode#DEPTH_BILATERAL} auxiliary targets while sharing all depth fetches.
     */
    void recordFusedGuided2BilateralUpsample(
            VkCommandBuffer cmd,
            int slot,
            long frameId,
            int guidedDstFormat,
            long guidedDstView,
            int aux0DstFormat,
            long aux0DstView,
            int aux1DstFormat,
            long aux1DstView,
            long halfGuidedView,
            long halfAux0View,
            long halfAux1View,
            long fullDepthView,
            long fullGuideView,
            int halfWidth,
            int halfHeight,
            int fullWidth,
            int fullHeight,
            float nearPlane,
            float farPlane) {
        ensureSharedObjects();
        long pipeline = fused3PipelineFor(guidedDstFormat, aux0DstFormat, aux1DstFormat);
        long set = nextDescriptorSet(slot, frameId, fullWidth, fullHeight);

        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (needsDescriptorUpdate(halfGuidedView, fullDepthView, fullGuideView, halfAux0View, halfAux1View)) {
                VkDescriptorImageInfo.Buffer infos = VkDescriptorImageInfo.calloc(5, stack);
                infos.get(0).sampler(linearSampler).imageView(halfGuidedView)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                infos.get(1).sampler(nearestSampler).imageView(fullDepthView)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                infos.get(2).sampler(nearestSampler).imageView(fullGuideView)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                infos.get(3).sampler(linearSampler).imageView(halfAux0View)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                infos.get(4).sampler(linearSampler).imageView(halfAux1View)
                        .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(5, stack);
                for (int i = 0; i < 5; i++) {
                    writes.get(i)
                            .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                            .dstSet(set)
                            .dstBinding(i)
                            .descriptorCount(1)
                            .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                            .pImageInfo(VkDescriptorImageInfo.create(infos.get(i).address(), 1));
                }
                vkUpdateDescriptorSets(device, writes, null);
                recordDescriptorUpdate(halfGuidedView, fullDepthView, fullGuideView, halfAux0View, halfAux1View);
            }

            VkRenderingAttachmentInfo.Buffer colorAtt = VkRenderingAttachmentInfo.calloc(3, stack);
            colorAtt.get(0)
                    .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO)
                    .imageView(guidedDstView)
                    .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            colorAtt.get(1)
                    .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO)
                    .imageView(aux0DstView)
                    .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            colorAtt.get(2)
                    .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO)
                    .imageView(aux1DstView)
                    .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE);

            VkRenderingInfo renderInfo = VkRenderingInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDERING_INFO)
                    .layerCount(1)
                    .pColorAttachments(colorAtt);
            renderInfo.renderArea().offset().set(0, 0);
            renderInfo.renderArea().extent().set(fullWidth, fullHeight);

            vkCmdBeginRendering(cmd, renderInfo);
            try {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
                VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
                viewport.get(0).x(0f).y(0f).width(fullWidth).height(fullHeight)
                        .minDepth(0f).maxDepth(1f);
                vkCmdSetViewport(cmd, 0, viewport);
                VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
                scissor.get(0).offset().set(0, 0);
                scissor.get(0).extent().set(fullWidth, fullHeight);
                vkCmdSetScissor(cmd, 0, scissor);
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelineLayout,
                        0, stack.longs(set), null);
                vkCmdPushConstants(cmd, pipelineLayout, VK_SHADER_STAGE_FRAGMENT_BIT, 0,
                        stack.floats(
                                (float) halfWidth, (float) halfHeight,
                                (float) fullWidth, (float) fullHeight,
                                nearPlane, farPlane));
                vkCmdDraw(cmd, 3, 1, 0, 0);
            } finally {
                vkCmdEndRendering(cmd);
            }
        }
    }

    private long nextDescriptorSet(int slot, long frameId, int fullWidth, int fullHeight) {
        if (cachedFullWidth != fullWidth || cachedFullHeight != fullHeight) {
            cachedFullWidth = fullWidth;
            cachedFullHeight = fullHeight;
            for (int i = 0; i < framesInFlight; i++) {
                java.util.Arrays.fill(slotWrittenViews[i], 0L);
            }
        }
        int s = Math.floorMod(slot, framesInFlight);
        if (slotFrameIds[s] != frameId) {
            slotFrameIds[s] = frameId;
            slotCursor[s] = 0;
        }
        int idx = slotCursor[s];
        if (idx >= SETS_PER_SLOT) {
            idx = idx % SETS_PER_SLOT;
        }
        slotCursor[s] = idx + 1;
        lastSlotIndex = s;
        lastSetIndex = idx;
        return slotSets[s][idx];
    }

    private boolean needsDescriptorUpdate(long v0, long v1, long v2, long v3, long v4) {
        long[] cache = slotWrittenViews[lastSlotIndex];
        int base = lastSetIndex * 5;
        return cache[base] != v0 || cache[base + 1] != v1 || cache[base + 2] != v2
                || cache[base + 3] != v3 || cache[base + 4] != v4;
    }

    private void recordDescriptorUpdate(long v0, long v1, long v2, long v3, long v4) {
        long[] cache = slotWrittenViews[lastSlotIndex];
        int base = lastSetIndex * 5;
        cache[base] = v0;
        cache[base + 1] = v1;
        cache[base + 2] = v2;
        cache[base + 3] = v3;
        cache[base + 4] = v4;
    }

    private void ensureSharedObjects() {
        if (descriptorSetLayout != VK_NULL_HANDLE) {
            return;
        }
        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(5, stack);
            for (int i = 0; i < 5; i++) {
                bindings.get(i)
                        .binding(i)
                        .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .descriptorCount(1)
                        .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            }
            VkDescriptorSetLayoutCreateInfo dslInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                    .pBindings(bindings);
            LongBuffer out = stack.mallocLong(1);
            int res = vkCreateDescriptorSetLayout(device, dslInfo, null, out);
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateDescriptorSetLayout(PackBilateralUpsampler) failed: " + res);
            }
            descriptorSetLayout = out.get(0);

            VkPushConstantRange.Buffer pushRange = VkPushConstantRange.calloc(1, stack);
            pushRange.get(0)
                    .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT)
                    .offset(0)
                    .size(PUSH_BYTES);
            VkPipelineLayoutCreateInfo plInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                    .pSetLayouts(stack.longs(descriptorSetLayout))
                    .pPushConstantRanges(pushRange);
            res = vkCreatePipelineLayout(device, plInfo, null, out);
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkCreatePipelineLayout(PackBilateralUpsampler) failed: " + res);
            }
            pipelineLayout = out.get(0);

            linearSampler = createSampler(device, stack, VK_FILTER_LINEAR);
            nearestSampler = createSampler(device, stack, VK_FILTER_NEAREST);

            vertexModule = createShaderModule(device, stack,
                    ModShaderCompiler.compile(vertexShaderSource(), true));

            slotPools = new long[framesInFlight];
            slotSets = new long[framesInFlight][SETS_PER_SLOT];
            slotWrittenViews = new long[framesInFlight][SETS_PER_SLOT * 5];
            slotCursor = new int[framesInFlight];
            slotFrameIds = new long[framesInFlight];
            java.util.Arrays.fill(slotFrameIds, Long.MIN_VALUE);

            for (int s = 0; s < framesInFlight; s++) {
                VkDescriptorPoolSize.Buffer poolSize = VkDescriptorPoolSize.calloc(1, stack);
                poolSize.get(0)
                        .type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .descriptorCount(SETS_PER_SLOT * 5);
                VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                        .maxSets(SETS_PER_SLOT)
                        .pPoolSizes(poolSize);
                res = vkCreateDescriptorPool(device, poolInfo, null, out);
                if (res != VK_SUCCESS) {
                    throw new IllegalStateException("vkCreateDescriptorPool(PackBilateralUpsampler) failed: " + res);
                }
                slotPools[s] = out.get(0);

                LongBuffer layouts = stack.mallocLong(SETS_PER_SLOT);
                for (int i = 0; i < SETS_PER_SLOT; i++) {
                    layouts.put(i, descriptorSetLayout);
                }
                VkDescriptorSetAllocateInfo allocInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                        .descriptorPool(slotPools[s])
                        .pSetLayouts(layouts);
                LongBuffer allocated = stack.mallocLong(SETS_PER_SLOT);
                res = vkAllocateDescriptorSets(device, allocInfo, allocated);
                if (res != VK_SUCCESS) {
                    throw new IllegalStateException("vkAllocateDescriptorSets(PackBilateralUpsampler) failed: " + res);
                }
                for (int i = 0; i < SETS_PER_SLOT; i++) {
                    slotSets[s][i] = allocated.get(i);
                }
            }
        }
    }

    private long pipelineFor(UpsampleMode mode, int dstFormat) {
        long key = (((long) mode.ordinal()) << 32) | (dstFormat & 0xFFFFFFFFL);
        long cached = pipelinesByModeFormat.get(key);
        if (cached != 0L) {
            return cached;
        }
        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long fragModule = fragmentModules.computeIfAbsent(mode, m ->
                    createShaderModule(device, stack,
                            ModShaderCompiler.compile(fragmentShaderSource(m), false)));

            VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
            stages.get(0)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_VERTEX_BIT)
                    .module(vertexModule)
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
            VkPipelineRasterizationStateCreateInfo rasterizer = VkPipelineRasterizationStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO)
                    .polygonMode(VK_POLYGON_MODE_FILL)
                    .cullMode(VK_CULL_MODE_NONE)
                    .frontFace(VK_FRONT_FACE_CLOCKWISE)
                    .lineWidth(1.0f);
            VkPipelineMultisampleStateCreateInfo multisampling = VkPipelineMultisampleStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO)
                    .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
            VkPipelineDepthStencilStateCreateInfo depthStencil = VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO);
            VkPipelineColorBlendAttachmentState.Buffer blendAtt = VkPipelineColorBlendAttachmentState.calloc(1, stack);
            blendAtt.get(0)
                    .blendEnable(false)
                    .colorWriteMask(VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT
                            | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT);
            VkPipelineColorBlendStateCreateInfo colorBlending = VkPipelineColorBlendStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO)
                    .pAttachments(blendAtt);
            VkPipelineDynamicStateCreateInfo dynamicState = VkPipelineDynamicStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO)
                    .pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));
            VkPipelineRenderingCreateInfo renderingInfo = VkPipelineRenderingCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO)
                    .pColorAttachmentFormats(stack.ints(dstFormat));

            VkGraphicsPipelineCreateInfo.Buffer pipeInfo = VkGraphicsPipelineCreateInfo.calloc(1, stack);
            pipeInfo.get(0)
                    .sType(VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO)
                    .pNext(renderingInfo.address())
                    .pStages(stages)
                    .pVertexInputState(vertexInput)
                    .pInputAssemblyState(inputAssembly)
                    .pViewportState(viewportState)
                    .pRasterizationState(rasterizer)
                    .pMultisampleState(multisampling)
                    .pDepthStencilState(depthStencil)
                    .pColorBlendState(colorBlending)
                    .pDynamicState(dynamicState)
                    .layout(pipelineLayout);

            LongBuffer out = stack.mallocLong(1);
            int res = PipelineCreateCensus.createGraphicsUncached(device, pipeInfo, out, "pack-bilateral");
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateGraphicsPipelines(PackBilateralUpsampler) failed: " + res);
            }
            long pipeline = out.get(0);
            pipelinesByModeFormat.put(key, pipeline);
            return pipeline;
        }
    }
    private long fusedPipelineFor(int guidedDstFormat, int auxDstFormat) {
        long key = (((long) guidedDstFormat) << 32) | (auxDstFormat & 0xFFFFFFFFL);
        long cached = fusedPipelinesByFormatPair.get(key);
        if (cached != 0L) {
            return cached;
        }
        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (fusedGuidedBilateralModule == VK_NULL_HANDLE) {
                fusedGuidedBilateralModule = createShaderModule(device, stack,
                        ModShaderCompiler.compile(fusedGuidedBilateralFragmentShaderSource(), false));
            }
            VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
            stages.get(0)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_VERTEX_BIT)
                    .module(vertexModule)
                    .pName(stack.UTF8("main"));
            stages.get(1)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_FRAGMENT_BIT)
                    .module(fusedGuidedBilateralModule)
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
            VkPipelineRasterizationStateCreateInfo rasterizer = VkPipelineRasterizationStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO)
                    .polygonMode(VK_POLYGON_MODE_FILL)
                    .cullMode(VK_CULL_MODE_NONE)
                    .frontFace(VK_FRONT_FACE_CLOCKWISE)
                    .lineWidth(1.0f);
            VkPipelineMultisampleStateCreateInfo multisampling = VkPipelineMultisampleStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO)
                    .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
            VkPipelineDepthStencilStateCreateInfo depthStencil = VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO);
            VkPipelineColorBlendAttachmentState.Buffer blendAtt = VkPipelineColorBlendAttachmentState.calloc(2, stack);
            int allMask = VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT
                    | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT;
            blendAtt.get(0).blendEnable(false).colorWriteMask(allMask);
            blendAtt.get(1).blendEnable(false).colorWriteMask(allMask);
            VkPipelineColorBlendStateCreateInfo colorBlending = VkPipelineColorBlendStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO)
                    .pAttachments(blendAtt);
            VkPipelineDynamicStateCreateInfo dynamicState = VkPipelineDynamicStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO)
                    .pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));
            VkPipelineRenderingCreateInfo renderingInfo = VkPipelineRenderingCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO)
                    .pColorAttachmentFormats(stack.ints(guidedDstFormat, auxDstFormat));

            VkGraphicsPipelineCreateInfo.Buffer pipeInfo = VkGraphicsPipelineCreateInfo.calloc(1, stack);
            pipeInfo.get(0)
                    .sType(VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO)
                    .pNext(renderingInfo.address())
                    .pStages(stages)
                    .pVertexInputState(vertexInput)
                    .pInputAssemblyState(inputAssembly)
                    .pViewportState(viewportState)
                    .pRasterizationState(rasterizer)
                    .pMultisampleState(multisampling)
                    .pDepthStencilState(depthStencil)
                    .pColorBlendState(colorBlending)
                    .pDynamicState(dynamicState)
                    .layout(pipelineLayout);

            LongBuffer out = stack.mallocLong(1);
            int res = PipelineCreateCensus.createGraphicsUncached(device, pipeInfo, out, "pack-bilateral");
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateGraphicsPipelines(PackBilateralUpsampler-fused) failed: " + res);
            }
            long pipeline = out.get(0);
            fusedPipelinesByFormatPair.put(key, pipeline);
            return pipeline;
        }
    }


    static long packFused3Key(int guidedDstFormat, int aux0DstFormat, int aux1DstFormat) {
        return (guidedDstFormat & 0x1FFFFFL)
                | ((aux0DstFormat & 0x1FFFFFL) << 21)
                | ((aux1DstFormat & 0x1FFFFFL) << 42);
    }

    private long fused3PipelineFor(int guidedDstFormat, int aux0DstFormat, int aux1DstFormat) {
        long key = packFused3Key(guidedDstFormat, aux0DstFormat, aux1DstFormat);
        long cached = fused3PipelinesByFormats.get(key);
        if (cached != 0L) {
            return cached;
        }
        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (fusedGuided2BilateralModule == VK_NULL_HANDLE) {
                fusedGuided2BilateralModule = createShaderModule(device, stack,
                        ModShaderCompiler.compile(fusedGuided2BilateralFragmentShaderSource(), false));
            }
            VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
            stages.get(0)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_VERTEX_BIT)
                    .module(vertexModule)
                    .pName(stack.UTF8("main"));
            stages.get(1)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_FRAGMENT_BIT)
                    .module(fusedGuided2BilateralModule)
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
            VkPipelineRasterizationStateCreateInfo rasterizer = VkPipelineRasterizationStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO)
                    .polygonMode(VK_POLYGON_MODE_FILL)
                    .cullMode(VK_CULL_MODE_NONE)
                    .frontFace(VK_FRONT_FACE_CLOCKWISE)
                    .lineWidth(1.0f);
            VkPipelineMultisampleStateCreateInfo multisampling = VkPipelineMultisampleStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO)
                    .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
            VkPipelineDepthStencilStateCreateInfo depthStencil = VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO);
            VkPipelineColorBlendAttachmentState.Buffer blendAtt = VkPipelineColorBlendAttachmentState.calloc(3, stack);
            int allMask = VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT
                    | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT;
            blendAtt.get(0).blendEnable(false).colorWriteMask(allMask);
            blendAtt.get(1).blendEnable(false).colorWriteMask(allMask);
            blendAtt.get(2).blendEnable(false).colorWriteMask(allMask);
            VkPipelineColorBlendStateCreateInfo colorBlending = VkPipelineColorBlendStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO)
                    .pAttachments(blendAtt);
            VkPipelineDynamicStateCreateInfo dynamicState = VkPipelineDynamicStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO)
                    .pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));
            VkPipelineRenderingCreateInfo renderingInfo = VkPipelineRenderingCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO)
                    .pColorAttachmentFormats(stack.ints(guidedDstFormat, aux0DstFormat, aux1DstFormat));

            VkGraphicsPipelineCreateInfo.Buffer pipeInfo = VkGraphicsPipelineCreateInfo.calloc(1, stack);
            pipeInfo.get(0)
                    .sType(VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO)
                    .pNext(renderingInfo.address())
                    .pStages(stages)
                    .pVertexInputState(vertexInput)
                    .pInputAssemblyState(inputAssembly)
                    .pViewportState(viewportState)
                    .pRasterizationState(rasterizer)
                    .pMultisampleState(multisampling)
                    .pDepthStencilState(depthStencil)
                    .pColorBlendState(colorBlending)
                    .pDynamicState(dynamicState)
                    .layout(pipelineLayout);

            LongBuffer out = stack.mallocLong(1);
            int res = PipelineCreateCensus.createGraphicsUncached(device, pipeInfo, out, "pack-bilateral");
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateGraphicsPipelines(PackBilateralUpsampler-fused3) failed: " + res);
            }
            long pipeline = out.get(0);
            fused3PipelinesByFormats.put(key, pipeline);
            return pipeline;
        }
    }

    private static long createSampler(VkDevice device, MemoryStack stack, int filter) {
        VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                .magFilter(filter)
                .minFilter(filter)
                .mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST)
                .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .minLod(0f)
                .maxLod(0f);
        LongBuffer out = stack.mallocLong(1);
        int res = vkCreateSampler(device, info, null, out);
        if (res != VK_SUCCESS) {
            throw new IllegalStateException("vkCreateSampler(PackBilateralUpsampler) failed: " + res);
        }
        return out.get(0);
    }

    private static long createShaderModule(VkDevice device, MemoryStack stack, byte[] spirvBytes) {
        ByteBuffer buf = org.lwjgl.system.MemoryUtil.memAlloc(spirvBytes.length);
        try {
            buf.put(spirvBytes).flip();
            VkShaderModuleCreateInfo info = VkShaderModuleCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO)
                    .pCode(buf);
            LongBuffer out = stack.mallocLong(1);
            int res = vkCreateShaderModule(device, info, null, out);
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateShaderModule(PackBilateralUpsampler) failed: " + res);
            }
            return out.get(0);
        } finally {
            org.lwjgl.system.MemoryUtil.memFree(buf);
        }
    }

    @Override
    public void close() {
        VkDevice device = context.device();
        for (long pipeline : pipelinesByModeFormat.values()) {
            if (pipeline != VK_NULL_HANDLE) {
                vkDestroyPipeline(device, pipeline, null);
            }
        }
        pipelinesByModeFormat.clear();
        for (long pipeline : fusedPipelinesByFormatPair.values()) {
            if (pipeline != VK_NULL_HANDLE) {
                vkDestroyPipeline(device, pipeline, null);
            }
        }
        fusedPipelinesByFormatPair.clear();
        if (fusedGuidedBilateralModule != VK_NULL_HANDLE) {
            vkDestroyShaderModule(device, fusedGuidedBilateralModule, null);
            fusedGuidedBilateralModule = VK_NULL_HANDLE;
        }
        for (long pipeline : fused3PipelinesByFormats.values()) {
            if (pipeline != VK_NULL_HANDLE) {
                vkDestroyPipeline(device, pipeline, null);
            }
        }
        fused3PipelinesByFormats.clear();
        if (fusedGuided2BilateralModule != VK_NULL_HANDLE) {
            vkDestroyShaderModule(device, fusedGuided2BilateralModule, null);
            fusedGuided2BilateralModule = VK_NULL_HANDLE;
        }
        for (long mod : fragmentModules.values()) {
            if (mod != VK_NULL_HANDLE) {
                vkDestroyShaderModule(device, mod, null);
            }
        }
        fragmentModules.clear();
        if (vertexModule != VK_NULL_HANDLE) {
            vkDestroyShaderModule(device, vertexModule, null);
            vertexModule = VK_NULL_HANDLE;
        }
        if (slotPools != null) {
            for (int i = 0; i < slotPools.length; i++) {
                if (slotPools[i] != VK_NULL_HANDLE) {
                    vkDestroyDescriptorPool(device, slotPools[i], null);
                    slotPools[i] = VK_NULL_HANDLE;
                }
            }
            slotPools = null;
        }
        if (linearSampler != VK_NULL_HANDLE) {
            vkDestroySampler(device, linearSampler, null);
            linearSampler = VK_NULL_HANDLE;
        }
        if (nearestSampler != VK_NULL_HANDLE) {
            vkDestroySampler(device, nearestSampler, null);
            nearestSampler = VK_NULL_HANDLE;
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
