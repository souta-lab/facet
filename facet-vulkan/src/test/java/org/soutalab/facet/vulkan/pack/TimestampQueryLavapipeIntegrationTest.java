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
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.soutalab.facet.vulkan.FrameCoordinator;

import java.nio.IntBuffer;
import java.nio.LongBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_COMMAND_BUFFER_LEVEL_PRIMARY;
import static org.lwjgl.vulkan.VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
import static org.lwjgl.vulkan.VK10.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_NOT_READY;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUERY_RESULT_64_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUERY_RESULT_WITH_AVAILABILITY_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUERY_TYPE_TIMESTAMP;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_GRAPHICS_BIT;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkAllocateCommandBuffers;
import static org.lwjgl.vulkan.VK10.vkBeginCommandBuffer;
import static org.lwjgl.vulkan.VK10.vkCmdResetQueryPool;
import static org.lwjgl.vulkan.VK10.vkCmdWriteTimestamp;
import static org.lwjgl.vulkan.VK10.vkCreateCommandPool;
import static org.lwjgl.vulkan.VK10.vkCreateDevice;
import static org.lwjgl.vulkan.VK10.vkCreateFence;
import static org.lwjgl.vulkan.VK10.vkCreateInstance;
import static org.lwjgl.vulkan.VK10.vkCreateQueryPool;
import static org.lwjgl.vulkan.VK10.vkDestroyCommandPool;
import static org.lwjgl.vulkan.VK10.vkDestroyDevice;
import static org.lwjgl.vulkan.VK10.vkDestroyFence;
import static org.lwjgl.vulkan.VK10.vkDestroyInstance;
import static org.lwjgl.vulkan.VK10.vkDestroyQueryPool;
import static org.lwjgl.vulkan.VK10.vkDeviceWaitIdle;
import static org.lwjgl.vulkan.VK10.vkEndCommandBuffer;
import static org.lwjgl.vulkan.VK10.vkEnumeratePhysicalDevices;
import static org.lwjgl.vulkan.VK10.vkGetDeviceQueue;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceProperties;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceQueueFamilyProperties;
import static org.lwjgl.vulkan.VK10.vkGetQueryPoolResults;
import static org.lwjgl.vulkan.VK10.vkQueueSubmit;
import static org.lwjgl.vulkan.VK10.vkWaitForFences;
import static org.lwjgl.vulkan.VK13.VK_API_VERSION_1_3;

/**
 * Headless Vulkan integration test (runs on Lavapipe in CI/VM) proving the fixed
 * timestamp query pool lifecycle:
 * <ul>
 *   <li>25-pass pack frame (50 queries) fits inside {@code PackFrameExecutor.MAX_STAGE_QUERIES}
 *       with zero capacity drops across 2 in-flight slots;</li>
 *   <li>an unwritten tail returns {@code VK_NOT_READY} with valid availability words;</li>
 *   <li>every written span produces available endpoints and non-negative wrap-safe deltas under
 *       {@link FrameCoordinator#timestampDeltaTicks(long, long, long)}.</li>
 * </ul>
 */
class TimestampQueryLavapipeIntegrationTest {

