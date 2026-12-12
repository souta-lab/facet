/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK13.*;

/**
 * Live Lavapipe 1280x720 A/B benchmark and pixel-equivalence test for
 * {@link PackBilateralUpsampler} ({@code DEPTH_BILATERAL} and {@code DEPTH_COLOR_GUIDED}).
 */
class PackBilateralUpsamplerLavapipeBenchmarkTest {

    private static final int FULL_W = 1280;
    private static final int FULL_H = 720;
    private static final int HALF_W = FULL_W / 2;
    private static final int HALF_H = FULL_H / 2;
    private static final int WARMUP_ROUNDS = 10;
    private static final int MEASURE_ROUNDS = 61;

    private static final String LEGACY_DEPTH_BILATERAL_FRAG = """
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
            float linearDepth(float d) {
                float denom = pc.farPlane + pc.nearPlane - d * (pc.farPlane - pc.nearPlane);
                return (2.0 * pc.nearPlane * pc.farPlane) / max(denom, 1e-4);
            }
            void main() {
                ivec2 fullMax = ivec2(pc.fullSize) - ivec2(1);
                ivec2 halfMax = ivec2(pc.halfSize) - ivec2(1);
                ivec2 p = clamp(ivec2(gl_FragCoord.xy), ivec2(0), fullMax);
                float dFull = texelFetch(uFullDepth, p, 0).r;
                float zFull = linearDepth(dFull);
                bool skyFull = dFull >= 0.99999;

                vec2 halfCoord = (vec2(p) + 0.5) * 0.5 - 0.5;
                ivec2 q0 = ivec2(floor(halfCoord));
                vec2 f = clamp(halfCoord - vec2(q0), 0.0, 1.0);

                vec4 accum = vec4(0.0);
                float weightSum = 0.0;
                vec4 bestColor = vec4(0.0);
                float bestDiff = 1e20;

                for (int dy = 0; dy <= 1; dy++) {
                    float wy = (dy == 0) ? (1.0 - f.y) : f.y;
                    for (int dx = 0; dx <= 1; dx++) {
                        float wx = (dx == 0) ? (1.0 - f.x) : f.x;
                        ivec2 q = clamp(q0 + ivec2(dx, dy), ivec2(0), halfMax);
                        ivec2 qFull = min(q * 2 + ivec2(1), fullMax);
                        float dSample = texelFetch(uFullDepth, qFull, 0).r;
                        float zSample = linearDepth(dSample);
                        bool skySample = dSample >= 0.99999;
                        vec4 cSample = texelFetch(uHalfColor, q, 0);

                        float relDiff = abs(zFull - zSample) / max(zFull, 0.05);
                        float depthW = (skyFull != skySample)
                                ? 1e-5
                                : 1.0 / (1.0 + 64.0 * relDiff * relDiff);
                        float w = max(wx * wy, 0.01) * depthW;
                        accum += cSample * w;
                        weightSum += w;
                        float absDiff = (skyFull != skySample) ? 1e10 : relDiff;
                        if (absDiff < bestDiff) {
                            bestDiff = absDiff;
                            bestColor = cSample;
                        }
                    }
                }
                oColor = (weightSum > 1e-4) ? (accum / weightSum) : bestColor;
            }
            """;

