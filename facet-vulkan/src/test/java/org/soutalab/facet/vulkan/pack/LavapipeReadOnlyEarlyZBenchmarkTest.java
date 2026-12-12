package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkClearDepthStencilValue;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan13Features;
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
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.lwjgl.vulkan.VkViewport;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.shader.BlendStateSpec;
import org.soutalab.facet.vulkan.FrameCoordinator;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.system.MemoryUtil.memByteBuffer;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK13.*;

/**
 * Live Lavapipe A/B GPU benchmark and bit-exact pixel-equivalence test for the
 * universal Vulkan 1.0 read-only Early-Z path ({@code VK_COMPARE_OP_GREATER} +
 * viewport {@code minDepth=maxDepth=1.0f}) that brings sky Early-Z rejection to
 * GPUs without {@code depthBounds} (such as Intel UHD 630 Gen9.5 ANV and Lavapipe).
 */
class LavapipeReadOnlyEarlyZBenchmarkTest {

    private static final int WIDTH = 1280;
    private static final int HEIGHT = 720;
    private static final int SKY_ROWS = 324; // 45% sky (depth=1.0), 55% geometry (depth=0.5)

    private static final String FULLSCREEN_VERT = """
            #version 450
            layout(location = 0) out vec2 vUv;
            void main() {
                vec2 p = vec2((gl_VertexIndex & 1) * 4.0 - 1.0, (gl_VertexIndex & 2) * 2.0 - 1.0);
                vUv = p * 0.5 + 0.5;
                gl_Position = vec4(p, 0.0, 1.0);
            }
            """;

    private static final String HEAVY_DEFERRED_FRAG = """
            #version 450
            layout(location = 0) in vec2 vUv;
            layout(location = 0) out vec4 outColor;
            void main() {
                // Simulate a heavy deferred lighting / shadow-sampling shader on geometry pixels.
                // Under Early-Z (Arm B), sky pixels (depth == 1.0) never enter this shader.
                // Under baseline (Arm A), sky pixels still execute until late/branching work.
                vec3 acc = vec3(vUv.x, vUv.y, 0.25);
                for (int i = 0; i < 64; i++) {
                    float fi = float(i) * 0.015625;
                    acc = sin(acc * 3.14159 + vec3(fi, fi * 1.3, fi * 0.7)) * 0.5 + 0.5;
                }
                if (gl_FragCoord.y < 324.0) {
                    discard;
                }
                outColor = vec4(acc, 1.0);
            }
            """;

    private static final String DEPTH_FILL_VERT = """
            #version 450
            void main() {
                // Covers bottom 55% of framebuffer (y in [324..720) -> NDC y in [-0.1..1.0]).
                vec2 pts[3] = vec2[](vec2(-1.0, -0.1), vec2(3.0, -0.1), vec2(-1.0, 3.0));
                gl_Position = vec4(pts[gl_VertexIndex], 0.5, 1.0);
            }
            """;

    private static final String DEPTH_FILL_FRAG = """
            #version 450
            void main() {}
            """;

    private static byte[] compileGlsl(String source, String stage) throws Exception {
        Path tmpIn = Files.createTempFile("facet-lvp-", "." + stage);
        Path tmpOut = Files.createTempFile("facet-lvp-", ".spv");
        try {
            Files.writeString(tmpIn, source);
            Process p = new ProcessBuilder("glslangValidator", "-V", "-S", stage,
                    tmpIn.toString(), "-o", tmpOut.toString())
                    .redirectErrorStream(true)
                    .start();
            String log = new String(p.getInputStream().readAllBytes());
            int rc = p.waitFor();
            assertEquals(0, rc, "glslangValidator failed: " + log);
            return Files.readAllBytes(tmpOut);
        } finally {
            Files.deleteIfExists(tmpIn);
            Files.deleteIfExists(tmpOut);
        }
    }

    private static int[] toWords(byte[] spv) {
        IntBuffer ib = ByteBuffer.wrap(spv).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        int[] words = new int[ib.remaining()];
        ib.get(words);
        return words;
    }