    @Test
    void multiSlot25PassTimestampHarvestSucceedsOnRealVulkanDevice() {
        VkInstance instance = null;
        VkDevice device = null;
        long cmdPool = 0L;
        long queryPool = 0L;
        long[] fences = new long[2];

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkApplicationInfo appInfo = VkApplicationInfo.calloc(stack)
                    .sType$Default()
                    .pApplicationName(stack.UTF8("FacetTimestampLavapipeTest"))
                    .apiVersion(VK_API_VERSION_1_3);
            VkInstanceCreateInfo instInfo = VkInstanceCreateInfo.calloc(stack)
                    .sType$Default()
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
            Assumptions.assumeTrue(devCount.get(0) > 0, "No Vulkan physical devices available");
            PointerBuffer pDevs = stack.mallocPointer(devCount.get(0));
            vkEnumeratePhysicalDevices(instance, devCount, pDevs);

            VkPhysicalDevice phys = null;
            int graphicsFamily = -1;
            long validBits = 0L;
            String deviceName = "";
            for (int d = 0; d < devCount.get(0); d++) {
                VkPhysicalDevice cand = new VkPhysicalDevice(pDevs.get(d), instance);
                IntBuffer qCount = stack.ints(0);
                vkGetPhysicalDeviceQueueFamilyProperties(cand, qCount, null);
                VkQueueFamilyProperties.Buffer qProps = VkQueueFamilyProperties.calloc(qCount.get(0), stack);
                vkGetPhysicalDeviceQueueFamilyProperties(cand, qCount, qProps);
                for (int q = 0; q < qCount.get(0); q++) {
                    if ((qProps.get(q).queueFlags() & VK_QUEUE_GRAPHICS_BIT) != 0
                            && qProps.get(q).timestampValidBits() > 0) {
                        phys = cand;
                        graphicsFamily = q;
                        validBits = Integer.toUnsignedLong(qProps.get(q).timestampValidBits());
                        VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc(stack);
                        vkGetPhysicalDeviceProperties(cand, props);
                        deviceName = props.deviceNameString();
                        break;
                    }
                }
                if (phys != null) {
                    break;
                }
            }
            Assumptions.assumeTrue(phys != null, "No graphics+timestamp Vulkan device available");

            long mask = FrameCoordinator.timestampMaskForBits(validBits);
            assertTrue(mask != 0L, "timestampMask must be non-zero for " + deviceName);

            VkDeviceQueueCreateInfo.Buffer qCreate = VkDeviceQueueCreateInfo.calloc(1, stack);
            qCreate.get(0).sType$Default().queueFamilyIndex(graphicsFamily).pQueuePriorities(stack.floats(1.0f));
            VkDeviceCreateInfo devInfo = VkDeviceCreateInfo.calloc(stack)
                    .sType$Default()
                    .pQueueCreateInfos(qCreate);
            PointerBuffer pDev = stack.mallocPointer(1);
            assertEquals(VK_SUCCESS, vkCreateDevice(phys, devInfo, null, pDev));
            device = new VkDevice(pDev.get(0), phys, devInfo);

            PointerBuffer pQueue = stack.mallocPointer(1);
            vkGetDeviceQueue(device, graphicsFamily, 0, pQueue);
            VkQueue queue = new VkQueue(pQueue.get(0), device);

            LongBuffer handle = stack.mallocLong(1);
            VkCommandPoolCreateInfo poolInfo = VkCommandPoolCreateInfo.calloc(stack)
                    .sType$Default()
                    .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
                    .queueFamilyIndex(graphicsFamily);
            assertEquals(VK_SUCCESS, vkCreateCommandPool(device, poolInfo, null, handle));
            cmdPool = handle.get(0);

            int slots = 2;
            int queriesPerSlot = PackFrameExecutor.MAX_STAGE_QUERIES;
            int passCount = 25; // 50 queries (> old 32 cap)
            assertTrue(passCount * 2 < queriesPerSlot);

            VkQueryPoolCreateInfo qpInfo = VkQueryPoolCreateInfo.calloc(stack)
                    .sType$Default()
                    .queryType(VK_QUERY_TYPE_TIMESTAMP)
                    .queryCount(queriesPerSlot * slots);
            assertEquals(VK_SUCCESS, vkCreateQueryPool(device, qpInfo, null, handle));
            queryPool = handle.get(0);

            VkCommandBufferAllocateInfo cbAlloc = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType$Default()
                    .commandPool(cmdPool)
                    .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(slots);
            PointerBuffer pCbs = stack.mallocPointer(slots);
            assertEquals(VK_SUCCESS, vkAllocateCommandBuffers(device, cbAlloc, pCbs));

            VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack).sType$Default();
            for (int slot = 0; slot < slots; slot++) {
                assertEquals(VK_SUCCESS, vkCreateFence(device, fenceInfo, null, handle));
                fences[slot] = handle.get(0);

                VkCommandBuffer cb = new VkCommandBuffer(pCbs.get(slot), device);
                VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                        .sType$Default()
                        .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
                assertEquals(VK_SUCCESS, vkBeginCommandBuffer(cb, beginInfo));

                int slotBase = slot * queriesPerSlot;
                vkCmdResetQueryPool(cb, queryPool, slotBase, queriesPerSlot);
                for (int p = 0; p < passCount; p++) {
                    vkCmdWriteTimestamp(cb, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, queryPool, slotBase + p * 2);
                    vkCmdWriteTimestamp(cb, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, queryPool, slotBase + p * 2 + 1);
                }
                assertEquals(VK_SUCCESS, vkEndCommandBuffer(cb));

                VkSubmitInfo submit = VkSubmitInfo.calloc(stack)
                        .sType$Default()
                        .pCommandBuffers(stack.pointers(cb.address()));
                assertEquals(VK_SUCCESS, vkQueueSubmit(queue, submit, fences[slot]));
            }