    private static final String LEGACY_DEPTH_COLOR_GUIDED_FRAG = """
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
            float linearDepth(float d) {
                float denom = pc.farPlane + pc.nearPlane - d * (pc.farPlane - pc.nearPlane);
                return (2.0 * pc.nearPlane * pc.farPlane) / max(denom, 1e-4);
            }
            void main() {
                ivec2 fullMax = ivec2(pc.fullSize) - ivec2(1);
                ivec2 halfMax = ivec2(pc.halfSize) - ivec2(1);
                ivec2 p = clamp(ivec2(gl_FragCoord.xy), ivec2(0), fullMax);
                float dFull = texelFetch(uFullDepth, p, 0).r;
                float zFull = linearDepth(dFull);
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
                float bestDiff = 1e20;

                const ivec2 offsets[5] = ivec2[5](
                    ivec2( 0,  0), ivec2(-1,  0), ivec2( 1,  0), ivec2( 0, -1), ivec2( 0,  1)
                );
                const float spatialWeights[5] = float[5](1.0, 0.5, 0.5, 0.5, 0.5);

                for (int k = 0; k < 5; k++) {
                    ivec2 q = clamp(qCenter + offsets[k], ivec2(0), halfMax);
                    ivec2 qFull = min(q * 2 + ivec2(1), fullMax);
                    float dSample = texelFetch(uFullDepth, qFull, 0).r;
                    float zSample = linearDepth(dSample);
                    bool skySample = dSample >= 0.99999;

                    vec4 oSample = texelFetch(uHalfColor, q, 0);
                    vec3 iSample = texelFetch(uFullGuide, qFull, 0).rgb;

                    float relDiff = abs(zFull - zSample) / max(zFull, 0.05);
                    float depthW = (skyFull != skySample)
                            ? 1e-5
                            : 1.0 / (1.0 + 64.0 * relDiff * relDiff);
                    float w = spatialWeights[k] * depthW;

                    sumI += iSample * w;
                    sumO += oSample.rgb * w;
                    sumII += (iSample * iSample) * w;
                    sumIO += (iSample * oSample.rgb) * w;
                    sumAlpha += oSample.a * w;
                    weightSum += w;

                    float absDiff = (skyFull != skySample) ? 1e10 : relDiff;
                    if (absDiff < bestDiff) {
                        bestDiff = absDiff;
                        bestColor = oSample;
                    }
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

    @Test
    void optimizedBilateralAndGuidedUpsamplersMatchLegacyAndSpeedUpOnLavapipe() {
        byte[] vertSpv = ModShaderCompiler.compile(PackBilateralUpsampler.vertexShaderSource(), true);
        byte[] legacyBiSpv = ModShaderCompiler.compile(LEGACY_DEPTH_BILATERAL_FRAG, false);
        byte[] optBiSpv = ModShaderCompiler.compile(
                PackBilateralUpsampler.fragmentShaderSource(org.soutalab.facet.core.shader.PackExecutionPlan.UpsampleMode.DEPTH_BILATERAL), false);
        byte[] legacyGuidedSpv = ModShaderCompiler.compile(LEGACY_DEPTH_COLOR_GUIDED_FRAG, false);
        byte[] optGuidedSpv = ModShaderCompiler.compile(
                PackBilateralUpsampler.fragmentShaderSource(org.soutalab.facet.core.shader.PackExecutionPlan.UpsampleMode.DEPTH_COLOR_GUIDED), false);

        VkInstance instance = null;
        VkDevice device = null;
        long cmdPool = 0L;
        long dsl = 0L;
        long pl = 0L;
        long sampler = 0L;
        long descPool = 0L;
        long pipeLegacyBi = 0L, pipeOptBi = 0L, pipeLegacyG = 0L, pipeOptG = 0L;
        long halfImg = 0L, halfMem = 0L, halfView = 0L;
        long depthImg = 0L, depthMem = 0L, depthView = 0L;
        long guideImg = 0L, guideMem = 0L, guideView = 0L;
        long outImg = 0L, outMem = 0L, outView = 0L;
        long stagingBuf = 0L, stagingMem = 0L;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkApplicationInfo appInfo = VkApplicationInfo.calloc(stack)
                    .sType$Default().pApplicationName(stack.UTF8("facet-upsample-bench"))
                    .apiVersion(VK_API_VERSION_1_3);
            VkInstanceCreateInfo ici = VkInstanceCreateInfo.calloc(stack)
                    .sType$Default().pApplicationInfo(appInfo);
            PointerBuffer pInst = stack.mallocPointer(1);
            int res;
            try {
                res = vkCreateInstance(ici, null, pInst);
            } catch (Throwable t) {
                Assumptions.assumeTrue(false, "Vulkan loader unavailable: " + t.getMessage());
                return;
            }
            Assumptions.assumeTrue(res == VK_SUCCESS, "Vulkan unavailable: " + res);
            instance = new VkInstance(pInst.get(0), ici);

            IntBuffer devCount = stack.ints(0);
            vkEnumeratePhysicalDevices(instance, devCount, null);
            Assumptions.assumeTrue(devCount.get(0) > 0, "No Vulkan devices");
            PointerBuffer devs = stack.mallocPointer(devCount.get(0));
            vkEnumeratePhysicalDevices(instance, devCount, devs);

            VkPhysicalDevice phys = null;
            int gfxFamily = -1;
            String deviceName = "";
            for (int d = 0; d < devCount.get(0); d++) {
                VkPhysicalDevice cand = new VkPhysicalDevice(devs.get(d), instance);
                VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc(stack);
                vkGetPhysicalDeviceProperties(cand, props);
                IntBuffer qCount = stack.ints(0);
                vkGetPhysicalDeviceQueueFamilyProperties(cand, qCount, null);
                VkQueueFamilyProperties.Buffer qProps = VkQueueFamilyProperties.calloc(qCount.get(0), stack);
                vkGetPhysicalDeviceQueueFamilyProperties(cand, qCount, qProps);
                int fam = -1;
                for (int q = 0; q < qCount.get(0); q++) {
                    if ((qProps.get(q).queueFlags() & VK_QUEUE_GRAPHICS_BIT) != 0) {
                        fam = q;
                        break;
                    }
                }
                if (fam >= 0 && (phys == null || props.deviceType() == VK_PHYSICAL_DEVICE_TYPE_CPU)) {
                    phys = cand;
                    gfxFamily = fam;
                    deviceName = props.deviceNameString();
                    if (props.deviceType() == VK_PHYSICAL_DEVICE_TYPE_CPU) break;
                }
            }
            Assumptions.assumeTrue(phys != null && gfxFamily >= 0, "No graphics queue");

            VkPhysicalDeviceVulkan13Features f13 = VkPhysicalDeviceVulkan13Features.calloc(stack)
                    .sType$Default().dynamicRendering(true).synchronization2(true);
            VkDeviceQueueCreateInfo.Buffer qci = VkDeviceQueueCreateInfo.calloc(1, stack);
            qci.get(0).sType$Default().queueFamilyIndex(gfxFamily).pQueuePriorities(stack.floats(1.0f));
            VkDeviceCreateInfo dci = VkDeviceCreateInfo.calloc(stack)
                    .sType$Default().pNext(f13).pQueueCreateInfos(qci);
            PointerBuffer pDev = stack.mallocPointer(1);
            res = vkCreateDevice(phys, dci, null, pDev);
            Assumptions.assumeTrue(res == VK_SUCCESS, "Device creation failed: " + res);
            device = new VkDevice(pDev.get(0), phys, dci);

            PointerBuffer pQueue = stack.mallocPointer(1);
            vkGetDeviceQueue(device, gfxFamily, 0, pQueue);
            VkQueue queue = new VkQueue(pQueue.get(0), device);

            LongBuffer handle = stack.mallocLong(1);
            assertEquals(VK_SUCCESS, vkCreateCommandPool(device,
                    VkCommandPoolCreateInfo.calloc(stack).sType$Default()
                            .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
                            .queueFamilyIndex(gfxFamily), null, handle));
            cmdPool = handle.get(0);
            PointerBuffer pCmd = stack.mallocPointer(1);
            assertEquals(VK_SUCCESS, vkAllocateCommandBuffers(device,
                    VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                            .commandPool(cmdPool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                            .commandBufferCount(1), pCmd));
            VkCommandBuffer cmd = new VkCommandBuffer(pCmd.get(0), device);

            VkPhysicalDeviceMemoryProperties memProps = VkPhysicalDeviceMemoryProperties.calloc(stack);
            vkGetPhysicalDeviceMemoryProperties(phys, memProps);

            long[] halfRes = createImage2D(device, stack, memProps, HALF_W, HALF_H, VK_FORMAT_R8G8B8A8_UNORM,
                    VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT);
            halfImg = halfRes[0]; halfMem = halfRes[1]; halfView = halfRes[2];
            long[] depthRes = createImage2D(device, stack, memProps, FULL_W, FULL_H, VK_FORMAT_R32_SFLOAT,
                    VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT);
            depthImg = depthRes[0]; depthMem = depthRes[1]; depthView = depthRes[2];
            long[] guideRes = createImage2D(device, stack, memProps, FULL_W, FULL_H, VK_FORMAT_R8G8B8A8_UNORM,
                    VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT);
            guideImg = guideRes[0]; guideMem = guideRes[1]; guideView = guideRes[2];
            long[] outRes = createImage2D(device, stack, memProps, FULL_W, FULL_H, VK_FORMAT_R8G8B8A8_UNORM,
                    VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
            outImg = outRes[0]; outMem = outRes[1]; outView = outRes[2];

            long fullBytes = (long) FULL_W * FULL_H * 4L;
            assertEquals(VK_SUCCESS, vkCreateBuffer(device,
                    VkBufferCreateInfo.calloc(stack).sType$Default()
                            .size(fullBytes)
                            .usage(VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT),
                    null, handle));
            stagingBuf = handle.get(0);
            VkMemoryRequirements req = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(device, stagingBuf, req);
            assertEquals(VK_SUCCESS, vkAllocateMemory(device,
                    VkMemoryAllocateInfo.calloc(stack).sType$Default()
                            .allocationSize(req.size())
                            .memoryTypeIndex(findMemType(memProps, req.memoryTypeBits(),
                                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)),
                    null, handle));
            stagingMem = handle.get(0);
            assertEquals(VK_SUCCESS, vkBindBufferMemory(device, stagingBuf, stagingMem, 0L));

            // Upload realistic scene: 45% sky (depth=1.0), 55% terraced terrain with depth steps
            uploadRgba8(device, cmd, queue, stagingBuf, stagingMem, halfImg, HALF_W, HALF_H, true);
            uploadRgba8(device, cmd, queue, stagingBuf, stagingMem, guideImg, FULL_W, FULL_H, false);
            uploadDepthR32F(device, cmd, queue, stagingBuf, stagingMem, depthImg, FULL_W, FULL_H);

            VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(3, stack);
            for (int i = 0; i < 3; i++) {
                bindings.get(i).binding(i).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            }
            assertEquals(VK_SUCCESS, vkCreateDescriptorSetLayout(device,
                    VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings),
                    null, handle));
            dsl = handle.get(0);

            VkPushConstantRange.Buffer pushRange = VkPushConstantRange.calloc(1, stack);
            pushRange.get(0).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT).offset(0).size(24);
            assertEquals(VK_SUCCESS, vkCreatePipelineLayout(device,
                    VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                            .pSetLayouts(stack.longs(dsl)).pPushConstantRanges(pushRange), null, handle));
            pl = handle.get(0);

            assertEquals(VK_SUCCESS, vkCreateSampler(device,
                    VkSamplerCreateInfo.calloc(stack).sType$Default()
                            .magFilter(VK_FILTER_NEAREST).minFilter(VK_FILTER_NEAREST)
                            .mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST)
                            .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                            .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                            .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE), null, handle));
            sampler = handle.get(0);

            VkDescriptorPoolSize.Buffer dpSize = VkDescriptorPoolSize.calloc(1, stack);
            dpSize.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(3);
            assertEquals(VK_SUCCESS, vkCreateDescriptorPool(device,
                    VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                            .maxSets(1).pPoolSizes(dpSize), null, handle));
            descPool = handle.get(0);
            assertEquals(VK_SUCCESS, vkAllocateDescriptorSets(device,
                    VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                            .descriptorPool(descPool).pSetLayouts(stack.longs(dsl)), handle));
            long descSet = handle.get(0);

            VkDescriptorImageInfo.Buffer infos = VkDescriptorImageInfo.calloc(3, stack);
            infos.get(0).sampler(sampler).imageView(halfView).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            infos.get(1).sampler(sampler).imageView(depthView).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            infos.get(2).sampler(sampler).imageView(guideView).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(3, stack);
            for (int i = 0; i < 3; i++) {
                writes.get(i).sType$Default().dstSet(descSet).dstBinding(i).descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .pImageInfo(VkDescriptorImageInfo.create(infos.get(i).address(), 1));
            }
            vkUpdateDescriptorSets(device, writes, null);

            pipeLegacyBi = createPipeline(device, stack, pl, vertSpv, legacyBiSpv);
            pipeOptBi = createPipeline(device, stack, pl, vertSpv, optBiSpv);
            pipeLegacyG = createPipeline(device, stack, pl, vertSpv, legacyGuidedSpv);
            pipeOptG = createPipeline(device, stack, pl, vertSpv, optGuidedSpv);

            runAbPair("DEPTH_BILATERAL", deviceName, device, queue, cmd, pl, descSet,
                    pipeLegacyBi, pipeOptBi, outImg, outView, stagingBuf, stagingMem, (int) fullBytes);
            runAbPair("DEPTH_COLOR_GUIDED", deviceName, device, queue, cmd, pl, descSet,
                    pipeLegacyG, pipeOptG, outImg, outView, stagingBuf, stagingMem, (int) fullBytes);
        } finally {
            if (device != null) {
                vkDeviceWaitIdle(device);
                for (long p : new long[]{pipeLegacyBi, pipeOptBi, pipeLegacyG, pipeOptG})
                    if (p != 0L) vkDestroyPipeline(device, p, null);
                if (pl != 0L) vkDestroyPipelineLayout(device, pl, null);
                if (sampler != 0L) vkDestroySampler(device, sampler, null);
                if (descPool != 0L) vkDestroyDescriptorPool(device, descPool, null);
                if (dsl != 0L) vkDestroyDescriptorSetLayout(device, dsl, null);
                for (long v : new long[]{halfView, depthView, guideView, outView})
                    if (v != 0L) vkDestroyImageView(device, v, null);
                for (long img : new long[]{halfImg, depthImg, guideImg, outImg})
                    if (img != 0L) vkDestroyImage(device, img, null);
                for (long m : new long[]{halfMem, depthMem, guideMem, outMem})
                    if (m != 0L) vkFreeMemory(device, m, null);
                if (stagingBuf != 0L) vkDestroyBuffer(device, stagingBuf, null);
                if (stagingMem != 0L) vkFreeMemory(device, stagingMem, null);
                if (cmdPool != 0L) vkDestroyCommandPool(device, cmdPool, null);
                vkDestroyDevice(device, null);
            }
            if (instance != null) vkDestroyInstance(instance, null);
        }
    }

    private static void runAbPair(String label, String deviceName, VkDevice device, VkQueue queue,
                                  VkCommandBuffer cmd, long pl, long descSet,
                                  long pipeLegacy, long pipeOpt, long outImg, long outView,
                                  long stagingBuf, long stagingMem, int fullBytes) {
        byte[] pxLegacy = drawAndReadback(device, queue, cmd, pl, descSet, pipeLegacy, outImg, outView, stagingBuf, stagingMem, fullBytes);
        byte[] pxOpt = drawAndReadback(device, queue, cmd, pl, descSet, pipeOpt, outImg, outView, stagingBuf, stagingMem, fullBytes);
        int maxDiff = 0;
        for (int i = 0; i < pxLegacy.length; i++) {
            int d = Math.abs((pxLegacy[i] & 0xFF) - (pxOpt[i] & 0xFF));
            if (d > maxDiff) maxDiff = d;
        }
        assertTrue(maxDiff <= 1, label + " pixel diff must be <= 1 LSB, got " + maxDiff);

        for (int w = 0; w < WARMUP_ROUNDS; w++) {
            drawOnly(queue, cmd, pl, descSet, pipeLegacy, outImg, outView);
            drawOnly(queue, cmd, pl, descSet, pipeOpt, outImg, outView);
        }
        long[] legNs = new long[MEASURE_ROUNDS];
        long[] optNs = new long[MEASURE_ROUNDS];
        for (int r = 0; r < MEASURE_ROUNDS; r++) {
            if ((r & 1) == 0) {
                long t0 = System.nanoTime();
                drawOnly(queue, cmd, pl, descSet, pipeLegacy, outImg, outView);
                legNs[r] = System.nanoTime() - t0;
                long t1 = System.nanoTime();
                drawOnly(queue, cmd, pl, descSet, pipeOpt, outImg, outView);
                optNs[r] = System.nanoTime() - t1;
            } else {
                long t1 = System.nanoTime();
                drawOnly(queue, cmd, pl, descSet, pipeOpt, outImg, outView);
                optNs[r] = System.nanoTime() - t1;
                long t0 = System.nanoTime();
                drawOnly(queue, cmd, pl, descSet, pipeLegacy, outImg, outView);
                legNs[r] = System.nanoTime() - t0;
            }
        }
        Arrays.sort(legNs);
        Arrays.sort(optNs);
        double legP50 = legNs[MEASURE_ROUNDS / 2] / 1_000_000.0;
        double optP50 = optNs[MEASURE_ROUNDS / 2] / 1_000_000.0;
        double speedup = legP50 / optP50;
        double deltaPct = (optP50 - legP50) / legP50 * 100.0;
        System.out.printf(
                "[Facet] LAVAPIPE_UPSAMPLE_AB mode=%s device=\"%s\" res=%dx%d "
                        + "legacyP50=%.3fms optP50=%.3fms delta=%.1f%% speedup=%.2fx maxDiff=%d%n",
                label, deviceName, FULL_W, FULL_H, legP50, optP50, deltaPct, speedup, maxDiff);
        assertTrue(optP50 < legP50, label + " optimized upsampler should beat legacy on Lavapipe");
    }

    private static void drawOnly(VkQueue queue, VkCommandBuffer cmd, long pl, long descSet,
                                 long pipeline, long outImg, long outView) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkResetCommandBuffer(cmd, 0);
            vkBeginCommandBuffer(cmd, VkCommandBufferBeginInfo.calloc(stack)
                    .sType$Default().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT));
            VkImageMemoryBarrier2.Buffer b = VkImageMemoryBarrier2.calloc(1, stack);
            b.get(0).sType$Default()
                    .srcStageMask(VK_PIPELINE_STAGE_2_TOP_OF_PIPE_BIT).srcAccessMask(0L)
                    .dstStageMask(VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .dstAccessMask(VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .image(outImg).subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
            vkCmdPipelineBarrier2(cmd, VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(b));

            VkRenderingAttachmentInfo.Buffer att = VkRenderingAttachmentInfo.calloc(1, stack);
            att.get(0).sType$Default().imageView(outView)
                    .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            vkCmdBeginRendering(cmd, VkRenderingInfo.calloc(stack).sType$Default()
                    .renderArea(a -> a.offset(o -> o.set(0, 0)).extent(e -> e.width(FULL_W).height(FULL_H)))
                    .layerCount(1).pColorAttachments(att));
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            VkViewport.Buffer vp = VkViewport.calloc(1, stack);
            vp.get(0).x(0).y(0).width(FULL_W).height(FULL_H).minDepth(0f).maxDepth(1f);
            vkCmdSetViewport(cmd, 0, vp);
            VkRect2D.Buffer sc = VkRect2D.calloc(1, stack);
            sc.get(0).offset(o -> o.set(0, 0)).extent(e -> e.width(FULL_W).height(FULL_H));
            vkCmdSetScissor(cmd, 0, sc);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pl, 0, stack.longs(descSet), null);
            FloatBuffer pc = stack.floats(HALF_W, HALF_H, FULL_W, FULL_H, 0.05f, 256.0f);
            vkCmdPushConstants(cmd, pl, VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
            vkCmdDraw(cmd, 3, 1, 0, 0);
            vkCmdEndRendering(cmd);
            vkEndCommandBuffer(cmd);
            vkQueueSubmit(queue, VkSubmitInfo.calloc(stack).sType$Default()
                    .pCommandBuffers(stack.pointers(cmd)), VK_NULL_HANDLE);
            vkQueueWaitIdle(queue);
        }
    }

    private static byte[] drawAndReadback(VkDevice device, VkQueue queue, VkCommandBuffer cmd,
                                          long pl, long descSet, long pipeline, long outImg, long outView,
                                          long stagingBuf, long stagingMem, int fullBytes) {
        drawOnly(queue, cmd, pl, descSet, pipeline, outImg, outView);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkResetCommandBuffer(cmd, 0);
            vkBeginCommandBuffer(cmd, VkCommandBufferBeginInfo.calloc(stack)
                    .sType$Default().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT));
            VkImageMemoryBarrier2.Buffer b = VkImageMemoryBarrier2.calloc(1, stack);
            b.get(0).sType$Default()
                    .srcStageMask(VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT)
                    .srcAccessMask(VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_2_TRANSFER_BIT).dstAccessMask(VK_ACCESS_2_TRANSFER_READ_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .image(outImg).subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
            vkCmdPipelineBarrier2(cmd, VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(b));
            VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack);
            copy.get(0).imageSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .mipLevel(0).baseArrayLayer(0).layerCount(1))
                    .imageExtent(e -> e.width(FULL_W).height(FULL_H).depth(1));
            vkCmdCopyImageToBuffer(cmd, outImg, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, stagingBuf, copy);
            vkEndCommandBuffer(cmd);
            vkQueueSubmit(queue, VkSubmitInfo.calloc(stack).sType$Default()
                    .pCommandBuffers(stack.pointers(cmd)), VK_NULL_HANDLE);
            vkQueueWaitIdle(queue);

            PointerBuffer pMap = stack.mallocPointer(1);
            assertEquals(VK_SUCCESS, vkMapMemory(device, stagingMem, 0, fullBytes, 0, pMap));
            byte[] out = new byte[fullBytes];
            MemoryUtil.memByteBuffer(pMap.get(0), fullBytes).get(out);
            vkUnmapMemory(device, stagingMem);
            return out;
        }
    }

    private static long[] createImage2D(VkDevice device, MemoryStack stack,
                                        VkPhysicalDeviceMemoryProperties memProps,
                                        int w, int h, int format, int usage) {
        LongBuffer handle = stack.mallocLong(1);
        assertEquals(VK_SUCCESS, vkCreateImage(device,
                VkImageCreateInfo.calloc(stack).sType$Default()
                        .imageType(VK_IMAGE_TYPE_2D).format(format)
                        .extent(e -> e.width(w).height(h).depth(1))
                        .mipLevels(1).arrayLayers(1).samples(VK_SAMPLE_COUNT_1_BIT)
                        .tiling(VK_IMAGE_TILING_OPTIMAL).usage(usage)
                        .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED), null, handle));
        long img = handle.get(0);
        VkMemoryRequirements req = VkMemoryRequirements.calloc(stack);
        vkGetImageMemoryRequirements(device, img, req);
        assertEquals(VK_SUCCESS, vkAllocateMemory(device,
                VkMemoryAllocateInfo.calloc(stack).sType$Default()
                        .allocationSize(req.size())
                        .memoryTypeIndex(findMemType(memProps, req.memoryTypeBits(),
                                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT)), null, handle));
        long mem = handle.get(0);
        assertEquals(VK_SUCCESS, vkBindImageMemory(device, img, mem, 0L));
        assertEquals(VK_SUCCESS, vkCreateImageView(device,
                VkImageViewCreateInfo.calloc(stack).sType$Default()
                        .image(img).viewType(VK_IMAGE_VIEW_TYPE_2D).format(format)
                        .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                                .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1)),
                null, handle));
        return new long[]{img, mem, handle.get(0)};
    }

    private static void uploadRgba8(VkDevice device, VkCommandBuffer cmd, VkQueue queue,
                                    long stagingBuf, long stagingMem, long img, int w, int h, boolean half) {
        int bytes = w * h * 4;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pMap = stack.mallocPointer(1);
            assertEquals(VK_SUCCESS, vkMapMemory(device, stagingMem, 0, bytes, 0, pMap));
            ByteBuffer bb = MemoryUtil.memByteBuffer(pMap.get(0), bytes);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    bb.put((byte) ((x * (half ? 3 : 2) + y) & 0xFF));
                    bb.put((byte) ((y * 3 + x) & 0xFF));
                    bb.put((byte) (((x ^ y) * 5) & 0xFF));
                    bb.put((byte) 255);
                }
            }
            vkUnmapMemory(device, stagingMem);
            copyStagingToSampled(cmd, queue, stagingBuf, img, w, h);
        }
    }

    private static void uploadDepthR32F(VkDevice device, VkCommandBuffer cmd, VkQueue queue,
                                        long stagingBuf, long stagingMem, long img, int w, int h) {
        int bytes = w * h * 4;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pMap = stack.mallocPointer(1);
            assertEquals(VK_SUCCESS, vkMapMemory(device, stagingMem, 0, bytes, 0, pMap));
            ByteBuffer bb = MemoryUtil.memByteBuffer(pMap.get(0), bytes).order(ByteOrder.LITTLE_ENDIAN);
            int skyRows = (int) (h * 0.45);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    float d;
                    if (y < skyRows) {
                        d = 1.0f;
                    } else {
                        // Terraced terrain blocks: mostly flat patches with sharp silhouette edges
                        int block = ((x / 32) + (y / 32)) & 7;
                        d = 0.55f + block * 0.05f;
                    }
                    bb.putFloat(d);
                }
            }
            vkUnmapMemory(device, stagingMem);
            copyStagingToSampled(cmd, queue, stagingBuf, img, w, h);
        }
    }

    private static void copyStagingToSampled(VkCommandBuffer cmd, VkQueue queue,
                                             long stagingBuf, long img, int w, int h) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkResetCommandBuffer(cmd, 0);
            vkBeginCommandBuffer(cmd, VkCommandBufferBeginInfo.calloc(stack)
                    .sType$Default().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT));
            VkImageMemoryBarrier2.Buffer b = VkImageMemoryBarrier2.calloc(1, stack);
            b.get(0).sType$Default()
                    .srcStageMask(VK_PIPELINE_STAGE_2_TOP_OF_PIPE_BIT).srcAccessMask(0L)
                    .dstStageMask(VK_PIPELINE_STAGE_2_TRANSFER_BIT).dstAccessMask(VK_ACCESS_2_TRANSFER_WRITE_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .image(img).subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
            vkCmdPipelineBarrier2(cmd, VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(b));

            VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack);
            copy.get(0).imageSubresource(s -> s.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                            .mipLevel(0).baseArrayLayer(0).layerCount(1))
                    .imageExtent(e -> e.width(w).height(h).depth(1));
            vkCmdCopyBufferToImage(cmd, stagingBuf, img, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy);

            b.get(0).sType$Default()
                    .srcStageMask(VK_PIPELINE_STAGE_2_TRANSFER_BIT).srcAccessMask(VK_ACCESS_2_TRANSFER_WRITE_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT).dstAccessMask(VK_ACCESS_2_SHADER_SAMPLED_READ_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            vkCmdPipelineBarrier2(cmd, VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(b));
            vkEndCommandBuffer(cmd);
            vkQueueSubmit(queue, VkSubmitInfo.calloc(stack).sType$Default()
                    .pCommandBuffers(stack.pointers(cmd)), VK_NULL_HANDLE);
            vkQueueWaitIdle(queue);
        }
    }

    private static long createPipeline(VkDevice device, MemoryStack stack, long layout,
                                       byte[] vertSpv, byte[] fragSpv) {
        LongBuffer handle = stack.mallocLong(1);
        ByteBuffer vBuf = MemoryUtil.memAlloc(vertSpv.length).put(vertSpv).flip();
        ByteBuffer fBuf = MemoryUtil.memAlloc(fragSpv.length).put(fragSpv).flip();
        long vm = 0L, fm = 0L;
        try {
            assertEquals(VK_SUCCESS, vkCreateShaderModule(device,
                    VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(vBuf), null, handle));
            vm = handle.get(0);
            assertEquals(VK_SUCCESS, vkCreateShaderModule(device,
                    VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(fBuf), null, handle));
            fm = handle.get(0);
            VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
            stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vm).pName(stack.UTF8("main"));
            stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fm).pName(stack.UTF8("main"));
            VkPipelineColorBlendAttachmentState.Buffer blendAtt = VkPipelineColorBlendAttachmentState.calloc(1, stack);
            blendAtt.get(0).colorWriteMask(0xF);
            VkPipelineRenderingCreateInfo rend = VkPipelineRenderingCreateInfo.calloc(stack)
                    .sType$Default().pColorAttachmentFormats(stack.ints(VK_FORMAT_R8G8B8A8_UNORM));
            VkGraphicsPipelineCreateInfo.Buffer gpci = VkGraphicsPipelineCreateInfo.calloc(1, stack);
            gpci.get(0).sType$Default().pNext(rend).pStages(stages)
                    .pVertexInputState(VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default())
                    .pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default()
                            .topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST))
                    .pViewportState(VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default()
                            .viewportCount(1).scissorCount(1))
                    .pRasterizationState(VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
                            .polygonMode(VK_POLYGON_MODE_FILL).cullMode(VK_CULL_MODE_NONE).lineWidth(1.0f))
                    .pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
                            .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT))
                    .pColorBlendState(VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default()
                            .pAttachments(blendAtt))
                    .pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default()
                            .pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR)))
                    .layout(layout);
            assertEquals(VK_SUCCESS, vkCreateGraphicsPipelines(device, VK_NULL_HANDLE, gpci, null, handle));
            return handle.get(0);
        } finally {
            if (vm != 0L) vkDestroyShaderModule(device, vm, null);
            if (fm != 0L) vkDestroyShaderModule(device, fm, null);
            MemoryUtil.memFree(vBuf);
            MemoryUtil.memFree(fBuf);
        }
    }

    private static int findMemType(VkPhysicalDeviceMemoryProperties props, int typeBits, int flags) {
        for (int i = 0; i < props.memoryTypeCount(); i++) {
            if ((typeBits & (1 << i)) != 0 && (props.memoryTypes(i).propertyFlags() & flags) == flags) {
                return i;
            }
        }
        throw new IllegalStateException("No matching memory type");
    }
}