    @Test
    void universalDepthTestEarlyZEligibilityAndFragCoordZDetection() throws Exception {
        byte[] fragSpv = compileGlsl(HEAVY_DEFERRED_FRAG, "frag");
        assertFalse(PackFrameExecutor.fragmentReadsFragCoordZ(toWords(fragSpv)),
                "shader reading only gl_FragCoord.y must not be flagged as reading gl_FragCoord.z");

        byte[] fragZSpv = compileGlsl("""
                #version 450
                layout(location = 0) out vec4 outColor;
                void main() { outColor = vec4(gl_FragCoord.z, 0.0, 0.0, 1.0); }
                """, "frag");
        assertTrue(PackFrameExecutor.fragmentReadsFragCoordZ(toWords(fragZSpv)),
                "shader reading gl_FragCoord.z must be conservatively rejected");

        ActiveRenderTargets loadColor = new ActiveRenderTargets(
                List.of(new ActiveRenderTargets.RenderTargetView(
                        100L, VK_FORMAT_R16G16B16A16_SFLOAT,
                        ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE)),
                null, WIDTH, HEIGHT);
        BlendStateSpec opaque = BlendStateSpec.opaque(1);

        assertTrue(PackFrameExecutor.isFullscreenReadOnlyDepthTestEarlyZEligible(
                true, false, true, false, false, WIDTH, HEIGHT,
                loadColor, opaque, true, false, true, false));
        assertFalse(PackFrameExecutor.isFullscreenReadOnlyDepthTestEarlyZEligible(
                true, false, true, false, false, WIDTH, HEIGHT,
                loadColor, opaque, true, false, true, true));
    }

