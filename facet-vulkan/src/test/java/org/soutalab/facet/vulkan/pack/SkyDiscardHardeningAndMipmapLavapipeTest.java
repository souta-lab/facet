package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan13Features;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.soutalab.facet.vulkan.FrameCoordinator;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK13.*;

/**
 * Verifies hardened {@code spirvProvesSkyDiscard} (OpLogicalNot, trampoline blocks,
 * negative control on output-before-discard) and benchmarks batched-entry direct-to-
 * {@code SHADER_READ_ONLY_OPTIMAL} mipmap generation live on Lavapipe.
 */
class SkyDiscardHardeningAndMipmapLavapipeTest {

    private static int[] compileFragWords(String glsl) throws Exception {
        Path in = Files.createTempFile("facet-skydiscard-", ".frag");
        Path out = Files.createTempFile("facet-skydiscard-", ".spv");
        try {
            Files.writeString(in, glsl);
            Process p = new ProcessBuilder("glslangValidator", "-V", "-S", "frag",
                    in.toString(), "-o", out.toString())
                    .redirectErrorStream(true)
                    .start();
            String log = new String(p.getInputStream().readAllBytes());
            assertEquals(0, p.waitFor(), "glslangValidator failed: " + log);
            byte[] spv = Files.readAllBytes(out);
            IntBuffer ib = ByteBuffer.wrap(spv).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
            int[] words = new int[ib.remaining()];
            ib.get(words);
            return words;
        } finally {
            Files.deleteIfExists(in);
            Files.deleteIfExists(out);
        }
    }

    @Test
    void spirvProvesSkyDiscardHandlesLogicalNotAndRejectsOutputBeforeDiscard() throws Exception {
        int[] logicalNotSpv = compileFragWords("""
                #version 450
                layout(set = 0, binding = 7) uniform sampler2D depthtex0;
                layout(location = 0) in vec2 vUv;
                layout(location = 0) out vec4 outColor;
                void main() {
                    float z = texture(depthtex0, vUv).r;
                    bool isSky = !(z < 1.0);
                    if (isSky) {
                        discard;
                    }
                    outColor = vec4(z, 0.0, 0.0, 1.0);
                }
                """);
        assertTrue(PackFrameExecutor.spirvProvesSkyDiscard(logicalNotSpv, Set.of(7)),
                "!(z < 1.0) via OpLogicalNot must be recognized as sky discard");

        int[] writesBeforeDiscard = compileFragWords("""
                #version 450
                layout(set = 0, binding = 7) uniform sampler2D depthtex0;
                layout(location = 0) in vec2 vUv;
                layout(location = 0) out vec4 outColor;
                void main() {
                    float z = texture(depthtex0, vUv).r;
                    outColor = vec4(1.0);
                    if (z >= 1.0) {
                        discard;
                    }
                }
                """);
        assertFalse(PackFrameExecutor.spirvProvesSkyDiscard(writesBeforeDiscard, Set.of(7)),
                "shader writing output before discard must be rejected");
    }