            // Wait for both slots (simulating multi-slot completion before drain).
            assertEquals(VK_SUCCESS, vkWaitForFences(device, stack.longs(fences[0], fences[1]), true, 5_000_000_000L));

            // A complete prefix succeeds. Including reset but unwritten slots returns
            // VK_NOT_READY while each written pair still has valid availability words.
            LongBuffer fullBuf = stack.mallocLong(queriesPerSlot * 2);
            int prefix = vkGetQueryPoolResults(device, queryPool, 0, passCount * 2, fullBuf, 16L,
                    VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WITH_AVAILABILITY_BIT);
            assertEquals(VK_SUCCESS, prefix, "all written timestamps must be ready after the fence");

            int totalAvailableSpans = 0;
            for (int slot = 0; slot < slots; slot++) {
                int slotBase = slot * queriesPerSlot;
                int rc = vkGetQueryPoolResults(device, queryPool, slotBase, queriesPerSlot, fullBuf, 16L,
                        VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WITH_AVAILABILITY_BIT);
                assertEquals(VK_NOT_READY, rc, "unwritten tail on slot " + slot);

                for (int p = 0; p < passCount; p++) {
                    int sIdx = p * 2;
                    int eIdx = p * 2 + 1;
                    assertTrue(fullBuf.get(sIdx * 2 + 1) != 0L, "start available on slot " + slot + " pass " + p);
                    assertTrue(fullBuf.get(eIdx * 2 + 1) != 0L, "end available on slot " + slot + " pass " + p);
                    long ticks = FrameCoordinator.timestampDeltaTicks(
                            fullBuf.get(sIdx * 2), fullBuf.get(eIdx * 2), mask);
                    assertTrue(ticks >= 0L, "wrap-safe delta must be non-negative on slot " + slot + " pass " + p);
                    totalAvailableSpans++;
                }
                // Unwritten tail must stay availability == 0.
                assertEquals(0L, fullBuf.get((passCount * 2) * 2 + 1),
                        "unwritten tail query must report availability=0");
            }
            assertEquals(slots * passCount, totalAvailableSpans);
            System.out.println("[Facet] LAVAPIPE_TIMESTAMP_VERIFY device=\"" + deviceName
                    + "\" validBits=" + validBits + " slots=" + slots + " spans=" + totalAvailableSpans
                    + " unavailable=0");
        } finally {
            if (device != null) {
                vkDeviceWaitIdle(device);
                for (long fence : fences) {
                    if (fence != 0L) {
                        vkDestroyFence(device, fence, null);
                    }
                }
                if (queryPool != 0L) {
                    vkDestroyQueryPool(device, queryPool, null);
                }
                if (cmdPool != 0L) {
                    vkDestroyCommandPool(device, cmdPool, null);
                }
                vkDestroyDevice(device, null);
            }
            if (instance != null) {
                vkDestroyInstance(instance, null);
            }
        }
    }
}