    @Test
    void universalDepthTestEarlyZSpeedsUpLavapipeAndMatchesBaselineBitExact() throws Exception {
        byte[] fsVertSpv = compileGlsl(FULLSCREEN_VERT, "vert");
        byte[] fsFragSpv = compileGlsl(HEAVY_DEFERRED_FRAG, "frag");
        byte[] depthVertSpv = compileGlsl(DEPTH_FILL_VERT, "vert");
        byte[] depthFragSpv = compileGlsl(DEPTH_FILL_FRAG, "frag");

        VkInstance instance = null;
        VkDevice device = null;
        long cmdPool = 0L;
        long queryPool = 0L;
        long pipeLayout = 0L;
        long pDepthFill = 0L;
        long pBaseline = 0L;
        long pEarlyZ = 0L;
        long mFsVert = 0L, mFsFrag = 0L, mDVert = 0L, mDFrag = 0L;
        long colorImgA = 0L, colorMemA = 0L, colorViewA = 0L;
        long colorImgB = 0L, colorMemB = 0L, colorViewB = 0L;
        long depthImg = 0L, depthMem = 0L, depthView = 0L;
        long readBuf = 0L, readMem = 0L;
        long fence = 0L;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkApplicationInfo appInfo = VkApplicationInfo.calloc(stack)
                    .sType$Default()
                    .pApplicationName(stack.UTF8("FacetLavapipeEarlyZBench"))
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
            int gfxFamily = 0;
            long tsMask = FrameCoordinator.timestampMaskForBits(Integer.toUnsignedLong(qProps.get(0).timestampValidBits()));

            VkDeviceQueueCreateInfo.Buffer qCreate = VkDeviceQueueCreateInfo.calloc(1, stack);
            qCreate.get(0).sType$Default().queueFamilyIndex(gfxFamily).pQueuePriorities(stack.floats(1.0f));
            VkPhysicalDeviceVulkan13Features vk13 = VkPhysicalDeviceVulkan13Features.calloc(stack)
                    .sType$Default()
                    .dynamicRendering(true)
                    .synchronization2(true);
            VkDeviceCreateInfo devInfo = VkDeviceCreateInfo.calloc(stack)
                    .sType$Default()
                    .pNext(vk13.address())
                    .pQueueCreateInfos(qCreate);
            PointerBuffer pDev = stack.mallocPointer(1);
            assertEquals(VK_SUCCESS, vkCreateDevice(phys, devInfo, null, pDev));
            device = new VkDevice(pDev.get(0), phys, devInfo);

            PointerBuffer pQueue = stack.mallocPointer(1);
            vkGetDeviceQueue(device, gfxFamily, 0, pQueue);
            VkQueue queue = new VkQueue(pQueue.get(0), device);

            VkPhysicalDeviceMemoryProperties memProps = VkPhysicalDeviceMemoryProperties.calloc(stack);
            vkGetPhysicalDeviceMemoryProperties(phys, memProps);

            LongBuffer h = stack.mallocLong(1);
            assertEquals(VK_SUCCESS, vkCreateCommandPool(device, VkCommandPoolCreateInfo.calloc(stack)
                    .sType$Default().flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
                    .queueFamilyIndex(gfxFamily), null, h));
            cmdPool = h.get(0);

            assertEquals(VK_SUCCESS, vkCreateQueryPool(device, VkQueryPoolCreateInfo.calloc(stack)
                    .sType$Default().queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(4), null, h));
            queryPool = h.get(0);

            assertEquals(VK_SUCCESS, vkCreateFence(device, VkFenceCreateInfo.calloc(stack).sType$Default(), null, h));
            fence = h.get(0);

            assertEquals(VK_SUCCESS, vkCreatePipelineLayout(device,
                    VkPipelineLayoutCreateInfo.calloc(stack).sType$Default(), null, h));
            pipeLayout = h.get(0);

            // Create images: colorA, colorB, depth
            long[] cA = createImage(device, memProps, stack, VK_FORMAT_R8G8B8A8_UNORM,
                    VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT, VK_IMAGE_ASPECT_COLOR_BIT);
            colorImgA = cA[0]; colorMemA = cA[1]; colorViewA = cA[2];
            long[] cB = createImage(device, memProps, stack, VK_FORMAT_R8G8B8A8_UNORM,
                    VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT, VK_IMAGE_ASPECT_COLOR_BIT);
            colorImgB = cB[0]; colorMemB = cB[1]; colorViewB = cB[2];
            long[] dImg = createImage(device, memProps, stack, VK_FORMAT_D32_SFLOAT,
                    VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT, VK_IMAGE_ASPECT_DEPTH_BIT);
            depthImg = dImg[0]; depthMem = dImg[1]; depthView = dImg[2];

            // Staging buffer for pixel equivalence readback
            long bufSize = (long) WIDTH * HEIGHT * 4L;
            assertEquals(VK_SUCCESS, vkCreateBuffer(device, VkBufferCreateInfo.calloc(stack)
                    .sType$Default().size(bufSize).usage(VK_BUFFER_USAGE_TRANSFER_DST_BIT), null, h));
            readBuf = h.get(0);
            VkMemoryRequirements req = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(device, readBuf, req);
            int hostMemType = findMemType(memProps, req.memoryTypeBits(),
                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
            assertEquals(VK_SUCCESS, vkAllocateMemory(device, VkMemoryAllocateInfo.calloc(stack)
                    .sType$Default().allocationSize(req.size()).memoryTypeIndex(hostMemType), null, h));
            readMem = h.get(0);
            assertEquals(VK_SUCCESS, vkBindBufferMemory(device, readBuf, readMem, 0));

            mFsVert = createShader(device, stack, fsVertSpv);
            mFsFrag = createShader(device, stack, fsFragSpv);
            mDVert = createShader(device, stack, depthVertSpv);
            mDFrag = createShader(device, stack, depthFragSpv);

            pDepthFill = createPipeline(device, stack, pipeLayout, mDVert, mDFrag,
                    0, VK_FORMAT_D32_SFLOAT, true, true, VK_COMPARE_OP_ALWAYS);
            pBaseline = createPipeline(device, stack, pipeLayout, mFsVert, mFsFrag,
                    VK_FORMAT_R8G8B8A8_UNORM, 0, false, false, VK_COMPARE_OP_ALWAYS);
            pEarlyZ = createPipeline(device, stack, pipeLayout, mFsVert, mFsFrag,
                    VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_D32_SFLOAT, true, false, VK_COMPARE_OP_GREATER);

            PointerBuffer pCb = stack.mallocPointer(1);
            assertEquals(VK_SUCCESS, vkAllocateCommandBuffers(device, VkCommandBufferAllocateInfo.calloc(stack)
                    .sType$Default().commandPool(cmdPool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(1), pCb));
            VkCommandBuffer cb = new VkCommandBuffer(pCb.get(0), device);

            // Populate depth buffer once: top 45% = 1.0 (sky), bottom 55% = 0.5 (geometry), then DEPTH_READ_ONLY_OPTIMAL
            beginCmd(cb, stack);
            transition(cb, stack, depthImg, VK_IMAGE_ASPECT_DEPTH_BIT,
                    VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_DEPTH_ATTACHMENT_OPTIMAL,
                    VK_PIPELINE_STAGE_2_TOP_OF_PIPE_BIT, 0,
                    VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT, VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
            VkRenderingAttachmentInfo dAtt = VkRenderingAttachmentInfo.calloc(stack).sType$Default()
                    .imageView(depthView).imageLayout(VK_IMAGE_LAYOUT_DEPTH_ATTACHMENT_OPTIMAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            dAtt.clearValue().depthStencil().depth(1.0f).stencil(0);
            vkCmdBeginRendering(cb, VkRenderingInfo.calloc(stack).sType$Default()
                    .renderArea(r -> r.offset(o -> o.set(0, 0)).extent(e -> e.set(WIDTH, HEIGHT)))
                    .layerCount(1).pDepthAttachment(dAtt));
            setViewportScissor(cb, stack, 0.0f, 1.0f);
            vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_GRAPHICS, pDepthFill);
            vkCmdDraw(cb, 3, 1, 0, 0);
            vkCmdEndRendering(cb);
            transition(cb, stack, depthImg, VK_IMAGE_ASPECT_DEPTH_BIT,
                    VK_IMAGE_LAYOUT_DEPTH_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_DEPTH_READ_ONLY_OPTIMAL,
                    VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT, VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT,
                    VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT, VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_READ_BIT);
            submitAndWait(device, queue, cb, fence, stack);

            int warmup = 3;
            int reps = 11;
            double[] baselineMs = new double[reps];
            double[] earlyZMs = new double[reps];

            for (int i = 0; i < warmup + reps; i++) {
                double tA = runTimedPass(device, queue, cb, fence, queryPool, tsMask, tsPeriod,
                        colorImgA, colorViewA, 0L, pBaseline, false, stack);
                double tB = runTimedPass(device, queue, cb, fence, queryPool, tsMask, tsPeriod,
                        colorImgB, colorViewB, depthView, pEarlyZ, true, stack);
                if (i >= warmup) {
                    baselineMs[i - warmup] = tA;
                    earlyZMs[i - warmup] = tB;
                }
            }

            // Verify 100% bit-exact pixel equality between Arm A (baseline) and Arm B (Early-Z)
            byte[] pixelsA = readbackImage(device, queue, cb, fence, colorImgA, readBuf, readMem, (int) bufSize, stack);
            byte[] pixelsB = readbackImage(device, queue, cb, fence, colorImgB, readBuf, readMem, (int) bufSize, stack);
            assertArrayEquals(pixelsA, pixelsB, "Early-Z output must be bit-exact with baseline across all 1280x720 pixels");

            Arrays.sort(baselineMs);
            Arrays.sort(earlyZMs);
            double p50Base = baselineMs[reps / 2];
            double p50EarlyZ = earlyZMs[reps / 2];
            double speedup = p50Base / p50EarlyZ;
            double reductionPct = (1.0 - p50EarlyZ / p50Base) * 100.0;

            System.out.printf(java.util.Locale.ROOT,
                    "[Facet] LAVAPIPE_EARLYZ_AB device=\"%s\" res=%dx%d sky=%.0f%%"
                            + " baselineP50=%.3fms (%.1f FPS) earlyZP50=%.3fms (%.1f FPS)"
                            + " delta=-%.1f%% speedup=%.2fx pixelBitExact=true%n",
                    deviceName, WIDTH, HEIGHT, (SKY_ROWS * 100.0 / HEIGHT),
                    p50Base, 1000.0 / p50Base, p50EarlyZ, 1000.0 / p50EarlyZ,
                    reductionPct, speedup);

            assertTrue(p50EarlyZ < p50Base,
                    "Universal Depth-Test Early-Z must reduce GPU time on Lavapipe (base="
                            + p50Base + "ms, earlyZ=" + p50EarlyZ + "ms)");
        } finally {
            if (device != null) {
                vkDeviceWaitIdle(device);
                if (fence != 0L) vkDestroyFence(device, fence, null);
                if (pDepthFill != 0L) vkDestroyPipeline(device, pDepthFill, null);
                if (pBaseline != 0L) vkDestroyPipeline(device, pBaseline, null);
                if (pEarlyZ != 0L) vkDestroyPipeline(device, pEarlyZ, null);
                if (pipeLayout != 0L) vkDestroyPipelineLayout(device, pipeLayout, null);
                if (mFsVert != 0L) vkDestroyShaderModule(device, mFsVert, null);
                if (mFsFrag != 0L) vkDestroyShaderModule(device, mFsFrag, null);
                if (mDVert != 0L) vkDestroyShaderModule(device, mDVert, null);
                if (mDFrag != 0L) vkDestroyShaderModule(device, mDFrag, null);
                if (colorViewA != 0L) vkDestroyImageView(device, colorViewA, null);
                if (colorImgA != 0L) vkDestroyImage(device, colorImgA, null);
                if (colorMemA != 0L) vkFreeMemory(device, colorMemA, null);
                if (colorViewB != 0L) vkDestroyImageView(device, colorViewB, null);
                if (colorImgB != 0L) vkDestroyImage(device, colorImgB, null);
                if (colorMemB != 0L) vkFreeMemory(device, colorMemB, null);
                if (depthView != 0L) vkDestroyImageView(device, depthView, null);
                if (depthImg != 0L) vkDestroyImage(device, depthImg, null);
                if (depthMem != 0L) vkFreeMemory(device, depthMem, null);
                if (readBuf != 0L) vkDestroyBuffer(device, readBuf, null);
                if (readMem != 0L) vkFreeMemory(device, readMem, null);
                if (queryPool != 0L) vkDestroyQueryPool(device, queryPool, null);
                if (cmdPool != 0L) vkDestroyCommandPool(device, cmdPool, null);
                vkDestroyDevice(device, null);
            }
            if (instance != null) vkDestroyInstance(instance, null);
        }
    }

    private static double runTimedPass(VkDevice device, VkQueue queue, VkCommandBuffer cb, long fence,
                                       long queryPool, long tsMask, double tsPeriod,
                                       long colorImg, long colorView, long depthView,
                                       long pipeline, boolean earlyZ, MemoryStack stack) {
        beginCmd(cb, stack);
        vkCmdResetQueryPool(cb, queryPool, 0, 2);
        transition(cb, stack, colorImg, VK_IMAGE_ASPECT_COLOR_BIT,
                VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                VK_PIPELINE_STAGE_2_TOP_OF_PIPE_BIT, 0,
                VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT, VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT);

        // Pre-clear color to deterministic sky value (0.2, 0.4, 0.8, 1.0) in a separate scope so both arms match.
        VkRenderingAttachmentInfo.Buffer clearAtt = VkRenderingAttachmentInfo.calloc(1, stack);
        clearAtt.get(0).sType$Default().imageView(colorView)
                .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
        clearAtt.get(0).clearValue().color().float32(0, 0.2f).float32(1, 0.4f).float32(2, 0.8f).float32(3, 1.0f);
        vkCmdBeginRendering(cb, VkRenderingInfo.calloc(stack).sType$Default()
                .renderArea(r -> r.offset(o -> o.set(0, 0)).extent(e -> e.set(WIDTH, HEIGHT)))
                .layerCount(1).pColorAttachments(clearAtt));
        vkCmdEndRendering(cb);

        // Timed deferred fullscreen pass
        vkCmdWriteTimestamp(cb, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, queryPool, 0);
        VkRenderingAttachmentInfo.Buffer colorAtt = VkRenderingAttachmentInfo.calloc(1, stack);
        colorAtt.get(0).sType$Default().imageView(colorView)
                .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
        VkRenderingInfo ri = VkRenderingInfo.calloc(stack).sType$Default()
                .renderArea(r -> r.offset(o -> o.set(0, 0)).extent(e -> e.set(WIDTH, HEIGHT)))
                .layerCount(1).pColorAttachments(colorAtt);
        if (earlyZ) {
            VkRenderingAttachmentInfo roDepth = VkRenderingAttachmentInfo.calloc(stack).sType$Default()
                    .imageView(depthView).imageLayout(VK_IMAGE_LAYOUT_DEPTH_READ_ONLY_OPTIMAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD).storeOp(VK_ATTACHMENT_STORE_OP_NONE);
            ri.pDepthAttachment(roDepth);
        }
        vkCmdBeginRendering(cb, ri);
        setViewportScissor(cb, stack, earlyZ ? 1.0f : 0.0f, 1.0f);
        vkCmdBindPipeline(cb, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
        vkCmdDraw(cb, 3, 1, 0, 0);
        vkCmdEndRendering(cb);
        vkCmdWriteTimestamp(cb, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, queryPool, 1);

        submitAndWait(device, queue, cb, fence, stack);
        LongBuffer res = stack.mallocLong(4);
        assertEquals(VK_SUCCESS, vkGetQueryPoolResults(device, queryPool, 0, 2, res, 16L,
                VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WITH_AVAILABILITY_BIT));
        long ticks = FrameCoordinator.timestampDeltaTicks(res.get(0), res.get(2), tsMask);
        return (ticks * tsPeriod) / 1_000_000.0;
    }

    private static byte[] readbackImage(VkDevice device, VkQueue queue, VkCommandBuffer cb, long fence,
                                        long image, long buf, long mem, int size, MemoryStack stack) {
        beginCmd(cb, stack);
        transition(cb, stack, image, VK_IMAGE_ASPECT_COLOR_BIT,
                VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT, VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT,
                VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_READ_BIT);
        VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
        region.get(0).imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0).baseArrayLayer(0).layerCount(1);
        region.get(0).imageExtent().set(WIDTH, HEIGHT, 1);
        vkCmdCopyImageToBuffer(cb, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, buf, region);
        submitAndWait(device, queue, cb, fence, stack);

        PointerBuffer pp = stack.mallocPointer(1);
        assertEquals(VK_SUCCESS, vkMapMemory(device, mem, 0, size, 0, pp));
        byte[] out = new byte[size];
        memByteBuffer(pp.get(0), size).get(out);
        vkUnmapMemory(device, mem);
        return out;
    }

    private static long[] createImage(VkDevice device, VkPhysicalDeviceMemoryProperties memProps,
                                      MemoryStack stack, int format, int usage, int aspect) {
        LongBuffer h = stack.mallocLong(1);
        assertEquals(VK_SUCCESS, vkCreateImage(device, VkImageCreateInfo.calloc(stack).sType$Default()
                .imageType(VK_IMAGE_TYPE_2D).format(format)
                .extent(e -> e.set(WIDTH, HEIGHT, 1)).mipLevels(1).arrayLayers(1)
                .samples(VK_SAMPLE_COUNT_1_BIT).tiling(VK_IMAGE_TILING_OPTIMAL).usage(usage), null, h));
        long img = h.get(0);
        VkMemoryRequirements req = VkMemoryRequirements.calloc(stack);
        vkGetImageMemoryRequirements(device, img, req);
        int mt = findMemType(memProps, req.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        assertEquals(VK_SUCCESS, vkAllocateMemory(device, VkMemoryAllocateInfo.calloc(stack).sType$Default()
                .allocationSize(req.size()).memoryTypeIndex(mt), null, h));
        long mem = h.get(0);
        assertEquals(VK_SUCCESS, vkBindImageMemory(device, img, mem, 0));
        assertEquals(VK_SUCCESS, vkCreateImageView(device, VkImageViewCreateInfo.calloc(stack).sType$Default()
                .image(img).viewType(VK_IMAGE_VIEW_TYPE_2D).format(format)
                .subresourceRange(r -> r.aspectMask(aspect).baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1)),
                null, h));
        return new long[]{img, mem, h.get(0)};
    }

    private static int findMemType(VkPhysicalDeviceMemoryProperties props, int typeBits, int reqFlags) {
        for (int i = 0; i < props.memoryTypeCount(); i++) {
            if ((typeBits & (1 << i)) != 0 && (props.memoryTypes(i).propertyFlags() & reqFlags) == reqFlags) {
                return i;
            }
        }
        throw new IllegalStateException("No matching memory type");
    }

    private static long createShader(VkDevice device, MemoryStack stack, byte[] spv) {
        ByteBuffer buf = stack.malloc(spv.length).put(spv).flip();
        LongBuffer h = stack.mallocLong(1);
        assertEquals(VK_SUCCESS, vkCreateShaderModule(device, VkShaderModuleCreateInfo.calloc(stack)
                .sType$Default().pCode(buf), null, h));
        return h.get(0);
    }

    private static long createPipeline(VkDevice device, MemoryStack stack, long layout, long vert, long frag,
                                       int colorFormat, int depthFormat, boolean depthTest, boolean depthWrite, int cmp) {
        VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
        stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vert).pName(stack.UTF8("main"));
        stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(frag).pName(stack.UTF8("main"));

        VkPipelineRenderingCreateInfo rend = VkPipelineRenderingCreateInfo.calloc(stack).sType$Default();
        if (colorFormat != 0) rend.pColorAttachmentFormats(stack.ints(colorFormat));
        if (depthFormat != 0) rend.depthAttachmentFormat(depthFormat);

        VkPipelineColorBlendAttachmentState.Buffer blendAtt = colorFormat != 0
                ? VkPipelineColorBlendAttachmentState.calloc(1, stack) : null;
        if (blendAtt != null) blendAtt.get(0).colorWriteMask(0xF);

        VkGraphicsPipelineCreateInfo.Buffer pci = VkGraphicsPipelineCreateInfo.calloc(1, stack);
        pci.get(0).sType$Default().pNext(rend.address())
                .pStages(stages)
                .pVertexInputState(VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default())
                .pInputAssemblyState(VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default()
                        .topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST))
                .pViewportState(VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default()
                        .viewportCount(1).scissorCount(1))
                .pRasterizationState(VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
                        .polygonMode(VK_POLYGON_MODE_FILL).cullMode(VK_CULL_MODE_NONE).lineWidth(1.0f))
                .pMultisampleState(VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
                        .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT))
                .pDepthStencilState(VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
                        .depthTestEnable(depthTest).depthWriteEnable(depthWrite).depthCompareOp(cmp))
                .pColorBlendState(VkPipelineColorBlendStateCreateInfo.calloc(stack).sType$Default()
                        .pAttachments(blendAtt))
                .pDynamicState(VkPipelineDynamicStateCreateInfo.calloc(stack).sType$Default()
                        .pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR)))
                .layout(layout);
        LongBuffer h = stack.mallocLong(1);
        assertEquals(VK_SUCCESS, vkCreateGraphicsPipelines(device, VK_NULL_HANDLE, pci, null, h));
        return h.get(0);
    }

    private static void beginCmd(VkCommandBuffer cb, MemoryStack stack) {
        assertEquals(VK_SUCCESS, vkResetCommandBuffer(cb, 0));
        assertEquals(VK_SUCCESS, vkBeginCommandBuffer(cb, VkCommandBufferBeginInfo.calloc(stack)
                .sType$Default().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)));
    }

    private static void setViewportScissor(VkCommandBuffer cb, MemoryStack stack, float minD, float maxD) {
        VkViewport.Buffer vp = VkViewport.calloc(1, stack);
        vp.get(0).x(0).y(0).width(WIDTH).height(HEIGHT).minDepth(minD).maxDepth(maxD);
        vkCmdSetViewport(cb, 0, vp);
        VkRect2D.Buffer sc = VkRect2D.calloc(1, stack);
        sc.get(0).offset(o -> o.set(0, 0)).extent(e -> e.set(WIDTH, HEIGHT));
        vkCmdSetScissor(cb, 0, sc);
    }

    private static void transition(VkCommandBuffer cb, MemoryStack stack, long image, int aspect,
                                   int oldLayout, int newLayout, long srcStage, long srcAccess,
                                   long dstStage, long dstAccess) {
        VkImageMemoryBarrier2.Buffer b = VkImageMemoryBarrier2.calloc(1, stack);
        b.get(0).sType$Default().srcStageMask(srcStage).srcAccessMask(srcAccess)
                .dstStageMask(dstStage).dstAccessMask(dstAccess)
                .oldLayout(oldLayout).newLayout(newLayout).image(image)
                .subresourceRange(r -> r.aspectMask(aspect).baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1));
        vkCmdPipelineBarrier2(cb, VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(b));
    }

    private static void submitAndWait(VkDevice device, VkQueue queue, VkCommandBuffer cb, long fence, MemoryStack stack) {
        assertEquals(VK_SUCCESS, vkEndCommandBuffer(cb));
        assertEquals(VK_SUCCESS, vkResetFences(device, fence));
        assertEquals(VK_SUCCESS, vkQueueSubmit(queue, VkSubmitInfo.calloc(stack).sType$Default()
                .pCommandBuffers(stack.pointers(cb.address())), fence));
        assertEquals(VK_SUCCESS, vkWaitForFences(device, fence, true, 10_000_000_000L));
    }
}