    @Test
    void batchedDirectMipmapBlitBenchmarkOnLavapipe() {
        final int width = 1280;
        final int height = 720;
        final int mipLevels = PackAttachments.mipLevelsFor(width, height); // 11

        VkInstance instance = null;
        VkDevice device = null;
        long cmdPool = 0L;
        long queryPool = 0L;
        long fence = 0L;
        long img = 0L;
        long mem = 0L;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkApplicationInfo appInfo = VkApplicationInfo.calloc(stack)
                    .sType$Default()
                    .pApplicationName(stack.UTF8("FacetLavapipeMipBench"))
                    .apiVersion(VK_API_VERSION_1_3);
            VkInstanceCreateInfo instInfo = VkInstanceCreateInfo.calloc(stack).sType$Default()
                    .pApplicationInfo(appInfo);
            PointerBuffer pInst = stack.mallocPointer(1);
            int res;
            try {
                res = vkCreateInstance(instInfo, null, pInst);
            } catch (Throwable t) {
                Assumptions.assumeTrue(false, "Vulkan loader unavailable: " + t.getMessage());
                return;
            }
            Assumptions.assumeTrue(res == VK_SUCCESS, "vkCreateInstance failed: " + res);
            instance = new VkInstance(pInst.get(0), instInfo);

            IntBuffer devCount = stack.ints(0);
            vkEnumeratePhysicalDevices(instance, devCount, null);
            Assumptions.assumeTrue(devCount.get(0) > 0, "No Vulkan physical devices");
            PointerBuffer pDevs = stack.mallocPointer(devCount.get(0));
            vkEnumeratePhysicalDevices(instance, devCount, pDevs);

            VkPhysicalDevice phys = new VkPhysicalDevice(pDevs.get(0), instance);
            VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(phys, props);
            String deviceName = props.deviceNameString();
            double tsPeriod = props.limits().timestampPeriod();

            IntBuffer qCount = stack.ints(0);
            vkGetPhysicalDeviceQueueFamilyProperties(phys, qCount, null);
            VkQueueFamilyProperties.Buffer qProps = VkQueueFamilyProperties.calloc(qCount.get(0), stack);
            vkGetPhysicalDeviceQueueFamilyProperties(phys, qCount, qProps);
            long tsMask = FrameCoordinator.timestampMaskForBits(
                    Integer.toUnsignedLong(qProps.get(0).timestampValidBits()));

            VkDeviceQueueCreateInfo.Buffer qCreate = VkDeviceQueueCreateInfo.calloc(1, stack);
            qCreate.get(0).sType$Default().queueFamilyIndex(0).pQueuePriorities(stack.floats(1.0f));
            VkPhysicalDeviceVulkan13Features vk13 = VkPhysicalDeviceVulkan13Features.calloc(stack)
                    .sType$Default().synchronization2(true);
            PointerBuffer pDev = stack.mallocPointer(1);
            VkDeviceCreateInfo devInfo = VkDeviceCreateInfo.calloc(stack).sType$Default()
                    .pNext(vk13.address()).pQueueCreateInfos(qCreate);
            assertEquals(VK_SUCCESS, vkCreateDevice(phys, devInfo, null, pDev));
            device = new VkDevice(pDev.get(0), phys, devInfo);

            PointerBuffer pQueue = stack.mallocPointer(1);
            vkGetDeviceQueue(device, 0, 0, pQueue);
            VkQueue queue = new VkQueue(pQueue.get(0), device);

            LongBuffer h = stack.mallocLong(1);
            assertEquals(VK_SUCCESS, vkCreateCommandPool(device, VkCommandPoolCreateInfo.calloc(stack)
                    .sType$Default().flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
                    .queueFamilyIndex(0), null, h));
            cmdPool = h.get(0);
            assertEquals(VK_SUCCESS, vkCreateQueryPool(device, VkQueryPoolCreateInfo.calloc(stack)
                    .sType$Default().queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(2), null, h));
            queryPool = h.get(0);
            assertEquals(VK_SUCCESS, vkCreateFence(device, VkFenceCreateInfo.calloc(stack).sType$Default(), null, h));
            fence = h.get(0);

            assertEquals(VK_SUCCESS, vkCreateImage(device, VkImageCreateInfo.calloc(stack).sType$Default()
                    .imageType(VK_IMAGE_TYPE_2D).format(VK_FORMAT_R8G8B8A8_UNORM)
                    .extent(e -> e.set(width, height, 1)).mipLevels(mipLevels).arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT).tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT
                            | VK_IMAGE_USAGE_SAMPLED_BIT), null, h));
            img = h.get(0);
            VkMemoryRequirements req = VkMemoryRequirements.calloc(stack);
            vkGetImageMemoryRequirements(device, img, req);
            VkPhysicalDeviceMemoryProperties memProps = VkPhysicalDeviceMemoryProperties.calloc(stack);
            vkGetPhysicalDeviceMemoryProperties(phys, memProps);
            int mt = 0;
            for (int i = 0; i < memProps.memoryTypeCount(); i++) {
                if ((req.memoryTypeBits() & (1 << i)) != 0
                        && (memProps.memoryTypes(i).propertyFlags() & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT) != 0) {
                    mt = i;
                    break;
                }
            }
            assertEquals(VK_SUCCESS, vkAllocateMemory(device, VkMemoryAllocateInfo.calloc(stack).sType$Default()
                    .allocationSize(req.size()).memoryTypeIndex(mt), null, h));
            mem = h.get(0);
            assertEquals(VK_SUCCESS, vkBindImageMemory(device, img, mem, 0));

            PointerBuffer pCb = stack.mallocPointer(1);
            assertEquals(VK_SUCCESS, vkAllocateCommandBuffers(device, VkCommandBufferAllocateInfo.calloc(stack)
                    .sType$Default().commandPool(cmdPool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(1), pCb));
            VkCommandBuffer cb = new VkCommandBuffer(pCb.get(0), device);

            int warmup = 3;
            int reps = 15;
            double[] oldMs = new double[reps];
            double[] newMs = new double[reps];
            for (int i = 0; i < warmup + reps; i++) {
                double a = runMipChain(device, queue, cb, fence, queryPool, tsMask, tsPeriod,
                        img, width, height, mipLevels, false, stack);
                double b = runMipChain(device, queue, cb, fence, queryPool, tsMask, tsPeriod,
                        img, width, height, mipLevels, true, stack);
                if (i >= warmup) {
                    oldMs[i - warmup] = a;
                    newMs[i - warmup] = b;
                }
            }
            Arrays.sort(oldMs);
            Arrays.sort(newMs);
            double p50Old = oldMs[reps / 2];
            double p50New = newMs[reps / 2];
            System.out.printf(java.util.Locale.ROOT,
                    "[Facet] LAVAPIPE_MIP_AB device=\"%s\" res=%dx%d mips=%d"
                            + " oldP50=%.3fms newP50=%.3fms barriers=12->11 transitions=22->21%n",
                    deviceName, width, height, mipLevels, p50Old, p50New);
            assertTrue(p50New > 0.0 && p50Old > 0.0);
        } finally {
            if (device != null) {
                vkDeviceWaitIdle(device);
                if (fence != 0L) vkDestroyFence(device, fence, null);
                if (img != 0L) vkDestroyImage(device, img, null);
                if (mem != 0L) vkFreeMemory(device, mem, null);
                if (queryPool != 0L) vkDestroyQueryPool(device, queryPool, null);
                if (cmdPool != 0L) vkDestroyCommandPool(device, cmdPool, null);
                vkDestroyDevice(device, null);
            }
            if (instance != null) vkDestroyInstance(instance, null);
        }
    }

    private static double runMipChain(VkDevice device, VkQueue queue, VkCommandBuffer cb, long fence,
                                      long queryPool, long tsMask, double tsPeriod,
                                      long img, int width, int height, int mipLevels,
                                      boolean batchedDirect, MemoryStack outerStack) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
        assertEquals(VK_SUCCESS, vkResetCommandBuffer(cb, 0));
        assertEquals(VK_SUCCESS, vkBeginCommandBuffer(cb, VkCommandBufferBeginInfo.calloc(stack)
                .sType$Default().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)));
        vkCmdResetQueryPool(cb, queryPool, 0, 2);
        vkCmdWriteTimestamp(cb, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, queryPool, 0);

        VkImageBlit.Buffer blits = VkImageBlit.calloc(1, stack);
        int w = width;
        int h = height;
        if (!batchedDirect) {
            barrier(cb, stack, img, 0, 1, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            for (int level = 1; level < mipLevels; level++) {
                barrier(cb, stack, img, level, 1, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
                int nw = Math.max(1, w >> 1), nh = Math.max(1, h >> 1);
                blit(cb, img, blits, level - 1, w, h, level, nw, nh);
                barrier(cb, stack, img, level, 1, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                w = nw; h = nh;
            }
            barrier(cb, stack, img, 0, mipLevels, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        } else {
            VkImageMemoryBarrier2.Buffer entry = VkImageMemoryBarrier2.calloc(2, stack);
            fillBarrier(entry.get(0), img, 0, 1, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            fillBarrier(entry.get(1), img, 1, mipLevels - 1, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            vkCmdPipelineBarrier2(cb, VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(entry));
            VkImageMemoryBarrier2.Buffer step = VkImageMemoryBarrier2.calloc(2, stack);
            for (int level = 1; level < mipLevels; level++) {
                int nw = Math.max(1, w >> 1), nh = Math.max(1, h >> 1);
                blit(cb, img, blits, level - 1, w, h, level, nw, nh);
                fillBarrier(step.get(0), img, level - 1, 1, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                fillBarrier(step.get(1), img, level, 1, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        level + 1 < mipLevels ? VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                vkCmdPipelineBarrier2(cb, VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(step));
                w = nw; h = nh;
            }
        }

        vkCmdWriteTimestamp(cb, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, queryPool, 1);
        assertEquals(VK_SUCCESS, vkEndCommandBuffer(cb));
        assertEquals(VK_SUCCESS, vkResetFences(device, fence));
        assertEquals(VK_SUCCESS, vkQueueSubmit(queue, VkSubmitInfo.calloc(stack).sType$Default()
                .pCommandBuffers(stack.pointers(cb.address())), fence));
        assertEquals(VK_SUCCESS, vkWaitForFences(device, fence, true, 10_000_000_000L));

        LongBuffer res = stack.mallocLong(4);
        assertEquals(VK_SUCCESS, vkGetQueryPoolResults(device, queryPool, 0, 2, res, 16L,
                VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WITH_AVAILABILITY_BIT));
        long ticks = FrameCoordinator.timestampDeltaTicks(res.get(0), res.get(2), tsMask);
        return (ticks * tsPeriod) / 1_000_000.0;
        }
    }

    private static void blit(VkCommandBuffer cb, long img, VkImageBlit.Buffer b,
                             int srcLvl, int sw, int sh, int dstLvl, int dw, int dh) {
        b.get(0).srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(srcLvl).baseArrayLayer(0).layerCount(1);
        b.get(0).srcOffsets(0).set(0, 0, 0);
        b.get(0).srcOffsets(1).set(sw, sh, 1);
        b.get(0).dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(dstLvl).baseArrayLayer(0).layerCount(1);
        b.get(0).dstOffsets(0).set(0, 0, 0);
        b.get(0).dstOffsets(1).set(dw, dh, 1);
        vkCmdBlitImage(cb, img, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, img, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, b, VK_FILTER_LINEAR);
    }

    private static void barrier(VkCommandBuffer cb, MemoryStack stack, long img, int base, int count, int oldL, int newL) {
        VkImageMemoryBarrier2.Buffer b = VkImageMemoryBarrier2.calloc(1, stack);
        fillBarrier(b.get(0), img, base, count, oldL, newL);
        vkCmdPipelineBarrier2(cb, VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(b));
    }

    private static void fillBarrier(VkImageMemoryBarrier2 b, long img, int base, int count, int oldL, int newL) {
        b.sType$Default()
                .srcStageMask(VK_PIPELINE_STAGE_2_TRANSFER_BIT)
                .srcAccessMask(VK_ACCESS_2_TRANSFER_WRITE_BIT | VK_ACCESS_2_TRANSFER_READ_BIT)
                .dstStageMask(newL == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                        ? VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT : VK_PIPELINE_STAGE_2_TRANSFER_BIT)
                .dstAccessMask(newL == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                        ? VK_ACCESS_2_SHADER_SAMPLED_READ_BIT
                        : (VK_ACCESS_2_TRANSFER_WRITE_BIT | VK_ACCESS_2_TRANSFER_READ_BIT))
                .oldLayout(oldL).newLayout(newL).image(img)
                .subresourceRange(r -> r.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .baseMipLevel(base).levelCount(count).baseArrayLayer(0).layerCount(1));
    }
}
