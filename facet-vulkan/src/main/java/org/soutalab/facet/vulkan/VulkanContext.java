package org.soutalab.facet.vulkan;

import org.lwjgl.PointerBuffer;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.core.EarlyGpuDevicePreference;
import org.soutalab.facet.harness.HarnessConfig;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;
import org.soutalab.facet.vulkan.batch.SharedQuadIndexBuffer;
import org.soutalab.facet.vulkan.bindless.BindlessTextureBinding;
import org.soutalab.facet.vulkan.hal.PresentEngine;
import org.soutalab.facet.vulkan.hal.SlabAllocator;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.EXTDebugUtils;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCallbackDataEXT;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCreateInfoEXT;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkLayerProperties;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryBarrier2;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceIDProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.lwjgl.vulkan.VK;
import org.lwjgl.vulkan.VK12;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.lwjgl.vulkan.EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT;
import static org.lwjgl.vulkan.EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT;
import static org.lwjgl.vulkan.EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT;
import static org.lwjgl.vulkan.EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT;
import static org.lwjgl.vulkan.EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT;
import static org.lwjgl.vulkan.KHRExternalMemoryFd.VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME;
import static org.lwjgl.vulkan.KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME;
import static org.lwjgl.vulkan.KHRExternalSemaphoreFd.VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceProperties2;
import static org.lwjgl.vulkan.KHRSurface.vkDestroySurfaceKHR;
import static org.lwjgl.vulkan.KHRSurface.vkGetPhysicalDeviceSurfaceSupportKHR;

/**
 * A persistent Vulkan device created for exactly the GPU the current OpenGL context runs on.
 * <p>
 * The instance is created without layers unless {@code -Dfacet.vulkan.validation=true} asks for the Khronos
 * validation layer, the physical device is matched by the GL device UUID (the same fail-closed rule
 * {@link VulkanBootstrap} proves: a CPU device and a device below Vulkan 1.2 are rejected, and nothing ever falls
 * back to another GPU), the external memory/semaphore FD extensions are required, and one logical device with a
 * single graphics+transfer queue is created.
 * <p>
 * <b>Threading:</b> every method except {@link #isAvailable()} and {@link #create(String)} touches live Vulkan
 * objects and must be called on the render thread that owns the OpenGL context. {@link #create(String)} also needs
 * a current GL context, because the device UUIDs it matches against are read from GL.
 * <p>
 * <b>Quality:</b> the command and upload helpers are bootstrap-quality. They allocate one command buffer per call,
 * submit it, wait for the whole queue to go idle and free it again. That is correct and simple, but far too coarse
 * for a frame loop; a later increment replaces it with batched submissions and fences.
 */
public final class VulkanContext {
    /** Startup constants read once: every use site then pays no lookup. */
    private static final boolean VALIDATION_REQUESTED = HarnessConfig.bool("vulkanValidation", true);

    /**
     * The video settings screen's validation-layer override, or null when unset: the
     * harness resolution above stays the seat for legs, and the setting wins while it
     * is pushed. Read at instance creation, so a change applies on the next start.
     */
    private static volatile Boolean validationOverride;

    public static void setValidationOverride(Boolean requested) {
        validationOverride = requested;
    }

    /**
     * The user's explicit physical-device preference from {@code presentation.gpu_device}
     * (issue #1881): "auto", "discrete", "integrated", a device-name substring, or a device
     * UUID. Read once by matchPhysicalDevice on the GL-less path; changing it needs a restart.
     * Null clears back to "auto".
     * <p>
     * The push seat alone is too late (issue #1892): the GL-less backend chooses the device
     * before FacetMod's config push runs, so the coremod also seats the value read straight
     * from the config file in {@link EarlyGpuDevicePreference}, and selection falls back to
     * that seat while nothing was pushed. A pushed value always wins.
     */
    private static volatile String gpuDevicePreference;

    public static void setGpuDevicePreference(String preference) {
        gpuDevicePreference = preference;
    }

    static String gpuDevicePreference() {
        return EarlyGpuDevicePreference.resolve(gpuDevicePreference);
    }

    /** {@return whether the Khronos validation layer should be enabled at instance creation}. */
    public static boolean validationRequested() {
        // A harness run keeps its own resolution: the settings bridge pushes the
        // config's default (off) at startup, and that push must not strip validation
        // from an acceptance leg that asked for it through the harness.
        if (HarnessConfig.enabled()) {
            return VALIDATION_REQUESTED;
        }
        Boolean override = validationOverride;
        return override != null ? override.booleanValue() : VALIDATION_REQUESTED;
    }
    private static final boolean HIDE_FD_EXTENSIONS =
            DebugProps.bool(VulkanContext.HIDE_FD_EXTENSIONS_PROPERTY);
    private static final boolean PIPELINE_CACHE_DISABLED =
            pipelineCacheDisabled(org.soutalab.facet.core.FacetDebugFlags.probeString("facet.vulkan.pipelineCache"));

    /**
     * Pure parse for {@link #PIPELINE_CACHE_DISABLED}: only an ASCII any-case
     * {@code false} disables the pipeline cache. {@code String.equalsIgnoreCase}
     * also folds Unicode case, so a long-s spelling (fal\u017fe) disabled the
     * cache instead of reading as an unrecognised value and leaving it enabled
     * like any other non-{@code false} value.
     */
    static boolean pipelineCacheDisabled(String value) {
        if (value == null || value.length() != "false".length()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c + ('a' - 'A'));
            }
            if (c != "false".charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static final int REQUIRED_API_MAJOR = 1;
    // Vulkan 1.3 since the v0.4.0 S1-a stage: the HAL is built on the 1.3 core (dynamic rendering and
    // synchronization2 as core features), so a 1.2 device is passed over at selection like a CPU
    // device is. Every leg environment (HD 620 / UHD 630 ANV, RX 6400 RADV) reports 1.3.
    private static final int REQUIRED_API_MINOR = 3;

    /**
     * Whether a {@code VK_PHYSICAL_DEVICE_TYPE_CPU} device may be selected. Default off: a software ICD (lavapipe)
     * exists alongside every real GPU, and choosing it silently would render slowly rather than report the
     * no-matching-device failure. {@code -Dfacet.vulkan.allowCpuDevice=true} is for test legs on hosts with no
     * DRM device at all, where the software rasterizer is the intended device.
     */
    private static final boolean ALLOW_CPU_DEVICE = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.allowCpuDevice");

    static final String VALIDATION_LAYER_NAME = "VK_LAYER_KHRONOS_validation";

    /** Vulkan requires buffer copy offsets and sizes to be a multiple of 4. */
    private static final int COPY_ALIGNMENT = 4;

    /** Floor for the cached staging buffer so a stream of small uploads does not reallocate every time. */
    private static final long STAGING_MINIMUM_BYTES = 64L * 1024L;

    private VkInstance instance;
    /** Extensions actually enabled on this instance (not merely advertised by the loader). */
    private java.util.Set<String> enabledInstanceExtensions = java.util.Collections.emptySet();
    private VkPhysicalDevice physicalDevice;

    /** The device's 2D image dimension limit, or 0 when the contract has not been reported yet. */
    private int maxImageDimension2D;
    /**
     * Whether this context is the OpenGL-interop (bridge) configuration, i.e. whether a GL device identity was
     * available to match against. It is the one thing that decides whether the fd-sharing extensions are part of the
     * device contract: with a bridge there is a GL image and a GL semaphore to share by fd, and without one (the
     * GL-less configuration, {@code openGl == null}) there is nothing on the other end of a fd. The audit's B02 is
     * that the extensions were required and enabled unconditionally, which excluded devices that are otherwise valid
     * for the native path and tied the GL-less path to Linux fd semantics it never uses.
     */
    private boolean interopPath;
    private VkDevice device;
    /**
     * The one shared quad index buffer every immediate quad draw addresses (Stage 5 slice S5-0).
     * Created once at the end of {@link #initialize}, before the first frame whose batches can
     * carry it, and deleted in {@link #delete()} ahead of the device. Its upload rides the deferred
     * upload batch, which the first frame's submission flushes before anything reads the pattern.
     */
    private SharedQuadIndexBuffer sharedQuadIndexBuffer;
    /**
     * The backend's pipeline prewarm, registered by the terrain backend when it wires the
     * startup warm set (Stage 5 slice S5-0). The context holds the reference only so that
     * {@link #delete()} can stop the background compiler before any render pass or the device
     * itself is destroyed: a compile still in flight while {@code vkDestroyDevice} runs would
     * create pipelines against a dying device. Null until the backend registers it.
     */
    private PipelinePrewarm pipelinePrewarm;
    // Once the driver reports device loss, even fence reset/destroy can crash natively.
    // Deliberately leak device-owned handles until the failed process exits.
    private volatile boolean deviceLost;
    private VkQueue queue;
    private final org.soutalab.facet.vulkan.hal.QueueAccess queueAccess =
            new org.soutalab.facet.vulkan.hal.QueueAccess(FacetWindow::sdlPumpEvents);
    /** The owner of the swapchain lending contract (lanechat #8830); built with the queue, before any swapchain. */
    private PresentEngine presentEngine;
    /**
     * The frame colour format, once decided (Stage 1 BGRA ignition, R1 revised): 0 while undecided. The
     * decision is {@link SwapchainCreateArguments#frameColorFormat} over the present engine's adopted
     * format; it latches the first time it is made from an informed state (a generation exists, or direct
     * present is off and the answer cannot change), and the first frame target notes its own format here,
     * so every format-shaped object created afterwards - render passes, pipelines, the frame image itself
     * on recreation - agrees with the frame that exists. A later generation in a different format does not
     * move it: the borrow gate compares formats and presents composed, never mismatched.
     */
    private int frameColorFormat;
    /**
     * The last provisional answer {@link #facet$frameColorFormat} handed out while the decision
     * was unlatched; 0 while none was. Kept only so the latch can report the decision's move: the
     * provisional answer is the classic format, and a session whose decision later latches to BGRA
     * has a window in which format-shaped objects were built against the provisional answer - the
     * window the R-06 format axis lives in - so the move itself is the event a leg reads to know
     * whether that window existed (FACET_FRAME_FORMAT_MOVED).
     */
    private int provisionalFrameColorFormat;
    private int queueFamilyIndex = -1;
    private int computeQueueFamilyIndex = -1;
    private boolean dedicatedComputeQueueRequested;
    private org.soutalab.facet.vulkan.hal.AsyncComputeQueue asyncComputeQueue;
    private long pendingGraphicsWaitTimelineSemaphore = VK_NULL_HANDLE;
    private long pendingGraphicsWaitTimelineValue;
    private int pendingGraphicsWaitTimelineStageMask;
    private String deviceName;
    private String deviceUuid;
    /** The device's own Vulkan API version and type, kept for the driver/contract lines. */
    private int deviceApiVersion;
    private int deviceType = -1;
    private long commandPool = VK_NULL_HANDLE;

    /** The bound on a submission's fence wait, matching the renderer's frame waits. */
    /**
     * Bounded wait for a single already-submitted deferred entry's GPU completion (5s).
     * Starts only after {@code vkQueueSubmit} has actually accepted the batch; CPU-side
     * pre-submit work (such as cold-cache shader compilation on {@code Facet-Pack-Worker})
     * is separated into {@link #PRE_SUBMIT_TIMEOUT_NANOS}.
     */
    private static final long SUBMIT_TIMEOUT_NANOS = 5_000_000_000L;
    /**
     * Safety upper bound for Phase 1 pre-submit wait: waiting for {@code Facet-PresentSubmit}
     * to finish deferred pack recording ({@code Facet-Pack-Worker} cold pipeline/shader compile)
     * and issue {@code vkQueueSubmit} before starting the 5s GPU-execution timer.
     */
    static final long PRE_SUBMIT_TIMEOUT_NANOS = 60_000_000_000L;
    /**
     * Queue waits on the bootstrap submit path, where the API offers no timeout. Reported at teardown so a run says
     * how often the unbounded path was taken; the frame path never uses it.
     */
    public static int bootstrapQueueWaits;
    /**
     * How long those waits took, so a session can say whether the unbounded path is where a stall or a spike comes
     * from instead of only how often it was taken: total and worst, in milliseconds.
     * <p>
     * The prime suspect for the "GPU stalled" latch is a wait that never returned within the bound the frame path
     * uses (5 s). The bootstrap waits have no bound at all, so their distribution is the measurement that says
     * whether the unbounded path is a hazard in practice or only in principle.
     */
    public static long bootstrapQueueWaitMillis;
    /** Per-submission fence waits on the bootstrap path: the bounded replacement for the queue-wide idle (BH-27). */
    public static int bootstrapSubmitWaits;
    public static long bootstrapSubmitWaitMillis;
    public static long bootstrapSubmitWaitWorstMillis;
    /**
     * How many submissions this process has confirmed complete, monotone, one per successful (or device-lost) fence
     * wait (OPT-04's completion epoch).
     * <p>
     * Resource reuse must be decided by completion, never by a frame number having moved. This is the single number
     * that carries that fact out of the wait sites, so a resource can record the epoch of the submission that last
     * used it and be reused only when this counter has reached it. A device loss counts: the queue is not reading
     * anything any more, which is the property the reuse rule actually needs.
     */
    public static long completedSubmissions;

    /** {@return the completion epoch, the count of submissions whose completion has been confirmed}. */
    public static long completedEpoch() {
        return completedSubmissions;
    }

    /**
     * Records that a fence wait confirmed a submission's completion (OPT-04).
     * <p>
     * The backend owns its frame fence and waits on it directly rather than through this class's helpers, so the epoch
     * has to be advanced from both places; a lost device counts here for the same reason it counts in
     * {@code submitWithSemaphores}: nothing is executing any more, which is the fact resource reuse needs.
     *
     * @param lostDevice whether the wait reported {@code VK_ERROR_DEVICE_LOST} rather than success
     */
    public static void noteCompletionConfirmed(boolean lostDevice) {
        completedSubmissions++;
        if (lostDevice) {
            submitDeviceLost++;
        }
    }
    public static long bootstrapQueueWaitWorstMillis;
    /** Submissions whose fence did not signal within the bound: a stall, counted so it can be read after the fact. */
    public static int submitTimeouts;
    /**
     * The rest of the wait-outcome matrix, one counter per named state (audit B04): a wait that confirmed completion,
     * a wait that reported the device lost (completion-equivalent for pending/in-use purposes), and a wait that
     * neither completed nor timed out - OOM or UNKNOWN - whose submission is quarantined because the queue may still
     * own it. The four states are distinguished rather than collapsed into "the wait failed".
     */
    public static int submitCompletions;
    public static int submitDeviceLost;
    public static int submitWaitFailures;
    /** Bootstrap-path queue waits that did not confirm completion, and were therefore not treated as done. */
    public static int queueWaitFailures;
    /** Device-wide waits at teardown that did not confirm idle, so quarantined resources were deliberately held. */
    public static int deviceIdleFailures;
    /** Readback buffers whose submission was not confirmed complete (#449: held by {@link ReadbackQuarantine}). */
    private final ReadbackQuarantine readbackQuarantine = new ReadbackQuarantine();

    /** Hands a readback buffer and its memory to the teardown list instead of freeing them. */
    public void quarantineReadbackBuffer(long buffer, long memory, String why) {
        this.readbackQuarantine.quarantine(buffer, memory, why);
    }

    /** Frees a readback allocation whose binding failed, where nothing can reference it because nothing was submitted. */
    public void releaseReadbackAllocation(long buffer, long memory) {
        if (buffer != 0L) {
            vkDestroyBuffer(this.device, buffer, null);
        }
        if (memory != 0L) {
            VulkanContext.freeMemory(this.device, memory);
        }
    }

    /** {@return how many readback buffers were quarantined instead of freed}. */
    public long readbackQuarantines() {
        return this.readbackQuarantine.count();
    }

    /** Command buffers and fences whose submission timed out: never freed while the queue may still own them. */
    private final java.util.Set<VkCommandBuffer> quarantinedCommandBuffers = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.Set<Long> quarantinedFences = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Cleared when a submission times out: a device that stopped making progress gets no further work. */
    private volatile boolean usable = true;
    /**
     * How many times {@link #submitWithSemaphores} ran, and how many of those actually carried a wait.
     * <p>
     * This exists because the validation messages name the acquire semaphore as "not waited on" while the calling code
     * passes it, and the question is whether the call this code builds is the call the driver receives. A counter is
     * used rather than a print: an earlier attempt at printing from here coincided with a run whose terrain passes all
     * errored, and while that link is unproven, a counter costs nothing and cannot perturb anything.
     */
    public static int submitWithSemaphoresCalls;
    /**
     * Every {@code vkQueueSubmit} the process issues, from every path: the work submissions, the deferred
     * submissions and the uploads all land here, so "submissions per frame" is one counter instead of a sum
     * over call sites.
     */
    public static int queueSubmitCalls;

    /**
     * Per-path split of every {@code vkQueueSubmit} (q-0967, SUBMIT-CENSUS-0963 section 4-1): the single
     * {@link #queueSubmitCalls} total could not say which path a submit came from, and the raw present submit
     * never passed a {@code queueSubmitCalls} increment site at all. The endCommands labels are the reason
     * strings callers already pass; the semaphore split is by overload form (scalar vs array); the raw
     * counters are incremented at submit sites outside this class. Read through
     * {@link #queueSubmitByPathSummary()}, which {@link #uploadBatchSummary()} appends to the run-end line.
     */
    private static final java.util.Map<String, Long> QUEUE_SUBMIT_BY_END_COMMANDS_LABEL =
            new java.util.LinkedHashMap<String, Long>();
    /** The endCommands label in force on the calling thread; {@code null} counts as {@code unlabelled}. */
    private static final ThreadLocal<String> END_COMMANDS_LABEL = new ThreadLocal<String>();
    /** {@code vkQueueSubmit} calls issued by the scalar {@code submitWithSemaphores} overload. */
    public static long queueSubmitBySemaphoreScalar;
    /** {@code vkQueueSubmit} calls issued by the array {@code submitWithSemaphores} overload. */
    public static long queueSubmitBySemaphoreArray;
    /** Raw present submits (VulkanSwapchain / PresentEngine) that bypass every counter above. */
    public static long rawPresentSubmits;
    /** GllessFrameTarget borrow-acquire drain submits (also inside {@link #queueSubmitCalls}). */
    public static long rawBorrowDrainSubmits;
    /** AsyncComputeQueue submits on the async compute queue (outside {@link #queueSubmitCalls}). */
    public static long rawAsyncComputeSubmits;
    /** ShaderPackRuntime one-shot submits (outside {@link #queueSubmitCalls}). */
    public static long rawPackOneShotSubmits;

    /** Records one {@code endCommands} submit under its caller label. */
    public static synchronized void noteQueueSubmitEndCommands(String label) {
        String key = label == null ? "unlabelled" : label;
        Long seen = QUEUE_SUBMIT_BY_END_COMMANDS_LABEL.get(key);
        QUEUE_SUBMIT_BY_END_COMMANDS_LABEL.put(key, Long.valueOf(seen == null ? 1L : seen.longValue() + 1L));
    }

    /** {@return the per-path submit census as one bracket-ready line fragment}. */
    public static synchronized String queueSubmitByPathSummary() {
        StringBuilder labels = new StringBuilder("endCommands{");
        boolean first = true;
        for (java.util.Map.Entry<String, Long> entry : QUEUE_SUBMIT_BY_END_COMMANDS_LABEL.entrySet()) {
            if (!first) {
                labels.append(", ");
            }
            first = false;
            labels.append(entry.getKey()).append('=').append(entry.getValue().longValue());
        }
        labels.append('}');
        return labels.toString()
                + " semaphoreScalar=" + queueSubmitBySemaphoreScalar
                + " semaphoreArray=" + queueSubmitBySemaphoreArray
                + " batchedDeferred=" + batchedSubmitCalls
                + " rawPresent=" + rawPresentSubmits
                + " rawBorrowDrain=" + rawBorrowDrainSubmits
                + " rawAsyncCompute=" + rawAsyncComputeSubmits
                + " rawPackOneShot=" + rawPackOneShotSubmits;
    }

    private VkPhysicalDeviceMemoryProperties memoryProperties;
    private long debugMessenger = VK_NULL_HANDLE;

    // Cached host-visible staging buffer. VulkanBuffer and VulkanArena stream through it instead of allocating a
    // transfer buffer per call. The mapping is kept for the lifetime of the buffer, which is legal because the
    // memory is host-coherent and every upload waits for the queue to go idle before it returns.
    private long stagingBuffer = VK_NULL_HANDLE;
    private long stagingMemory = VK_NULL_HANDLE;
    private long stagingMappedAddress;
    /**
     * Ring slots and their size.
     * <p>
     * Sixteen slots rather than eight, from a measurement of the phases themselves: on the (g) leg shape a frame
     * stages 35 copies and 6.65 MB ({@code uploadCopiesBatched=11116}, {@code uploadCopyBytesTotal=2116239008} over
     * 318 frames), so an 8 MiB ring wrapped every 1.2 frames and the reservation path still waited on the oldest
     * deferred submission 211 times - {@code uploadPhaseMicros=[reserve=605028 copy=311460 ...]} puts 1.90 ms of every
     * frame in the reservation path, nearly all of it those waits. Sixteen slots give the ring a ~2.4-frame wrap, so a
     * batch's fence has signalled by the time its slot is wanted again. The memory cost is bounded and reported:
     * {@code uploadRingBytes} goes from 8 MiB to 16 MiB of host-visible staging.
     * <p>
     * The reuse rule is unchanged and is the point of the ring: a slot is free only after the fence of the submission
     * that read it has signalled ({@link #facet$pollDeferredSubmits()}), never because a frame number moved.
     */
    private static final int UPLOAD_SLOT_COUNT = 16;
    private static final long UPLOAD_SLOT_BYTES = 1L << 20;
    private long uploadRingBuffer = VK_NULL_HANDLE;
    private long uploadRingMemory = VK_NULL_HANDLE;
    private long uploadRingMapped;
    private long uploadRingCapacity;
    private final long[] uploadSlotCursor = new long[UPLOAD_SLOT_COUNT];
    /**
     * {@code true} while an in-flight batch's copies still read the slot. Set when {@link #flushUploads()} hands a
     * batch to the queue, cleared when that batch's fence is confirmed - by a poll, by the ring-pressure wait, or by
     * {@link #facet$settleDeferredSubmits()}. The slot's cursor is already zeroed at submit, so the flag is the whole
     * gate: {@link #facet$writableSlot} never gives the CPU a slot the queue is still reading.
     */
    private final boolean[] uploadSlotFree = new boolean[UPLOAD_SLOT_COUNT];
    {
        // false is "owned by a batch still in flight": a slot starts free and only a submitted batch closes it.
        java.util.Arrays.fill(this.uploadSlotFree, true);
    }
    private int uploadSlot = -1;

    /**
     * One submission the queue owns but the CPU has not confirmed: its command buffer, a bitmask of the
     * upload-ring slots its copies read (0 for submissions that touched none), and the batch whose confirmation
     * - its fence on the fallback path, its timeline value on a timeline device - stands for it.
     * <p>
     * This queue is what replaces "submit, then wait, then free" on the render thread. A submission that only the GPU
     * needs to order - an upload batch, a texture patch, the present blit - is tracked here rather than waited on the
     * spot; its batch's confirmation is what releases the resources it still reads (the command buffer, the ring
     * slots), and that happens at the first {@link #facet$pollDeferredSubmits()} or bounded wait that sees it
     * confirmed. Confirmed order is submission order, because the queue executes submissions in order, so polls only
     * ever free from the head.
     */
    private static final class DeferredSubmit {
        private VkCommandBuffer commandBuffer;
        private long fence;
        private long uploadSlotMask;
        /**
         * Texture staging slices a texture batch handed to this entry, with the service
         * that owns their pool: either a frame-riding batch (H6) recorded into this
         * entry's frame buffer, or a coalesced standalone batch (q-facet-v040-1002) whose
         * own one-shot buffer this entry carries. The batch's completion stamp is this
         * entry's batch identity, resolved onto the slices at reclaim
         * ({@link TextureStagingPool#resolveFrameRiding(long, long)}). Null for every entry
         * that carries no texture batch.
         */
        private long[] textureStagingSlices;
        private TextureUploadService textureStagingService;
        /** Wait/signal sets carried until the batch flush records them into its VkSubmitInfo array. */
        private long[] waitSemaphores;
        private int[] waitStages;
        private long[] signalSemaphores;
        /** The batch this submission's fence belongs to; null on the legacy per-submit path. */
        private SharedBatch batch;
        /**
         * {@code >= 0} marks a frame-slot command buffer: it belongs to the frame coordinator's own pool and is
         * NOT freed on reclaim - the slot stays a reusable resource, and {@link #slotReclaim} performs the
         * completion bookkeeping the slot fence would have made. {@code -1} is the pool-owned buffer the original
         * deferred path frees.
         */
        private int frameSlot = -1;
        /**
         * Marks a buffer this context does not own (S5-D1): the direct present's pre-recorded transition,
         * allocated from the swapchain's own command pool and persistent for that pool's whole life.
         * Reclaim keeps the entry's completion bookkeeping (the batch count, the shared fence) but never
         * recycles the buffer, and the failure paths never quarantine it - freeing another pool's buffer
         * is VUID-vkFreeCommandBuffers-pCommandBuffers-00048, and a use-after-free once the owning pool
         * is destroyed.
         */
        private boolean externalBuffer;
        /**
         * Runs at reclaim (and at batched-submit failure) with the lost-device flag, exactly once, instead of the
         * pool free: the caller's per-slot confirmation - the thing the armed slot fence used to stand for.
         */
        private java.util.function.Consumer<Boolean> slotReclaim;
        /**
         * Wave 11: optional deferred primary-CB batch resolver (e.g. PackRenderWorker ticket)
         * awaited on AsyncPresentSubmitter's worker thread inside {@link #submitBatch} right
         * before {@code vkQueueSubmit}, eliminating main-thread stalls for pack recording.
         */
        private AwaitedBatch deferredCommandBatch;
        /**
         * #1878 bisect instrument: set by {@link #submitBatch}'s expansion when
         * this entry's command buffer came out of a deferred resolver, because
         * the expansion clears {@link #deferredCommandBatch} before the submit
         * detail is formatted. Pure bookkeeping for the failure line; never
         * read by any submit or reclaim path.
         */
        private boolean resolvedFromResolver;
        /**
         * #1494 K4 instrument: the recording frame generation this entry was recorded
         * for, stamped by {@link #facet$submitDeferredFrame} from the coordinator's
         * hint; -1 for entries no frame generation claims. Read only by the
         * discrim1494present probe's fold seat.
         */
        private long recordingFrameId = -1L;
    }

    /**
     * One batched {@code vkQueueSubmit}: on a device without a frame timeline, a single fence armed by the call
     * and shared by every entry the batch carried; on a timeline device the batch carries no fence at all and
     * its {@link #timelineValue} is the only confirmation currency (R-56). The fence stays out of the idle pool
     * until the last entry reclaims - handing it out early would arm it for a new submission while earlier batch
     * entries still complete against it. {@link #pending} counts unreclaimed entries, not pending submissions:
     * it starts at the batch's entry count and the reclaim decrements.
     */
    static final class SharedBatch {
        static final int SUBMIT_STATE_PENDING = 0;
        static final int SUBMIT_STATE_SUBMITTED = 1;
        static final int SUBMIT_STATE_FAILED = 2;
        static final int SUBMIT_STATE_DROPPED = 3;

        private long fence;
        /**
         * The frame-timeline value this batch's submission signals (Stage 2). Allocated in
         * submission order (either at async-present detach or in {@link #submitBatch}) and 0 when
         * the device has no timeline or the batch has not been assigned one yet. On async-present
         * batches the value is pre-allocated before {@code vkQueueSubmit}, so callers must check
         * {@link #submitState} (via {@link #awaitSubmitOutcome}) before waiting on the timeline
         * semaphore to avoid timing CPU-side pre-submit work as a GPU hang.
         */
        private long timelineValue;
        private int pending;
        /** The creating context's serial for this batch (item 529, instrument I3). */
        private long serial;
        /** {@code System.nanoTime()} of the successful queue submission; 0 while the batch is unsubmitted (I4). */
        private volatile long submittedNanos;
        /** Lifecycle state separating pre-submit work from actual GPU execution. */
        private volatile int submitState = SUBMIT_STATE_PENDING;
        /** The batch's composition at submission: frame-slot entries, plain deferred entries, semaphore carriers (I3). */
        private int frameEntries;
        private int deferredEntries;
        private int semaphoreEntries;
        /** The compute-timeline wait this batch's first submission carries; a null handle when it has none. */
        private long waitTimelineSemaphore;
        private long waitTimelineValue;
        private int waitTimelineStageMask;
        /** Wave 10: highest PipelinedRenderThread ticket whose spliced CB rides in this batch. */
        private long renderTicket;
        /** Wave 11: highest TerrainRenderWorker ticket whose spliced CB rides in this batch. */
        private long terrainTicket;
        /** Wave 11: true when at least one DeferredSubmit in this batch carries a deferredCommandBatch. */
        private boolean hasDeferredCommandBatches;

        int submitState() {
            return this.submitState;
        }

        boolean isSubmitted() {
            return this.submitState == SUBMIT_STATE_SUBMITTED;
        }

        void markSubmitted(long nanos) {
            synchronized (this) {
                if (this.submitState == SUBMIT_STATE_PENDING) {
                    this.submittedNanos = nanos;
                    this.submitState = SUBMIT_STATE_SUBMITTED;
                    this.notifyAll();
                }
            }
        }

        void markFailed() {
            synchronized (this) {
                if (this.submitState == SUBMIT_STATE_PENDING) {
                    this.submitState = SUBMIT_STATE_FAILED;
                    this.notifyAll();
                }
            }
        }

        void markDropped() {
            synchronized (this) {
                if (this.submitState == SUBMIT_STATE_PENDING) {
                    this.submitState = SUBMIT_STATE_DROPPED;
                    this.notifyAll();
                }
            }
        }

        /**
         * Blocks until this batch leaves {@link #SUBMIT_STATE_PENDING} (waking immediately on
         * {@link #markSubmitted}, {@link #markFailed}, or {@link #markDropped}), or returns
         * {@link #SUBMIT_STATE_PENDING} if {@code canStillSubmit} becomes false, {@code maxWaitNanos}
         * elapses, or the thread is interrupted.
         */
        int awaitSubmitOutcome(java.util.function.BooleanSupplier canStillSubmit,
                long maxWaitNanos, long pollIntervalMillis) {
            int state = this.submitState;
            if (state != SUBMIT_STATE_PENDING) {
                return state;
            }
            long startNanos = System.nanoTime();
            long interval = Math.max(1L, pollIntervalMillis);
            synchronized (this) {
                while ((state = this.submitState) == SUBMIT_STATE_PENDING) {
                    if (canStillSubmit != null && !canStillSubmit.getAsBoolean()) {
                        return SUBMIT_STATE_PENDING;
                    }
                    long waitMillis = interval;
                    if (maxWaitNanos > 0L) {
                        long remainingNanos = maxWaitNanos - (System.nanoTime() - startNanos);
                        if (remainingNanos <= 0L) {
                            return SUBMIT_STATE_PENDING;
                        }
                        long remainingMillis = (remainingNanos + 999_999L) / 1_000_000L;
                        if (remainingMillis < waitMillis) {
                            waitMillis = remainingMillis;
                        }
                    }
                    try {
                        this.wait(waitMillis);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return this.submitState;
                    }
                }
                return state;
            }
        }
    }

    /**
     * Guarded by this context's lock: the client thread and the full-frame worker both queue and flush.
     * <p>
     * Submissions queued for the next {@link #facet$flushBatchedSubmits()} call, in logical submission order.
     * Each entry is also already in {@link #deferredSubmits} so await/poll lookups find it by its batch token; its
     * batch's confirmation is armed only when the flush submits the whole array - which is why every wait and every
     * poll flushes first: waiting on an unsubmitted batch would read as a stall that is really just "not submitted yet".
     */
    private final java.util.ArrayList<DeferredSubmit> pendingBatchedSubmits = new java.util.ArrayList<DeferredSubmit>();
    /**
     * Runs at the one point a batch flush is known accepted — the success tail of
     * {@link #facet$flushBatchedSubmits()} — and only when no recording is open
     * and no batch is pending anymore. The terrain backend registers its
     * pending-retirement checkpoint here (T3 design section 2.3): that is what
     * keeps the checkpoint stamp from ever naming a submission the queue has not
     * accepted, including while S5-D1 holds a frame's batch for the direct
     * present (INV-1b). Registered once, when the backend is constructed.
     */
    private Runnable postBatchFlushHook;
    private java.util.function.LongConsumer pendingHiZReduction;
    /** Reductions whose batch is submitted, waiting to run without this context's lock; guarded by it. */
    private final java.util.ArrayDeque<Runnable> submittedHiZReductions = new java.util.ArrayDeque<Runnable>(2);
    private final java.util.ArrayList<DeferredSubmit> flushBatchScratch = new java.util.ArrayList<DeferredSubmit>();
    private SharedBatch pendingBatch;
    /** Serial of the most recent batch this context created; the next takes the next value (item 529, I3). */
    private long batchSerialSequence;
    /** Batched deferred submits are unconditional: every deferred submit joins the batch. */
    private static final boolean BATCHED_SUBMITS = true;
    private int batchedFlushes;
    private int batchedSubmissions;

    /**
     * The submissions currently owned by the queue, oldest first. Every bounded wait and every poll reclaims from the
     * head: a fence that has not signaled keeps every newer entry pending too, which is the same ordering guarantee a
     * full drain had, expressed per entry instead of per device.
     */
    private final java.util.ArrayDeque<DeferredSubmit> deferredSubmits = new java.util.ArrayDeque<DeferredSubmit>();
    /** Reclaimed entries wait here for the next submission; the fields are cleared before an entry returns. */
    private final java.util.ArrayDeque<DeferredSubmit> deferredEntryPool = new java.util.ArrayDeque<DeferredSubmit>();
    private static final int DEFERRED_ENTRY_POOL_CAP = 256;
    /** Reclaimed SharedBatch holders, avoiding per-flush allocation. */
    private final java.util.ArrayDeque<SharedBatch> sharedBatchPool = new java.util.ArrayDeque<SharedBatch>();
    private static final int SHARED_BATCH_POOL_CAP = 32;
    /** Reset fences ready to arm the next deferred submission; bounded so an idle run does not hoard them. */
    private static final int IDLE_DEFERRED_FENCE_CAP = 16;
    private final long[] idleDeferredFences = new long[IDLE_DEFERRED_FENCE_CAP];
    private int idleDeferredFenceCount;
    private int deferredSubmitsOutstanding;
    private int deferredSubmitsPeak;
    /**
     * The timeline counter value the most recent poll read, and the {@link #batchedSubmitCalls} count
     * at that moment. A later poll in the same burst - no submission and no bounded wait in between -
     * reuses the read instead of issuing a second {@code vkGetSemaphoreCounterValue}: the counter is
     * monotonic, so the cached value is never ahead of the truth, and a poll is advisory (it only
     * decides what to reclaim now versus at the next poll), so reading a value the driver already
     * reported can only defer a reclaim, never fabricate one. A submission anywhere in the process
     * advances the shared counter and voids the cache; a bounded wait voids it explicitly in
     * {@link #facet$awaitDeferredEntry}. {@code -1} is "no usable read".
     */
    private long timelineCompletedCache = -1L;
    /**
     * The newest batch the queue accepted, and the newest batch a failed submit abandoned: the two
     * identities a device-loss dump brackets the guilty submission with (see
     * {@link #facet$describeSubmitLedger(long)}). Plain references, written on the submit paths only.
     */
    private SharedBatch lastSubmittedBatch;
    private SharedBatch lastAbandonedBatch;
    /**
     * Issue #1878 instrument (PREREG-1878-SUBMITSEAT, instrument 2): the last 64 batches the
     * queue accepted, recorded at {@link #submitBatch}'s success tail and printed by
     * {@link #abandonFailedBatch} as {@code FACET_LAST_ACCEPTED_BATCHES}, so the range between
     * the last accepted serial and a failed batch's serial names the submissions that can
     * hold the fault. Record-only; the submit path never reads it back.
     */
    private final AcceptedBatchRing acceptedBatchRing = new AcceptedBatchRing();
    private long timelineCompletedCacheSubmits = -1L;
    private long deferredReclaims;
    private long deferredWaits;
    private long deferredWaitMillis;
    private long deferredWaitWorstMillis;
    /**
     * Deferred submissions still owned by the queue at teardown. A run that ended with them unconfirmed held onto
     * their command buffers and fences deliberately - the same rule {@link #quarantinedCommandBuffers} already states
     * for timed-out waits, applied to resources a run simply stopped waiting for.
     */
    private int deferredHeldAtTeardown;
    /**
     * Every copy this frame has recorded but not submitted.
     * <p>
     * The destination is a {@link VulkanBuffer} reference, not a handle, because the handle can be replaced between
     * the record and the flush: the arena grows its buffer when a mesh does not fit, and {@code ensureCapacity}
     * destroys the old {@code VkBuffer}. Resolving at flush time is what makes that transparent instead of dangling
     * (the first attempt recorded the handle and lost the device: plan.md 0.224).
     */
    // Serialized by facet$flushUploads. Only the prefixes populated this batch are read.
    private UploadScratch uploadScratch = new UploadScratch(0);
    private final long[] uploadResult = new long[3];

    static final class UploadScratch {
        final long[] destinations, sources, distinctDestinations, distinctSources;

        UploadScratch(int size) {
            destinations = new long[size];
            sources = new long[size];
            distinctDestinations = new long[size];
            distinctSources = new long[size];
        }

        UploadScratch ensureCapacity(int count) {
            int capacity = destinations.length;
            return count <= capacity ? this : new UploadScratch(Math.max(count, capacity + capacity / 2));
        }
    }

    private final java.util.List<PendingUpload> pendingUploads = new java.util.ArrayList<PendingUpload>();
    private final java.util.ArrayDeque<PendingUpload> pendingUploadPool = new java.util.ArrayDeque<PendingUpload>();
    private static final int PENDING_UPLOAD_POOL_CAP = 1024;
    private java.util.Set<String> cachedDeviceExtensionNames;

    /** One pending copy: where it goes, where its bytes already are, and how many. */
    private static final class PendingUpload {
        private VulkanBuffer target;
        private long destinationOffset;
        private long stagingOffset;
        private long size;
        /**
         * The {@code VkBuffer} the copy reads from, or {@code VK_NULL_HANDLE} for the
         * upload ring (whose bytes were memCopied into {@link #stagingOffset} at record
         * time). A named source (the terrain staging chunk pool, final-form Step 5) is
         * read by the GPU directly: no ring slot is consumed and no CPU copy happens.
         */
        private long sourceBuffer;

        private PendingUpload(VulkanBuffer target, long destinationOffset, long stagingOffset, long size) {
            this.target = target;
            this.destinationOffset = destinationOffset;
            this.stagingOffset = stagingOffset;
            this.size = size;
            this.sourceBuffer = VK_NULL_HANDLE;
        }

        private void set(VulkanBuffer target, long destinationOffset, long stagingOffset, long size) {
            this.target = target;
            this.destinationOffset = destinationOffset;
            this.stagingOffset = stagingOffset;
            this.size = size;
            this.sourceBuffer = VK_NULL_HANDLE;
        }
    }

    private PendingUpload obtainPendingUpload(VulkanBuffer target, long destinationOffset, long stagingOffset,
            long size) {
        PendingUpload entry = this.pendingUploadPool.pollFirst();
        if (entry == null) {
            return new PendingUpload(target, destinationOffset, stagingOffset, size);
        }
        entry.set(target, destinationOffset, stagingOffset, size);
        return entry;
    }

    private PendingUpload obtainPendingUpload(VulkanBuffer target, long destinationOffset,
            long sourceBuffer, long sourceOffset, long size) {
        PendingUpload entry = obtainPendingUpload(target, destinationOffset, sourceOffset, size);
        entry.sourceBuffer = sourceBuffer;
        return entry;
    }

    private void recyclePendingUploads() {
        for (int i = 0, n = this.pendingUploads.size(); i < n; i++) {
            PendingUpload entry = this.pendingUploads.get(i);
            entry.target = null;
            if (this.pendingUploadPool.size() < PENDING_UPLOAD_POOL_CAP) {
                this.pendingUploadPool.addLast(entry);
            }
        }
        this.pendingUploads.clear();
    }
    private long uploadCopiesBatched;
    private long uploadCopiesFlushed;
    private long uploadFlushes;
    private long uploadFlushMillis;
    private long uploadFlushWorstMillis;
    private long uploadFallbackCopies;
    private long uploadDroppedCopies;
    /** Flushes caused by the ring filling mid-frame rather than by a submission boundary. */
    private long uploadEarlyFlushesForRingPressure;
    /**
     * Bounded waits on the oldest outstanding batch paid while reserving a slot, under the deferred shape: the only
     * GPU wait the upload path still makes, and only when all {@link #UPLOAD_SLOT_COUNT} slots belong to batches
     * whose fences have not yet been confirmed.
     */
    private long uploadRingPressureWaits;
    /** Ring slots freed by a non-blocking poll of the deferred queue rather than by a wait. */
    private long uploadRingPressurePollsReclaimed;
    // The upload path's own phases, so the bracket it lands in can be taken apart per frame rather than guessed at.
    // Counting and timing only: no ordering, no ownership, nothing about when a copy runs changes.
    private long uploadReserveNanos;
    /**
     * The two parts of the reserve bracket that are not booking cost, timed separately so the bracket can be
     * split after the fact (item 363 caveat 2, ITEM363-AUDIT §2.6): the one-time ring creation inside the first
     * reserve, and the ring-pressure waits (the early flush, the deferred-submit poll and the fence waits) that
     * the bracket absorbs when the ring is full. {@code reserveBook} is derived, never timed directly:
     * {@code uploadReserveNanos - uploadRingInitNanos - uploadReserveWaitNanos}.
     */
    private long uploadRingInitNanos;
    private long uploadReserveWaitNanos;
    private long uploadCopyNanos;
    private long uploadCopyBytes;
    /** Upload copies and bytes by producer: 0 = VulkanArena (terrain/immediate meshes), 1 = VulkanBuffer. */
    private final long[] uploadCopiesByKind = new long[2];
    private final long[] uploadBytesByKind = new long[2];
    private long uploadPollNanos;
    private long uploadRecordNanos;
    private long uploadSubmitNanos;
    /** One-line-per-flush trace, for reading what a flush cost without a profiler. */
    private static final boolean UPLOAD_TRACE = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.uploadTrace");
    /**
     * Final-form Step 3 (Transfer Prelude): when on, a flush that finds the unified frame command buffer
     * recording records the pending copies into that buffer at the flush point instead of opening an upload
     * command buffer of its own and submitting it separately, so a frame costs one submit for its copies as
     * well as its draws. Off (the default) the flush is byte-identical to the pre-Step-3 path. The copies'
     * ring slots then ride the frame's own deferred entry: {@link #facet$submitDeferredFrame} drains
     * {@link #framePreludeUploadSlotMask} into the entry, and the ordinary reclaim frees them when the frame
     * confirms - never earlier, which is the only direction that is safe.
     */
    public static final boolean UNIFIED_TRANSFER_PRELUDE =
            true;
    /** Ring slot mask accumulated by prelude flushes into the currently open frame buffer, drained by its submit. */
    private long framePreludeUploadSlotMask;
    /**
     * Texture staging slices accumulated by frame-riding texture batches (H6) into the
     * currently open frame buffer, drained into the frame's deferred entry by
     * {@link #facet$submitDeferredFrame} and stamped with that entry's batch identity at its
     * reclaim - the texture form of {@link #framePreludeUploadSlotMask}'s ledger.
     */
    private final java.util.ArrayList<Long> framePreludeTextureSlices = new java.util.ArrayList<Long>();
    /** Texture batches that rode the open frame buffer instead of submitting their own. */
    private long texturePreludeBatches;

    /**
     * Who forced a {@link #facet$flushBatchedSubmits()} flush, for the caller census in
     * {@link #uploadBatchSummary()}: the batched submits a frame still costs several queue
     * submissions, and the census names which path each one came from instead of only counting
     * them (H6-residual, NEON-H6-JUDGMENT-2026-12-09 section 1).
     */
    public enum FlushSubmitCaller {
        PRESENT, TEXTURE_STANDALONE, HIZ_SEED, READBACK, DIRECT_GL, OTHER
    }

    /** Flushes that took a batch, split by {@link FlushSubmitCaller}. */
    private final long[] flushBatchedSubmitCallers = new long[FlushSubmitCaller.values().length];
    /** The caller tag in force on the calling thread; {@link FlushSubmitCaller#OTHER} unless a tagged entry set it. */
    private final ThreadLocal<FlushSubmitCaller> flushSubmitCaller =
            ThreadLocal.withInitial(() -> FlushSubmitCaller.OTHER);
    /** Flushes that recorded into the open frame buffer instead of submitting their own command buffer. */
    private long preludeFlushes;
    /** Copies those prelude flushes carried. */
    private long preludeCopies;
    /** Copies whose destination was destroyed before the flush: nothing reads it, so the copy is skipped. */
    private long uploadSkippedDeletedDestinations;
    private long stagingCapacityBytes;
    /**
     * The S3R-1 per-frame upload byte budget's ledger (accounting layer only: {@link #flushUploads()}
     * still records every pending copy, and the ledger counts what each window carried and how much of
     * it ran over the budget). Created lazily by {@link #facet$uploadBudget()} because the budget
     * depends on the device type, which is only known once the device is created.
     */
    private UploadBudgetLedger uploadBudget;
    /**
     * The exact frame key supplied for the budget window (layer 2): the terrain backend's {@code frameId},
     * handed over at the frame's definition points by {@link #facet$supplyUploadBudgetFrameKey(long)}.
     * Meaningful only while {@link #uploadBudgetFrameKeySupplied} holds; before the first supply the
     * window key falls back to the layer-1 derivation in {@link #facet$uploadBudgetWindowKey()}.
     */
    private long uploadBudgetFrameKey;
    private boolean uploadBudgetFrameKeySupplied;
    /**
     * The key the most recent flush accounting used: a mirror of the ledger's window key, kept so the
     * producer side can read how much the window a key names has carried so far (the layer-2 drain's
     * starvation rule reads it through {@link #facet$uploadBudgetWindowBytes(long)}). Every
     * {@code noteFlushed} call goes through the one site in {@link #flushUploads()}, so this mirror
     * cannot drift from the ledger's own window.
     */
    private long uploadBudgetFlushedKey = Long.MIN_VALUE;
    /**
     * The S3R-3 shared texture upload service (landing A): one staging pool and one FIFO queue
     * for every verbatim full-level texture upload, replacing the per-texture staging buffers.
     * The service is pure queue policy; this context owns its device seam - the backing buffer
     * below, the batch recording, and the budget gate. Created lazily by
     * {@link #facet$textureUploadService()} because the backing needs the device.
     */
    private TextureUploadService textureUploadService;
    /**
     * Synchronous waits for a texture staging stamp ({@link #facet$awaitTextureStamp}): how many, how long in
     * total, and the worst single one, in milliseconds. Kept apart from the bootstrap submit counters
     * ({@code bootstrapSubmitWaitMillis} counts only the {@code endCommands} one-copy path's fence waits) and
     * from the generic deferred-wait totals (which mix every await reason), so a leg can say whether the
     * texture staging pool's exhaustion waits - the UP-1 seat - actually happened, on either completion path:
     * the timeline path's {@code awaitValue} records nothing anywhere else, and the fence path's wait otherwise
     * lands in the all-reasons deferred totals only. Counting and timing only: no ordering or ownership change.
     */
    private long textureStampWaits;
    private long textureStampWaitMillis;
    private long textureStampWaitWorstMillis;
    private long textureStagingBuffer = VK_NULL_HANDLE;
    private long textureStagingAddress;
    /**
     * Fence-path completion watermark for deferred batches: the highest batch serial a reclaim
     * has confirmed. The timeline path reads its currency from the timeline's own counter; the
     * fence path has no counter, so reclaims advance this instead, and texture staging stamps
     * (batch serials there) are compared against it.
     */
    private long deferredConfirmedSerial;
    /**
     * The requests the budget gate has already noted as deferred, by identity: a queued request
     * the gate is re-asked about (every flush re-forms batches from the head) must not be noted
     * twice, and its submission settles exactly the note its deferral made.
     */
    private final java.util.Set<TextureUploadService.UploadRequest> textureDeferredNoted =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    /** The shared texture staging pool's size: two 64 MiB slabs' worth, covering the largest
     * whole upload observed (the 4096x4224 font atlas, 69,206,016 B) with batching headroom. */
    private static final long TEXTURE_STAGING_CAPACITY_BYTES = 128L << 20;

    /** {@return the upload budget ledger, creating it on first use}. */
    UploadBudgetLedger facet$uploadBudget() {
        UploadBudgetLedger ledger = this.uploadBudget;
        if (ledger == null) {
            ledger = new UploadBudgetLedger(facet$uploadBudgetBytes(this.deviceType),
                    UploadBudgetLedger.DEFAULT_DEFERRED_CAP_BYTES);
            this.uploadBudget = ledger;
        }
        return ledger;
    }

    /**
     * {@return the shared texture upload service, creating it and its staging backing on first
     * use}. The backing is one buffer of {@link #TEXTURE_STAGING_CAPACITY_BYTES} bound into the
     * host-visible slab pool - the same shape the per-texture staging buffers used, one per
     * texture; the service's slices replace those, so the buffer count falls as textures move
     * onto this path, and the slab allocation is the pool's ordinary oversize handling.
     */
    TextureUploadService facet$textureUploadService() {
        TextureUploadService service = this.textureUploadService;
        if (service != null) {
            return service;
        }
        long buffer;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack)
                    .sType$Default()
                    .size(TEXTURE_STAGING_CAPACITY_BYTES)
                    .usage(VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreateBuffer(this.device, bufferInfo, null, handle), "vkCreateBuffer(texture staging)");
            buffer = handle.get(0);
            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(this.device, buffer, requirements);
            SlabAllocator allocator = facet$hostVisibleSlabs(requirements.memoryTypeBits());
            SlabAllocator.SlabAllocation allocation = allocator.allocate(requirements.size(), requirements.alignment(), "textureStagingPool");
            allocator.bindBuffer(buffer, allocation);
            this.textureStagingAddress = allocator.mappedAddress(allocation);
        }
        this.textureStagingBuffer = buffer;
        service = new TextureUploadService(TEXTURE_STAGING_CAPACITY_BYTES, 16L);
        this.textureUploadService = service;
        return service;
    }

    /** {@return the shared texture upload service, or null when no upload has created it yet}. */
    TextureUploadService facet$textureUploadServiceOrNull() {
        return this.textureUploadService;
    }

    /**
     * {@return the completion currency the texture staging pool's stamps are compared against}:
     * the frame timeline's counter on the timeline path; on the fence path, the highest batch
     * serial a reclaim has confirmed ({@link #deferredConfirmedSerial}).
     */
    private long facet$textureUploadCompletedValue() {
        return this.frameTimeline != null ? this.frameTimeline.completedValue() : this.deferredConfirmedSerial;
    }

    /**
     * {@return the timeline value the deferred batch with {@code serial} will signal}, or 0 when
     * no live entry carries it (already reclaimed, or the fence path, whose batches signal no
     * timeline value).
     */
    private synchronized long facet$deferredBatchTimelineValue(long serial) {
        for (DeferredSubmit entry : this.deferredSubmits) {
            if (entry.batch != null && entry.batch.serial == serial) {
                return entry.batch.timelineValue;
            }
        }
        return 0L;
    }

    /**
     * The upload budget gate the texture service's gated flush consults (S3R-3 landing A,
     * section 3-5 of the window record): a DEFERRABLE request issues while the window has room;
     * over budget it is noted as deferred once (the identity set keeps a re-ask from noting it
     * twice) and refused; when the ledger's deferral cap refuses the note, the request issues
     * anyway - the cap is the starvation bound, and the ledger counts the forced issue itself.
     * A request that was noted and later submits settles its note in the submitter.
     */
    private boolean facet$textureUploadMayIssue(TextureUploadService.UploadRequest request) {
        UploadBudgetLedger ledger = facet$uploadBudget();
        if (!ledger.wouldExceed(facet$uploadBudgetWindowKey(), request.byteCount)) {
            return true;
        }
        if (this.textureDeferredNoted.contains(request)) {
            return false;
        }
        if (ledger.noteDeferred(request.byteCount)) {
            this.textureDeferredNoted.add(request);
            return false;
        }
        return true;
    }

    /**
     * The texture service's batch submitter, in two forms. The prelude form (H6): while the
     * unified frame buffer is recording and no wait-driving drain is active, the batch is
     * recorded into that buffer ({@link #facet$recordTextureBatchIntoFrame}) and the frame's
     * own submission carries it. The standalone form below: write every request's bytes into
     * its resolved staging slice, record the transitions and copies (and the mip chain where
     * asked) into one command buffer from the context's own one-shot pool, and submit it
     * through the NORMAL deferred entry ({@link #facet$submitDeferred}) - the buffer is the
     * context's own, so the D1 external entry, which exists for buffers another owner must
     * never see recycled or quarantined, does not apply.
     * <p>
     * The standalone form itself has two sub-forms (q-facet-v040-1002). The coalesced form -
     * the default: the batch's entry joins the pending batched submits and rides to the
     * next natural flush point (the frame boundary / present) instead of forcing a
     * vkQueueSubmit of its own; the batch's staging slices ride the entry
     * ({@link DeferredSubmit#textureStagingSlices}) and its reclaim stamps them, exactly as
     * a frame-riding batch's slices are stamped by the frame entry's reclaim, so this form
     * reports {@link TextureUploadService.BatchSubmitter#FRAME_RIDING}. No ordering is
     * lost: the flush this replaces never waited - it only submitted earlier - and every
     * reader of the uploaded texels is a GPU command ordered after the copies in the same
     * queue stream, which submission order already guarantees. The drain form - while a
     * wait-driving drain is active: the submission is flushed before the stamp is read,
     * because the timeline value is only allocated at flush time and the drain awaits the
     * stamps it is handed, which a riding batch does not have until its reclaim.
     *
     * @return the completion stamp: the batch's timeline value, or its serial on the fence
     *         path; {@link TextureUploadService.BatchSubmitter#FRAME_RIDING} for a batch that
     *         rode the frame buffer or a coalesced deferred entry, whose stamp the carrying
     *         entry's reclaim resolves
     */
    private long facet$submitTextureBatch(java.util.List<TextureUploadService.ResolvedUpload> batch) {
        if (UNIFIED_TRANSFER_PRELUDE && !this.textureDrainActive) {
            // Final-form Step 3 / H6 (Transfer Prelude, texture form): the unified frame
            // buffer is recording, so the batch joins it at this flush point instead of
            // opening a command buffer of its own - no extra vkQueueSubmit, the frame's own
            // submission carries the copies. The drain drivers force the standalone submit
            // below: a drain awaits batch stamps, and a frame-riding batch's stamp does not
            // exist until the frame's reclaim, so a seat that may wait never rides.
            VkCommandBuffer frameBuffer = facet$openFrameBuffer();
            if (frameBuffer != null) {
                return facet$recordTextureBatchIntoFrame(frameBuffer, batch);
            }
        }
        VkCommandBuffer commandBuffer = beginCommands();
        long batchBytes = facet$recordTextureBatchChunked(commandBuffer, batch, null);
        UploadBudgetLedger ledger = facet$uploadBudget();
        ledger.noteFlushed(facet$uploadBudgetWindowKey(), batchBytes);
        for (TextureUploadService.ResolvedUpload resolved : batch) {
            if (this.textureDeferredNoted.remove(resolved.request)) {
                ledger.noteDeferredIssued(resolved.request.byteCount);
            }
        }
        if (!this.textureDrainActive) {
            // Coalesced form (q-facet-v040-1002): no flush of our own. The entry joins
            // the pending batched submits and the next natural flush point carries it;
            // the slices ride the entry and resolve at its reclaim - the frame-riding
            // ledger, one submission later than the drain form's own flush at the
            // earliest, never earlier than the submission that actually carries them.
            long[] slices = new long[batch.size()];
            for (int i = 0; i < batch.size(); i++) {
                slices[i] = batch.get(i).stagingOffset;
            }
            facet$submitDeferredTexture(commandBuffer, slices);
            return TextureUploadService.BatchSubmitter.FRAME_RIDING;
        }
        // Drain form: a drain awaits the stamps it is handed, and the timeline value is
        // only allocated at flush time, so this form still flushes before reading it.
        long token = facet$submitDeferred(commandBuffer, 0L);
        facet$flushBatchedSubmits(FlushSubmitCaller.TEXTURE_STANDALONE);
        if (this.frameTimeline != null) {
            long value = facet$deferredBatchTimelineValue(token);
            if (value > 0L) {
                return value;
            }
        }
        return token;
    }

    /**
     * The frame-riding form of {@link #facet$submitTextureBatch}: the same staging writes and
     * the same recordings, into the open frame buffer instead of a one-shot buffer of the
     * batch's own. The batch's slices accumulate into {@link #framePreludeTextureSlices}; the
     * frame's deferred entry takes them over at its submit and its reclaim stamps them with
     * the batch's completion identity, so the pool retires them on the frame's confirmation -
     * one frame later than the standalone batch's own submission, never earlier. The budget
     * ledger and the deferred-note settling mirror the standalone submit exactly, so the
     * accounting reads the same whichever vehicle carried the batch.
     *
     * @return {@link TextureUploadService.BatchSubmitter#FRAME_RIDING}
     */
    private long facet$recordTextureBatchIntoFrame(VkCommandBuffer frameBuffer,
            java.util.List<TextureUploadService.ResolvedUpload> batch) {
        long batchBytes = facet$recordTextureBatchChunked(frameBuffer, batch,
                stagingOffset -> this.framePreludeTextureSlices.add(Long.valueOf(stagingOffset)));
        UploadBudgetLedger ledger = facet$uploadBudget();
        ledger.noteFlushed(facet$uploadBudgetWindowKey(), batchBytes);
        for (TextureUploadService.ResolvedUpload resolved : batch) {
            if (this.textureDeferredNoted.remove(resolved.request)) {
                ledger.noteDeferredIssued(resolved.request.byteCount);
            }
        }
        this.texturePreludeBatches++;
        return TextureUploadService.BatchSubmitter.FRAME_RIDING;
    }

    /**
     * How many uploads share one {@link MemoryStack} frame in a texture batch. The bound is
     * the q-facet-v040-1331 crash budget, not a tuning knob: a whole upload allocates a
     * barrier (~72 B), a copy (~56 B) and a blit plus a barrier (~152 B) per mip level from
     * the stack, so even a 15-level upload stays near 2.3 KiB and a chunk of eight peaks
     * around 18 KiB - far under the 64 KiB stack, with room for frames the caller already
     * holds. One frame per batch (the pre-0cb5326508c2 shape) grows with the batch and
     * crashed on loading-finish drains; one frame per upload (0cb5326508c2 itself) pays a
     * stackPush/pop plus a fresh frame setup for every single texture and is the seat the
     * #1683 bisect isolated for the RX BSL P50 step from the 3.5 ms band into the 6 ms band.
     * Chunking keeps the bounded footprint and cuts the push/pop frequency by the chunk
     * factor; the recordings themselves are byte-identical, because the {@code vkCmd*}
     * calls copy their structs by value at record time whichever frame supplied them.
     */
    private static final int TEXTURE_UPLOAD_STACK_CHUNK_UPLOADS = 8;

    /**
     * Records a whole texture batch in chunks of {@link #TEXTURE_UPLOAD_STACK_CHUNK_UPLOADS}
     * uploads per stack frame (see that constant for the budget). {@code sliceSink}, when
     * non-null, receives each upload's staging offset right after its recording - the
     * frame-riding form's slice ledger.
     *
     * @return the batch's total byte count
     */
    private long facet$recordTextureBatchChunked(VkCommandBuffer commandBuffer,
            java.util.List<TextureUploadService.ResolvedUpload> batch,
            java.util.function.LongConsumer sliceSink) {
        long batchBytes = 0L;
        for (int start = 0; start < batch.size(); start += TEXTURE_UPLOAD_STACK_CHUNK_UPLOADS) {
            int end = Math.min(batch.size(), start + TEXTURE_UPLOAD_STACK_CHUNK_UPLOADS);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                for (int i = start; i < end; i++) {
                    TextureUploadService.ResolvedUpload resolved = batch.get(i);
                    facet$recordTextureUpload(commandBuffer, stack, resolved);
                    if (sliceSink != null) {
                        sliceSink.accept(resolved.stagingOffset);
                    }
                    batchBytes += resolved.request.byteCount;
                }
            }
        }
        return batchBytes;
    }

    /**
     * Records one resolved upload into the caller's stack frame: the staging write, then
     * the whole-image or single-level recording. The frame is the caller's because the
     * per-upload push/pop this replaced was the #1683 regression seat; the chunked frame
     * in {@link #facet$recordTextureBatchChunked} is what keeps the batch's stack
     * footprint bounded (q-facet-v040-1331).
     */
    private void facet$recordTextureUpload(VkCommandBuffer commandBuffer, MemoryStack stack,
            TextureUploadService.ResolvedUpload resolved) {
        TextureUploadService.UploadRequest request = resolved.request;
        MemoryUtil.memCopy(request.sourceAddress,
                this.textureStagingAddress + resolved.stagingOffset, request.byteCount);
        if (request.generateMips) {
            facet$recordTextureUploadWhole(commandBuffer, stack, request, resolved.stagingOffset);
        } else {
            facet$recordTextureUploadLevel(commandBuffer, stack, request, resolved.stagingOffset);
        }
    }

    /** The shader stages that may sample a mirrored texture (the texture path's SAMPLING_STAGES). */
    private static final int TEXTURE_SAMPLING_STAGES =
            VK_PIPELINE_STAGE_VERTEX_SHADER_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;

    /**
     * Records one whole-image texture upload into the batch buffer, mirroring
     * {@code VulkanGlTexture.copyToImage}'s level-0 recording exactly - entry barrier over every
     * level with the whole-upload masks, the copy, the blit chain, the tail barrier - except the
     * layout bookkeeping, which stays with the texture: the intermediate layouts the chain passes
     * through are internal to this recording, and the texture records the final state itself.
     */
    private void facet$recordTextureUploadWhole(VkCommandBuffer commandBuffer, MemoryStack stack,
            TextureUploadService.UploadRequest request, long stagingOffset) {
        TextureUploadService.Region region = request.region;
        int levels = request.imageLevels;
        int[] entryMasks = VulkanGlTexture.wholeUploadEntryBarrierMasks(
                request.oldLayout != VK_IMAGE_LAYOUT_UNDEFINED);
        org.lwjgl.vulkan.VkImageMemoryBarrier.Buffer barrier =
                org.lwjgl.vulkan.VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default()
                .srcAccessMask(entryMasks[1])
                .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(request.image);
        barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, levels, 0, 1);
        BackendCallCounters.noteBarrier();
        vkCmdPipelineBarrier(commandBuffer, entryMasks[0], VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);

        org.lwjgl.vulkan.VkBufferImageCopy.Buffer copy = org.lwjgl.vulkan.VkBufferImageCopy.calloc(1, stack);
        copy.get(0).bufferOffset(stagingOffset).bufferRowLength(0).bufferImageHeight(0);
        copy.get(0).imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(region.mipLevel).baseArrayLayer(region.baseLayer).layerCount(region.layerCount);
        copy.get(0).imageOffset().set(region.x, region.y, 0);
        copy.get(0).imageExtent().set(region.width, region.height, 1);
        vkCmdCopyBufferToImage(commandBuffer, this.textureStagingBuffer, request.image,
                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy);

        int levelWidth = region.width;
        int levelHeight = region.height;
        for (int level = 1; level < levels; level++) {
            int nextWidth = Math.max(1, levelWidth / 2);
            int nextHeight = Math.max(1, levelHeight / 2);
            if (level == 1) {
                org.lwjgl.vulkan.VkImageMemoryBarrier.Buffer toSource =
                        org.lwjgl.vulkan.VkImageMemoryBarrier.calloc(1, stack);
                toSource.get(0).sType$Default()
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
                        .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                        .newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                        .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .image(request.image);
                toSource.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, level - 1, 1, 0, 1);
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, toSource);
            }
            org.lwjgl.vulkan.VkImageBlit.Buffer blit = org.lwjgl.vulkan.VkImageBlit.calloc(1, stack);
            blit.get(0).srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level - 1)
                    .baseArrayLayer(0).layerCount(1);
            blit.get(0).srcOffsets().get(0).set(0, 0, 0);
            blit.get(0).srcOffsets().get(1).set(levelWidth, levelHeight, 1);
            blit.get(0).dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(level)
                    .baseArrayLayer(0).layerCount(1);
            blit.get(0).dstOffsets().get(0).set(0, 0, 0);
            blit.get(0).dstOffsets().get(1).set(nextWidth, nextHeight, 1);
            vkCmdBlitImage(commandBuffer, request.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, request.image,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, blit, VK_FILTER_LINEAR);
            org.lwjgl.vulkan.VkImageMemoryBarrier.Buffer toSrc =
                    org.lwjgl.vulkan.VkImageMemoryBarrier.calloc(1, stack);
            toSrc.get(0).sType$Default()
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(request.image);
            toSrc.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, level, 1, 0, 1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, toSrc);
            levelWidth = nextWidth;
            levelHeight = nextHeight;
        }

        barrier.get(0)
                .srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                .oldLayout(levels > 1 ? VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL
                        : VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                .newLayout(request.newLayout);
        BackendCallCounters.noteBarrier();
        vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, TEXTURE_SAMPLING_STAGES, 0, null,
                null, barrier);
    }

    /**
     * Records one single-level texture upload into the batch buffer, mirroring
     * {@code VulkanGlTexture.copyMipLevelToImage}'s recording: the level from its recorded
     * layout to TRANSFER_DST, the copy, and straight back to the sampling layout.
     */
    private void facet$recordTextureUploadLevel(VkCommandBuffer commandBuffer, MemoryStack stack,
            TextureUploadService.UploadRequest request, long stagingOffset) {
        TextureUploadService.Region region = request.region;
        int previous = request.oldLayout;
        org.lwjgl.vulkan.VkImageMemoryBarrier.Buffer barrier =
                org.lwjgl.vulkan.VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default()
                .srcAccessMask(previous == VK_IMAGE_LAYOUT_UNDEFINED ? 0
                        : VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                .oldLayout(previous)
                .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(request.image);
        barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, region.mipLevel, 1, 0, 1);
        BackendCallCounters.noteBarrier();
        vkCmdPipelineBarrier(commandBuffer, TEXTURE_SAMPLING_STAGES | VK_PIPELINE_STAGE_TRANSFER_BIT,
                VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);

        org.lwjgl.vulkan.VkBufferImageCopy.Buffer copy = org.lwjgl.vulkan.VkBufferImageCopy.calloc(1, stack);
        copy.get(0).bufferOffset(stagingOffset).bufferRowLength(0).bufferImageHeight(0);
        copy.get(0).imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                .mipLevel(region.mipLevel).baseArrayLayer(region.baseLayer).layerCount(region.layerCount);
        copy.get(0).imageOffset().set(region.x, region.y, 0);
        copy.get(0).imageExtent().set(region.width, region.height, 1);
        vkCmdCopyBufferToImage(commandBuffer, this.textureStagingBuffer, request.image,
                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy);

        barrier.get(0)
                .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                .newLayout(request.newLayout);
        BackendCallCounters.noteBarrier();
        vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, TEXTURE_SAMPLING_STAGES, 0, null,
                null, barrier);
    }

    /** Set while a texture flush driver runs, so a nested driver call (a poll inside an await) returns instead of recursing. */
    private boolean textureFlushDriving;
    /**
     * Set while a wait-driving texture drain runs: its batches must submit standalone
     * ({@link #facet$submitTextureBatch} reads this), because the drain awaits the stamps it
     * is handed and a frame-riding batch has no stamp until the frame's reclaim.
     */
    private boolean textureDrainActive;

    /**
     * Awaits one texture staging stamp: a timeline value on the timeline path, a batch serial on
     * the fence path (where the deferred await's outcome matrix applies). A five-second bound,
     * the frame path's bound; a timeout names the stall instead of proceeding against work the
     * queue may still be reading.
     */
    private void facet$awaitTextureStamp(long stamp) {
        long waitStarted = System.nanoTime();
        try {
            if (this.frameTimeline != null) {
                if (!this.frameTimeline.awaitValue(stamp, 5_000_000_000L)) {
                    throw new IllegalStateException("texture upload flush blocked on timeline value " + stamp
                            + " for 5s; the device did not confirm it");
                }
                return;
            }
            facet$awaitDeferredSubmit(stamp, "texture upload flush");
        } finally {
            facet$recordTextureStampWait(waitStarted);
        }
    }

    /**
     * Adds one texture staging stamp wait's duration to the UP-1 counters. Recorded on every exit, timeouts
     * included: a wait that never confirmed is still time the render thread spent waiting, which is the cost
     * these counters exist to name. Deliberately separate from
     * {@link #facet$recordBootstrapFenceWait(long)}: that one measures the bootstrap one-copy path, and folding
     * the two together is what made the older upload-wait windows unable to speak about this seat.
     */
    private void facet$recordTextureStampWait(long startedNanos) {
        long millis = (System.nanoTime() - startedNanos) / 1_000_000L;
        this.textureStampWaits++;
        this.textureStampWaitMillis += millis;
        if (millis > this.textureStampWaitWorstMillis) {
            this.textureStampWaitWorstMillis = millis;
        }
    }

    /**
     * The gated texture flush driver: submit what the budget gate allows, and drive an
     * IMMEDIATE-class block (staging space held by in-flight batches) by awaiting the oldest
     * in-flight stamp and flushing again, as the service's flush contract prescribes. Called at
     * the texture call sites and from the deferred poll's tail; re-entrant calls return.
     */
    public void facet$flushTextureUploads() {
        facet$flushTextureUploads(this::facet$textureUploadMayIssue);
    }

    /** {@link #facet$flushTextureUploads()} under another gate. */
    private synchronized void facet$flushTextureUploads(TextureUploadService.DeferralGate gate) {
        TextureUploadService service = this.textureUploadService;
        if (service == null || this.textureFlushDriving) {
            return;
        }
        this.textureFlushDriving = true;
        try {
            TextureUploadService.FlushResult result = service.flush(facet$textureUploadCompletedValue(),
                    this::facet$submitTextureBatch, gate);
            int guard = 0;
            while (result.blockedOnValue() > 0L && guard++ < 64) {
                facet$awaitTextureStamp(result.blockedOnValue());
                result = service.flush(facet$textureUploadCompletedValue(),
                        this::facet$submitTextureBatch, gate);
            }
        } finally {
            this.textureFlushDriving = false;
        }
    }

    /**
     * Wait-drives the texture queue, ungated, until {@code drained} holds: flush, and whenever
     * the queue is stuck behind in-flight staging slices, await the oldest stamp and flush
     * again. The correctness seats (image destroy/recreate, the patch paths, the synchronous
     * upload call sites) use this; a stall the awaits cannot clear names itself.
     */
    private void facet$drainTextureUploads(java.util.function.BooleanSupplier drained) {
        TextureUploadService service = this.textureUploadService;
        if (service == null || this.textureFlushDriving) {
            return;
        }
        this.textureFlushDriving = true;
        this.textureDrainActive = true;
        try {
            while (!drained.getAsBoolean()) {
                TextureUploadService.FlushResult result = service.flush(facet$textureUploadCompletedValue(),
                        this::facet$submitTextureBatch, null);
                if (drained.getAsBoolean()) {
                    break;
                }
                long oldest = service.stagingPool().oldestInFlightValue();
                if (oldest > 0L) {
                    facet$awaitTextureStamp(oldest);
                } else if (result.blockedOnValue() > 0L) {
                    facet$awaitTextureStamp(result.blockedOnValue());
                } else if (service.stagingPool().hasFrameRiding()) {
                    // Coalesced standalone texture batches (facet$submitDeferredTexture) and
                    // already-submitted frame entries also mark their slices FRAME_RIDING until
                    // reclaim resolves them. Flush any pending batched texture submits and
                    // reclaim the oldest deferred entry holding texture slices before yielding
                    // to a genuinely open frame recording (#1560).
                    if (facet$reclaimOneDeferredTextureSubmit()) {
                        continue;
                    }
                    // The only remaining space-holder is a batch riding the currently-open frame:
                    // its slices resolve at the frame's reclaim, which this thread cannot await -
                    // the frame submits when the recording this drain is nested in unwinds to its
                    // boundary. Waiting here would deadlock against that boundary, so the drain
                    // yields to it.
                    return;
                } else {
                    throw new IllegalStateException("texture upload drain made no progress: "
                            + service.pendingRequests() + " request(s) queued, nothing in flight");
                }
            }
        } finally {
            this.textureFlushDriving = false;
            this.textureDrainActive = false;
        }
    }

    /**
     * Flushes any unsubmitted batched texture submits and reclaims the oldest outstanding
     * deferred submission that holds texture staging slices (either a coalesced standalone
     * texture batch from {@link #facet$submitDeferredTexture} or an already-submitted frame
     * entry carrying prelude texture slices). Returns {@code true} when at least one such
     * entry was reclaimed (resolving its {@code FRAME_RIDING} slices for retirement), or
     * {@code false} when no pending or submitted deferred entry holds texture staging slices
     * (meaning any remaining {@code FRAME_RIDING} slices belong to the currently-open frame
     * command buffer and cannot be awaited without deadlocking).
     */
    private synchronized boolean facet$reclaimOneDeferredTextureSubmit() {
        int before = facet$countDeferredTextureSubmits();
        if (before == 0) {
            return false;
        }
        if (facet$hasPendingTextureBatchedSubmit()) {
            facet$flushBatchedSubmits(FlushSubmitCaller.TEXTURE_STANDALONE);
        }
        facet$pollDeferredSubmits();
        if (facet$countDeferredTextureSubmits() < before) {
            return true;
        }
        for (DeferredSubmit entry : this.deferredSubmits) {
            if (entry.textureStagingSlices != null) {
                facet$awaitDeferredEntry(entry, "texture upload drain");
                return true;
            }
        }
        return false;
    }

    private int facet$countDeferredTextureSubmits() {
        int count = 0;
        for (DeferredSubmit entry : this.deferredSubmits) {
            if (entry.textureStagingSlices != null) {
                count++;
            }
        }
        return count;
    }

    private boolean facet$hasPendingTextureBatchedSubmit() {
        for (int i = 0, n = this.pendingBatchedSubmits.size(); i < n; i++) {
            if (this.pendingBatchedSubmits.get(i).textureStagingSlices != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Issues every queued texture upload, without waiting for the GPU to finish any of them. For a caller whose next
     * commands only have to run after those uploads: the queue keeps submission order, so issuing them first is
     * enough. It still waits when a queued upload needs staging space that uploads in flight hold.
     */
    public void facet$issueQueuedTextureUploads() {
        synchronized (this) {
            TextureUploadService service = this.textureUploadService;
            if (service != null) {
                facet$drainTextureUploads(service::allIssued);
            }
        }
    }

    /** Drains the texture queue completely: nothing queued and no staging slice in flight. */
    public void facet$drainTextureUploads() {
        synchronized (this) {
        TextureUploadService service = this.textureUploadService;
        if (service == null) {
            return;
        }
        facet$drainTextureUploads(() -> service.allIssued()
                && !service.stagingPool().hasOutstanding());
            }
    }

    /**
     * Enqueues one texture upload (window record section 3-5, as amended by audit U1,
     * 2026-12-09): the gated flush runs first; when the budget gate or staging space leaves
     * this request queued, it STAYS queued and the budget path issues it later - the
     * frame-head prelude flush records it ahead of that frame's draws, and the deferred
     * poll's tail drives the gated flush between frames. The previous form wait-drove the
     * queue ungated until this request issued, which converted every budget deferral into
     * a same-frame burst (plus a stamp await when staging was stuck), so the budget never
     * actually smoothed anything on this path.
     * <p>
     * Two things made the old drain look necessary, and both are covered without it. The
     * source buffer's lifetime: a still-queued request's bytes are snapshotted into a
     * service-owned copy ({@link TextureUploadService#snapshotQueuedSource}), so the
     * caller may reuse or release its buffer as soon as this returns. The layout
     * bookkeeping: the texture side commits the post-upload layout at enqueue, which is
     * sound while the batch's barrier is recorded before the image's next sampling - the
     * prelude/poll drives above run before any later frame submits, and every seat that
     * retires or recreates the image (destroy/recreate, the patch paths) still drains the
     * queue first through {@link #facet$drainTextureUploads()}. A snapshot allocation
     * failure is named rather than silently reviving the ungated drain: without the copy
     * the deferral would read a buffer the caller no longer owns.
     */
    public void facet$enqueueTextureUpload(TextureUploadService.UploadRequest request) {
        synchronized (this) {
        TextureUploadService service = facet$textureUploadService();
        service.enqueue(request);
        facet$flushTextureUploads();
        if (service.isQueued(request) && !service.snapshotQueuedSource(request)) {
            throw new IllegalStateException("texture upload of " + request.byteCount
                    + " bytes stayed queued behind the upload budget but its source bytes"
                    + " could not be snapshotted; refusing to defer against a caller-owned"
                    + " source buffer");
        }
            }
    }

    /**
     * Issues the queued uploads of an image that is about to be drawn, whatever the budget says.
     * <p>
     * The budget may hold a picture back while nobody looks at it. Drawn before its upload, the image shows whatever
     * its memory held before: on an integrated GPU, whose budget the menu's pictures do not fit, the first menu frame
     * was the loading screen smeared over the panorama with blank buttons. Called where a descriptor is written, so a
     * draw whose descriptor is cached pays nothing.
     */
    void facet$issueTextureUploadsFor(long image) {
        TextureUploadService service = this.textureUploadService;
        if (service == null || service.pendingRequests() == 0) {
            return;
        }
        TextureUploadService.UploadRequest last = service.lastQueuedFor(image);
        if (last == null) {
            return;
        }
        facet$flushTextureUploads(TextureUploadService.throughRequest(last, this::facet$textureUploadMayIssue));
        if (service.isQueued(last)) {
            // No staging space left for it: the drain waits for the space, as every synchronous seat does.
            facet$drainTextureUploads(() -> !service.isQueued(last));
        }
    }

    /** Destroys the shared texture staging backing; the slab allocation dies with its pool. */
    private void destroyTextureStagingBacking() {
        if (this.textureUploadService != null) {
            // Uploads still queued at teardown are abandoned with the service; their
            // deferred source snapshots have no submitter left to release them.
            this.textureUploadService.releaseQueuedSnapshots();
        }
        if (this.textureStagingBuffer != VK_NULL_HANDLE) {
            vkDestroyBuffer(this.device, this.textureStagingBuffer, null);
            this.textureStagingBuffer = VK_NULL_HANDLE;
        }
        this.textureStagingAddress = 0L;
        this.textureUploadService = null;
    }

    /**
     * The video settings screen's upload budget override, in bytes (0 = unlimited), or null
     * when the setting is on AUTO. Set through {@link #setUploadBudgetOverrideBytes(Long)};
     * read when an upload budget ledger is created, so a change applies when the engine
     * next creates its context.
     */
    private static volatile Long uploadBudgetOverrideBytes;

    public static void setUploadBudgetOverrideBytes(Long bytes) {
        uploadBudgetOverrideBytes = bytes;
    }

    public static Long uploadBudgetOverrideBytes() {
        return uploadBudgetOverrideBytes;
    }

    /**
     * {@return the frame upload byte budget for a device type}: the design's defaults (integrated
     * 4 MiB, anything else 16 MiB), unless {@code -Dfacet.vulkan.uploadBudgetMiB} or the
     * settings screen's override overrides them (0 = unlimited, the A/B escape).
     * The property is consulted first while it is named; the setting speaks otherwise.
     */
    private static long facet$uploadBudgetBytes(int deviceType) {
        // The property is the A/B escape a leg launches with: while it is named, it
        // keeps the last word over the settings value pushed at startup.
        Long overrideMiB = org.soutalab.facet.core.FacetDebugFlags.probeLong("facet.vulkan.uploadBudgetMiB");
        if (overrideMiB != null) {
            return overrideMiB.longValue() <= 0L ? 0L : overrideMiB.longValue() << 20;
        }
        Long settingsOverride = uploadBudgetOverrideBytes;
        if (settingsOverride != null) {
            return settingsOverride.longValue();
        }
        return deviceType == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU
                ? UploadBudgetLedger.DEFAULT_INTEGRATED_BUDGET_BYTES
                : UploadBudgetLedger.DEFAULT_DISCRETE_BUDGET_BYTES;
    }

    /**
     * Supplies the exact frame key for the budget window (layer 2): the coordinator's
     * {@code uploadBudgetWindowSerial}, advanced once per frame at the swap-point boundary flush.
     * It is deliberately not the terrain backend's {@code frameId} (issue #955): that counter
     * advances only at the world snapshot boundary, so keying the window by it left the key at 0
     * through loading and the start screen, the window never rolled, and deferrable texture
     * uploads past the first window's budget starved permanently. Called at the frame's own flush
     * points in {@code FrameCoordinator}. A flush outside any frame (the settle paths) takes the
     * last supplied key: it belongs to no frame by definition, and attributing it to the most
     * recent one is the same lateness layer 1 had, never worse.
     * <p>
     * The serial is monotonic for the coordinator's lifetime; the ledger reads a changed key as
     * a fresh window, which is the correct attribution for each presented frame.
     */
    void facet$supplyUploadBudgetFrameKey(long frameKey) {
        this.uploadBudgetFrameKey = frameKey;
        this.uploadBudgetFrameKeySupplied = true;
    }

    /**
     * {@return the budget window key for a flush happening now}: the supplied exact frame key once
     * one has been supplied (layer 2). Before the first supply - startup flushes ahead of the first
     * {@code setupTerrain} - the layer-1 derivation stands: the timeline's last allocated value, so
     * flushes between two batch submissions share one window, or the flush count without a timeline
     * (pre-Stage-2 paths).
     */
    long facet$uploadBudgetWindowKey() {
        if (this.uploadBudgetFrameKeySupplied) {
            return this.uploadBudgetFrameKey;
        }
        return this.frameTimeline != null ? this.frameTimeline.lastAllocatedValue() : this.uploadFlushes;
    }

    /**
     * {@return the bytes the budget window belonging to {@code frameKey} has carried so far}, or 0
     * when that window has not opened yet. The ledger only exposes its current window, so this reads
     * it through {@link #uploadBudgetFlushedKey}: a key that is not the last flushed key names a
     * window with nothing in it.
     */
    long facet$uploadBudgetWindowBytes(long frameKey) {
        return frameKey == this.uploadBudgetFlushedKey ? facet$uploadBudget().windowBytes() : 0L;
    }

    /**
     * Context generations across the process: {@link #create(String)} takes the next value for each context it
     * makes (item 529, instrument I6). The crash breadcrumb ring is static and outlives a renderer reload, so
     * the records a context leaves carry its generation - without it, a reload's new context would read the old
     * one's operations as its own.
     */
    private static final java.util.concurrent.atomic.AtomicLong CONTEXT_GENERATIONS =
            new java.util.concurrent.atomic.AtomicLong();
    /** This context's generation, from {@link #CONTEXT_GENERATIONS}; 0 until {@link #create(String)} assigns it. */
    private long generation;

    /**
     * Monotonic generation bumped whenever a {@code VkImageView} or {@code VkSampler}
     * that may be referenced by a cached descriptor set is retired or destroyed (audit X8).
     */
    private final java.util.concurrent.atomic.AtomicLong imageViewRetireGeneration =
            new java.util.concurrent.atomic.AtomicLong();

    /** Returns the monotonic image-view / sampler retirement generation for this context. */
    public long imageViewRetireGeneration() {
        return this.imageViewRetireGeneration.get();
    }

    /** Records that a {@code VkImageView} or {@code VkSampler} on this context has been retired or destroyed. */
    public void noteImageViewRetired() {
        this.imageViewRetireGeneration.incrementAndGet();
        this.unattributedRetireSerial = this.viewRetireSerial.incrementAndGet();
    }

    // -- handle-carrying retirement records (H3, NEON-FINALFORM 問4-H3) ------------
    // The generation above answers "did anything retire"; the compiled pack
    // graph needs the narrower question "did a view a live variant names
    // retire", so retirements that know their handle record it here under a
    // serial. The pack executor is the only drainer (one live executor per
    // context): it drains with a watermark serial, and records at or below
    // the watermark are pruned by the drain. A retirement recorded without
    // a handle stays visible through unattributedRetireSerial and degrades
    // the executor's check to the conservative full drop, so correctness
    // never depends on every site carrying its handle.

    /** Serial of the most recent recorded retirement; also the drain currency. */
    private final java.util.concurrent.atomic.AtomicLong viewRetireSerial =
            new java.util.concurrent.atomic.AtomicLong();
    /** Retired view/sampler handle -> the serial it retired at. */
    private final java.util.concurrent.ConcurrentHashMap<Long, Long> retiredViewSerials =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** Serial of the most recent retirement recorded without a handle, or -1. */
    private volatile long unattributedRetireSerial = -1L;
    /**
     * Cap on {@link #retiredViewSerials} records. The pack executor is the
     * only drainer, so with no pack executor live (a shader-off session)
     * nothing prunes the map and it would grow for the whole session.
     */
    private static final int RETIRED_VIEW_RECORD_CAP = 4096;

    /**
     * Records the retirement of one specific {@code VkImageView} or
     * {@code VkSampler} handle (H3). A zero handle degrades to the
     * unattributed form. At the record cap the accumulated records are
     * dropped and the window is marked unattributed instead, so the next
     * drain stays conservative (full drop) rather than precise;
     * correctness never depends on the records surviving.
     */
    public void noteImageViewRetired(long handle) {
        this.imageViewRetireGeneration.incrementAndGet();
        if (handle != 0L) {
            if (this.retiredViewSerials.size() >= RETIRED_VIEW_RECORD_CAP
                    && !this.retiredViewSerials.containsKey(handle)) {
                this.retiredViewSerials.clear();
                this.unattributedRetireSerial = this.viewRetireSerial.incrementAndGet();
            }
            this.retiredViewSerials.put(handle, this.viewRetireSerial.incrementAndGet());
        } else {
            this.unattributedRetireSerial = this.viewRetireSerial.incrementAndGet();
        }
    }

    /**
     * One retirement drain (H3): the handles retired in the window, whether
     * an unattributed retirement landed in it, and the watermark the
     * drainer must pass to the next drain.
     */
    public record RetiredViews(long[] handles, boolean unattributed, long watermark) {
    }

    /**
     * Reusable drain target for {@link #drainRetiredViewsInto}: a grow-only
     * handle scratch plus the drain's scalar results, so the once-per-frame
     * production drain allocates nothing. The handles are valid only in
     * {@code [0, count)} and only until the next drain into the same target:
     * the single production drainer ({@code PackFrameExecutor.checkGraphRetirements})
     * reads them synchronously inside its one call and retains nothing, and
     * nothing it calls re-enters the drain, so the scratch never aliases
     * across drains.
     */
    public static final class RetiredViewsDrain {
        private long[] handles = new long[8];
        private int count;
        private boolean unattributed;
        private long watermark;

        public int count() {
            return this.count;
        }

        public long handleAt(int index) {
            return this.handles[index];
        }

        public boolean unattributed() {
            return this.unattributed;
        }

        public long watermark() {
            return this.watermark;
        }

        private void reset(long sinceSerial) {
            this.count = 0;
            this.unattributed = false;
            this.watermark = sinceSerial;
        }

        private void add(long handle) {
            if (this.count == this.handles.length) {
                this.handles = java.util.Arrays.copyOf(this.handles, this.handles.length * 2);
            }
            this.handles[this.count++] = handle;
        }
    }

    /**
     * Drains the retirements recorded after {@code sinceSerial}: returns
     * their handles and advances the watermark only over records this
     * drain actually observed, so a record can never be skipped unseen.
     * Records at or below {@code sinceSerial} are pruned - the single
     * drainer has consumed them, and a retirement can only endanger
     * variants built before it, all of which predate the drain. Recording
     * and draining both run on the render thread, as every retirement
     * site and the pack executor do.
     */
    public RetiredViews drainRetiredViews(long sinceSerial) {
        RetiredViewsDrain drain = new RetiredViewsDrain();
        drainRetiredViewsInto(drain, sinceSerial);
        long[] handles = java.util.Arrays.copyOf(drain.handles, drain.count);
        return new RetiredViews(handles, drain.unattributed, drain.watermark);
    }

    /**
     * The allocation-free form of {@link #drainRetiredViews} for the
     * once-per-frame production drainer: fills {@code out} (reset first)
     * instead of allocating a list, a boxed handle per record, an exact-size
     * array and the result record on every call. The drain semantics are
     * identical: the watermark advances only over records this drain
     * observed, and records at or below {@code sinceSerial} are pruned.
     */
    public void drainRetiredViewsInto(RetiredViewsDrain out, long sinceSerial) {
        out.reset(sinceSerial);
        for (java.util.Map.Entry<Long, Long> entry : this.retiredViewSerials.entrySet()) {
            long serial = entry.getValue();
            if (serial > sinceSerial) {
                out.add(entry.getKey().longValue());
                if (serial > out.watermark) {
                    out.watermark = serial;
                }
            } else {
                this.retiredViewSerials.remove(entry.getKey(), serial);
            }
        }
        if (this.unattributedRetireSerial > sinceSerial) {
            out.unattributed = true;
            if (this.unattributedRetireSerial > out.watermark) {
                out.watermark = this.unattributedRetireSerial;
            }
        }
    }

    /**
     * The most recent device-loss report in this process, in the form {@link #facet$deviceCreationFailure}
     * quotes (item 529, candidate (a)). Static because the reader is a <em>successor</em> context: after a
     * loss, a renderer reload creates a new context whose {@code vkCreateDevice} refusal is the downstream
     * of the loss the old context reported, and the two records used to live in different files. Written
     * only by {@link #facet$lostDevice(String)}, the one funnel every reported loss passes through, so a
     * loss nobody reported is never claimed here.
     */
    private static volatile String lastDeviceLossReport;

    private VulkanContext() {
    }

    /**
     * Reports whether the LWJGL Vulkan bindings and a Vulkan 1.2 (or newer) loader are present.
     * <p>
     * This is deliberately cheap and never throws: a missing binding class, a missing native loader and a too old
     * loader all report {@code false}. It does not look for a matching physical device, because that needs an
     * instance; {@link #create(String)} does that and reports the reason when it fails.
     */
    public static boolean isAvailable() {
        return availabilityProblem() == null;
    }

    /**
     * Returns null when the Vulkan loader supports at least 1.3, or a bounded,
     * actionable diagnostic. This deliberately does not create a Vulkan instance.
     * A missing Java binding and a broken native loader must not produce the same
     * misleading "bindings unavailable on classpath" error.
     */
    public static String availabilityProblem() {
        try {
            int version = VK.getInstanceVersionSupported();
            if (version >= org.lwjgl.vulkan.VK13.VK_API_VERSION_1_3) {
                return null;
            }
            return "Vulkan loader API " + ((version >>> 22) & 0x7f) + "."
                    + ((version >>> 12) & 0x3ff) + " is below the required Vulkan 1.3";
        } catch (NoClassDefFoundError error) {
            return "LWJGL Vulkan Java binding class missing: " + error;
        } catch (RuntimeException | LinkageError error) {
            return "Vulkan loader/binding initialization failed: " + error.getClass().getName()
                    + (error.getMessage() == null ? "" : ": " + error.getMessage());
        }
    }

    /**
     * Creates the Vulkan instance, picks the physical device and creates the logical device, the queue and the command
     * pool. Render thread only. There is no OpenGL context to match against, so the device is selected by the
     * renderer's own requirements (device type, API version, queue families) rather than by a GL UUID.
     *
     * @param applicationName application name reported to the driver; must not be null or empty
     * @throws IllegalStateException when Vulkan is unusable: no bindings or loader, a loader older than 1.2, no
     *                               suitable physical device, missing
     *                               {@code VK_KHR_external_memory_fd}/{@code VK_KHR_external_semaphore_fd}, no
     *                               graphics+transfer queue family, or a failed object creation
     */
    public static VulkanContext create(String applicationName) {
        if (applicationName == null || applicationName.isEmpty()) {
            throw new IllegalArgumentException("applicationName must not be null or empty");
        }
        requireLoader();
        GlDeviceIdentity openGl = inspectOpenGl();
        if (openGl != null && openGl.deviceUuids.isEmpty()) {
            throw new IllegalStateException("The current OpenGL context does not expose device UUIDs"
                    + " (GL_EXT_memory_object is missing), so no Vulkan device can be matched to the GL GPU.");
        }
        if (openGl == null) {
            // No identity at all: there is nothing to match and no interop to set up. This is the no-bridge configuration, and
            // it must fail with a reason rather than with a NullPointerException - which is exactly what it did when the flag
            // that exercises this path was left in the run script for two rounds.
            System.out.println("[Facet] proceeding with no OpenGL identity: no device matching and no interop bridge");
        }
        VulkanContext context = new VulkanContext();
        context.generation = CONTEXT_GENERATIONS.incrementAndGet();
        try {
            context.initialize(applicationName, openGl);
        } catch (RuntimeException | LinkageError error) {
            // Never leave half a device behind: a failed create() must be as if it had never been called.
            context.delete();
            if (error instanceof IllegalStateException) {
                throw (IllegalStateException) error;
            }
            throw new IllegalStateException("Vulkan device creation failed: " + describe(error), error);
        }
        return context;
    }

    /**
     * {@return whether the logical device was created with this extension}.
     * <p>
     * The swapchain functions are device extensions: enabling the surface extension on the instance without this is
     * what made the first probes fail inside LWJGL's function-pointer check.
     */
    public boolean hasDeviceExtension(String name) {
        if (name == null || this.device == null || this.physicalDevice == null) {
            return false;
        }
        return facet$cachedDeviceExtensions().contains(name);
    }

    /** {@return whether the physical device offers this extension}, enabled or not; false when it cannot be asked. */
    private boolean facet$deviceOffers(String name) {
        if (name == null || this.physicalDevice == null) {
            return false;
        }
        try {
            return facet$cachedDeviceExtensions().contains(name);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private java.util.Set<String> facet$cachedDeviceExtensions() {
        java.util.Set<String> cached = this.cachedDeviceExtensionNames;
        if (cached != null) {
            return cached;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            cached = deviceExtensionNames(stack, this.physicalDevice);
            this.cachedDeviceExtensionNames = cached;
            return cached;
        }
    }

    /**
     * {@return whether the instance was created with this extension}.
     * <p>
     * Surface extensions such as {@code VK_KHR_wayland_surface} are instance extensions, so the swapchain asks here
     * rather than guessing from the platform name.
     */
    public boolean hasInstanceExtension(String name) {
        return name != null && this.instance != null && this.enabledInstanceExtensions.contains(name);
    }

    /** The Vulkan instance that owns the device. */
    public VkInstance instance() {
        return this.instance;
    }

    /** The physical device matched to the GL GPU. */
    public VkPhysicalDevice physicalDevice() {
        return this.physicalDevice;
    }

    /** The logical device. */
    public VkDevice device() {
        return this.device;
    }

    /** The single queue taken from the graphics+transfer family. */
    public VkQueue queue() {
        return this.queue;
    }

    /** {@return the guard every use of {@link #queue()} goes through}. */
    public org.soutalab.facet.vulkan.hal.QueueAccess queueAccess() {
        return this.queueAccess;
    }

    /** {@return this context's present engine}: the owner of the swapchain lending contract (lanechat #8830). */
    public PresentEngine presentEngine() {
        return this.presentEngine;
    }

    /**
     * {@return the format the frame colour image is allocated in} (Stage 1 BGRA ignition, R1 revised; see
     * {@link SwapchainCreateArguments#frameColorFormat} for the rule and the rejected mutable-format
     * alternative). While no generation exists and direct present is on, the answer is provisional - the
     * classic format, not latched - because a surface that appears later may still be followed; the frame
     * target's creation is the point that makes the answer final (see
     * {@link #facet$noteFrameColorFormat}).
     */
    public int facet$frameColorFormat() {
        if (this.frameColorFormat != 0) {
            return this.frameColorFormat;
        }
        int adopted = this.presentEngine == null ? SwapchainCreateArguments.FORMAT_UNDEFINED
                : this.presentEngine.swapchainFormat();
        // Direct present is the only present form (the Stage 1 path; its opt-out property was
        // removed in stage 8), so the decision is always made in the direct shape.
        int decided = SwapchainCreateArguments.frameColorFormat(adopted, true,
                VulkanColorFormat.usable(this.physicalDevice,
                        RenderTargetRegistry.TargetFormatClass.BGRA8_UNORM));
        if (adopted != SwapchainCreateArguments.FORMAT_UNDEFINED) {
            facet$latchFrameColorFormat(decided);
        } else {
            this.provisionalFrameColorFormat = decided;
        }
        return decided;
    }

    /**
     * Fixes the frame colour decision for this context's lifetime. When a provisional answer
     * differing from the latched one was handed out earlier, the decision has moved, and the move
     * is printed once, at the moment it happens: a leg reads the line together with the
     * per-generation swapchain describe lines to establish which format the session latched and
     * whether a provisional window existed at all. A session that latches the classic format has
     * no move and prints no line.
     */
    private void facet$latchFrameColorFormat(int decided) {
        int provisional = this.provisionalFrameColorFormat;
        this.frameColorFormat = decided;
        if (provisional != 0 && provisional != decided) {
            System.out.println("[Facet] FACET_FRAME_FORMAT_MOVED provisional=" + provisional
                    + " latched=" + decided);
        }
    }

    /** {@return the frame colour format as a format class}: the vocabulary the pair resolution pins to. */
    public RenderTargetRegistry.TargetFormatClass facet$frameFormatClass() {
        return facet$frameColorFormat() == SwapchainCreateArguments.FORMAT_B8G8R8A8_UNORM
                ? RenderTargetRegistry.TargetFormatClass.BGRA8_UNORM
                : RenderTargetRegistry.TargetFormatClass.RGBA8_UNORM;
    }

    /**
     * Notes the format a frame target was actually created in, fixing the decision for this context's
     * lifetime. The target computes its format from {@link #facet$frameColorFormat()} after the present
     * path has had its chance to create a generation, so the noted value is the informed one in every
     * realistic flow; when swapchain creation failed at that moment the noted value is the classic format
     * and the session presents composed even if a BGRA generation appears later - the safe degradation,
     * recorded here rather than discovered from a mismatched framebuffer.
     */
    public void facet$noteFrameColorFormat(int format) {
        if (this.frameColorFormat == 0) {
            facet$latchFrameColorFormat(format);
        }
    }

    /** Index of the queue family the queue was taken from. */
    public int queueFamilyIndex() {
        return this.queueFamilyIndex;
    }

    /**
     * Index of the compute queue family. Equals {@link #queueFamilyIndex()} when the device runs on
     * the single-queue fallback path (UHD 630, HD 620, Mali r49p1, or disabled by probe flag).
     */
    public int computeQueueFamilyIndex() {
        return this.computeQueueFamilyIndex >= 0 ? this.computeQueueFamilyIndex : this.queueFamilyIndex;
    }

    /** {@return whether a dedicated async compute queue is active on this device}. */
    public boolean hasDedicatedComputeQueue() {
        return this.asyncComputeQueue != null;
    }

    /** {@return the dedicated async compute queue, or {@code null} on single-queue fallback devices}. */
    public org.soutalab.facet.vulkan.hal.AsyncComputeQueue asyncComputeQueue() {
        return this.asyncComputeQueue;
    }

    /**
     * Registers a cross-queue timeline semaphore wait to be attached to the next graphics batch flush
     * ({@link #facet$flushBatchedSubmits()}). Coalesces repeated waits on the same semaphore by taking
     * the maximum value and OR-ing the destination stage masks.
     */
    public void facet$addGraphicsTimelineWait(long semaphore, long value, int dstStageMask) {
        if (semaphore == VK_NULL_HANDLE || value <= 0L) {
            return;
        }
        if (this.pendingGraphicsWaitTimelineSemaphore == VK_NULL_HANDLE) {
            this.pendingGraphicsWaitTimelineSemaphore = semaphore;
            this.pendingGraphicsWaitTimelineValue = value;
            this.pendingGraphicsWaitTimelineStageMask = dstStageMask;
        } else if (this.pendingGraphicsWaitTimelineSemaphore == semaphore) {
            if (value > this.pendingGraphicsWaitTimelineValue) {
                this.pendingGraphicsWaitTimelineValue = value;
            }
            this.pendingGraphicsWaitTimelineStageMask |= dstStageMask;
        } else {
            // Different timeline semaphore while one is already pending: flush the current batch first
            // so each batch carries at most one cross-queue timeline wait cleanly.
            facet$flushBatchedSubmits();
            this.pendingGraphicsWaitTimelineSemaphore = semaphore;
            this.pendingGraphicsWaitTimelineValue = value;
            this.pendingGraphicsWaitTimelineStageMask = dstStageMask;
        }
    }

    /** {@return the matched device's VkPhysicalDeviceType, or -1 before selection} */
    public int deviceType() {
        return this.deviceType;
    }

    /** {@return the device's 2D image dimension limit (16384 when it has not been queried)}. */
    public int maxImageDimension2D() {
        return this.maxImageDimension2D > 0 ? this.maxImageDimension2D : 16384;
    }

    /** Driver-reported name of the matched device, for diagnostics. */
    public String deviceName() {
        return this.deviceName;
    }

    /** Lower-case hex form of the matched device UUID, the same form GL reports. */
    public String deviceUuid() {
        return this.deviceUuid;
    }

    /**
     * Allocates a command buffer from the context's pool and starts recording it with
     * {@code VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT}.
     * <p>
     * Any thread: each records from a pool of its own ({@link CommandLane}), and the buffer must be ended, submitted
     * or abandoned on the thread that began it. Every buffer returned here must be handed to
     * {@link #endCommands(VkCommandBuffer)}; this is the bootstrap submit path, not a reusable frame command buffer.
     */
    public VkCommandBuffer beginCommands() {
        synchronized (this) {
        requireUsable();
        CommandLane lane = facet$commandLane();
        // Loading a large atlas can submit thousands of texture patches without presenting a frame. Frame-boundary
        // polling therefore cannot bound the number of command buffers (and their driver-side state) retained here.
        // First reclaim completed submissions; if the queue is still full, wait for its oldest submission before
        // allocating another buffer. The wait also flushes an unarmed batched submission before inspecting its fence.
        if (lane.idle.isEmpty() && this.deferredSubmitsOutstanding >= MAX_DEFERRED_COMMAND_BUFFERS) {
            facet$pollDeferredSubmits();
            if (lane.idle.isEmpty() && this.deferredSubmitsOutstanding >= MAX_DEFERRED_COMMAND_BUFFERS) {
                facet$awaitOldestDeferredSubmit("command buffer pressure");
                facet$pollDeferredSubmits();
            }
        }
        // The driver may hand back a command buffer whose memory a previous submission is still reading, so the
        // queue is drained before a new one is allocated. Validation flags the alternative as a pending-state
        // reuse, and a half-rewritten command stream is exactly the kind of fault that makes a shader read the
        // wrong data. This is deliberately bootstrap quality; a real frame uses a small pool of buffers and fences.
        // BH-27: this used to drain the whole queue before allocating a command buffer, because a previous
        // submission might still be reading one. That is no longer needed: every buffer on this path is freed only
        // after its own submission's fence has signalled (endCommands), and the pool is never reset, so a new
        // allocation cannot disturb a buffer in flight. The queue-wide wait is gone; bootstrapQueueWaits now counts
        // only the waits that remain (shutdown and rebuild paths).
        VkCommandBuffer commandBuffer;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            commandBuffer = lane.idle.pollLast();
            if (commandBuffer == null) {
                VkCommandBufferAllocateInfo allocate = VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                        .commandPool(lane.pool)
                        .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                        .commandBufferCount(1);
                PointerBuffer handle = stack.mallocPointer(1);
                check(vkAllocateCommandBuffers(this.device, allocate, handle), "vkAllocateCommandBuffers");
                commandBuffer = new LaneCommandBuffer(handle.get(0), this.device, lane);
                commandBufferAllocations++;
            } else {
                commandBufferReuses++;
            }
            VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            int result = vkBeginCommandBuffer(commandBuffer, begin);
            if (result != VK_SUCCESS) {
                // The buffer is already allocated, so it must be freed before the failure is reported.
                vkFreeCommandBuffers(this.device, lane.pool, commandBuffer);
                check(result, "vkBeginCommandBuffer");
            }
        }
        // A one-shot recording joins the same layout discipline as a frame recording (audit N05): a shared
        // image's transition noted into this buffer stays pending until the submission carrying it is accepted -
        // endCommands commits after its submit, and a deferred buffer is committed when its batch flush submits
        // it. Without the token, noteForeignTransition's unbound fallback promoted a merely recorded layout to
        // fact at record time, and a pair operation running on a one-shot buffer (a chain-pair bootstrap clear,
        // a texture copy) could declare a shared depth image attached while it still sat in the read layout -
        // the pack terrain route's VUID-vkCmdDraw-None-09600, where the same shared depth alternates between
        // the frame recording and one-shot buffers several times a frame.
        VulkanGlTexture.beginLayoutRecording(commandBuffer);
        return commandBuffer;
            }
    }

    /**
     * One thread's command pool and the buffers of it whose submission has completed, kept for the next
     * {@link #beginCommands()} on that thread instead of freed.
     * <p>
     * Vulkan lets one thread at a time use a pool, and recording into any of its buffers is such a use. The client
     * thread and the full-frame worker both record one-shot commands, and from one shared pool they corrupted the
     * driver's memory; the crash came later, in whatever call met the damage.
     * <p>
     * Every one-shot recording used to allocate a buffer and free it after its fence. Measured on Enigmatica 2 Expert's
     * loading screen (AMD RX 6400, RADV): {@code vkAllocateCommandBuffers} was the largest single item on the client
     * thread, because thousands of texture uploads each paid a fresh driver-side command buffer. The pool carries
     * {@code RESET_COMMAND_BUFFER_BIT}, so {@code vkBeginCommandBuffer} resets a recycled buffer implicitly; a buffer only
     * enters {@link #idle} once nothing can still execute it. The list is guarded by the context's lock, since either
     * thread may confirm the other's submission.
     */
    private static final class CommandLane {
        final Thread owner = Thread.currentThread();
        final long pool;
        final java.util.ArrayDeque<VkCommandBuffer> idle = new java.util.ArrayDeque<VkCommandBuffer>();

        CommandLane(long pool) {
            this.pool = pool;
        }
    }

    /** A one-shot command buffer that remembers which lane's pool it came from. */
    private static final class LaneCommandBuffer extends VkCommandBuffer {
        final CommandLane lane;

        LaneCommandBuffer(long handle, VkDevice device, CommandLane lane) {
            super(handle, device);
            this.lane = lane;
        }
    }

    /** One lane per recording thread, guarded by this context's lock; only two threads record in practice. */
    private final java.util.ArrayList<CommandLane> commandLanes = new java.util.ArrayList<CommandLane>(2);
    private static final int IDLE_COMMAND_BUFFER_CAP = 256;
    private static final int MAX_DEFERRED_COMMAND_BUFFERS = 128;
    static long commandBufferAllocations;
    static long commandBufferReuses;

    /** {@return the calling thread's lane, creating its pool on first use}. The caller holds the lock. */
    private CommandLane facet$commandLane() {
        Thread current = Thread.currentThread();
        for (int i = 0; i < this.commandLanes.size(); i++) {
            CommandLane lane = this.commandLanes.get(i);
            if (lane.owner == current) {
                return lane;
            }
        }
        long pool = this.commandLanes.isEmpty() ? this.commandPool : facet$createCommandPool();
        CommandLane lane = new CommandLane(pool);
        this.commandLanes.add(lane);
        return lane;
    }

    private long facet$createCommandPool() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandPoolCreateInfo pool = VkCommandPoolCreateInfo.calloc(stack).sType$Default()
                    .queueFamilyIndex(this.queueFamilyIndex)
                    .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
            LongBuffer poolHandle = stack.mallocLong(1);
            check(vkCreateCommandPool(this.device, pool, null, poolHandle), "vkCreateCommandPool");
            return poolHandle.get(0);
        }
    }

    private long facet$poolOf(VkCommandBuffer commandBuffer) {
        return commandBuffer instanceof LaneCommandBuffer owned ? owned.lane.pool : this.commandPool;
    }

    /**
     * Returns a completed one-shot buffer to its lane, or frees it past the cap. Freeing uses the pool, so only the
     * lane's own thread does it; a buffer confirmed by the other thread is always kept.
     */
    private synchronized void facet$recycleCommandBuffer(VkCommandBuffer commandBuffer) {
        CommandLane lane = commandBuffer instanceof LaneCommandBuffer owned ? owned.lane : null;
        if (lane != null && (lane.owner != Thread.currentThread()
                || this.usable && lane.idle.size() < IDLE_COMMAND_BUFFER_CAP)) {
            lane.idle.addLast(commandBuffer);
        } else {
            vkFreeCommandBuffers(this.device, facet$poolOf(commandBuffer), commandBuffer);
        }
    }

    /**
     * Names a Vulkan object in validation messages, so a layout or lifetime error says which texture it is about
     * instead of only a handle. A no-op unless validation (and with it debug utils) is on; never throws.
     */
    public void facet$nameObject(int objectType, long handle, String name) {
        if (this.debugMessenger == VK_NULL_HANDLE || handle == VK_NULL_HANDLE || this.device == null) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkDebugUtilsObjectNameInfoEXT info = org.lwjgl.vulkan.VkDebugUtilsObjectNameInfoEXT
                    .calloc(stack).sType$Default().objectType(objectType).objectHandle(handle)
                    .pObjectName(stack.UTF8(name));
            EXTDebugUtils.vkSetDebugUtilsObjectNameEXT(this.device, info);
        } catch (RuntimeException | LinkageError ignored) {
            // A name is a diagnostic: a binding or loader without it must not affect rendering.
        }
    }

    /**
     * Frees a command buffer that was begun and will not be submitted.
     * <p>
     * The copy path's native route pre-checks everything it can before {@link #beginCommands()}, but a recording that
     * throws must not leave the buffer allocated: this is the same cleanup the failure paths inside this class do, and
     * it exists so a caller outside it can do the same rather than leak one allocation per refused copy.
     */
    public void facet$abandonCommands(VkCommandBuffer commandBuffer) {
        if (commandBuffer != null) {
            vkFreeCommandBuffers(this.device, facet$poolOf(commandBuffer), commandBuffer);
        }
    }

    /**
     * Ends and submits a command buffer, waiting on one semaphore and signalling another.
     * <p>
     * {@link #endCommands} submits with no semaphores and then drains the queue, which is what the one-shot uploads
     * want. A presentation needs more: the submission that modifies the acquired image must *wait* on the semaphore the
     * acquire signalled, and the presentation must wait on a signal from that submission instead. The validation layer
     * reports the alternative as "pSubmits[0] performs a layout transition on presentable VkImage ... but VkSemaphore
     * ... signaled by image acquire operation was not waited on".
     * <p>
     * The fence is waited for, so the command buffer can be freed, but the queue is not drained: the signal semaphore
     * is handed to the caller's presentation, which waits on it.
     */
    public void submitWithSemaphores(VkCommandBuffer commandBuffer, long waitSemaphore, long signalSemaphore) {
        submitWithSemaphoresImpl(commandBuffer, null, null, waitSemaphore, signalSemaphore, true);
    }

    /**
     * Ends and submits a command buffer waiting on several semaphores and signalling several.
     * <p>
     * The frame's presentation needs exactly this: it must wait both the window-system acquire and the GL-to-Vulkan
     * bridge semaphore - the shared image is only complete once GL has signalled - and it must signal the bridge's done
     * semaphore as well as its own, because GL waits on that one inside {@code endFrame}. Signalling only the
     * render-finished semaphore leaves GL waiting for a submission that never signalled it, which is the deadlock
     * the frame target's contract warns about.
     * <p>
     * Counts are set explicitly: LWJGL's {@code pWaitSemaphores} writes only the pointer, so a calloc'd struct waits on
     * nothing.
     */
    public void submitWithSemaphores(VkCommandBuffer commandBuffer, long[] waitSemaphores, long[] signalSemaphores) {
        submitWithSemaphoresImpl(commandBuffer, waitSemaphores, signalSemaphores, VK_NULL_HANDLE, VK_NULL_HANDLE,
                false);
    }

    /**
     * Shared body of the two {@code submitWithSemaphores} overloads. In scalar mode the single wait/signal
     * handles are taken from {@code scalarWaitSemaphore}/{@code scalarSignalSemaphore} and the array arguments
     * are ignored, so the scalar overload never materialises a one-element array; in array mode the handles
     * come from the arrays. Either way the compaction (null handles dropped, one ALL_COMMANDS stage per wait)
     * writes straight into MemoryStack buffers - no heap array is allocated on a path that runs about 30 times
     * a frame (PERF-SCOUT6 E-1).
     */
    private void submitWithSemaphoresImpl(VkCommandBuffer commandBuffer, long[] waitSemaphores,
            long[] signalSemaphores, long scalarWaitSemaphore, long scalarSignalSemaphore, boolean scalarMode) {
        if (commandBuffer == null) {
            throw new IllegalArgumentException("commandBuffer must not be null");
        }
        requireUsable();
        submitWithSemaphoresCalls++;
        // Deferred (batched) submissions logically precede this direct one; flushing first keeps logical and queue
        // order identical - without it a vkQueueSubmit here would jump ahead of entries the frame already submitted.
        facet$flushBatchedSubmits();
        long fence = VK_NULL_HANDLE;
        try {
            check(vkEndCommandBuffer(commandBuffer), "vkEndCommandBuffer");
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer fenceHandle = stack.mallocLong(1);
                check(vkCreateFence(this.device, org.lwjgl.vulkan.VkFenceCreateInfo.calloc(stack).sType$Default(), null,
                        fenceHandle), "vkCreateFence(submitWithSemaphores)");
                fence = fenceHandle.get(0);
                VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType$Default()
                        .pCommandBuffers(stack.pointers(commandBuffer));
                // Count first and fill the stack buffers directly: this runs once per window (about 30 a frame), and
                // the two ArrayLists plus a boxed Long per semaphore were per-window garbage for a call that copies
                // the values into stack memory immediately. The intermediate heap arrays the compaction used to
                // stage through were the same garbage one level down, so the compaction writes into the
                // MemoryStack buffers themselves (PERF-SCOUT6 E-1).
                int waitCount = 0;
                if (scalarMode) {
                    waitCount = scalarWaitSemaphore != VK_NULL_HANDLE ? 1 : 0;
                } else {
                    for (long semaphore : waitSemaphores) {
                        if (semaphore != VK_NULL_HANDLE) {
                            waitCount++;
                        }
                    }
                }
                if (waitCount > 0) {
                    // Explicit count, and one destination stage for each semaphore: LWJGL's pWaitSemaphores writes only
                    // the pointer. ALL_COMMANDS because the command buffer begins with a layout transition, which a wait
                    // whose stage mask does not cover it does not order against.
                    LongBuffer waitHandles = stack.mallocLong(waitCount);
                    IntBuffer stageMasks = stack.mallocInt(waitCount);
                    if (scalarMode) {
                        waitHandles.put(0, scalarWaitSemaphore);
                        stageMasks.put(0, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT);
                    } else {
                        int filled = 0;
                        for (long semaphore : waitSemaphores) {
                            if (semaphore != VK_NULL_HANDLE) {
                                waitHandles.put(filled, semaphore);
                                stageMasks.put(filled, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT);
                                filled++;
                            }
                        }
                    }
                    submit.waitSemaphoreCount(waitCount);
                    submit.pWaitSemaphores(waitHandles);
                    submit.pWaitDstStageMask(stageMasks);
                }
                int signalCount = 0;
                if (scalarMode) {
                    signalCount = scalarSignalSemaphore != VK_NULL_HANDLE ? 1 : 0;
                } else {
                    for (long semaphore : signalSemaphores) {
                        if (semaphore != VK_NULL_HANDLE) {
                            signalCount++;
                        }
                    }
                }
                if (signalCount > 0) {
                    LongBuffer signalHandles = stack.mallocLong(signalCount);
                    if (scalarMode) {
                        signalHandles.put(0, scalarSignalSemaphore);
                    } else {
                        int filled = 0;
                        for (long semaphore : signalSemaphores) {
                            if (semaphore != VK_NULL_HANDLE) {
                                signalHandles.put(filled, semaphore);
                                filled++;
                            }
                        }
                    }
                    submit.pSignalSemaphores(signalHandles);
                }
                facet$awaitAsyncPresentIdle();
                VulkanContext.queueSubmitCalls++;
                if (scalarMode) {
                    queueSubmitBySemaphoreScalar++;
                } else {
                    queueSubmitBySemaphoreArray++;
                }
                        check(this.queueAccess.submit(this.queue, submit, fence), "vkQueueSubmit(submitWithSemaphores)");
                // From here the queue owns the command buffer and the fence. The three outcomes are kept apart,
                // because the cleanup that is right for one is a validation error for another (audit A02):
                //
                //  1. a failure BEFORE the submit - the queue never saw it, so freeing the buffer and destroying the
                //     fence is correct and is what the finally below does;
                //  2. the fence signals - the submission completed, so the same cleanup is correct;
                //  3. the wait times out - the submission may still be executing. Destroying its fence and freeing
                //     its command buffer while the queue may still read them is exactly what
                //     VUID-vkDestroyFence-fence-01120 and VUID-vkFreeCommandBuffers-pCommandBuffers-00047 describe.
                //
                // The bounded wait itself stays (an unbounded wait on the present path is a hang with no message),
                // but a timeout no longer throws into the unconditional cleanup. The buffer and the fence are handed
                // to a quarantine list, the context marks itself unusable so no further work is submitted on a device
                // that has stopped making progress, and the failure is named.
                int waited = vkWaitForFences(this.device, fence, true, SUBMIT_TIMEOUT_NANOS);
                if (waited == org.lwjgl.vulkan.VK10.VK_TIMEOUT) {
                    submitTimeouts++;
                    quarantine(commandBuffer, fence);
                    fence = VK_NULL_HANDLE;
                    commandBuffer = null;
                    this.usable = false;
                    throw new IllegalStateException("vkWaitForFences(submitWithSemaphores): the submission did not"
                            + " signal within " + (SUBMIT_TIMEOUT_NANOS / 1_000_000_000L) + "s. The device has stopped"
                            + " making progress: the submission's command buffer and fence are quarantined (never"
                            + " reset, re-recorded, freed or destroyed while the queue may own them), the context is"
                            + " marked unusable, and no further work is submitted on it"
                            + " (submitWithSemaphores timeouts=" + submitTimeouts + ")");
                }
                // Audit B04. The three remaining outcomes are not one outcome, and the cleanup that is right for one
                // is a validation error for another (VUID-vkDestroyFence-fence-01120,
                // VUID-vkFreeCommandBuffers-pCommandBuffers-00047):
                //
                //   SUCCESS        the submission completed; the finally below is correct.
                //   DEVICE_LOST    the device is gone. The spec treats a lost device as SUCCESS-equivalent for
                //                  pending/in-use purposes, so nothing is still executing and the finally is correct
                //                  too. This must NOT be grouped with "the wait did not complete" - the audit names
                //                  that mistake explicitly ([R4]).
                //   anything else  OUT_OF_HOST_MEMORY, OUT_OF_DEVICE_MEMORY, UNKNOWN: the wait did not confirm
                //                  completion, so the queue may still own the buffer and the fence. They are
                //                  quarantined exactly as on a timeout and the finally must not release them.
                if (waited == VK_SUCCESS) {
                    submitCompletions++;
                    completedSubmissions++;
                } else if (waited == org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST) {
                    submitDeviceLost++;
                    // SUCCESS-equivalent for reuse (audit B04): a lost device is not executing anything any more, so
                    // the submission is advanced in the completion epoch as well. Grouping it with "the wait did not
                    // complete" is the mistake the audit names, and it would hold every resource forever.
                    completedSubmissions++;
                    this.usable = false;
                    throw new IllegalStateException("vkWaitForFences(submitWithSemaphores) reported"
                            + " VK_ERROR_DEVICE_LOST: the submission is not going to complete because the device is"
                            + " gone. The command buffer and fence are released by the caller's cleanup, which is"
                            + " correct here - a lost device is SUCCESS-equivalent for pending/in-use purposes, so the"
                            + " queue no longer owns them (submitWithSemaphores lostDevices=" + submitDeviceLost + ")");
                } else {
                    submitWaitFailures++;
                    quarantine(commandBuffer, fence);
                    fence = VK_NULL_HANDLE;
                    commandBuffer = null;
                    this.usable = false;
                    throw new IllegalStateException("vkWaitForFences(submitWithSemaphores) did not confirm completion"
                            + " and did not time out: result=" + waited + ". The queue may still own the submission, so"
                            + " its command buffer and fence are quarantined rather than freed, and the context is"
                            + " marked unusable. This is not a lost device: only VK_ERROR_DEVICE_LOST is"
                            + " completion-equivalent for pending/in-use purposes"
                            + " (submitWithSemaphores waitFailures=" + submitWaitFailures + ")");
                }
            }
        } finally {
            if (fence != VK_NULL_HANDLE) {
                vkDestroyFence(this.device, fence, null);
            }
            if (commandBuffer != null) {
                vkFreeCommandBuffers(this.device, facet$poolOf(commandBuffer), commandBuffer);
            }
        }
    }

    /**
     * Holds resources whose submission may still be executing, so nothing resets, re-records, frees or destroys them.
     * <p>
     * They are released only at {@link #delete()}, after a device-wide wait, which is the one place where "the queue
     * is finished with them" is a fact rather than a hope.
     */
    private void quarantine(VkCommandBuffer commandBuffer, long fence) {
        this.quarantinedCommandBuffers.add(commandBuffer);
        if (fence != VK_NULL_HANDLE) {
            // A bootstrap-path submission carries no fence: the queue wait is the only completion signal there, and on
            // a non-confirming result the command buffer alone is held.
            this.quarantinedFences.add(Long.valueOf(fence));
        }
        QUARANTINED_COUNTS[0] = this.quarantinedCommandBuffers.size();
        QUARANTINED_COUNTS[1] = this.quarantinedFences.size();
    }

    /**
     * Holds only a fence whose submission may still be executing (S5-D1): an external entry's command
     * buffer belongs to its owner's pool, and quarantining it would free another pool's buffer at
     * {@link #delete()} - VUID-vkFreeCommandBuffers-pCommandBuffers-00048, and a use-after-free once
     * the owning pool is destroyed first.
     */
    private void quarantineFence(long fence) {
        if (fence != VK_NULL_HANDLE) {
            this.quarantinedFences.add(Long.valueOf(fence));
        }
        QUARANTINED_COUNTS[0] = this.quarantinedCommandBuffers.size();
        QUARANTINED_COUNTS[1] = this.quarantinedFences.size();
    }

    /** {@return the quarantined command buffers and fences still held, for the report}. */
    public static int[] quarantinedResourceCounts() {
        return new int[] {QUARANTINED_COUNTS[0], QUARANTINED_COUNTS[1]};
    }

    /** Live counts, updated by {@link #quarantine} - the sets themselves are per context, the report is static. */
    private static final int[] QUARANTINED_COUNTS = new int[2];

    /** {@return how many submissions timed out and left quarantined resources}, for the report. */
    public static int quarantinedSubmissions() {
        return submitTimeouts;
    }

    /**
     * {@return the wait-outcome matrix as one line}: how many waits confirmed completion, timed out, reported the
     * device lost, or returned something else - each a state with its own cleanup rule (audit B04).
     */
    public static String waitOutcomeSummary() {
        return "completions=" + submitCompletions
                + " timeouts=" + submitTimeouts
                + " lostDevices=" + submitDeviceLost
                + " unconfirmed=" + submitWaitFailures
                + " queueWaitFailures=" + queueWaitFailures
                + " deviceIdleFailures=" + deviceIdleFailures;
    }

    /** Per-caller count of command buffers that take the one-copy submit path, so the path can be attributed. */
    private final java.util.Map<String, Integer> submitReasons = new java.util.LinkedHashMap<String, Integer>();

    /**
     * {@code endCommands} with the caller named. The one-copy path submits and waits per call, so "which caller
     * issues them" is the question that decides what to fix; the name is recorded here rather than inferred from a
     * stack walk on the hot path.
     */
    public void endCommands(VkCommandBuffer commandBuffer, String reason) {
        Integer seen = this.submitReasons.get(reason);
        this.submitReasons.put(reason, Integer.valueOf(seen == null ? 1 : seen.intValue() + 1));
        String previous = END_COMMANDS_LABEL.get();
        END_COMMANDS_LABEL.set(reason);
        try {
            endCommands(commandBuffer);
        } finally {
            if (previous == null) {
                END_COMMANDS_LABEL.remove();
            } else {
                END_COMMANDS_LABEL.set(previous);
            }
        }
    }

    /** {@return the per-caller counts of the one-copy submit path} */
    public java.util.Map<String, Integer> submitReasons() {
        return this.submitReasons;
    }

    /**
     * Ends recording, submits the command buffer to the context queue, waits for the queue to go idle and frees the
     * command buffer. The wait is what makes the bootstrap-quality upload path safe: when this method returns, the
     * recorded copies have completed and the staging memory can be reused or destroyed.
     * <p>
     * Render thread only.
     */
    public void endCommands(VkCommandBuffer commandBuffer) {
        endCommands(commandBuffer, VK_NULL_HANDLE, 0);
    }

    /**
     * As {@link #endCommands(VkCommandBuffer)}, but the one-shot submission waits on
     * {@code waitSemaphore} at {@code waitDstStageMask} before executing. This is the only
     * one-shot form allowed to touch a swapchain image whose acquire has not been waited yet
     * (#1494): a bare submit that transitions an acquired image without waiting its acquire
     * semaphore is exactly what the validation layer reports as
     * UNASSIGNED-non-acquired-swapchain-image-used. The caller owns the wait's consumption:
     * a semaphore signal is waited exactly once, so whoever passes one in here must not let
     * any other submission wait the same signal.
     */
    public void endCommands(VkCommandBuffer commandBuffer, long waitSemaphore, int waitDstStageMask) {
        if (commandBuffer == null) {
            throw new IllegalArgumentException("commandBuffer must not be null");
        }
        requireUsable();
        // Batched deferred submits precede this bootstrap submission logically, so they go first physically. It
        // matters more than ordering: this path waits on its own fence, and a pending batch submitted after it
        // would still complete correctly - the flush simply keeps the queue's order the order callers saw.
        facet$flushBatchedSubmits();
        boolean releasedToQueue = true;
        try {
            check(vkEndCommandBuffer(commandBuffer), "vkEndCommandBuffer");
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType$Default()
                        .pCommandBuffers(stack.pointers(commandBuffer));
                if (waitSemaphore != VK_NULL_HANDLE) {
                    submit.waitSemaphoreCount(1)
                            .pWaitSemaphores(stack.longs(waitSemaphore))
                            .pWaitDstStageMask(stack.ints(waitDstStageMask));
                }
                // BH-27: the submit gets its own fence and this path waits on that fence, not on the whole queue.
                // The queue-wide idle it used to do (twice per copy, once in beginCommands and once here) drained
                // every other submission in flight, so every upload and every present serialised the renderer against
                // the GPU. The fence is what makes freeing this command buffer correct: only this submission has to
                // complete, and the queue keeps running while it does.
                LongBuffer fenceHandle = stack.mallocLong(1);
                check(vkCreateFence(this.device, VkFenceCreateInfo.calloc(stack).sType$Default(), null, fenceHandle),
                        "vkCreateFence(bootstrap submit)");
                long fence = fenceHandle.get(0);
                boolean fenceHeld = false;
                try {
                    facet$awaitAsyncPresentIdle();
                    VulkanContext.queueSubmitCalls++;
                    noteQueueSubmitEndCommands(END_COMMANDS_LABEL.get());
                        check(this.queueAccess.submit(this.queue, submit, fence), "vkQueueSubmit");
                        // The queue accepted this one-shot submission, so the layout transitions recorded into
                        // it are fact now - and only now (the recording was opened in beginCommands). This path
                        // waits on its own fence below, so acceptance here is the exact point the frame path's
                        // submission bookkeeping commits at.
                        VulkanGlTexture.commitLayoutRecording(commandBuffer);
                    long waitStarted = System.nanoTime();
                    int waited = vkWaitForFences(this.device, fence, true, SUBMIT_TIMEOUT_NANOS);
                    facet$recordBootstrapFenceWait(waitStarted);
                    if (waited == VK_SUCCESS) {
                        bootstrapSubmitWaits++;
                        completedSubmissions++;
                    } else if (waited == VK_TIMEOUT) {
                        // A submission that does not complete within the bound is the stall the frame path already
                        // reports by name; here it means the command buffer must not be freed.
                        submitTimeouts++;
                        this.usable = false;
                        releasedToQueue = false;
                        quarantine(commandBuffer, fence);
                        throw new IllegalStateException("vkWaitForFences(bootstrap submit) did not signal within "
                                + (SUBMIT_TIMEOUT_NANOS / 1_000_000_000L) + "s; the command buffer is quarantined"
                                + " rather than freed (submitTimeouts=" + submitTimeouts + ")");
                    } else if (waited == org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST) {
                        submitDeviceLost++;
                        // The lost-device rule the deferred path states: after a loss, no handle recycling or
                        // destruction may be assumed. The fence is therefore not destroyed and the command
                        // buffer is not recycled - both are quarantined for teardown - and the loss is thrown
                        // so the caller stops instead of reusing the staging this copy was writing into.
                        releasedToQueue = false;
                        fenceHeld = true;
                        quarantine(commandBuffer, fence);
                        throw facet$lostDevice("vkWaitForFences(bootstrap submit)");
                    } else {
                        queueWaitFailures++;
                        this.usable = false;
                        releasedToQueue = false;
                        quarantine(commandBuffer, fence);
                        throw new IllegalStateException("vkWaitForFences(bootstrap submit) returned " + waited
                                + "; the command buffer is quarantined rather than freed (queueWaitFailures="
                                + queueWaitFailures + ")");
                    }
                } finally {
                    if (!fenceHeld) {
                        vkDestroyFence(this.device, fence, null);
                    }
                }
            }
        } finally {
            if (releasedToQueue) {
                facet$recycleCommandBuffer(commandBuffer);
            }
        }
    }

    // ------------------------------------------------------------------ deferred submissions

    /**
     * A fence for a deferred submission: reset and reusable, from the pool when one is free, created otherwise.
     * Fence objects are cheap but not free, so the pool caps at {@link #IDLE_DEFERRED_FENCE_CAP} and anything beyond
     * is destroyed at reclaim instead of hoarded.
     */
    private long facet$borrowDeferredFence() {
        if (this.idleDeferredFenceCount > 0) {
            return this.idleDeferredFences[--this.idleDeferredFenceCount];
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreateFence(this.device,
                    org.lwjgl.vulkan.VkFenceCreateInfo.calloc(stack).sType$Default(), null, handle),
                    "vkCreateFence(deferred submit)");
            return handle.get(0);
        }
    }

    /**
     * Submits {@code commandBuffer} with no semaphores and tracks it as outstanding instead of waiting for it.
     * {@return the token naming the batch the submission joined - its {@link SharedBatch#serial} - which the
     * caller may wait on later through {@link #facet$awaitDeferredSubmit(long, String)}. The token is not a
     * fence handle: on a timeline device the batch carries no fence, so a handle is not the caller's to hold
     * (R-56). Serials start at 1, so 0 keeps the "no submission" meaning VK_NULL_HANDLE had for holders.
     * <p>
     * The CPU no longer blocks on the submission the queue just took: the fence is what frees the command buffer and
     * releases the upload-ring slots the batch read ({@code uploadSlotMask}, 0 when it read none), and that happens at
     * the next {@link #facet$pollDeferredSubmits()}, {@link #facet$awaitOldestDeferredSubmit(String)} or
     * {@link #facet$settleDeferredSubmits()} that confirms it - the OPT-04 epoch counts confirmed completions the
     * same way a wait did. This is the path for submissions only the GPU orders: the upload batch, texture patches and
     * the present blit. The render thread used to pay one full {@code vkWaitForFences} for each of them, and every
     * such wait inherited whatever the queue still had in flight - the serialisation the user's frame spikes show.
     * <p>
     * Render thread only.
     */
    public long facet$submitDeferred(VkCommandBuffer commandBuffer, long uploadSlotMask) {
        return facet$submitDeferredInternal(commandBuffer, uploadSlotMask, null);
    }

    /**
     * The coalesced texture batch's deferred entry (q-facet-v040-1002): the batch's
     * staging slices ride the entry, and its reclaim stamps them with the carrying
     * batch's completion identity ({@link #facet$resolveFrameRidingTextureSlices}) -
     * the same ledger a frame-riding batch's slices use, so the pool retires them at
     * the submission that actually carried the copies, never at a stamp read early.
     *
     * @return the carrying batch's serial, as {@link #facet$submitDeferred} returns
     */
    private long facet$submitDeferredTexture(VkCommandBuffer commandBuffer, long[] textureSlices) {
        return facet$submitDeferredInternal(commandBuffer, 0L, textureSlices);
    }

    private synchronized long facet$submitDeferredInternal(VkCommandBuffer commandBuffer, long uploadSlotMask,
            long[] textureSlices) {
        if (commandBuffer == null) {
            throw new IllegalArgumentException("commandBuffer must not be null");
        }
        requireUsable();
        check(vkEndCommandBuffer(commandBuffer), "vkEndCommandBuffer (deferred)");
        DeferredSubmit entry = takeDeferredEntry();
        entry.commandBuffer = commandBuffer;
        entry.externalBuffer = false;
        entry.uploadSlotMask = uploadSlotMask;
        // Set unconditionally: a pooled entry must never carry a previous batch's slices.
        entry.textureStagingSlices = textureSlices;
        entry.textureStagingService = textureSlices != null ? this.textureUploadService : null;
        entry.batch = facet$currentBatch();
        entry.batch.pending++;
        entry.fence = entry.batch.fence;
        this.pendingBatchedSubmits.add(entry);
        this.deferredSubmits.add(entry);
        this.deferredSubmitsOutstanding++;
        if (this.deferredSubmitsOutstanding > this.deferredSubmitsPeak) {
            this.deferredSubmitsPeak = this.deferredSubmitsOutstanding;
        }
        SubmitTrail.note(SubmitTrail.DEFERRED, entry.batch.serial, uploadSlotMask);
        return entry.batch.serial;
    }

    /**
     * Queues an ALREADY-ENDED frame-slot command buffer into the batched-submit list.
     * {@return the token naming the batch - its {@link SharedBatch#serial} - which the caller records as the
     * slot's stand-in (R-56: the batch's shared fence before the token migration)}.
     * <p>
     * The vkQueueSubmit fence limit - one per call - is the only thing keeping every frame recording on its own
     * driver call: ~8-9 recordings per frame were ~8-9 submits. The batch's one confirmation - its fence on the
     * fallback path, its timeline value on a timeline device - stands for every entry,
     * and {@link DeferredSubmit#slotReclaim} runs the slot's completion bookkeeping at reclaim exactly once -
     * the same facts an armed per-slot fence used to publish. Order is preserved by entry order inside the batch:
     * entries flush in the sequence they were queued, which is what the per-call submits expressed.
     * <p>
     * {@link #facet$submitDeferred}'s contract differs in two places deliberately: the buffer is not ended here
     * (the coordinator already ended it inside its own bookkeeping), and it is never freed on reclaim - a frame
     * slot's buffer belongs to the coordinator's pool and outlives the entry.
     * <p>
     * The buffer joins the batched deferred list; there is no per-call submit path.
     */
    public synchronized long facet$submitDeferredFrame(VkCommandBuffer commandBuffer, long[] waitSemaphores, int[] waitStages,
            long[] signalSemaphores, int frameSlot, java.util.function.Consumer<Boolean> slotReclaim) {
        if (commandBuffer == null || frameSlot < 0 || slotReclaim == null) {
            throw new IllegalArgumentException("deferred frame submit needs a buffer, a slot and a reclaim callback");
        }
        requireUsable();
        DeferredSubmit entry = takeDeferredEntry();
        entry.commandBuffer = commandBuffer;
        entry.externalBuffer = false;
        entry.batch = facet$currentBatch();
        entry.batch.pending++;
        entry.fence = entry.batch.fence;
        entry.waitSemaphores = waitSemaphores;
        entry.waitStages = waitStages;
        entry.signalSemaphores = signalSemaphores;
        entry.recordingFrameId = this.entryRecordingFrameHint;
        entry.frameSlot = frameSlot;
        entry.slotReclaim = slotReclaim;
        // Final-form Step 3: copies a prelude flush recorded into this buffer read ring slots whose mask the
        // flush accumulated on the context; the entry takes it over here, and the ordinary reclaim frees those
        // slots when this frame confirms - the same ledger every other deferred entry uses, one frame later
        // than the upload batch it replaces and never earlier.
        entry.uploadSlotMask = this.framePreludeUploadSlotMask;
        this.framePreludeUploadSlotMask = 0L;
        // Final-form Step 3 / H6: texture batches a prelude flush recorded into this buffer
        // read staging slices whose offsets the flush accumulated on the context; the entry
        // takes them over here, and its reclaim stamps them with this batch's completion
        // identity - the same ledger as the ring slots above, resolved at the same point.
        if (!this.framePreludeTextureSlices.isEmpty()) {
            long[] slices = new long[this.framePreludeTextureSlices.size()];
            for (int i = 0; i < slices.length; i++) {
                slices[i] = this.framePreludeTextureSlices.get(i).longValue();
            }
            entry.textureStagingSlices = slices;
            entry.textureStagingService = this.textureUploadService;
            this.framePreludeTextureSlices.clear();
        }
        this.pendingBatchedSubmits.add(entry);
        this.deferredSubmits.add(entry);
        this.deferredSubmitsOutstanding++;
        if (this.deferredSubmitsOutstanding > this.deferredSubmitsPeak) {
            this.deferredSubmitsPeak = this.deferredSubmitsOutstanding;
        }
        return entry.batch.serial;
    }

    /**
     * Queues an ALREADY-ENDED command buffer this context does not own into the batched-submit list,
     * carrying the caller's wait/signal semaphores - the direct present's pre-recorded final transition
     * (S5-D1). {@return whether the entry joined a batch that already held entries}, the caller's
     * census of whether the transition rode the frame's own submission or flushed alone.
     * <p>
     * The buffer is never ended here (its owner recorded it once, with SIMULTANEOUS_USE), never
     * recycled at reclaim and never quarantined on failure: it belongs to the owner's pool for that
     * pool's whole life, and the deferred machinery only borrows it for one submission. The entry
     * otherwise behaves exactly like a frame entry: it joins the current batch, shares the batch
     * fence and is confirmed by the same poll, and its completion bookkeeping runs unchanged.
     * <p>
     * Compact contract: null semaphore handles are dropped here, the same rule
     * {@code VulkanSwapchain.submitPreRecorded} applied - {@link #submitChunk} passes the arrays
     * through untouched, so a {@code VK_NULL_HANDLE} wait would reach the driver. A wait list that
     * compacts to nothing is passed on as {@code null}/{@code null}.
     * <p>
     * Render thread only.
     */
    public boolean facet$submitDeferredExternal(VkCommandBuffer commandBuffer, long waitSemaphore,
            long signalSemaphore) {
        // Scalar fast path (PERF-SCOUT6 E-2): the present fallback carries at most one wait (the unconsumed
        // acquire, ALL_COMMANDS) and one signal (renderFinished). The array overload's caller used to
        // materialise three one-element arrays that this side then compacted into three more; here the
        // entry's arrays are built directly, and a VK_NULL_HANDLE wait compacts to the same null/null the
        // array path produces for an all-null wait list.
        long[] waits = null;
        int[] stages = null;
        if (waitSemaphore != VK_NULL_HANDLE) {
            waits = new long[] {waitSemaphore};
            stages = new int[] {org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT};
        }
        long[] signals = signalSemaphore != VK_NULL_HANDLE ? new long[] {signalSemaphore} : null;
        return facet$submitDeferredExternalCompacted(commandBuffer, waits, stages, signals);
    }

    public boolean facet$submitDeferredExternal(VkCommandBuffer commandBuffer, long[] waitSemaphores,
            int[] waitStages, long[] signalSemaphores) {
        if (commandBuffer == null) {
            throw new IllegalArgumentException("commandBuffer must not be null");
        }
        requireUsable();
        long[] waits = null;
        int[] stages = null;
        if (waitSemaphores != null) {
            int kept = 0;
            for (long semaphore : waitSemaphores) {
                if (semaphore != VK_NULL_HANDLE) {
                    kept++;
                }
            }
            if (kept > 0) {
                waits = new long[kept];
                stages = new int[kept];
                int slot = 0;
                for (int i = 0; i < waitSemaphores.length; i++) {
                    if (waitSemaphores[i] != VK_NULL_HANDLE) {
                        waits[slot] = waitSemaphores[i];
                        stages[slot] = waitStages != null && i < waitStages.length
                                ? waitStages[i] : org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
                        slot++;
                    }
                }
            }
        }
        long[] signals = null;
        if (signalSemaphores != null) {
            int kept = 0;
            for (long semaphore : signalSemaphores) {
                if (semaphore != VK_NULL_HANDLE) {
                    kept++;
                }
            }
            if (kept > 0) {
                signals = new long[kept];
                int slot = 0;
                for (long semaphore : signalSemaphores) {
                    if (semaphore != VK_NULL_HANDLE) {
                        signals[slot++] = semaphore;
                    }
                }
            }
        }
        return facet$submitDeferredExternalCompacted(commandBuffer, waits, stages, signals);
    }

    /**
     * Enqueues an external entry whose wait/stage/signal arrays are already compacted (no null handles,
     * exact length, {@code null} for an empty list). Shared by the array overload above, which compacts
     * arbitrary caller lists, and the scalar fast path, which builds its one-element arrays directly.
     */
    private synchronized boolean facet$submitDeferredExternalCompacted(VkCommandBuffer commandBuffer, long[] waits,
            int[] stages, long[] signals) {
        if (commandBuffer == null) {
            throw new IllegalArgumentException("commandBuffer must not be null");
        }
        requireUsable();
        boolean joined = !this.pendingBatchedSubmits.isEmpty();
        DeferredSubmit entry = takeDeferredEntry();
        entry.commandBuffer = commandBuffer;
        entry.externalBuffer = true;
        entry.uploadSlotMask = 0L;
        entry.frameSlot = -1;
        entry.slotReclaim = null;
        entry.deferredCommandBatch = null;
        entry.resolvedFromResolver = false;
        entry.waitSemaphores = waits;
        entry.waitStages = stages;
        entry.signalSemaphores = signals;
        entry.batch = facet$currentBatch();
        entry.batch.pending++;
        entry.fence = entry.batch.fence;
        this.pendingBatchedSubmits.add(entry);
        this.deferredSubmits.add(entry);
        this.deferredSubmitsOutstanding++;
        if (this.deferredSubmitsOutstanding > this.deferredSubmitsPeak) {
            this.deferredSubmitsPeak = this.deferredSubmitsOutstanding;
        }
        return joined;
    }

    /**
     * Wave 11: enqueues a placeholder external submission whose primary command buffer(s) are
     * produced asynchronously on a render worker thread and resolved inside {@link #submitBatch}
     * (on {@link AsyncPresentSubmitter}'s worker thread when enabled) right before
     * {@code vkQueueSubmit}. The main thread never stalls waiting for the worker.
     */
    public synchronized boolean facet$submitDeferredExternalBatch(
            java.util.function.Supplier<java.util.List<VkCommandBuffer>> batchResolver) {
        if (batchResolver == null) {
            throw new IllegalArgumentException("batchResolver must not be null");
        }
        requireUsable();
        boolean joined = !this.pendingBatchedSubmits.isEmpty();
        DeferredSubmit entry = takeDeferredEntry();
        entry.commandBuffer = null;
        entry.externalBuffer = true;
        entry.uploadSlotMask = 0L;
        entry.frameSlot = -1;
        entry.slotReclaim = null;
        entry.deferredCommandBatch = new AwaitedBatch(batchResolver);
        entry.waitSemaphores = null;
        entry.waitStages = null;
        entry.signalSemaphores = null;
        entry.batch = facet$currentBatch();
        entry.batch.pending++;
        entry.batch.hasDeferredCommandBatches = true;
        entry.fence = entry.batch.fence;
        this.pendingBatchedSubmits.add(entry);
        this.deferredSubmits.add(entry);
        this.deferredSubmitsOutstanding++;
        if (this.deferredSubmitsOutstanding > this.deferredSubmitsPeak) {
            this.deferredSubmitsPeak = this.deferredSubmitsOutstanding;
        }
        return joined;
    }

    /**
     * Frees a confirmed deferred submission: its command buffer goes back to the pool, its fence is reset and pooled
     * (or destroyed past the cap), and the upload-ring slots it read become writable again. The submission's
     * completion counts once in the OPT-04 epoch.
     */
    private void facet$reclaimDeferred(DeferredSubmit entry, boolean lostDevice) {
        // The 2026-10-29 Windows crash is precisely inside vkResetFences on this path:
        // vkWaitForFences reported DEVICE_LOST, then reclaim tried to reset its fence.
        // No Vulkan handle recycling, resetting, or destruction is safe to assume now.
        if (lostDevice || this.deviceLost) {
            throw facet$lostDevice("reclaimDeferred");
        }
        if (entry.frameSlot >= 0) {
            // A slot-owned buffer is never freed: the slot's own pool keeps it for the next recording. The reclaim
            // is the completion event the slot fence stood for, so the callback runs the slot bookkeeping instead.
            if (entry.slotReclaim != null) {
                entry.slotReclaim.accept(Boolean.valueOf(lostDevice));
            }
        } else if (!entry.externalBuffer) {
            facet$recycleCommandBuffer(entry.commandBuffer);
        }
        // An external buffer (S5-D1) is not recycled either: its owner's pool keeps it for the pool's
        // whole life and this entry only borrowed it for one submission. The batch count and fence
        // handling below are the entry's completion bookkeeping and run unchanged.
        entry.commandBuffer = null;
        entry.slotReclaim = null;
        if (entry.batch != null && entry.batch.serial > this.deferredConfirmedSerial) {
            // This reclaim is a confirmed completion of the batch's submission (the poll only
            // reaches it past a confirmed head), so the fence path's completion watermark
            // advances to its serial: the texture staging pool's stamps are batch serials there.
            this.deferredConfirmedSerial = entry.batch.serial;
        }
        facet$resolveFrameRidingTextureSlices(entry);
        if (entry.batch != null) {
            // The fence is the batch's: armed once for every entry it carried, it returns to the pool only when the
            // last entry reclaims - pooling it early would let a new submission arm a fence older entries still
            // complete against.
            SharedBatch completedBatch = entry.batch;
            completedBatch.pending--;
            if (completedBatch.pending == 0) {
                entry.fence = completedBatch.fence;
                entry.batch = null;
                if (completedBatch != this.pendingBatch
                        && this.sharedBatchPool.size() < SHARED_BATCH_POOL_CAP) {
                    completedBatch.fence = VK_NULL_HANDLE;
                    this.sharedBatchPool.addLast(completedBatch);
                }
                if (!this.quarantinedFences.isEmpty() && this.quarantinedFences.contains(Long.valueOf(entry.fence))) {
                    // A sibling entry of this batch timed out and quarantined the shared fence: the quarantine
                    // set owns it until teardown's device-wide wait, so it is neither reset nor pooled here.
                    entry.fence = VK_NULL_HANDLE;
                }
            } else {
                entry.fence = VK_NULL_HANDLE;
            }
        }
        int reset = org.lwjgl.vulkan.VK10.VK_SUCCESS;
        if (entry.fence != VK_NULL_HANDLE && this.idleDeferredFenceCount < IDLE_DEFERRED_FENCE_CAP) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer handle = stack.mallocLong(1);
                handle.put(0, entry.fence);
                reset = vkResetFences(this.device, handle);
            }
        }
        if (entry.fence != VK_NULL_HANDLE) {
            if (reset == org.lwjgl.vulkan.VK10.VK_SUCCESS && this.idleDeferredFenceCount < IDLE_DEFERRED_FENCE_CAP) {
                this.idleDeferredFences[this.idleDeferredFenceCount++] = entry.fence;
            } else {
                vkDestroyFence(this.device, entry.fence, null);
            }
        }
        long mask = entry.uploadSlotMask;
        if (mask != 0L) {
            for (int slot = 0; slot < UPLOAD_SLOT_COUNT; slot++) {
                if ((mask & (1L << slot)) != 0L) {
                    this.uploadSlotFree[slot] = true;
                }
            }
            entry.uploadSlotMask = 0L;
        }
        this.deferredSubmitsOutstanding--;
        this.deferredReclaims++;
        noteCompletionConfirmed(lostDevice);
        // The entry is done with: clear what it held so a pooled instance cannot pin a command buffer, a batch or a
        // semaphore array, then hand it back. The handles themselves were released above.
        entry.commandBuffer = null;
        entry.waitSemaphores = null;
        entry.waitStages = null;
        entry.signalSemaphores = null;
        entry.batch = null;
        entry.slotReclaim = null;
        entry.deferredCommandBatch = null;
        entry.resolvedFromResolver = false;
        entry.recordingFrameId = -1L;
        entry.frameSlot = -1;
        entry.externalBuffer = false;
        if (this.deferredEntryPool.size() < DEFERRED_ENTRY_POOL_CAP) {
            this.deferredEntryPool.addLast(entry);
        }
    }

    /**
     * Final-form Step 3 / H6: a frame entry that carried texture batches riding its buffer
     * resolves their staging slices at its reclaim - the one point the batch's completion
     * identity (the timeline value on the timeline path, the batch serial on the fence path,
     * the same currency {@link #facet$submitTextureBatch} returns for a standalone batch) is
     * both allocated and confirmed reached, so stamping the slices with it can only retire
     * them late, never early. A missing identity leaves the slices riding rather than freeing
     * them against a guess. The entry's fields are cleared either way: a pooled entry must
     * not pin a service or a slice array.
     */
    private void facet$resolveFrameRidingTextureSlices(DeferredSubmit entry) {
        long[] textureSlices = entry.textureStagingSlices;
        if (textureSlices == null) {
            return;
        }
        TextureUploadService textureService = entry.textureStagingService;
        entry.textureStagingSlices = null;
        entry.textureStagingService = null;
        if (textureService != null && entry.batch != null) {
            long stamp = this.frameTimeline != null ? entry.batch.timelineValue : entry.batch.serial;
            if (stamp > 0L) {
                for (int i = 0; i < textureSlices.length; i++) {
                    textureService.stagingPool().resolveFrameRiding(textureSlices[i], stamp);
                }
            }
        }
    }

    /** {@return an entry from the pool, or a new one when it is empty}. */
    private DeferredSubmit takeDeferredEntry() {
        DeferredSubmit pooled = this.deferredEntryPool.pollFirst();
        return pooled != null ? pooled : new DeferredSubmit();
    }

    /** {@return the batch the next deferred submit joins, borrowing a fence on first use}. */
    private SharedBatch facet$currentBatch() {
        if (this.pendingBatch == null) {
            SharedBatch batch = this.sharedBatchPool.pollFirst();
            if (batch == null) {
                batch = new SharedBatch();
            } else {
                batch.pending = 0;
                batch.submittedNanos = 0L;
                batch.submitState = SharedBatch.SUBMIT_STATE_PENDING;
                batch.timelineValue = 0L;
                batch.frameEntries = 0;
                batch.deferredEntries = 0;
                batch.semaphoreEntries = 0;
                batch.renderTicket = 0L;
                batch.terrainTicket = 0L;
                batch.hasDeferredCommandBatches = false;
            }
            // R-56: a timeline device confirms a batch by the counter alone, so its batches never borrow a
            // fence - nothing is created, armed, queried or reset for them, which is also what makes the
            // poll's counter-only reclaim legal (the 01123 proof obligation attaches to vkResetFences, and
            // there is no fence to reset). The borrow and the idle pool serve the fallback path only.
            batch.fence = this.frameTimeline != null ? VK_NULL_HANDLE : facet$borrowDeferredFence();
            batch.serial = ++this.batchSerialSequence;
            this.pendingBatch = batch;
        }
        return this.pendingBatch;
    }

    /**
     * Wall time inside the enforced submission of the deferred list. This is the path the frame statistics' earlier
     * counters did not see: the batched entries are enqueued elsewhere and only submitted here, so the profile put 55%
     * of the client thread's samples in vkQueueSubmit while the counted calls read a few hundred microseconds.
     */
    static long batchedSubmitNanos;
    static long batchedSubmitCalls;
    static long batchedFlushCalls;

    /** {@return the deferred submission's cost as one line}, for the frame statistics. */
    public static String batchedSubmitSummary() {
        long calls = batchedSubmitCalls;
        return "batchedSubmit[calls=" + calls
                + " totalMs=" + (batchedSubmitNanos / 1000000L)
                + " meanMs=" + String.format(java.util.Locale.ROOT, "%.3f",
                        calls == 0 ? 0.0 : batchedSubmitNanos / 1e6 / calls)
                + " flushes=" + batchedFlushCalls
                + " commandBuffers=" + coalescedCommandBuffers
                + " submitInfosSaved=" + savedSubmitInfos + "]";
    }

    // A producer/consumer recorded before the normal present flush must see the seed's
    // actual timeline value before adding a compute wait to a later graphics batch.
    public void facet$flushPendingHiZSeed() {
        if (this.pendingHiZReduction != null) {
            facet$flushBatchedSubmits(FlushSubmitCaller.HIZ_SEED);
        }
        facet$runSubmittedHiZReductions();
    }

    public void facet$awaitHiZDescriptors(long value) {
        try {
            if (!this.asyncComputeQueue.awaitValue(value, 1_000_000_000L)) {
                throw new IllegalStateException("Timed out waiting for async HiZ descriptor reuse");
            }
        } catch (RuntimeException failure) {
            if (this.asyncComputeQueue.isDeviceLost()) {
                throw facet$lostDevice("async HiZ descriptor reuse");
            }
            throw failure;
        }
    }

    void facet$afterHiZSeedSubmit(java.util.function.LongConsumer reduction) {
        assert !this.pendingBatchedSubmits.isEmpty() && this.pendingHiZReduction == null;
        this.pendingHiZReduction = reduction;
    }

    /**
     * {@link #facet$flushBatchedSubmits()} under a caller tag, for the caller census in
     * {@link #uploadBatchSummary()}. The tag is thread-local and restored on exit, so a flush
     * forced from inside another flush keeps the outer caller's tag.
     */
    public void facet$flushBatchedSubmits(FlushSubmitCaller caller) {
        FlushSubmitCaller previous = this.flushSubmitCaller.get();
        this.flushSubmitCaller.set(caller);
        try {
            facet$flushBatchedSubmits();
        } finally {
            this.flushSubmitCaller.set(previous);
        }
    }

    /**
     * Submits every queued deferred submission in one {@code vkQueueSubmit} call: one VkSubmitInfo per entry, each
     * keeping its own command buffer and wait/signal semaphores, and the batch's single confirmation armed by the
     * call - the shared fence on the fallback path, the timeline signal on a timeline device. The render thread
     * measured its deferred submits at roughly one driver call each - the queue saw about
     * eight group closes per frame inside the offer path alone - so the entries are gathered and the batch's
     * completion stands for all of them; per-submit order on one queue is preserved by array order.
     * <p>
     * Every path that could observe a submission completes or starts must flush first: a token a caller was handed
     * names a batch that is only submitted when this runs, so awaiting it before the flush is a stall of the
     * caller's own making.
     */
    public void facet$flushBatchedSubmits() {
        boolean outermost = !Thread.holdsLock(this);
        if (outermost) {
            facet$awaitPendingRecordings();
        }
        facet$flushQueuedSubmits();
        if (outermost) {
            facet$runSubmittedHiZReductions();
        }
    }

    /** Command buffers another thread is still recording; asked for once, and the answer or failure is kept. */
    private static final class AwaitedBatch {
        private java.util.function.Supplier<java.util.List<VkCommandBuffer>> source;
        private java.util.List<VkCommandBuffer> buffers;
        private Throwable failure;

        AwaitedBatch(java.util.function.Supplier<java.util.List<VkCommandBuffer>> source) {
            this.source = source;
        }

        /** Waits for the recording. A failure is thrown by {@link #get()}, where the batch is submitted. */
        synchronized void await() {
            if (this.source != null) {
                try {
                    this.buffers = this.source.get();
                } catch (RuntimeException | Error thrown) {
                    this.failure = thrown;
                }
                this.source = null;
            }
        }

        synchronized java.util.List<VkCommandBuffer> get() {
            await();
            if (this.failure instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (this.failure instanceof Error error) {
                throw error;
            }
            return this.buffers;
        }
    }

    /**
     * Waits for the threads whose work the next flush carries. They may need this context's lock to finish, so the
     * flush does its waiting here, before it takes the lock.
     */
    private void facet$awaitPendingRecordings() {
        facet$awaitAsyncPresentIdle();
        long ticket;
        java.util.ArrayList<AwaitedBatch> resolvers = null;
        synchronized (this) {
            SharedBatch batch = this.pendingBatch;
            ticket = batch == null ? 0L : batch.renderTicket;
            if (batch != null && batch.hasDeferredCommandBatches) {
                resolvers = new java.util.ArrayList<>();
                for (DeferredSubmit entry : this.pendingBatchedSubmits) {
                    if (entry.deferredCommandBatch != null) {
                        resolvers.add(entry.deferredCommandBatch);
                    }
                }
            }
        }
        PipelinedRenderThread renderThread = this.pipelinedRenderThread;
        if (ticket > 0L && renderThread != null) {
            renderThread.awaitTicket(ticket);
        }
        if (resolvers != null) {
            for (AwaitedBatch resolver : resolvers) {
                resolver.await();
            }
        }
    }

    /**
     * Runs the reductions of submitted batches. A reduction takes the terrain frontend's lock, and the frontend takes
     * this context's lock while it holds its own, so running one under this context's lock can stop both threads for
     * good. A flush made by a caller that already holds the lock leaves its reduction queued: the next flush without
     * the lock runs it, or {@link #facet$flushPendingHiZSeed()}, which every reader of the pyramid calls first.
     */
    private void facet$runSubmittedHiZReductions() {
        while (true) {
            Runnable reduction;
            synchronized (this) {
                reduction = this.submittedHiZReductions.pollFirst();
            }
            if (reduction == null) {
                return;
            }
            try {
                reduction.run();
            } catch (RuntimeException failure) {
                if (this.asyncComputeQueue.isDeviceLost()) {
                    throw facet$lostDevice("async HiZ reduction");
                }
                throw failure;
            }
        }
    }

    private synchronized void facet$flushQueuedSubmits() {
        facet$awaitAsyncPresentIdle();
        if (this.pendingBatchedSubmits.isEmpty()) {
            return;
        }
        this.flushBatchedSubmitCallers[this.flushSubmitCaller.get().ordinal()]++;
        SharedBatch batch = this.pendingBatch;
        this.pendingBatch = null;
        takeGraphicsTimelineWait(batch);
        java.util.ArrayList<DeferredSubmit> entries = this.flushBatchScratch;
        entries.clear();
        entries.addAll(this.pendingBatchedSubmits);
        this.pendingBatchedSubmits.clear();
        var reduction = this.pendingHiZReduction;
        this.pendingHiZReduction = null;
        Throwable submitError = submitBatch(batch, entries);
        if (submitError != null) {
            this.usable = false;
            this.deviceLost = true;
            // Some chunks may already be executing, and this failure might be
            // VK_ERROR_DEVICE_LOST. Freeing their buffers/fence is unsafe.
            for (DeferredSubmit entry : entries) {
                // An external entry (S5-D1) carries no GL layout recording - its owner recorded the
                // transitions itself - so there is nothing to abandon for it.
                if (entry.commandBuffer != null && !entry.externalBuffer) {
                    VulkanGlTexture.abandonLayoutRecording(entry.commandBuffer,
                            "the batched submit failed; the recording is dropped with the batch");
                }
            }
            abandonFailedBatch(batch, new java.util.ArrayList<DeferredSubmit>(entries));
            entries.clear();
            if (submitError instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw (LinkageError) submitError;
        }
        // The queue accepted every entry in this batch, so each entry's recorded layout transitions are fact
        // now - and they are committed here, in batch order, for EVERY entry: frame-slot entries, one-shot
        // entries queued through facet$submitDeferred, and external entries alike. #1494: the coordinator
        // used to commit frame and splice recordings at queue time, ahead of this flush, so a one-shot
        // entry queued earlier in the batch but committed here landed its transitions after the frame's in
        // the ledger while the queue executed it before them - the confirmed layout then mirrored the
        // real one and the next barrier on the owned frame image declared a stale oldLayout
        // (VUID-VkImageMemoryBarrier-oldLayout-01197, in both directions at pause open). A true external
        // entry (S5-D1) carries no GL layout recording - its owner recorded the transitions itself - so
        // committing it here is a no-op; the coordinator's splice buffers ride as external entries but DO
        // carry a recording, and this loop is the one place theirs is committed in queue order.
        for (DeferredSubmit entry : entries) {
            if (entry.commandBuffer != null) {
                VulkanGlTexture.commitLayoutRecording(entry.commandBuffer);
            }
        }
        entries.clear();
        facet$queueHiZReduction(reduction, batch.timelineValue);
        // The batch is accepted and committed: this is the one point a checkpoint
        // may stamp against the submission currency. The failure path above never
        // reaches here, and the guards keep the stamp from firing while a
        // recording is still open or a later batch is already pending (INV-1b).
        Runnable flushHook = this.postBatchFlushHook;
        if (flushHook != null && !facet$recordingOpen() && !facet$hasPendingBatchedSubmits()) {
            flushHook.run();
        }
    }

    /**
     * Attaches {@code signalSemaphore} to the last entry currently queued in {@link #pendingBatchedSubmits}
     * when the direct-present layout transition was already folded into the frame's own command buffer,
     * eliminating the separate pre-recorded transition command buffer on the hot path.
     *
     * @return {@code true} if the semaphore was attached to a pending entry; {@code false} if no pending
     *         entry exists (caller falls back to submitting the pre-recorded transition buffer)
     */
    public synchronized boolean facet$attachPresentSignalToLastPending(long signalSemaphore) {
        if (signalSemaphore == VK_NULL_HANDLE || this.pendingBatchedSubmits.isEmpty()) {
            return false;
        }
        DeferredSubmit last = this.pendingBatchedSubmits.get(this.pendingBatchedSubmits.size() - 1);
        // #1494 instr: name the entry kind/sequence the folded present signal lands on,
        // so a leg can check it against the entry that carried the borrowed content.
        if (Discrim1494PresentProbe.enabled()) {
            Discrim1494PresentProbe.logFoldedSignal(Discrim1494PresentProbe.entryKind(
                    last.frameSlot >= 0, last.externalBuffer, last.deferredCommandBatch != null),
                    this.pendingBatchedSubmits.size() - 1, this.pendingBatchedSubmits.size(),
                    last.frameSlot, this.directGlFrameSlot(),
                    last.batch != null ? last.batch.serial : 0L, last.recordingFrameId,
                    last.deferredCommandBatch != null, FrameCoordinator.lastFinishedFrameId);
        }
        if (last.signalSemaphores == null || last.signalSemaphores.length == 0) {
            last.signalSemaphores = new long[] {signalSemaphore};
        } else {
            long[] grown = java.util.Arrays.copyOf(last.signalSemaphores, last.signalSemaphores.length + 1);
            grown[last.signalSemaphores.length] = signalSemaphore;
            last.signalSemaphores = grown;
        }
        return true;
    }

    private AsyncPresentSubmitter<SharedBatch, DeferredSubmit> asyncPresentSubmitter;
    private volatile Runnable asyncPreAcquireHook;

    void setAsyncPreAcquireHook(Runnable hook) {
        this.asyncPreAcquireHook = hook;
        AsyncPresentSubmitter<SharedBatch, DeferredSubmit> submitter = this.asyncPresentSubmitter;
        if (submitter != null) {
            submitter.setPostDirectPresentHook(hook);
        }
    }

    private AsyncPresentSubmitter<SharedBatch, DeferredSubmit> ensureAsyncPresentSubmitter() {
        if (this.asyncPresentSubmitter == null) {
            this.asyncPresentSubmitter = new AsyncPresentSubmitter<>(
                    this::submitBatch,
                    (borrowed, renderFinished) -> this.presentEngine.present(borrowed, renderFinished),
                    (batch, entries) -> {
                        if (batch != null) {
                            batch.markFailed();
                        }
                        this.usable = false;
                        this.deviceLost = true;
                        abandonFailedBatch(batch, new java.util.ArrayList<>(entries));
                    },
                    borrowed -> {
                        if (this.presentEngine != null && borrowed != null) {
                            this.presentEngine.abandon(borrowed);
                        }
                        return null;
                    },
                    new AsyncPresentSubmitter.ComposedPresentOps() {
                        @Override
                        public Throwable submit(long recordedCommandBuffer, long acquireSemaphore,
                                long renderFinishedSemaphore, long acquireWaitFence) {
                            try (MemoryStack stack = MemoryStack.stackPush()) {
                                org.lwjgl.vulkan.VkSubmitInfo submit =
                                        org.lwjgl.vulkan.VkSubmitInfo.calloc(stack).sType$Default()
                                                .pCommandBuffers(stack.pointers(recordedCommandBuffer));
                                if (acquireSemaphore != VK_NULL_HANDLE) {
                                    submit.waitSemaphoreCount(1)
                                            .pWaitSemaphores(stack.longs(acquireSemaphore))
                                            .pWaitDstStageMask(stack.ints(
                                                    org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT));
                                }
                                if (renderFinishedSemaphore != VK_NULL_HANDLE) {
                                    submit.pSignalSemaphores(stack.longs(renderFinishedSemaphore));
                                }
                                VulkanContext.rawPresentSubmits++;
                                int result = VulkanContext.this.queueAccess.submit(
                                        VulkanContext.this.queue, submit, acquireWaitFence);
                                return result == VK_SUCCESS ? null
                                        : new IllegalStateException("present image: vkQueueSubmit failed with " + result);
                            } catch (Throwable error) {
                                return error;
                            }
                        }

                        @Override
                        public int present(long swapchainHandle, int imageIndex, long renderFinishedSemaphore) {
                            org.soutalab.facet.vulkan.hal.SwapchainAccess access =
                                    VulkanContext.this.presentEngine.swapchainAccess();
                            access.lock();
                            try (MemoryStack stack = MemoryStack.stackPush()) {
                                org.lwjgl.vulkan.VkPresentInfoKHR present =
                                        org.lwjgl.vulkan.VkPresentInfoKHR.calloc(stack).sType$Default()
                                                .pWaitSemaphores(stack.longs(renderFinishedSemaphore))
                                                .swapchainCount(1)
                                                .pSwapchains(stack.longs(swapchainHandle))
                                                .pImageIndices(stack.ints(imageIndex));
                                return VulkanContext.this.queueAccess.present(
                                        VulkanContext.this.queue, present);
                            } finally {
                                access.unlock();
                            }
                        }
                    });
            this.asyncPresentSubmitter.setOnBatchDropped(batch -> {
                if (batch != null) {
                    batch.markDropped();
                }
            });
            Runnable hook = this.asyncPreAcquireHook;
            if (hook != null) {
                this.asyncPresentSubmitter.setPostDirectPresentHook(hook);
            }
        }
        return this.asyncPresentSubmitter;
    }

    /**
     * Moves the registered compute-timeline wait onto the batch it was registered for. Runs on the render thread,
     * where the batch is detached: the present worker submits the batch later, and by then the render thread may
     * have registered the next frame's wait.
     */
    private volatile PipelinedRenderThread pipelinedRenderThread;
    private long pendingRenderTicket;

    void facet$registerPipelinedRenderThread(PipelinedRenderThread thread) {
        this.pipelinedRenderThread = thread;
    }

    void facet$notePendingRenderTicket(long ticket) {
        if (ticket > this.pendingRenderTicket) {
            this.pendingRenderTicket = ticket;
        }
    }

    private void takeGraphicsTimelineWait(SharedBatch batch) {
        batch.waitTimelineSemaphore = this.pendingGraphicsWaitTimelineSemaphore;
        batch.waitTimelineValue = this.pendingGraphicsWaitTimelineValue;
        batch.waitTimelineStageMask = this.pendingGraphicsWaitTimelineStageMask;
        this.pendingGraphicsWaitTimelineSemaphore = VK_NULL_HANDLE;
        this.pendingGraphicsWaitTimelineValue = 0L;
        this.pendingGraphicsWaitTimelineStageMask = 0;
        batch.renderTicket = this.pendingRenderTicket;
        this.pendingRenderTicket = 0L;
    }

    /** {@return whether this context can offload the current pending batch + direct present to the async worker}. */
    public boolean facet$canAsyncPresent() {
        return AsyncPresentSubmitter.ENABLED
                && !this.deviceLost
                && this.usable
                && this.frameTimeline != null
                && this.presentEngine != null
                && !this.pendingBatchedSubmits.isEmpty();
    }

    /**
     * Detaches the pending batch on the render thread (pre-allocating its timeline value in strict
     * submission order and committing GL layout recordings) and hands {@code vkQueueSubmit} and
     * {@code vkQueuePresentKHR} to the dedicated FIFO worker thread.
     */
    public void facet$enqueueAsyncBatchAndPresent(long swapchainHandle,
            org.soutalab.facet.vulkan.hal.PresentEngine.BorrowedImage borrowed, long renderFinished) {
        facet$detachBatchAndPresent(swapchainHandle, borrowed, renderFinished);
        if (!Thread.holdsLock(this)) {
            facet$runSubmittedHiZReductions();
        }
    }

    private synchronized void facet$detachBatchAndPresent(long swapchainHandle,
            org.soutalab.facet.vulkan.hal.PresentEngine.BorrowedImage borrowed, long renderFinished) {
        SharedBatch batch = this.pendingBatch;
        this.pendingBatch = null;
        takeGraphicsTimelineWait(batch);
        final java.util.function.LongConsumer reduction = this.pendingHiZReduction;
        this.pendingHiZReduction = null;
        AsyncPresentSubmitter<SharedBatch, DeferredSubmit> submitter = ensureAsyncPresentSubmitter();
        java.util.ArrayList<DeferredSubmit> entries = submitter.borrowEntriesList();
        entries.clear();
        entries.addAll(this.pendingBatchedSubmits);
        this.pendingBatchedSubmits.clear();
        if (this.frameTimeline != null && !entries.isEmpty() && batch.timelineValue == 0L) {
            synchronized (this.timelineValueLock) {
                batch.timelineValue = this.frameTimeline.nextValue();
            }
        }
        for (DeferredSubmit entry : entries) {
            if (entry.commandBuffer != null) {
                VulkanGlTexture.commitLayoutRecording(entry.commandBuffer);
            }
        }
        Runnable flushHook = this.postBatchFlushHook;
        if (flushHook != null && !facet$recordingOpen() && !facet$hasPendingBatchedSubmits()) {
            flushHook.run();
        }
        final long batchTimelineValue = batch.timelineValue;
        // (the commit loop above covers every entry, external ones included - see
        // facet$flushBatchedSubmits for the #1494 ordering rule)
        submitter.enqueue(batch, entries, swapchainHandle, borrowed, renderFinished);
        facet$queueHiZReduction(reduction, batchTimelineValue);
    }

    /** {@return whether this context can offload a composed (pre-recorded blit) present to the async worker}. */
    public boolean facet$canAsyncComposedPresent() {
        return AsyncPresentSubmitter.ENABLED
                && !this.deviceLost
                && this.usable
                && this.frameTimeline != null;
    }

    /**
     * Detaches any pending deferred batch on the render thread and hands the batch submission,
     * the pre-recorded blit {@code vkQueueSubmit}, and {@code vkQueuePresentKHR} to the dedicated
     * FIFO worker thread so composed presents (e.g. under {@code FACET_BORROW_BYPASS reason=main-sampled})
     * do not block the render thread on FIFO vsync.
     */
    public void facet$enqueueAsyncComposedPresent(long swapchainHandle, long recordedCommandBuffer,
            int imageIndex, long acquireSemaphore, long renderFinished, long acquireWaitFence) {
        facet$detachComposedPresent(swapchainHandle, recordedCommandBuffer, imageIndex, acquireSemaphore,
                renderFinished, acquireWaitFence);
        if (!Thread.holdsLock(this)) {
            facet$runSubmittedHiZReductions();
        }
    }

    private synchronized void facet$detachComposedPresent(long swapchainHandle, long recordedCommandBuffer,
            int imageIndex, long acquireSemaphore, long renderFinished, long acquireWaitFence) {
        AsyncPresentSubmitter<SharedBatch, DeferredSubmit> submitter = ensureAsyncPresentSubmitter();
        SharedBatch batch = null;
        java.util.ArrayList<DeferredSubmit> entries = null;
        java.util.function.LongConsumer reduction = null;
        long batchTimelineValue = 0L;
        if (this.pendingBatch != null && !this.pendingBatchedSubmits.isEmpty()) {
            batch = this.pendingBatch;
            this.pendingBatch = null;
            takeGraphicsTimelineWait(batch);
            reduction = this.pendingHiZReduction;
            this.pendingHiZReduction = null;
            entries = submitter.borrowEntriesList();
            entries.clear();
            entries.addAll(this.pendingBatchedSubmits);
            this.pendingBatchedSubmits.clear();
            if (this.frameTimeline != null && batch.timelineValue == 0L) {
                synchronized (this.timelineValueLock) {
                    batch.timelineValue = this.frameTimeline.nextValue();
                }
            }
            for (DeferredSubmit entry : entries) {
                if (entry.commandBuffer != null) {
                    VulkanGlTexture.commitLayoutRecording(entry.commandBuffer);
                }
            }
            Runnable flushHook = this.postBatchFlushHook;
            if (flushHook != null && !facet$recordingOpen() && !facet$hasPendingBatchedSubmits()) {
                flushHook.run();
            }
            batchTimelineValue = batch.timelineValue;
        }
        submitter.enqueueComposed(batch, entries, swapchainHandle, recordedCommandBuffer, imageIndex,
                acquireSemaphore, renderFinished, acquireWaitFence, null);
        facet$queueHiZReduction(reduction, batchTimelineValue);
    }

    /**
     * Queues a submitted or detached batch's Hi-Z reduction. The batch itself may still be waiting on the present
     * worker: a timeline wait may be submitted before the submission that signals it. The caller holds the lock.
     */
    private void facet$queueHiZReduction(java.util.function.LongConsumer reduction, long batchTimelineValue) {
        if (reduction != null) {
            this.submittedHiZReductions.addLast(() -> reduction.accept(batchTimelineValue));
        }
    }

    /** Waits until all offloaded async submit/present jobs have finished on the worker thread. */
    public void facet$awaitAsyncPresentIdle() {
        AsyncPresentSubmitter<SharedBatch, DeferredSubmit> submitter = this.asyncPresentSubmitter;
        if (submitter != null) {
            submitter.awaitIdle();
        }
    }

    java.util.List<AsyncPresentSubmitter.Verdict> facet$drainAsyncPresentVerdicts() {
        AsyncPresentSubmitter<SharedBatch, DeferredSubmit> submitter = this.asyncPresentSubmitter;
        return submitter == null ? java.util.Collections.emptyList() : submitter.drainVerdicts();
    }

    String facet$asyncPresentTimingSummary() {
        AsyncPresentSubmitter<SharedBatch, DeferredSubmit> submitter = this.asyncPresentSubmitter;
        if (submitter == null) {
            return "asyncPresent=0";
        }
        return "asyncPresent=" + submitter.asyncEnqueues()
                + " workerSubmitMs=" + (submitter.workerSubmitNanos() / 1_000_000L)
                + " workerQueueMs=" + (submitter.workerQueueNanos() / 1_000_000L)
                + " stalls=" + submitter.stalls()
                + " staleDropped=" + submitter.staleDropped()
                + " slowWaits=" + submitter.slowWaits();
    }

    /** Runs {@code task} on the present worker whenever it has no frame to send; see {@link LoadingScreenSurface}. */
    void startPresentIdleTask(AsyncPresentSubmitter.IdleTask task) {
        ensureAsyncPresentSubmitter().startIdleTask(task);
    }

    /** {@return whether the idle task has stopped and its last run is over}. */
    boolean stopPresentIdleTask() {
        AsyncPresentSubmitter<SharedBatch, DeferredSubmit> submitter = this.asyncPresentSubmitter;
        return submitter == null || submitter.stopIdleTask(FacetWindow::sdlPumpEvents);
    }

    private void closeAsyncPresentSubmitter() {
        PipelinedRenderThread renderThread = this.pipelinedRenderThread;
        if (renderThread != null) {
            renderThread.drain();
        }
        AsyncPresentSubmitter<SharedBatch, DeferredSubmit> submitter = this.asyncPresentSubmitter;
        if (submitter != null) {
            submitter.awaitIdle();
            submitter.close();
            this.asyncPresentSubmitter = null;
        }
    }

    /**
     * {@return whether deferred entries are still queued for the next
     * {@link #facet$flushBatchedSubmits()}}: work that has been recorded but not yet
     * submitted. A teardown gate reads this because submitting is what turns a recorded
     * reference into a completable one - destroying what an unsubmitted entry names
     * would strand the entry itself, and flushing from inside a gate would hide the
     * caller's own ordering bug (the flush belongs to the caller's settle, M4). The
     * checkpoint hook above reads it for the dual reason: a stamp may only land once
     * no later batch is already pending (INV-1b).
     */
    public boolean facet$hasPendingBatchedSubmits() {
        return !this.pendingBatchedSubmits.isEmpty();
    }

    /** {@return how many deferred batches are queued but not yet submitted} (#1626 instrument:
     * the retire-queue frame-path flushes log this so a leg can prove whether a standalone
     * deferred batch was still outside the frame scheduler's currency at flush time). */
    public int facet$pendingBatchedSubmitCount() {
        return this.pendingBatchedSubmits.size();
    }

    /**
     * Registers the post-flush checkpoint hook (see {@link #postBatchFlushHook}).
     * Called once, by the terrain backend's constructor; a later registration
     * replaces the earlier one.
     */
    public void facet$setPostBatchFlushHook(Runnable hook) {
        this.postBatchFlushHook = hook;
    }

    /**
     * {@return whether every submission this context has made is confirmed complete}:
     * on a timeline device, the GPU-confirmed counter has reached the last allocated
     * value; on the fence path, no deferred submission is outstanding - the counter
     * only falls in {@link #facet$reclaimDeferred}, which a poll or a bounded wait
     * reaches only past a fence the driver has confirmed, so zero outstanding is the
     * idle-confirmed state, not merely an unobserved one. Unsubmitted entries are not
     * this method's subject (they are {@link #facet$hasPendingBatchedSubmits()}'s):
     * a caller composing the two answers has "nothing recorded, nothing in flight,
     * nothing unconfirmed", which is the quiescence a destructive teardown requires
     * (T3 design section 5.2, condition (4)).
     */
    public boolean facet$isSubmissionCompleted() {
        boolean graphicsDone = this.frameTimeline != null
                ? this.frameTimeline.completedValue() == this.frameTimeline.lastAllocatedValue()
                : this.deferredSubmitsOutstanding == 0;
        boolean computeDone = this.asyncComputeQueue == null || this.asyncComputeQueue.isIdle();
        return graphicsDone && computeDone;
    }

    /** Entry-count cap per submit chunk; the byte budget below is the binding limit. */
    private static final int SUBMIT_CHUNK = 128;

    /**
     * Estimated MemoryStack budget for one {@link #submitChunk} scope (q-facet-v040-1333).
     * The scope holds the whole {@code VkSubmitInfo} array plus every group's command-pointer,
     * semaphore-handle, stage and timeline-value buffers until {@code vkQueueSubmit} returns,
     * so its size grows with the chunk - the same batch-accumulation shape that crashed the
     * texture drain in q-facet-v040-1331. Chunking by entry count alone did not bound it:
     * 128 groups already estimate 18-27 KiB, and per-entry semaphore counts are uncapped.
     * 16 KiB leaves most of the 64 KiB stack to frames the caller already holds.
     */
    static final int SUBMIT_CHUNK_STACK_BUDGET = 16 * 1024;

    /**
     * Conservative per-entry stack estimate for {@link #submitChunk}: one {@code VkSubmitInfo}
     * (72 B), one command pointer (8 B) and alignment/slack, plus per wait semaphore a handle,
     * a stage and a timeline value (8+4+8 B) and per signal semaphore a handle and a value
     * (8+8 B). Group coalescing only makes the real scope smaller than the sum.
     */
    static int submitEntryStackBytes(int waitSemaphores, int signalSemaphores) {
        return 128 + waitSemaphores * 20 + signalSemaphores * 16;
    }

    /**
     * End index (exclusive) of the next submit chunk starting at {@code from}: at most
     * {@link #SUBMIT_CHUNK} entries and at most {@link #SUBMIT_CHUNK_STACK_BUDGET} estimated
     * stack bytes, but always at least one entry so a single oversize entry still submits.
     */
    static int planSubmitChunkEnd(int[] entryBytes, int from, int limit) {
        int end = from;
        int bytes = 0;
        while (end < limit && end - from < SUBMIT_CHUNK) {
            int entry = entryBytes[end];
            if (end > from && bytes + entry > SUBMIT_CHUNK_STACK_BUDGET) {
                break;
            }
            bytes += entry;
            end++;
        }
        return end;
    }

    /** {@return the filled prefix count}, writing group sizes into {@code sizes} instead of allocating one. */
    /** Writes group sizes into {@code sizes} and {@return how many were written}. */
    static int planSubmitGroupsInto(boolean[] barriers, int length, int[] sizes) {
        int n = 0;
        for (int i = 0; i < length;) {
            int end = i + 1;
            if (!barriers[i]) {
                while (end < length && !barriers[end]) end++;
            }
            sizes[n++] = end - i;
            i = end;
        }
        return n;
    }

    /**
     * Coalesces contiguous entries into the minimum number of {@code VkSubmitInfo} groups that preserve
     * exact Vulkan semaphore semantics: a {@code VkSubmitInfo} waits on its {@code pWaitSemaphores}
     * before executing all its {@code pCommandBuffers} in order and signals its {@code pSignalSemaphores}
     * after all of them complete. Therefore an entry may join the current group whenever the previous
     * entry has no signals and the current entry has no waits (e.g. a wait-only frame command buffer
     * followed by a signal-only present transition coalesces into ONE {@code VkSubmitInfo}).
     */
    static int planSubmitGroupsInto(boolean[] hasWaits, boolean[] hasSignals, int length, int[] sizes) {
        int n = 0;
        for (int i = 0; i < length;) {
            int end = i + 1;
            while (end < length && !hasSignals[end - 1] && !hasWaits[end]) {
                end++;
            }
            sizes[n++] = end - i;
            i = end;
        }
        return n;
    }

    static long coalescedCommandBuffers;
    static long savedSubmitInfos;

    /**
     * The wait stage for wait {@code w} of an entry: the caller's stage when one was supplied for that
     * index, {@code VK_PIPELINE_STAGE_ALL_COMMANDS_BIT} otherwise. {@code facet$submitDeferredFrame}
     * takes the caller's arrays unchecked, so a stage array that is null or shorter than the semaphore
     * array must degrade to the conservative stage here rather than throw out of the batch flush
     * (the frame-boundary AIOOBE this guards was invisible for a full day because the catching seats
     * recorded only the exception message, with no stack).
     */
    private static int waitStageAt(DeferredSubmit entry, int w) {
        return entry.waitStages != null && w < entry.waitStages.length
                ? entry.waitStages[w]
                : org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
    }

    /** Scratch for {@link #submitChunk}: rebuilt at the head of each call, never retained. */
    private boolean[] submitChunkWaits = new boolean[SUBMIT_CHUNK];
    private boolean[] submitChunkSignals = new boolean[SUBMIT_CHUNK];
    private int[] submitChunkGroups = new int[SUBMIT_CHUNK];
    private int[] submitChunkEntryBytes = new int[SUBMIT_CHUNK];

    /**
     * Batch composition counters (item 529, I3/I4), accumulated by {@link #submitChunk}'s per-entry
     * loop - which already reads every entry's semaphore arrays to plan the submit groups - and read
     * back by {@link #submitBatch} after the chunk loop. {@code submitBatch} resets both at entry;
     * they replace the dedicated composition scan {@code submitBatch} used to run over the whole
     * entry list after submission, a second full pass per flush whose field reads duplicated the
     * submit loop's own. Access follows the same single-submitter discipline as
     * {@link #flushBatchScratch}: a game-thread flush first idles the async presenter, so a worker
     * submission never overlaps one.
     */
    private int submitChunkFrameEntries;
    private int submitChunkSemaphoreEntries;

    /**
     * Issue #1878 instrument: the failing batch's composition, formatted by
     * {@link #formatBatchSubmitDetail} at the head of {@link #submitBatch} (after the
     * deferred-batch expansion and the timeline allocation, so it describes exactly what
     * is about to reach the queue) and printed as {@code FACET_BATCH_SUBMIT_DETAIL} when a
     * chunk submit fails. The PR #2029 line names the failing batch's serial and timeline
     * value but not what the batch waited on or carried, so a submit that returns
     * VK_ERROR_DEVICE_LOST could not be separated into "the batch waited on a compute
     * timeline value that was never submitted/signalled" versus "a command buffer in the
     * batch faulted" versus "the device was already lost". Access follows the same
     * single-submitter discipline as {@link #flushBatchScratch}.
     */
    private String lastSubmitDetail;

    /**
     * Grow-only scratch for the per-entry arrays {@link #submitBatch} fills to build
     * {@link #lastSubmitDetail} (#1822): the arrays are written and read inside the one
     * call and never escape it, so allocating five fresh arrays per batch was pure
     * transient churn on every flush (frame submits and upload batches alike). Only
     * the first {@code entries.size()} slots are live per call; the formatter's
     * entry-count form ignores the stale tail. Access follows the same
     * single-submitter discipline as {@link #lastSubmitDetail}.
     */
    private int[] submitDetailFrameSlots = new int[SUBMIT_CHUNK];
    private boolean[] submitDetailExternalFlags = new boolean[SUBMIT_CHUNK];
    private long[] submitDetailCommandBufferAddresses = new long[SUBMIT_CHUNK];
    private int[] submitDetailWaitCounts = new int[SUBMIT_CHUNK];
    private int[] submitDetailSignalCounts = new int[SUBMIT_CHUNK];
    private int[] submitDetailContentFlags = new int[SUBMIT_CHUNK];

    /**
     * Issue #1878 instrument: the always-on burst-window census over the
     * batches this context submits, fed from the same per-entry content
     * flags the loop beside it already computes for
     * {@link #lastSubmitDetail} - counters only, no per-submit formatting,
     * so the census adds no timing-class work of its own to the path it
     * observes. Access follows the same single-submitter discipline as
     * {@link #lastSubmitDetail}.
     */
    private final BurstSubmitCensus burstSubmitCensus = new BurstSubmitCensus();

    /**
     * Per-entry content flags for the #1878 bisect instrument, rendered as the
     * {@code /k=} suffix by {@link #formatBatchSubmitDetail}: what a plain
     * "deferred" entry actually carries, which the kind/cb/w/s form cannot
     * separate. T = texture staging slices ride this entry, U = the entry's
     * copies read upload-ring slots, R = the entry arrived as a deferred
     * primary-CB resolver (pack worker ticket), G = a recording frame
     * generation claims this entry (#1494 K4 stamp).
     */
    static final int SUBMIT_CONTENT_TEXTURE_STAGING = 1;
    static final int SUBMIT_CONTENT_UPLOAD_RING = 2;
    static final int SUBMIT_CONTENT_RESOLVER = 4;
    static final int SUBMIT_CONTENT_FRAME_GENERATION = 8;

    /**
     * Formats one batched submit's composition for the failure line: the batch identity,
     * the cross-queue timeline wait it carries (semaphore handle, value, stage mask), and
     * per entry its kind (frame slot / external / plain deferred), command buffer address
     * (0 when none), and wait/signal semaphore counts. Pure and device-free so the format
     * stays unit-testable.
     */
    static String formatBatchSubmitDetail(long serial, long timelineValue,
            long waitTimelineSemaphore, long waitTimelineValue, int waitTimelineStageMask,
            boolean resolverBatch, int[] frameSlots, boolean[] externalFlags,
            long[] commandBufferAddresses, int[] waitCounts, int[] signalCounts) {
        return formatBatchSubmitDetail(serial, timelineValue,
                waitTimelineSemaphore, waitTimelineValue, waitTimelineStageMask,
                resolverBatch, frameSlots, externalFlags,
                commandBufferAddresses, waitCounts, signalCounts, frameSlots.length);
    }

    /**
     * As {@link #formatBatchSubmitDetail(long, long, long, long, int, boolean, int[],
     * boolean[], long[], int[], int[])}, reading only the first {@code entryCount}
     * slots of each array, so a caller can pass grow-only scratch arrays whose tail
     * holds stale values from an earlier, larger batch (#1822). The rendered string
     * is identical to formatting exact-length copies of the first {@code entryCount}
     * slots.
     */
    static String formatBatchSubmitDetail(long serial, long timelineValue,
            long waitTimelineSemaphore, long waitTimelineValue, int waitTimelineStageMask,
            boolean resolverBatch, int[] frameSlots, boolean[] externalFlags,
            long[] commandBufferAddresses, int[] waitCounts, int[] signalCounts,
            int entryCount) {
        return formatBatchSubmitDetail(serial, timelineValue,
                waitTimelineSemaphore, waitTimelineValue, waitTimelineStageMask,
                resolverBatch, frameSlots, externalFlags,
                commandBufferAddresses, waitCounts, signalCounts, null, entryCount);
    }

    /**
     * As the counted form, plus a per-entry content-flag suffix ({@code /k=}
     * followed by the letters of {@link #SUBMIT_CONTENT_TEXTURE_STAGING} and
     * its siblings, or {@code -} when an entry carries none) so a failing
     * batch's plain deferred entries can be separated by what they carry in a
     * bisect (#1878). A null {@code contentFlags} renders exactly the counted
     * form, with no suffix.
     */
    static String formatBatchSubmitDetail(long serial, long timelineValue,
            long waitTimelineSemaphore, long waitTimelineValue, int waitTimelineStageMask,
            boolean resolverBatch, int[] frameSlots, boolean[] externalFlags,
            long[] commandBufferAddresses, int[] waitCounts, int[] signalCounts,
            int[] contentFlags, int entryCount) {
        if (entryCount < 0 || entryCount > frameSlots.length
                || entryCount > externalFlags.length
                || entryCount > commandBufferAddresses.length
                || entryCount > waitCounts.length
                || entryCount > signalCounts.length
                || (contentFlags != null && entryCount > contentFlags.length)) {
            throw new IllegalArgumentException("entryCount " + entryCount
                    + " outside the composition arrays");
        }
        StringBuilder detail = new StringBuilder(256);
        detail.append("serial=").append(serial)
                .append(" timelineValue=").append(timelineValue)
                .append(" waitTimeline{sem=").append(waitTimelineSemaphore)
                .append(" value=").append(waitTimelineValue)
                .append(" stage=0x").append(Integer.toHexString(waitTimelineStageMask)).append('}')
                .append(" resolverBatch=").append(resolverBatch)
                .append(" entries=").append(entryCount).append(" [");
        for (int i = 0; i < entryCount; i++) {
            if (i > 0) {
                detail.append(' ');
            }
            detail.append(i).append(':');
            if (frameSlots[i] >= 0) {
                detail.append("frame").append(frameSlots[i]);
            } else if (externalFlags[i]) {
                detail.append("external");
            } else {
                detail.append("deferred");
            }
            detail.append("/cb=").append(commandBufferAddresses[i] == 0L
                    ? "null" : "0x" + Long.toHexString(commandBufferAddresses[i]))
                    .append("/w").append(waitCounts[i])
                    .append("/s").append(signalCounts[i]);
            if (contentFlags != null) {
                detail.append("/k=");
                int flags = contentFlags[i];
                if (flags == 0) {
                    detail.append('-');
                } else {
                    if ((flags & SUBMIT_CONTENT_TEXTURE_STAGING) != 0) {
                        detail.append('T');
                    }
                    if ((flags & SUBMIT_CONTENT_UPLOAD_RING) != 0) {
                        detail.append('U');
                    }
                    if ((flags & SUBMIT_CONTENT_RESOLVER) != 0) {
                        detail.append('R');
                    }
                    if ((flags & SUBMIT_CONTENT_FRAME_GENERATION) != 0) {
                        detail.append('G');
                    }
                }
            }
        }
        detail.append(']');
        return detail.toString();
    }

    /** Frame timeline counter for the failure line; -1 when the read itself fails. */
    private long guardedCompletedValue() {
        if (this.frameTimeline == null) {
            return -1L;
        }
        try {
            return this.frameTimeline.completedValue();
        } catch (Throwable unreadable) {
            return -1L;
        }
    }

    /** Async compute timeline counter for the failure line; -1 when absent or unreadable. */
    private long guardedComputeCompletedValue() {
        if (this.asyncComputeQueue == null) {
            return -1L;
        }
        try {
            return this.asyncComputeQueue.completedValue();
        } catch (Throwable unreadable) {
            return -1L;
        }
    }

    private Throwable submitChunk(java.util.ArrayList<DeferredSubmit> entries, int from, int to, long fence,
            long timelineSemaphore, long timelineValue,
            long waitTimelineSemaphore, long waitTimelineValue, int waitTimelineStageMask) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int chunkSize = to - from;
            if (this.submitChunkWaits.length < chunkSize) {
                this.submitChunkWaits = new boolean[chunkSize];
                this.submitChunkSignals = new boolean[chunkSize];
                this.submitChunkGroups = new int[chunkSize];
            }
            boolean[] waits = this.submitChunkWaits;
            boolean[] signals = this.submitChunkSignals;
            for (int i = from; i < to; i++) {
                DeferredSubmit e = entries.get(i);
                boolean hasWaits = e.waitSemaphores != null && e.waitSemaphores.length > 0;
                boolean hasSignals = e.signalSemaphores != null && e.signalSemaphores.length > 0;
                waits[i - from] = hasWaits;
                signals[i - from] = hasSignals;
                // The batch composition count (item 529, I3/I4) rides this loop: it already reads
                // the two fields the count is made of, so submitBatch no longer re-reads them in a
                // scan of its own after the queue has taken the batch.
                if (e.frameSlot >= 0) {
                    this.submitChunkFrameEntries++;
                }
                if (hasWaits || hasSignals) {
                    this.submitChunkSemaphoreEntries++;
                }
            }
            int groupCount = planSubmitGroupsInto(waits, signals, chunkSize, this.submitChunkGroups);
            int[] groups = this.submitChunkGroups;
            VkSubmitInfo.Buffer submits = VkSubmitInfo.calloc(groupCount, stack);
            int position = from;
            for (int i = 0; i < groupCount; i++) {
                int count = groups[i];
                DeferredSubmit firstEntry = entries.get(position);
                DeferredSubmit lastEntry = entries.get(position + count - 1);
                VkSubmitInfo submit = submits.get(i).sType$Default();
                if (count == 1) {
                    submit.pCommandBuffers(stack.pointers(firstEntry.commandBuffer));
                } else {
                    PointerBuffer pointers = stack.mallocPointer(count);
                    for (int j = 0; j < count; j++) {
                        pointers.put(entries.get(position + j).commandBuffer);
                    }
                    pointers.flip();
                    submit.pCommandBuffers(pointers);
                }
                boolean attachWaitTimeline = i == 0
                        && waitTimelineSemaphore != VK_NULL_HANDLE
                        && waitTimelineValue > 0L;
                boolean attachSignalTimeline = i == groupCount - 1 && timelineValue > 0L;
                int binaryWaits = firstEntry.waitSemaphores == null ? 0 : firstEntry.waitSemaphores.length;
                int binarySignals = lastEntry.signalSemaphores == null ? 0 : lastEntry.signalSemaphores.length;

                if (attachWaitTimeline) {
                    LongBuffer waitHandles = stack.mallocLong(binaryWaits + 1);
                    IntBuffer waitStageBuf = stack.mallocInt(binaryWaits + 1);
                    for (int w = 0; w < binaryWaits; w++) {
                        waitHandles.put(w, firstEntry.waitSemaphores[w]);
                        waitStageBuf.put(w, waitStageAt(firstEntry, w));
                    }
                    waitHandles.put(binaryWaits, waitTimelineSemaphore);
                    waitStageBuf.put(binaryWaits, waitTimelineStageMask);
                    submit.waitSemaphoreCount(binaryWaits + 1);
                    submit.pWaitSemaphores(waitHandles);
                    submit.pWaitDstStageMask(waitStageBuf);
                } else if (binaryWaits > 0) {
                    IntBuffer waitStageBuf = stack.mallocInt(binaryWaits);
                    for (int w = 0; w < binaryWaits; w++) {
                        waitStageBuf.put(w, waitStageAt(firstEntry, w));
                    }
                    submit.waitSemaphoreCount(binaryWaits);
                    submit.pWaitSemaphores(stack.longs(firstEntry.waitSemaphores));
                    submit.pWaitDstStageMask(waitStageBuf);
                }

                if (attachSignalTimeline) {
                    LongBuffer signalHandles = stack.mallocLong(binarySignals + 1);
                    for (int s = 0; s < binarySignals; s++) {
                        signalHandles.put(s, lastEntry.signalSemaphores[s]);
                    }
                    signalHandles.put(binarySignals, timelineSemaphore);
                    submit.pSignalSemaphores(signalHandles);
                } else if (binarySignals > 0) {
                    submit.pSignalSemaphores(stack.longs(lastEntry.signalSemaphores));
                }

                if (attachWaitTimeline || attachSignalTimeline) {
                    // Single VkTimelineSemaphoreSubmitInfo per VkSubmitInfo (chaining two is a VUID
                    // violation): binary entries take 0L, timeline entries carry their real value.
                    org.lwjgl.vulkan.VkTimelineSemaphoreSubmitInfo timelineInfo =
                            org.lwjgl.vulkan.VkTimelineSemaphoreSubmitInfo.calloc(stack)
                                    .sType(org.lwjgl.vulkan.VK12
                                            .VK_STRUCTURE_TYPE_TIMELINE_SEMAPHORE_SUBMIT_INFO);
                    int totalWaits = binaryWaits + (attachWaitTimeline ? 1 : 0);
                    if (totalWaits > 0) {
                        LongBuffer waitValues = stack.mallocLong(totalWaits);
                        for (int w = 0; w < binaryWaits; w++) {
                            waitValues.put(w, 0L);
                        }
                        if (attachWaitTimeline) {
                            waitValues.put(binaryWaits, waitTimelineValue);
                        }
                        timelineInfo.pWaitSemaphoreValues(waitValues);
                    }
                    int totalSignals = binarySignals + (attachSignalTimeline ? 1 : 0);
                    if (totalSignals > 0) {
                        LongBuffer signalValues = stack.mallocLong(totalSignals);
                        for (int s = 0; s < binarySignals; s++) {
                            signalValues.put(s, 0L);
                        }
                        if (attachSignalTimeline) {
                            signalValues.put(binarySignals, timelineValue);
                        }
                        timelineInfo.pSignalSemaphoreValues(signalValues);
                    }
                    submit.pNext(timelineInfo.address());
                }
                position += count;
            }
            try {
                VulkanContext.queueSubmitCalls++;
                long batchedSubmitStarted = System.nanoTime();
                check(this.queueAccess.submit(this.queue, submits, fence), "vkQueueSubmit (batched deferred)");
                batchedSubmitNanos += System.nanoTime() - batchedSubmitStarted;
                batchedSubmitCalls++;
                coalescedCommandBuffers += to - from;
                savedSubmitInfos += (to - from) - groupCount;
            } catch (RuntimeException | LinkageError submitError) {
                return submitError;
            }
        }
        return null;
    }

    /**
     * Submits a detached batch in one {@code vkQueueSubmit}, on whichever thread holds the queue.
     *
     * @return the failure, or null; on failure the caller quarantines the entries through
     *         {@link #abandonFailedBatch} on its own thread
     */
    private Throwable submitBatch(SharedBatch batch, java.util.ArrayList<DeferredSubmit> entries) {
        if (batch != null && batch.renderTicket > 0L) {
            PipelinedRenderThread renderThread = this.pipelinedRenderThread;
            if (renderThread != null) {
                renderThread.awaitTicket(batch.renderTicket);
            }
        }
        if (batch != null && batch.hasDeferredCommandBatches) {
            java.util.ArrayList<DeferredSubmit> expanded = new java.util.ArrayList<>(entries.size() + 4);
            for (int i = 0; i < entries.size(); i++) {
                DeferredSubmit e = entries.get(i);
                AwaitedBatch resolver = e.deferredCommandBatch;
                if (resolver == null) {
                    expanded.add(e);
                    continue;
                }
                e.deferredCommandBatch = null;
                e.resolvedFromResolver = true;
                java.util.List<VkCommandBuffer> resolved = resolver.get();
                if (resolved == null || resolved.isEmpty()) {
                    continue;
                }
                boolean first = true;
                for (int k = 0; k < resolved.size(); k++) {
                    VkCommandBuffer cb = resolved.get(k);
                    if (cb == null) {
                        continue;
                    }
                    if (first) {
                        e.commandBuffer = cb;
                        expanded.add(e);
                        first = false;
                    } else {
                        DeferredSubmit extra = new DeferredSubmit();
                        extra.commandBuffer = cb;
                        extra.externalBuffer = true;
                        extra.resolvedFromResolver = true;
                        extra.batch = e.batch;
                        extra.fence = e.fence;
                        expanded.add(extra);
                    }
                }
            }
            entries = expanded;
        }
        // Stage 2: the batch's timeline value is allocated here, the one point every batch passes on its way
        // to the queue. Allocation order is submission order because the game thread's flush is the only
        // caller; the lock keeps that true even if a second submitting thread ever appears.
        // The value rides the last chunk's last submit info. On a timeline device it is the batch's only
        // confirmation - the batch carries no fence (R-56); on the fallback path the shared fence the last
        // chunk arms confirms the same batch beside it.
        if (this.frameTimeline != null && !entries.isEmpty() && batch.timelineValue == 0L) {
            synchronized (this.timelineValueLock) {
                batch.timelineValue = this.frameTimeline.nextValue();
            }
        }
        // #1494 K7: report this batch's CB handles to the probe, after the
        // deferred-batch expansion above has resolved every entry's buffer,
        // so a borrow begin's CB can be joined to the batch that submitted it.
        if (batch != null && Discrim1494PresentProbe.enabled()) {
            long[] cbHandles = new long[entries.size()];
            for (int i = 0; i < entries.size(); i++) {
                VkCommandBuffer cb = entries.get(i).commandBuffer;
                cbHandles[i] = cb != null ? cb.address() : 0L;
            }
            Discrim1494PresentProbe.noteSubmittedBatch(batch.serial, cbHandles, cbHandles.length,
                    batch.timelineValue);
            // #1494 K18b: this batch's entry census, so the probe's audit can
            // describe the batch that followed the content batch by serial.
            int k18Frame = 0;
            int k18External = 0;
            int k18Deferred = 0;
            for (int i = 0; i < entries.size(); i++) {
                DeferredSubmit e = entries.get(i);
                if (e.frameSlot >= 0) k18Frame++;
                if (e.externalBuffer) k18External++;
                if (e.deferredCommandBatch != null || e.resolvedFromResolver) k18Deferred++;
            }
            Discrim1494PresentProbe.noteK18BatchCensus(batch.serial, entries.size(),
                    k18Frame, k18External, k18Deferred);
        }
        // Issue #1878 instrument: describe this batch as it is about to reach the queue
        // (post-expansion, post-allocation), so a chunk failure below can print what the
        // batch waited on and carried instead of only its serial.
        if (batch != null) {
            int count = entries.size();
            if (this.submitDetailFrameSlots.length < count) {
                this.submitDetailFrameSlots = new int[count];
                this.submitDetailExternalFlags = new boolean[count];
                this.submitDetailCommandBufferAddresses = new long[count];
                this.submitDetailWaitCounts = new int[count];
                this.submitDetailSignalCounts = new int[count];
                this.submitDetailContentFlags = new int[count];
            }
            int[] frameSlots = this.submitDetailFrameSlots;
            boolean[] externalFlags = this.submitDetailExternalFlags;
            long[] commandBufferAddresses = this.submitDetailCommandBufferAddresses;
            int[] waitCounts = this.submitDetailWaitCounts;
            int[] signalCounts = this.submitDetailSignalCounts;
            int[] contentFlags = this.submitDetailContentFlags;
            for (int i = 0; i < count; i++) {
                DeferredSubmit e = entries.get(i);
                frameSlots[i] = e.frameSlot;
                externalFlags[i] = e.externalBuffer;
                commandBufferAddresses[i] = e.commandBuffer == null ? 0L : e.commandBuffer.address();
                waitCounts[i] = e.waitSemaphores == null ? 0 : e.waitSemaphores.length;
                signalCounts[i] = e.signalSemaphores == null ? 0 : e.signalSemaphores.length;
                int flags = 0;
                if (e.textureStagingSlices != null) {
                    flags |= SUBMIT_CONTENT_TEXTURE_STAGING;
                }
                if (e.uploadSlotMask != 0L) {
                    flags |= SUBMIT_CONTENT_UPLOAD_RING;
                }
                if (e.deferredCommandBatch != null || e.resolvedFromResolver) {
                    flags |= SUBMIT_CONTENT_RESOLVER;
                }
                if (e.recordingFrameId >= 0L) {
                    flags |= SUBMIT_CONTENT_FRAME_GENERATION;
                }
                contentFlags[i] = flags;
            }
            this.lastSubmitDetail = formatBatchSubmitDetail(batch.serial, batch.timelineValue,
                    batch.waitTimelineSemaphore, batch.waitTimelineValue, batch.waitTimelineStageMask,
                    batch.hasDeferredCommandBatches, frameSlots, externalFlags,
                    commandBufferAddresses, waitCounts, signalCounts, contentFlags, count);
            // Issue #1878 instrument: fold this batch into the burst-window census from the
            // flags just computed - counters only, no formatting on this path; the census
            // hands back a closed window's line at most once per 30 s window, and printing
            // that one line is the only output the census ever causes here.
            int burstFrameEntries = 0;
            int burstExternalEntries = 0;
            int burstTexture = 0;
            int burstUpload = 0;
            int burstResolver = 0;
            int burstGeneration = 0;
            int burstUnflagged = 0;
            for (int i = 0; i < count; i++) {
                if (frameSlots[i] >= 0) {
                    burstFrameEntries++;
                } else if (externalFlags[i]) {
                    burstExternalEntries++;
                }
                int flags = contentFlags[i];
                if (flags == 0) {
                    burstUnflagged++;
                } else {
                    if ((flags & SUBMIT_CONTENT_TEXTURE_STAGING) != 0) {
                        burstTexture++;
                    }
                    if ((flags & SUBMIT_CONTENT_UPLOAD_RING) != 0) {
                        burstUpload++;
                    }
                    if ((flags & SUBMIT_CONTENT_RESOLVER) != 0) {
                        burstResolver++;
                    }
                    if ((flags & SUBMIT_CONTENT_FRAME_GENERATION) != 0) {
                        burstGeneration++;
                    }
                }
            }
            // Census v2 (#1878 adjudication): presents counts actual
            // vkQueuePresentKHR calls (QueueAccess choke point), and
            // timelineAllocations is the window delta of the timeline's
            // lastAllocatedValue, covering pre-allocation routes too.
            // rawPresentSubmits keeps its own semantics for its consumers.
            String burstClosedLine = this.burstSubmitCensus.noteBatch(System.nanoTime(), count,
                    burstFrameEntries, count - burstFrameEntries - burstExternalEntries,
                    org.soutalab.facet.vulkan.hal.QueueAccess.presentsIssued(),
                    this.frameTimeline == null ? 0L : this.frameTimeline.lastAllocatedValue(),
                    batch.timelineValue,
                    burstTexture, burstUpload, burstResolver, burstGeneration, burstUnflagged);
            // Periodic census print is opt-in (PeriodicLog, default off); counters above run either way.
            if (burstClosedLine != null && PeriodicLog.enabled()) {
                System.err.println("[Facet] " + burstClosedLine);
            }
        }
        long waitTimelineSemaphore = batch.waitTimelineSemaphore;
        long waitTimelineValue = batch.waitTimelineValue;
        int waitTimelineStageMask = batch.waitTimelineStageMask;
        // In chunks: a loading screen can queue hundreds of uploads in one batch (measured on Enigmatica 2 Expert's
        // texture stitch: "OutOfMemoryError: Out of stack space" building one VkSubmitInfo array for all of them on the
        // 64 KiB MemoryStack). Chunks go to the queue in order and only the last arms the shared fence, which the
        // queue signals after every earlier submission - the same completion the single call gave.
        this.submitChunkFrameEntries = 0;
        this.submitChunkSemaphoreEntries = 0;
        if (this.submitChunkEntryBytes.length < entries.size()) {
            this.submitChunkEntryBytes = new int[entries.size()];
        }
        for (int i = 0; i < entries.size(); i++) {
            DeferredSubmit e = entries.get(i);
            this.submitChunkEntryBytes[i] = submitEntryStackBytes(
                    e.waitSemaphores == null ? 0 : e.waitSemaphores.length,
                    e.signalSemaphores == null ? 0 : e.signalSemaphores.length);
        }
        for (int from = 0; from < entries.size();) {
            int to = planSubmitChunkEnd(this.submitChunkEntryBytes, from, entries.size());
            boolean firstChunk = from == 0;
            boolean lastChunk = to == entries.size();
            Throwable failure = submitChunk(entries, from, to, lastChunk ? batch.fence : VK_NULL_HANDLE,
                    lastChunk && batch.timelineValue > 0L ? this.frameTimeline.semaphore() : VK_NULL_HANDLE,
                    lastChunk ? batch.timelineValue : 0L,
                    firstChunk ? waitTimelineSemaphore : VK_NULL_HANDLE,
                    firstChunk ? waitTimelineValue : 0L,
                    firstChunk ? waitTimelineStageMask : 0);
            if (failure != null) {
                // Issue #1878 instrument: print the failing batch's composition and the two
                // timeline counters the separation turns on. A batch whose cross-queue wait
                // value exceeds the compute queue's last submitted value waited on a signal
                // that was never submitted; one within the submitted range but past the
                // completed value waited on a wedged compute queue; one with no wait (or a
                // satisfied wait) puts the fault inside the batch's own command buffers or
                // in an earlier submission. The counter reads are guarded: on a lost device
                // they can themselves fail, and the instrument must never mask the failure.
                System.err.println("[Facet] FACET_BATCH_SUBMIT_DETAIL " + this.lastSubmitDetail
                        + " frameTimeline{lastAllocated=" + (this.frameTimeline == null
                                ? -1L : this.frameTimeline.lastAllocatedValue())
                        + " completed=" + guardedCompletedValue() + "}"
                        + " computeTimeline{lastSubmitted=" + (this.asyncComputeQueue == null
                                ? -1L : this.asyncComputeQueue.lastSubmittedValue())
                        + " completed=" + guardedComputeCompletedValue()
                        + " deviceLost=" + (this.asyncComputeQueue != null
                                && this.asyncComputeQueue.isDeviceLost()) + "}");
                // A failure after an earlier chunk reached the queue is a device-level error (the same call with the
                // same kind of entries just succeeded); the caller's free-everything path is then the lost-device one.
                if (batch != null) {
                    batch.markFailed();
                }
                return failure;
            }
            from = to;
        }
        batchedFlushCalls++;
        this.batchedFlushes++;
        this.batchedSubmissions += entries.size();
        // Item 529, instruments I3/I4: the batch's identity, composition and submission time are recorded here,
        // the one point every batch passes on its way to the queue. The composition counts were accumulated
        // by submitChunk's per-entry loop above (it reads the same fields to plan the submit groups), so no
        // second pass over the entry list runs here; the ring note is four array writes, and the submission
        // time is what a later loss measures the fence's outstanding time from.
        if (entries.isEmpty()) {
            batch.markDropped();
        } else {
            batch.markSubmitted(System.nanoTime());
        }
        this.lastSubmittedBatch = batch;
        this.acceptedBatchRing.record(batch.serial, batch.timelineValue, batch.submittedNanos);
        int frameEntries = this.submitChunkFrameEntries;
        int semaphoreEntries = this.submitChunkSemaphoreEntries;
        batch.frameEntries = frameEntries;
        batch.deferredEntries = entries.size() - frameEntries;
        batch.semaphoreEntries = semaphoreEntries;
        if (CrashBreadcrumbs.enabled()) {
            // R-56: the note's second number is the batch's timeline value - the confirmation a reader can
            // still check after the fact. The serial already rides the first number; the fence is gone from
            // the record because on a timeline device there is none, and on the fallback path the serial is
            // the identity that resolves it.
            CrashBreadcrumbs.note3(CrashBreadcrumbs.BATCH_SUBMIT,
                    (this.generation << 32) | (batch.serial & 0xffffffffL), batch.timelineValue,
                    CrashBreadcrumbs.packBatchComposition(entries.size(), frameEntries, semaphoreEntries));
        }
        return null;
    }

    /**
     * A batch whose submission failed: the entries leave the deferred queue and their resources are quarantined -
     * never freed, because in a multi-chunk batch an earlier chunk may already be executing on the GPU - and the
     * shared fence is quarantined with them. Each entry's {@link DeferredSubmit#slotReclaim} still runs, with the
     * lost-device flag, exactly once: the callback's contract names this path alongside reclaim, and the frame
     * coordinator's slot bookkeeping has no other completion event for a failed batch. Runs on the owning thread.
     */
    private void abandonFailedBatch(SharedBatch batch, java.util.ArrayList<DeferredSubmit> entries) {
        // In a multi-chunk batch, earlier chunks may have reached the GPU.
        // Do not free their VkCommandBuffers or reset/destroy the shared fence.
        this.lastAbandonedBatch = batch;
        this.usable = false;
        this.deviceLost = true;
        // A timeline batch has no fence to quarantine (R-56): the guard leaves the set untouched for it and
        // only the entries' command buffers are held, exactly as the design fixes for the timeline path.
        if (batch != null && batch.fence != VK_NULL_HANDLE) {
            this.quarantinedFences.add(Long.valueOf(batch.fence));
        }
        for (DeferredSubmit entry : entries) {
            this.deferredSubmits.remove(entry);
            this.deferredSubmitsOutstanding--;
            // External entries (S5-D1) are excluded: their buffer is the owner's pool's, and the batch
            // fence above already carries the quarantine for the whole submission.
            if (entry.commandBuffer != null && entry.frameSlot < 0 && !entry.externalBuffer) {
                this.quarantinedCommandBuffers.add(entry.commandBuffer);
            }
            entry.commandBuffer = null;
            if (entry.slotReclaim != null) {
                entry.slotReclaim.accept(Boolean.TRUE);
                entry.slotReclaim = null;
            }
        }
        System.err.println("[Facet] FACET_VULKAN_DEVICE_LOST: quarantined "
                + entries.size() + " deferred entries without calling the native driver.");
        // Issue #1878 instrument (PREREG-1878-SUBMITSEAT, instrument 2): the accepted-batch
        // ring goes on record on this same path, so the fault-candidate range (last accepted
        // serial + 1 .. failed serial) survives even when no failure detail line describes it.
        System.err.println("[Facet] " + this.acceptedBatchRing.format()
                + " failedSerial=" + (batch == null ? -1L : batch.serial));
        // Issue #1878 instrument: the burst window the loss landed in goes on record here,
        // on the one path every failed batched submit passes, so the census survives a loss
        // that no failure detail line describes (PREREG Band B).
        String burstLostLine = this.burstSubmitCensus.noteDeviceLost(System.nanoTime(),
                org.soutalab.facet.vulkan.hal.QueueAccess.presentsIssued(),
                this.frameTimeline == null ? 0L : this.frameTimeline.lastAllocatedValue());
        if (burstLostLine != null) {
            System.err.println("[Facet] " + burstLostLine);
        }
    }


    // Stage 2 submit unification: the async presenter worker is gone. The frame's batched submit, the
    // present blit's submit and vkQueuePresentKHR all run on the game thread, in frame order, so no queue
    // access needs a cross-thread join and no batch is ever "on the presenter". The worker's measured win
    // (paired KPI: p50 0.94x on Intel UHD 630 / AMD RX 6400) is deliberately traded for the single-submit
    // shape the overhaul plan fixes for Stage 2; the present cost stays attributed by the swapchain's own
    // present timing counters.

    /**
     * Reclaims every deferred submission whose completion is confirmed, in submission order, without waiting.
     * {@return how many were reclaimed}. A head whose completion is not confirmed ends the walk: the queue
     * executes submissions in order, so nothing newer can have completed either.
     * <p>
     * A timeline-stamped batch head is reclaimed by the frame timeline's counter alone (R-56): the batch
     * carries no fence, so there is nothing to query and - the point that makes the counter-only form legal -
     * nothing for the reclaim to reset. The 01123 proof obligation attaches to {@code vkResetFences}; the
     * two-stage form this replaced existed because a fence-carrying batch's reclaim ended in a reset whose
     * legality only the fence's own observed state could prove (Stage 2 integration leg: a counter-only
     * reclaim over fence-carrying batches produced VUID-vkResetFences-pFences-01123). Entries the counter
     * cannot confirm - no timeline on the device, no value on the batch, no batch at all - keep the fence
     * query below, unchanged.
     * <p>
     * Deliberately does NOT flush the pending batch first: a poll is a reclaim scan, and flushing here made every
     * mid-frame poll fragment the batch into ~1-entry submits (measured: 10.7 flushes/frame, submissions/batch 1.09).
     * Sites whose ordering or arming actually requires the queue to see the pending work call
     * {@link #facet$flushBatchedSubmits()} themselves - the awaits, the one-copy submit, the present path, the
     * frame boundary and the slot wait all do. Pending entries left unflushed are simply "not complete": their
     * fences are unarmed and read NOT_READY, which is the truthful answer a poll owes.
     */
    public int facet$pollDeferredSubmits() {
        return facet$pollDeferredSubmits(-1L);
    }

    /**
     * {@return the frame timeline's completed counter value}, reusing the previous poll's read when
     * no submission has been issued since it (see {@link #timelineCompletedCache}). The frame's
     * confirm points poll in bursts - the slot wait polls, then the frame-boundary poll runs in the
     * same breath - and each uncached read is a {@code vkGetSemaphoreCounterValue} ioctl, a fixed
     * per-frame cost on the submit-confirmation seat that the slow-CPU HD host pays at the same
     * amplified rate as the submit itself (RESIDUAL-1001 section 1.2: per-submit CPU 4.3x the RX
     * host). Callers that already hold a fresher read pass it to
     * {@link #facet$pollDeferredSubmits(long)} and never reach this.
     */
    private long facet$timelineCompletedCached() {
        long submits = batchedSubmitCalls;
        if (this.timelineCompletedCache >= 0L && this.timelineCompletedCacheSubmits == submits) {
            return this.timelineCompletedCache;
        }
        long value = this.frameTimeline.completedValue();
        this.timelineCompletedCache = value;
        this.timelineCompletedCacheSubmits = submits;
        return value;
    }

    /**
     * Polls deferred submissions using an optional caller-supplied completed timeline counter value.
     * When {@code knownCompletedTimelineValue >= 0L}, timeline-backed batches are judged against that value
     * without issuing a redundant {@code vkGetSemaphoreCounterValue} ioctl; when negative, the timeline
     * counter is queried at most once on demand.
     */
    public int facet$pollDeferredSubmits(long knownCompletedTimelineValue) {
        synchronized (this) {
        if (this.deviceLost) {
            throw facet$lostDevice("pollDeferredSubmits after previous loss");
        }
        int reclaimed = 0;
        // Stage 2 + R-56: the timeline's counter, read at most once per poll, is the whole confirmation for a
        // timeline batch: it names the batches worth reclaiming and, while it has not reached a batch's value,
        // settles that batch without any ioctl. It can stand alone because the batch carries no fence - the
        // reclaim below never reaches a vkResetFences for it, so the 01123 proof the two-stage form owed (a
        // counter-only reclaim over fence-carrying batches reset fences whose completion had never been
        // observed through the fence; measured on the Stage 2 integration leg, agera: 9 occurrences, all on
        // batches the counter alone had judged) has no object left to attach to.
        long timelineCompleted = knownCompletedTimelineValue;
        while (!this.deferredSubmits.isEmpty()) {
            DeferredSubmit head = this.deferredSubmits.peek();
            if (head.batch != null && head.batch == this.pendingBatch) {
                // Still in the unflushed batch: its fence is not armed, so it reads NOT_READY - known without the
                // ioctl a vkGetFenceStatus costs.
                break;
            }
            if (head.batch != null && head.batch.submitState() == SharedBatch.SUBMIT_STATE_PENDING) {
                // Detached to AsyncPresentSubmitter but vkQueueSubmit has not been issued yet (e.g. awaiting
                // Facet-Pack-Worker recording/compilation); avoid a futile counter read until submitted.
                break;
            }
            if (head.batch != null && head.batch.timelineValue > 0L && this.frameTimeline != null) {
                if (timelineCompleted < 0L) {
                    timelineCompleted = facet$timelineCompletedCached();
                }
                if (timelineCompleted < head.batch.timelineValue) {
                    // Not reached: the value is signalled by the batch's last submit info in queue order, so
                    // nothing the batch carried can have completed either.
                    break;
                }
                this.deferredSubmits.poll();
                facet$reclaimDeferred(head, false);
                reclaimed++;
                continue;
            }
            if (head.fence == 0L) {
                break;
            }
            int status = vkGetFenceStatus(this.device, head.fence);
            if (status == org.lwjgl.vulkan.VK10.VK_NOT_READY) {
                break;
            }
            if (status == org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST) {
                submitDeviceLost++;
                throw facet$lostDevice("vkGetFenceStatus(deferred)");
            }
            if (status != org.lwjgl.vulkan.VK10.VK_SUCCESS) {
                // OUT_OF_HOST_MEMORY and the like say nothing about the fence's state: leave the entry pending and
                // let a later poll or wait answer it instead of treating an inconclusive result as completion.
                break;
            }
            this.deferredSubmits.poll();
            facet$reclaimDeferred(head, false);
            reclaimed++;
        }
        // The texture queue's frame-side drive point: completions this poll confirmed may have
        // freed staging space, and a budget-deferred batch is re-judged against the new window
        // here rather than waiting for the next texture call site.
        if (this.textureUploadService != null && this.textureUploadService.pendingRequests() > 0) {
            facet$flushTextureUploads();
        }
        return reclaimed;
            }
    }

    /**
     * Boundedly waits on the oldest outstanding deferred submission - the one most likely to have completed and the
     * only one whose completion releases anything the head of the queue still holds - then reclaims it.
     * The wait-outcome matrix is {@link #endCommands}'s: success reclaims, a lost device counts as completion, a
     * timeout or another failure quarantines the resources the queue may still own and latches the context unusable.
     */
    private void facet$awaitOldestDeferredSubmit(String reason) {
        synchronized (this) {
            facet$flushBatchedSubmits();
            DeferredSubmit head = this.deferredSubmits.peek();
            if (head == null) {
                return;
            }
            facet$awaitDeferredEntry(head, reason);
        }
    }

    /**
     * Boundedly waits on the deferred submission identified by {@code token} - the batch serial
     * {@link #facet$submitDeferred} returned. {@return false when the token is no longer tracked because a
     * poll or settle already confirmed it}. Used by owners whose next write would overwrite memory the
     * submission still reads (a texture's staging buffer), so the wait covers only that one submission, never
     * the whole queue.
     */
    public boolean facet$awaitDeferredSubmit(long token, String reason) {
        if (this.deviceLost) {
            throw facet$lostDevice("awaitDeferredSubmit after previous loss");
        }
        if (token == VK_NULL_HANDLE) {
            return false;
        }
        facet$flushBatchedSubmits();
        // Waited for without the lock: the thread that finishes the batch may need it.
        facet$awaitDeferredTokenSubmitted(token, reason);
        synchronized (this) {
            for (DeferredSubmit entry : this.deferredSubmits) {
                if (entry.batch != null && entry.batch.serial == token) {
                    facet$awaitDeferredEntry(entry, reason);
                    return true;
                }
            }
        }
        return false;
    }

    static boolean canReclaimDeferred(int waitResult) {
        // A lost device is completion-equivalent for *pending ownership*, NOT a
        // license to call into a driver whose internal objects may already be gone.
        return waitResult == VK_SUCCESS;
    }

    boolean facet$isDeviceLost() {
        return this.deviceLost;
    }

    IllegalStateException facet$reportDeviceLost(String operation, int result) {
        return facet$lostDevice(operation + " (VkResult=" + result + ")");
    }

    private IllegalStateException facet$lostDevice(String operation) {
        // Item 529, instruments I6/I7: the dump's context section names this context's generation and carries
        // the deferred counters and the submit trail - both existed already and reached no loss report, so a
        // loss log could not say what the queue had been doing in the seconds before the detection.
        CrashBreadcrumbs.dump(operation, "context generation=" + this.generation
                + "\n" + facet$describeDeferred().trim()
                + "\n" + facet$describeSubmitLedger(System.nanoTime())
                + "\n" + SubmitTrail.describe());
        // Item 529, candidate (a): the process-level note a later vkCreateDevice refusal quotes, so the
        // refusal's own record names the loss it is downstream of instead of leaving the join to a
        // reporter's next submission.
        lastDeviceLossReport = facet$deviceLossReport(operation, this.generation,
                System.currentTimeMillis());
        this.usable = false;
        this.deviceLost = true;
        return new IllegalStateException("FACET_VULKAN_DEVICE_LOST at " + operation
                + ": stop all GPU operations. Driver objects/fences are held for process teardown; "
                + "a new Vulkan instance in this process cannot recover this device.");
    }

    /** The process-level loss note's one-line form: the reporting operation, its context generation, the wall time. */
    static String facet$deviceLossReport(String operation, long generation, long whenMillis) {
        return operation + " (context generation " + generation + ", at " + whenMillis + ")";
    }

    /**
     * The {@code vkCreateDevice} refusal's full sentence (item 529, candidate (a)): the result, the device,
     * the parameters the creation was asked with, and - when this process already reported a device loss -
     * that report, so the refusal reads as the loss's downstream rather than as an unrelated crash. Pure
     * and static so the sentence is pinnable without a device.
     */
    static String facet$deviceCreationFailure(int result, String deviceName,
            java.util.List<String> enabledExtensions, String featureSummary, String priorLossReport) {
        StringBuilder message = new StringBuilder(256);
        message.append("vkCreateDevice(").append(deviceName).append(") returned VkResult ").append(result)
                .append(". Enabled extensions: ").append(enabledExtensions)
                .append(". Enabled features: ").append(featureSummary).append('.');
        if (priorLossReport != null) {
            message.append(" A device loss was already reported in this process: ").append(priorLossReport)
                    .append(". This refusal is downstream of that loss - the device was already gone when the"
                            + " reload asked for a new one - not a fresh refusal of a healthy device.");
        } else {
            message.append(" No device loss was reported earlier in this process.");
        }
        return message.toString();
    }

    /** {@return the most recent device-loss report in this process}, or {@code null} when none was reported. */
    static String facet$lastDeviceLossReport() {
        return lastDeviceLossReport;
    }

    /**
     * The attribution a fatal wait adds to its trigger (item 529, instruments I3/I4/I5): how long the wait
     * itself ran, which batch the fence belonged to, and how long that batch had been outstanding. The pair is
     * what separates "the queue died during this wait" from "the queue was already dead when the wait began" -
     * a long outstanding time with a short wait puts the loss before the detection, not inside it. Formatted
     * only on the loss path; a wait that succeeds pays nothing for it.
     */
    private String facet$batchAttribution(DeferredSubmit entry, long waitedNanos) {
        StringBuilder attribution = new StringBuilder(80);
        attribution.append(" waitedMs=").append(waitedNanos / 1_000_000L);
        SharedBatch batch = entry.batch;
        if (batch != null) {
            attribution.append(" batch=g").append(this.generation).append(':').append(batch.serial);
            if (batch.submittedNanos != 0L) {
                attribution.append(" outstandingMs=")
                        .append((System.nanoTime() - batch.submittedNanos) / 1_000_000L);
            }
        }
        return attribution.toString();
    }

    /**
     * Phase 1 pre-submit barrier: ensures {@code batch} has actually been submitted via
     * {@code vkQueueSubmit} (or reached a terminal pre-submit failure/drop state) before any
     * caller starts a bounded GPU-execution wait ({@code vkWaitSemaphores} / {@code vkWaitForFences}).
     * Prevents cold-cache shader compilation on {@code Facet-Pack-Worker} (which parks
     * {@code Facet-PresentSubmit} inside {@link #submitBatch} before {@code vkQueueSubmit}) from
     * tripping the 5s GPU-hang timeout and latching {@code usable = false}.
     */
    private int facet$awaitBatchSubmitted(SharedBatch batch) {
        if (batch == null) {
            return SharedBatch.SUBMIT_STATE_SUBMITTED;
        }
        if (batch == this.pendingBatch) {
            facet$flushBatchedSubmits();
        }
        int state = batch.submitState();
        if (state != SharedBatch.SUBMIT_STATE_PENDING) {
            return state;
        }
        AsyncPresentSubmitter<SharedBatch, DeferredSubmit> submitter = this.asyncPresentSubmitter;
        return batch.awaitSubmitOutcome(
                () -> !this.deviceLost && submitter != null && submitter.isWorkerAlive(),
                PRE_SUBMIT_TIMEOUT_NANOS,
                25L);
    }

    /**
     * Ensures the batch carrying {@code token} has been submitted to {@code vkQueueSubmit} before
     * the caller starts a GPU-execution wait on its timeline value or fence.
     */
    public boolean facet$awaitDeferredTokenSubmitted(long token, String reason) {
        if (this.deviceLost) {
            throw facet$lostDevice("awaitDeferredTokenSubmitted(" + reason + ") after previous loss");
        }
        if (token == VK_NULL_HANDLE) {
            return true;
        }
        SharedBatch batch;
        synchronized (this) {
            batch = facet$batchForToken(this.deferredSubmits, token);
        }
        if (batch == null) {
            return true;
        }
        return facet$awaitBatchSubmitted(batch) == SharedBatch.SUBMIT_STATE_SUBMITTED;
    }

    /** The bounded wait itself, on one tracked entry; only an actually signaled fence is recycled. */
    private void facet$awaitDeferredEntry(DeferredSubmit entry, String reason) {
        if (this.deviceLost) {
            throw facet$lostDevice("awaitDeferredEntry after previous loss");
        }
        int submitState = facet$awaitBatchSubmitted(entry.batch);
        if (submitState != SharedBatch.SUBMIT_STATE_SUBMITTED) {
            if (this.deviceLost) {
                throw facet$lostDevice("awaitDeferredEntry(" + reason + ") before vkQueueSubmit");
            }
            if (submitState == SharedBatch.SUBMIT_STATE_DROPPED) {
                // Dropped before vkQueueSubmit (e.g. stale swapchain generation): never owned by the GPU.
                this.deferredSubmits.remove(entry);
                facet$reclaimDeferred(entry, false);
                return;
            }
            if (submitState == SharedBatch.SUBMIT_STATE_PENDING) {
                submitTimeouts++;
            } else {
                submitWaitFailures++;
            }
            this.usable = false;
            this.deferredSubmits.remove(entry);
            this.deferredSubmitsOutstanding--;
            if (entry.externalBuffer) {
                quarantineFence(entry.fence);
            } else {
                quarantine(entry.commandBuffer, entry.fence);
            }
            if (entry.batch != null) {
                entry.batch.pending--;
                entry.batch = null;
            }
            entry.commandBuffer = null;
            entry.uploadSlotMask = 0L;
            if (submitState == SharedBatch.SUBMIT_STATE_FAILED) {
                throw new IllegalStateException("deferred " + reason
                        + " batch failed before vkQueueSubmit (submitWaitFailures=" + submitWaitFailures + ")");
            }
            boolean workerAlive = this.asyncPresentSubmitter != null
                    && this.asyncPresentSubmitter.isWorkerAlive();
            throw new IllegalStateException("deferred " + reason
                    + " batch was not submitted to vkQueueSubmit within "
                    + (PRE_SUBMIT_TIMEOUT_NANOS / 1_000_000_000L)
                    + "s (workerAlive=" + workerAlive + ", submitTimeouts=" + submitTimeouts + ")");
        }
        // A wait that returns has watched completion advance with its own eyes: the poll cache's
        // read predates it and is void from here (see facet$timelineCompletedCached).
        this.timelineCompletedCache = -1L;
        if (entry.batch != null && entry.batch.timelineValue > 0L && this.frameTimeline != null) {
            // R-56: a timeline batch has no fence to wait on; the wait is on the batch's counter value, with
            // the same outcome matrix as the fence wait below.
            facet$awaitDeferredEntryTimeline(entry, reason);
            return;
        }
        long waitStarted = System.nanoTime();
        int waited = vkWaitForFences(this.device, entry.fence, true, SUBMIT_TIMEOUT_NANOS);
        long waitedNanos = System.nanoTime() - waitStarted;
        this.deferredWaits++;
        this.deferredWaitMillis += waitedNanos / 1_000_000L;
        if (waitedNanos / 1_000_000L > this.deferredWaitWorstMillis) {
            this.deferredWaitWorstMillis = waitedNanos / 1_000_000L;
        }
        if (waited == org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST) {
            submitDeviceLost++;
            // DO NOT call reclaimDeferred: it issues vkResetFences, the exact
            // native call in Neeyo's hs_err_pid24484.log crash stack. Keep all
            // handles untouched and stop the renderer.
            throw facet$lostDevice("vkWaitForFences(deferred " + reason + ")"
                    + facet$batchAttribution(entry, waitedNanos));
        }
        if (canReclaimDeferred(waited)) {
            this.deferredSubmits.remove(entry);
            facet$reclaimDeferred(entry, false);
            return;
        }
        if (waited == org.lwjgl.vulkan.VK10.VK_TIMEOUT) {
            submitTimeouts++;
        } else {
            submitWaitFailures++;
        }
        this.usable = false;
        this.deferredSubmits.remove(entry);
        this.deferredSubmitsOutstanding--;
        if (entry.externalBuffer) {
            // S5-D1: only the fence is quarantined - the buffer is the owner's pool's and must never
            // reach the quarantine set this context frees at teardown.
            quarantineFence(entry.fence);
        } else {
            quarantine(entry.commandBuffer, entry.fence);
        }
        if (entry.batch != null) {
            // This entry never reclaims, so its share of the batch count leaves with it: the count then names
            // only entries that can still reclaim. The fence itself stays the quarantine set's property -
            // reclaimDeferred checks the set before it would pool the fence at the count's end, so a sibling
            // reclaiming later cannot reset or pool a fence teardown owns.
            entry.batch.pending--;
            entry.batch = null;
        }
        // The slot confirmation is deliberately not run: the submission is unconfirmed, not lost, and this
        // branch latches the context unusable, so the coordinator submits nothing further against the slot.
        entry.commandBuffer = null;
        entry.uploadSlotMask = 0L;
        if (waited == org.lwjgl.vulkan.VK10.VK_TIMEOUT) {
            throw new IllegalStateException("vkWaitForFences(deferred " + reason + ") did not signal within "
                    + (SUBMIT_TIMEOUT_NANOS / 1_000_000_000L) + "s; the command buffer and fence are quarantined"
                    + " rather than freed (submitTimeouts=" + submitTimeouts + ")");
        }
        throw new IllegalStateException("vkWaitForFences(deferred " + reason + ") did not confirm completion"
                + " and did not time out: result=" + waited + ". The queue may still own the submission, so its"
                + " command buffer and fence are quarantined rather than freed, and the context is marked unusable."
                + " This is not a lost device: only VK_ERROR_DEVICE_LOST is completion-equivalent"
                + " (submitWaitFailures=" + submitWaitFailures + ")");
    }

    /**
     * The bounded wait on a timeline batch's entry (R-56): the fence wait's outcome matrix, restated on the
     * batch's timeline value. Success reclaims; a lost device is reported without reclaiming (no handle
     * recycling is safe, and there is no fence to recycle in any case); a timeout or another failure
     * quarantines the command buffer - the buffer only, there is no fence to hold with it - latches the
     * context unusable and throws. An external entry is the one exception (condition 2, R-66): its buffer
     * is its owner's pool's, so nothing is quarantined for it. The result code comes from
     * {@link org.soutalab.facet.vulkan.hal.FrameTimeline#awaitValueResult(long, long)} so each branch is
     * chosen on the code itself, not on an exception's wording.
     */
    private void facet$awaitDeferredEntryTimeline(DeferredSubmit entry, String reason) {
        SharedBatch batch = entry.batch;
        long waitStarted = System.nanoTime();
        int waited = this.frameTimeline.awaitValueResult(batch.timelineValue, SUBMIT_TIMEOUT_NANOS);
        long waitedNanos = System.nanoTime() - waitStarted;
        this.deferredWaits++;
        this.deferredWaitMillis += waitedNanos / 1_000_000L;
        if (waitedNanos / 1_000_000L > this.deferredWaitWorstMillis) {
            this.deferredWaitWorstMillis = waitedNanos / 1_000_000L;
        }
        if (waited == org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST) {
            submitDeviceLost++;
            // DO NOT call reclaimDeferred: on the fence path it issues vkResetFences, the exact native call
            // in Neeyo's hs_err_pid24484.log crash stack. Keep all handles untouched and stop the renderer.
            throw facet$lostDevice("vkWaitSemaphores(deferred " + reason + ")"
                    + facet$batchAttribution(entry, waitedNanos));
        }
        if (canReclaimDeferred(waited)) {
            this.deferredSubmits.remove(entry);
            facet$reclaimDeferred(entry, false);
            return;
        }
        if (waited == org.lwjgl.vulkan.VK10.VK_TIMEOUT) {
            submitTimeouts++;
        } else {
            submitWaitFailures++;
        }
        this.usable = false;
        this.deferredSubmits.remove(entry);
        this.deferredSubmitsOutstanding--;
        if (entry.externalBuffer) {
            // S5-D1 condition 2, timeline side (R-66): the fence path holds only the entry's fence,
            // because the buffer is the owner's pool's and must never reach the quarantine set this
            // context frees at teardown. This path has no fence to hold in its place, so an external
            // entry is quarantined not at all.
        } else {
            quarantine(entry.commandBuffer, VK_NULL_HANDLE);
        }
        // This entry never reclaims, so its share of the batch count leaves with it: the count then names
        // only entries that can still reclaim. There is no fence for the quarantine set to own here.
        batch.pending--;
        entry.batch = null;
        // The slot confirmation is deliberately not run, as on the fence path: the submission is unconfirmed,
        // not lost, and this branch latches the context unusable.
        entry.commandBuffer = null;
        entry.uploadSlotMask = 0L;
        if (waited == org.lwjgl.vulkan.VK10.VK_TIMEOUT) {
            throw new IllegalStateException("vkWaitSemaphores(deferred " + reason + ") did not reach value "
                    + batch.timelineValue + " within " + (SUBMIT_TIMEOUT_NANOS / 1_000_000_000L)
                    + "s; the command buffer is quarantined rather than freed (submitTimeouts="
                    + submitTimeouts + ")");
        }
        throw new IllegalStateException("vkWaitSemaphores(deferred " + reason + ") did not confirm completion"
                + " and did not time out: result=" + waited + ". The queue may still own the submission, so its"
                + " command buffer is quarantined rather than freed, and the context is marked unusable."
                + " This is not a lost device: only VK_ERROR_DEVICE_LOST is completion-equivalent"
                + " (submitWaitFailures=" + submitWaitFailures + ")");
    }

    /**
     * Waits, bounded per entry, for every deferred submission still outstanding - the "everything submitted has
     * completed" statement {@code settleUploads}, resource growth and teardown need.
     */
    public void facet$settleDeferredSubmits() {
        while (!this.deferredSubmits.isEmpty()) {
            facet$awaitOldestDeferredSubmit("settle");
        }
    }

    /** The deferred-submit counters, appended to the upload-path report. */
    private String facet$describeDeferred() {
        return " deferredSubmits[outstanding=" + this.deferredSubmitsOutstanding
                + " peak=" + this.deferredSubmitsPeak
                + " reclaims=" + this.deferredReclaims
                + " waits=" + this.deferredWaits
                + " waitMillis=" + this.deferredWaitMillis
                + " waitWorstMillis=" + this.deferredWaitWorstMillis
                + " heldAtTeardown=" + this.deferredHeldAtTeardown + "]"
                + " batched=[flushes=" + this.batchedFlushes + " submissions=" + this.batchedSubmissions
                + " pending=" + this.pendingBatchedSubmits.size() + " enabled=" + BATCHED_SUBMITS + "]";
    }

    /**
     * The submit ledger a device-loss dump carries (RD=12 initial-load DEVICE_LOST, q-facet-v040-2075/2092):
     * the counters and the trail name how much was submitted, but not WHICH batch the queue was executing
     * when the driver declared the context guilty - the batch composition (I3) and submission time (I4)
     * were recorded on the batch and reached no loss report. The queue executes in order, so the guilty
     * submission is the oldest batch whose completion was never confirmed: this line brackets it with the
     * newest accepted batch, the newest abandoned batch, the batch at the head of the outstanding queue,
     * and the newest timeline completion a poll observed. All fields are CPU-side numbers read without a
     * driver call, so the line is safe to build after the device is already gone. One leg carrying this
     * line separates the remaining candidates by the head batch's composition class (frame-slot entries,
     * plain deferred entries, semaphore carriers) and by how long it had been outstanding.
     */
    private String facet$describeSubmitLedger(long nowNanos) {
        DeferredSubmit head = this.deferredSubmits.peek();
        return " submitLedger[lastSubmitted=" + facet$formatBatchLedger(this.lastSubmittedBatch, nowNanos)
                + " lastAbandoned=" + facet$formatBatchLedger(this.lastAbandonedBatch, nowNanos)
                + " headOutstanding=" + facet$formatBatchLedger(head != null ? head.batch : null, nowNanos)
                + " timelineCompletedCached=" + this.timelineCompletedCache + "]";
    }

    private static String facet$formatBatchLedger(SharedBatch batch, long nowNanos) {
        if (batch == null) {
            return "none";
        }
        return facet$formatBatchLedger(batch.serial, batch.timelineValue, batch.submittedNanos, nowNanos,
                batch.frameEntries, batch.deferredEntries, batch.semaphoreEntries);
    }

    /** The one batch's ledger form; pure, so the format is pinnable without a device. */
    static String facet$formatBatchLedger(long serial, long timelineValue, long submittedNanos, long nowNanos,
            int frameEntries, int deferredEntries, int semaphoreEntries) {
        String age = submittedNanos > 0L
                ? " ageMs=" + (nowNanos - submittedNanos) / 1_000_000L
                : " ageMs=unsubmitted";
        return "serial=" + serial + " timeline=" + timelineValue + age
                + " entries[f=" + frameEntries + " d=" + deferredEntries + " sem=" + semaphoreEntries + "]";
    }

    /**
     * Copies {@code length} bytes from a native address into a device-local buffer through the cached staging buffer:
     * the source is copied into mapped host-coherent memory, a {@code vkCmdCopyBuffer} is recorded in a one-shot
     * command buffer, submitted, and waited for.
     * <p>
     * The copy size is padded up to a multiple of 4 because Vulkan requires it, so the destination range
     * {@code [destinationOffset, destinationOffset + length)} must be rounded up to 4 bytes by whoever allocated it
     * (the arena does). {@code destinationOffset} itself must already be a multiple of 4. The padding bytes are
     * written as zero, never as uninitialised staging data.
     * <p>
     * Render thread only.
     *
     * @param destination       handle of the destination {@code VkBuffer}
     * @param destinationOffset byte offset in the destination buffer, a multiple of 4
     * @param sourceAddress     native address to copy from
     * @param length            number of bytes to copy; zero performs no work
     */
    public synchronized void uploadToBuffer(long destination, long destinationOffset, long sourceAddress, long length) {
        if (sourceAddress == 0L) {
            throw new IllegalArgumentException("sourceAddress must be a non-null native address");
        }
        requireUploadArguments(destination, destinationOffset, length);
        if (length == 0L) {
            return;
        }
        long paddedLength = alignUp4(length);
        // Reverted to the settled one-copy path on 2026-10-12: the batched form below is written but not wired,
        // because it broke an invariant this path is the home of. A copy that is recorded and left pending names a
        // destination buffer handle, and the callers grow and replace destination buffers in the same frame
        // (VulkanArena.allocate -> VulkanBuffer.ensureCapacity destroys the old VkBuffer, and world teardown destroys
        // whole arenas), so the batch submitted later copied into handles that no longer existed: measured as
        // `vkQueueSubmit returned VkResult -4` (device lost) out of flushUploads on three legs. Batching is only
        // correct once a destination cannot be destroyed or have its segments reused while a copy into it is pending;
        // that is the ownership contract OPT-07 needs, and it is not this unit.
        facet$immediateStagingCopy(destination, destinationOffset, sourceAddress, length, paddedLength);
    }

    /**
     * Records a copy into a buffer this frame, resolved and submitted by {@link #flushUploads()} (OPT-07).
     * <p>
     * The destination is named by the {@link VulkanBuffer} rather than by its handle, so a growth between this call
     * and the flush is transparent: the copy lands in the buffer the object has at flush time, at the same offset
     * (offsets do not move across a growth). A destination released before the flush is skipped and counted. The
     * caller must not need the bytes before the next {@link #flushUploads()}; the frame's own submission calls it
     * before it submits anything that reads them.
     * <p>
     * Render thread only.
     */
    public void uploadToBuffer(VulkanBuffer target, long destinationOffset, long sourceAddress, long length) {
        uploadToBuffer(target, destinationOffset, sourceAddress, length, -1);
    }

    /**
     * The same staging copy, tagged with its producer so the run report can say which subsystem owns the volume.
     * <p>
     * {@code kind} 0 is the arena writer (terrain section meshes and the immediate groups' vertex/index data) and 1
     * is a plain {@link VulkanBuffer} write; -1 keeps the historic untagged path. Added because the upload copy
     * measured 0.68 ms/frame of the frame's 1.18 ms upload phase and the only existing total could not say whether
     * that is the terrain or the immediate path - a 15 GB/run volume with two possible owners.
     */
    public synchronized void uploadToBuffer(VulkanBuffer target, long destinationOffset, long sourceAddress, long length,
            int kind) {
        if (target == null) {
            throw new IllegalArgumentException("target must not be null");
        }
        if (sourceAddress == 0L) {
            throw new IllegalArgumentException("sourceAddress must be a non-null native address");
        }
        requireUploadArguments(target.buffer(), destinationOffset, length);
        if (length == 0L) {
            return;
        }
        long paddedLength = alignUp4(length);
        if (paddedLength <= UPLOAD_SLOT_BYTES) {
            facet$stageUploadPiece(target, destinationOffset, sourceAddress, length, paddedLength);
        } else {
            // D-6 (q-facet-v040-0151): a copy larger than one ring slot used to fall
            // whole into the immediate path - one dedicated submission and a fence
            // wait for a single terrain column (the DGPU_STAGED general column at
            // 84 B/quad crosses the 1 MiB slot past 12,484 quads). The copy is now
            // cut into slot-sized pieces, each staged and batched like any other
            // upload; the pieces land in consecutive destination ranges, so their
            // relative order carries no meaning. Only a piece the ring genuinely
            // cannot take (after the reserve path's own flush/poll/wait) still
            // takes the immediate path, and only that piece pays for it.
            long copied = 0L;
            while (copied < length) {
                long chunkLength = Math.min(UPLOAD_SLOT_BYTES, length - copied);
                facet$stageUploadPiece(target, destinationOffset + copied,
                        sourceAddress + copied, chunkLength, alignUp4(chunkLength));
                copied += chunkLength;
            }
        }
        this.uploadCopyBytes += length;
        if (kind >= 0 && kind < this.uploadCopiesByKind.length) {
            this.uploadCopiesByKind[kind]++;
            this.uploadBytesByKind[kind] += length;
        }
    }

    /**
     * Stages one slot-sized piece of an upload into the ring and enqueues it for
     * {@link #flushUploads()}; a piece the ring cannot take goes through the settled
     * immediate path instead (counted in {@link #uploadFallbackCopies}, so a workload
     * that needs the blocking form says so instead of hiding inside the batch
     * counters). The piece's padded length must not exceed {@link #UPLOAD_SLOT_BYTES}.
     */
    private void facet$stageUploadPiece(VulkanBuffer target, long destinationOffset, long sourceAddress,
            long length, long paddedLength) {
        long stagingOffset = facet$reserveUploadSlot(paddedLength);
        if (stagingOffset < 0L) {
            this.uploadFallbackCopies++;
            facet$immediateStagingCopy(target.buffer(), destinationOffset, sourceAddress, length, paddedLength);
            return;
        }
        long copyStarted = System.nanoTime();
        MemoryUtil.memCopy(sourceAddress, this.uploadRingMapped + stagingOffset, length);
        facet$zeroUploadTail(stagingOffset, length, paddedLength);
        this.uploadCopyNanos += System.nanoTime() - copyStarted;
        this.pendingUploads.add(obtainPendingUpload(target, destinationOffset, stagingOffset, paddedLength));
        this.uploadCopiesBatched++;
    }

    /** The heap-buffer half of {@link #uploadToBuffer(VulkanBuffer, long, long, long)}. */
    public void uploadToBuffer(VulkanBuffer target, long destinationOffset, ByteBuffer source) {
        uploadToBuffer(target, destinationOffset, source, -1);
    }

    /** The heap-buffer half, tagged with its producer like the native-address form. */
    public synchronized void uploadToBuffer(VulkanBuffer target, long destinationOffset, ByteBuffer source, int kind) {
        if (target == null) {
            throw new IllegalArgumentException("target must not be null");
        }
        if (source == null) {
            throw new IllegalArgumentException("source must not be null");
        }
        int length = source.remaining();
        requireUploadArguments(target.buffer(), destinationOffset, length);
        if (length == 0) {
            return;
        }
        long paddedLength = alignUp4(length);
        if (paddedLength <= UPLOAD_SLOT_BYTES) {
            facet$stageUploadPiece(target, destinationOffset, source, 0L, length, paddedLength);
        } else {
            // D-6 (q-facet-v040-0151): the same slot-sized chunking as the
            // native-address form; only a piece the ring cannot take pays for
            // the immediate path.
            long copied = 0L;
            while (copied < length) {
                long chunkLength = Math.min(UPLOAD_SLOT_BYTES, length - copied);
                facet$stageUploadPiece(target, destinationOffset + copied, source, copied,
                        chunkLength, alignUp4(chunkLength));
                copied += chunkLength;
            }
        }
        this.uploadCopyBytes += length;
        if (kind >= 0 && kind < this.uploadCopiesByKind.length) {
            this.uploadCopiesByKind[kind]++;
            this.uploadBytesByKind[kind] += length;
        }
    }

    /**
     * The heap-buffer piece of the chunked upload: copies the
     * {@code [sourceOffset, sourceOffset + length)} window of {@code source} (through
     * a duplicate; the source's own position is left untouched) into a ring slot, or
     * through the immediate path when the ring cannot take the piece.
     */
    private void facet$stageUploadPiece(VulkanBuffer target, long destinationOffset, ByteBuffer source,
            long sourceOffset, long length, long paddedLength) {
        long stagingOffset = facet$reserveUploadSlot(paddedLength);
        ByteBuffer window = source.duplicate();
        window.position((int) (source.position() + sourceOffset));
        window.limit((int) (source.position() + sourceOffset + length));
        if (stagingOffset < 0L) {
            this.uploadFallbackCopies++;
            facet$immediateStagingCopy(target.buffer(), destinationOffset, window, paddedLength);
            return;
        }
        ByteBuffer staging = MemoryUtil.memByteBuffer(this.uploadRingMapped + stagingOffset, (int) paddedLength);
        long copyStarted = System.nanoTime();
        MemoryUtil.memCopy(window, staging);
        facet$zeroUploadTail(stagingOffset, length, paddedLength);
        this.uploadCopyNanos += System.nanoTime() - copyStarted;
        this.pendingUploads.add(obtainPendingUpload(target, destinationOffset, stagingOffset, paddedLength));
        this.uploadCopiesBatched++;
    }

    /**
     * Records a buffer-to-buffer copy into this frame's upload batch, resolved and
     * submitted by {@link #flushUploads()} exactly like a ring-staged
     * {@link #uploadToBuffer(VulkanBuffer, long, long, long)} - except the bytes are
     * already in a device-visible buffer (the terrain staging chunk pool, final-form
     * Step 5), so nothing is memCopied and no ring slot is consumed: the GPU reads
     * {@code [sourceOffset, sourceOffset + length)} of {@code sourceBuffer} directly.
     * <p>
     * The destination is named by the {@link VulkanBuffer} object, so a growth
     * between record and flush is transparent, exactly as on the ring path; a
     * destination released before the flush is skipped and counted. The caller owns
     * the source range's lifetime: it must not be overwritten until the batch has
     * completed (the chunk pool's timeline retirement is that contract's home).
     * {@code sourceOffset} and {@code length} must be multiples of 4 - the producer
     * pads its runs, so no tail handling exists here.
     * <p>
     * Render thread only.
     */
    public synchronized void uploadFromBuffer(VulkanBuffer target, long destinationOffset, long sourceBuffer,
            long sourceOffset, long length, int kind) {
        if (target == null) {
            throw new IllegalArgumentException("target must not be null");
        }
        if (sourceBuffer == VK_NULL_HANDLE) {
            throw new IllegalArgumentException("sourceBuffer must not be VK_NULL_HANDLE");
        }
        requireUploadArguments(target.buffer(), destinationOffset, length);
        if (length == 0L) {
            return;
        }
        if ((sourceOffset & 3L) != 0L || (length & 3L) != 0L) {
            throw new IllegalArgumentException("buffer-to-buffer copies need 4-byte aligned"
                    + " sourceOffset and length: " + sourceOffset + ", " + length);
        }
        this.pendingUploads.add(obtainPendingUpload(target, destinationOffset, sourceBuffer, sourceOffset, length));
        this.uploadCopiesBatched++;
        this.uploadCopyBytes += length;
        if (kind >= 0 && kind < this.uploadCopiesByKind.length) {
            this.uploadCopiesByKind[kind]++;
            this.uploadBytesByKind[kind] += length;
        }
    }

    /**
     * Copies the remaining bytes of a heap buffer into a device-local buffer through the cached staging buffer.
     * The source buffer's position is left untouched; only a duplicate is consumed.
     * <p>
     * Render thread only. The same 4-byte padding contract as
     * {@link #uploadToBuffer(long, long, long, long)} applies to the destination range.
     */
    public synchronized void uploadToBuffer(long destination, long destinationOffset, ByteBuffer source) {
        if (source == null) {
            throw new IllegalArgumentException("source must not be null");
        }
        int length = source.remaining();
        requireUploadArguments(destination, destinationOffset, length);
        if (length == 0) {
            return;
        }
        long paddedLength = alignUp4(length);
        // Same revert as the native-address form above: a pending copy must not outlive its destination buffer.
        facet$immediateStagingCopy(destination, destinationOffset, source, paddedLength);
    }

    /**
     * Picks a memory type index that supports every flag in {@code requiredProperties} and is allowed by
     * {@code typeBits} (the {@code VkMemoryRequirements.memoryTypeBits} of the resource).
     *
     * @param purpose resource description used in the failure message
     * @throws IllegalStateException when no memory type satisfies the request
     */
    public int memoryTypeIndex(int typeBits, int requiredProperties, String purpose) {
        requireUsable();
        for (int i = 0; i < this.memoryProperties.memoryTypeCount(); i++) {
            if ((typeBits & (1 << i)) != 0
                    && (this.memoryProperties.memoryTypes(i).propertyFlags() & requiredProperties) == requiredProperties) {
                return i;
            }
        }
        throw new IllegalStateException("No Vulkan memory type on " + this.deviceName + " satisfies " + purpose
                + " (required flags 0x" + Integer.toHexString(requiredProperties)
                + ", allowed type bits 0x" + Integer.toHexString(typeBits) + ").");
    }

    /**
     * Pure memory-type selector that prefers a type matching {@code requiredProperties | preferredProperties}
     * and falls back to the first type matching {@code requiredProperties} alone. Returns {@code -1} when no
     * type in {@code typeBits} satisfies {@code requiredProperties}.
     */
    static int selectMemoryTypeIndex(int typeBits, int[] typePropertyFlags,
            int requiredProperties, int preferredProperties) {
        int fallback = -1;
        int desired = requiredProperties | preferredProperties;
        for (int i = 0; i < typePropertyFlags.length; i++) {
            if ((typeBits & (1 << i)) == 0) {
                continue;
            }
            int flags = typePropertyFlags[i];
            if ((flags & desired) == desired) {
                return i;
            }
            if (fallback < 0 && (flags & requiredProperties) == requiredProperties) {
                fallback = i;
            }
        }
        return fallback;
    }

    /**
     * Selects a Vulkan memory type matching {@code requiredProperties}, preferring one that also
     * carries {@code preferredProperties} (e.g. {@code VK_MEMORY_PROPERTY_HOST_CACHED_BIT} to avoid
     * Write-Combined CPU read stalls on dGPU ReBAR).
     */
    public int memoryTypeIndexPreferring(int typeBits, int requiredProperties,
            int preferredProperties, String purpose) {
        requireUsable();
        int count = this.memoryProperties.memoryTypeCount();
        int[] flags = new int[count];
        for (int i = 0; i < count; i++) {
            flags[i] = this.memoryProperties.memoryTypes(i).propertyFlags();
        }
        int selected = selectMemoryTypeIndex(typeBits, flags, requiredProperties, preferredProperties);
        if (selected >= 0) {
            return selected;
        }
        throw new IllegalStateException("No Vulkan memory type on " + this.deviceName + " satisfies " + purpose
                + " (required flags 0x" + Integer.toHexString(requiredProperties)
                + ", preferred flags 0x" + Integer.toHexString(preferredProperties)
                + ", allowed type bits 0x" + Integer.toHexString(typeBits) + ").");
    }

    /**
     * Rounds a byte count up to the next multiple of 4, the alignment Vulkan requires for buffer copies.
     */
    static long alignUp4(long value) {
        return (value + 3L) & ~3L;
    }

    /**
     * Adds one bootstrap submission fence wait's duration (BH-27). Kept apart from the queue-wait totals so a report
     * can say which of the two happened: the queue-wide idle is now zero on the normal path, and these are the
     * bounded per-submission waits that replaced it.
     */
    private static void facet$recordBootstrapFenceWait(long startedNanos) {
        long millis = (System.nanoTime() - startedNanos) / 1_000_000L;
        bootstrapSubmitWaitMillis += millis;
        if (millis > bootstrapSubmitWaitWorstMillis) {
            bootstrapSubmitWaitWorstMillis = millis;
        }
    }

    /**
     * Destroys the command pool, the staging buffer, the device and the instance. Safe to call more than once, and
     * safe to call on a context whose creation failed halfway through.
     * <p>
     * Render thread only.
     */
    public void delete() {
        closeAsyncPresentSubmitter();
        if (this.deviceLost) {
            // Let the OS reclaim native resources when the process exits. A
            // vkResetFences dereference already faulted in NVIDIA's driver, so
            // repeating vkDeviceWaitIdle/vkDestroyDevice here risks a second AV.
            System.err.println("[Facet] FACET_VULKAN_DEVICE_LOST: skipping Vulkan driver cleanup "
                    + "after a fatal native device loss; terminate the Minecraft process.");
            if (this.device != null) {
                // The pipeline cache is not destroyed on this path (the device is not to be touched again), but its
                // registry entry must not survive: a successor device reusing this address would otherwise be
                // served this dead device's cache (BH10-06).
                dropPipelineCache(this.device.address());
                // The destructions this device still has queued can never run - the device is not to be touched
                // again - so they are dropped and counted rather than left in the static queue, where a successor
                // backend's drain would execute them against this dead handle (L06-01/BH10-09).
                int droppedRetirements = VulkanRetireQueue.dropFor(this.device.address());
                if (droppedRetirements > 0) {
                    System.err.println("[Facet] FACET_VULKAN_DEVICE_LOST: " + droppedRetirements
                            + " retired destruction(s) of this device were dropped unexecuted");
                }
            }
            return;
        }
        // The prewarm's background compiler stops before anything on the device is waited on or
        // destroyed (fixed teardown order): a compile in flight creates pipelines, and creating
        // against a device whose render passes are being destroyed is the race this ordering
        // exists to exclude.
        closePipelinePrewarm();
        if (this.device != null) {
            final long deviceHandle = this.device.address();
            System.out.println("[Facet] FACET_WAIT_CENSUS bootstrapQueueWaits=" + bootstrapQueueWaits
                    + " bootstrapQueueWaitMillis=" + bootstrapQueueWaitMillis
                    + " bootstrapQueueWaitWorstMillis=" + bootstrapQueueWaitWorstMillis
                    + " submitWithSemaphoresCalls=" + submitWithSemaphoresCalls
                    + " submitTimeouts=" + submitTimeouts
                    + " " + waitOutcomeSummary()
                    + " " + uploadBatchSummary()
                    + " quarantinedCommandBuffers=" + this.quarantinedCommandBuffers.size()
                    + " quarantinedFences=" + this.quarantinedFences.size()
                    + " (the bootstrap submit path waits on the queue, which the API cannot bound; the frame path"
                    + " waits on its own fence with a 5s bound and reports a timeout as a stall)");
            // Every recorded copy is followed by a queue wait, so this only drains work that is already complete.
            //
            // Audit B04: this wait decides whether the quarantined resources may be released, and its result is
            // therefore checked. A device that reports itself idle releases them; a device that is lost releases them
            // too (SUCCESS-equivalent for pending/in-use purposes); a wait that fails for any other reason does NOT,
            // because the queue may still own them and freeing here is the same VUID the quarantine exists to avoid.
            // The resources are then left to the process teardown, and the count is reported.
            int idle = this.queueAccess.deviceWaitIdle(this.device);
            boolean releaseQuarantined = idle == VK_SUCCESS
                    || idle == org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST;
            if (!releaseQuarantined) {
                deviceIdleFailures++;
                System.out.println("[Facet] FACET_WAIT_CENSUS vkDeviceWaitIdle did not confirm the device was idle"
                        + " (result=" + idle + "): " + this.quarantinedCommandBuffers.size() + " quarantined command"
                        + " buffer(s) and " + this.quarantinedFences.size() + " fence(s) are NOT released - the queue"
                        + " may still own them, and freeing here is what VUID-vkFreeCommandBuffers-pCommandBuffers-00047"
                        + " and VUID-vkDestroyFence-fence-01120 describe");
            }
            // The quarantined submissions are released here and only here: the device-wide wait above is the one point
            // where "the queue is finished with them" is a fact. Before this they are neither reset nor freed.
            if (idle == org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST) {
                this.deviceLost = true;
                this.usable = false;
                System.err.println("[Facet] FACET_VULKAN_DEVICE_LOST: teardown wait reported "
                        + "device loss; skipping further native cleanup.");
                // Same disposition as the deviceLost entry above: this device's queued destructions are dropped
                // unexecuted, so no later drain can run them against the dead handle (L06-01/BH10-09). The
                // pipeline cache registry entry is dropped for the same reason (BH10-06).
                dropPipelineCache(deviceHandle);
                int droppedRetirements = VulkanRetireQueue.dropFor(deviceHandle);
                if (droppedRetirements > 0) {
                    System.err.println("[Facet] FACET_VULKAN_DEVICE_LOST: " + droppedRetirements
                            + " retired destruction(s) of this device were dropped unexecuted");
                }
                return;
            }
            if (releaseQuarantined) {
                for (VkCommandBuffer quarantined : this.quarantinedCommandBuffers) {
                    vkFreeCommandBuffers(this.device, facet$poolOf(quarantined), quarantined);
                }
                this.quarantinedCommandBuffers.clear();
                for (Long quarantinedFence : this.quarantinedFences) {
                    vkDestroyFence(this.device, quarantinedFence.longValue(), null);
                }
                this.quarantinedFences.clear();
                // Readback buffers quarantined with them (#364): the same device-wide wait is the point at which the
                // queue is known to be finished with the copies that were writing into them.
                this.readbackQuarantine.releaseAll(this.device);
                // The retire queue's share of this device, drained at the same point and for the same reason: the
                // wait above confirmed this device is idle, and this is the last moment its queued destructions
                // can legally run - after vkDestroyDevice below, an entry left queued would be executed by a
                // successor backend's drain against a dead handle (L06-01/BH10-09). Only this device's entries
                // are drained; another live device's entries are not this wait's to release.
                int drainedRetirements = VulkanRetireQueue.flushFor(deviceHandle);
                if (drainedRetirements > 0) {
                    System.out.println("[Facet] FACET_TEARDOWN destroyed " + drainedRetirements
                            + " retired resource(s) of this device at context delete");
                }
            }
            // Deferred submissions are under the same rule as the quarantine list: released only when the device
            // confirmed idle, otherwise counted as held. The fence pool itself is destroyed either way - on a
            // non-confirming wait the objects are already unreachable, which is what makes destroying them safe.
            // The upload ring is decided here too, under the same rule: the batches read it, so it is destroyed
            // only when a drain confirmed after the flush below makes "no batch is reading the ring" a fact.
            boolean ringDrained = false;
            if (releaseQuarantined) {
                try {
                    // Whatever is still queued was logically submitted already: push it to the queue so the drain
                    // below reclaims real completions rather than entries the GPU never saw.
                    facet$flushBatchedSubmits();
                } catch (RuntimeException | LinkageError ignored) {
                    // Teardown already knows the device state; a failed flush disposes of the entries itself.
                }
                if (this.deviceLost) {
                    // The flush itself reported the loss (its failure path quarantined the batch without
                    // touching handles). The rule at the head of this method applies unchanged: no further
                    // native cleanup. The rule's registry hygiene applies too: the pipeline cache entry and
                    // any retirements queued since the drain above must not survive this device (BH10-06 /
                    // L06-01), the same drops the other device-lost exits make.
                    System.err.println("[Facet] FACET_VULKAN_DEVICE_LOST: teardown flush reported "
                            + "device loss; skipping further native cleanup.");
                    dropPipelineCache(deviceHandle);
                    int droppedRetirements = VulkanRetireQueue.dropFor(deviceHandle);
                    if (droppedRetirements > 0) {
                        System.err.println("[Facet] FACET_VULKAN_DEVICE_LOST: " + droppedRetirements
                                + " retired destruction(s) of this device were dropped unexecuted");
                    }
                    return;
                }
                // The flush armed real submissions AFTER the device-wide wait above, so that wait says nothing
                // about them: reclaiming here without a second confirmation would recycle their command
                // buffers, reset the batch fence and release the ring slots the queue may still be executing
                // against. Wait again - the same "the queue is finished with them" fact the quarantine
                // release above rests on.
                ringDrained = true;
                if (!this.deferredSubmits.isEmpty()) {
                    int drained = this.queueAccess.deviceWaitIdle(this.device);
                    if (drained == org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST) {
                        this.deviceLost = true;
                        this.usable = false;
                        System.err.println("[Facet] FACET_VULKAN_DEVICE_LOST: teardown drain reported "
                                + "device loss; skipping further native cleanup.");
                        // The same registry hygiene as the other device-lost exits: the dead device's
                        // pipeline cache entry and queued retirements must not survive it (BH10-06 /
                        // L06-01).
                        dropPipelineCache(deviceHandle);
                        int droppedRetirements = VulkanRetireQueue.dropFor(deviceHandle);
                        if (droppedRetirements > 0) {
                            System.err.println("[Facet] FACET_VULKAN_DEVICE_LOST: " + droppedRetirements
                                    + " retired destruction(s) of this device were dropped unexecuted");
                        }
                        return;
                    }
                    ringDrained = drained == VK_SUCCESS;
                    if (!ringDrained) {
                        deviceIdleFailures++;
                        System.out.println("[Facet] FACET_WAIT_CENSUS vkDeviceWaitIdle did not confirm"
                                + " the deferred submissions drained (result=" + drained + "): "
                                + this.deferredSubmits.size() + " deferred submission(s) are NOT reclaimed"
                                + " and the upload ring is NOT destroyed - the queue may still own them");
                    }
                }
                if (ringDrained) {
                    while (!this.deferredSubmits.isEmpty()) {
                        facet$reclaimDeferred(this.deferredSubmits.poll(), false);
                    }
                } else {
                    this.deferredHeldAtTeardown = this.deferredSubmits.size();
                    this.deferredSubmits.clear();
                }
            } else {
                this.deferredHeldAtTeardown = this.deferredSubmits.size();
                this.deferredSubmits.clear();
                // The wait did not confirm idle, so this device's queued destructions may not run - and the
                // device is destroyed below regardless, so they never legally can. They are dropped and counted,
                // the same disposition as the held deferred submissions above, rather than left in the static
                // queue for a successor backend's drain to execute against the dead handle (L06-01/BH10-09).
                int droppedRetirements = VulkanRetireQueue.dropFor(deviceHandle);
                if (droppedRetirements > 0) {
                    System.out.println("[Facet] FACET_TEARDOWN " + droppedRetirements
                            + " retired destruction(s) of this device were NOT executed (the teardown wait did not"
                            + " confirm idle) and were dropped; the resources are left to the process teardown");
                }
            }
            if (ringDrained && this.directGlTeardown != null) {
                this.directGlTeardown.run();
                this.directGlTeardown = null;
            }
            if (ringDrained && this.vanillaPostTeardown != null) {
                this.vanillaPostTeardown.run();
                this.vanillaPostTeardown = null;
            }
            for (int i = 0; i < this.idleDeferredFenceCount; i++) {
                vkDestroyFence(this.device, this.idleDeferredFences[i], null);
            }
            this.idleDeferredFenceCount = 0;
            // The bindless binding dies before the shared quad index buffer and the frame-linear ring
            // (plan section 2.1's fixed order). The whole group - bindless, quad index, both staging
            // backings and the upload ring - is gated on ringDrained, the one confirmation that
            // postdates the teardown flush: queued submissions read the staging bytes and the ring,
            // so destroying any of them on an unconfirmed drain is the use-after-free the ring's own
            // gate exists to prevent (DS audit L-4: the staging destroys used to run ungated, beside
            // a comment claiming an idle confirmation that only ringDrained establishes). When the
            // drain did not confirm, the group is left to the process teardown, the same disposition
            // as the held deferred submissions above; the device is destroyed below regardless.
            if (ringDrained) {
                if (this.bindlessBinding != null) {
                    this.bindlessBinding.delete();
                    this.bindlessBinding = null;
                }
                if (this.sharedQuadIndexBuffer != null) {
                    this.sharedQuadIndexBuffer.delete();
                    this.sharedQuadIndexBuffer = null;
                }
                destroyStaging();
                destroyTextureStagingBacking();
                destroyUploadRing();
            } else {
                System.out.println("[Facet] FACET_TEARDOWN the bindless binding, shared quad index"
                        + " buffer, staging backings and upload ring are NOT destroyed (the teardown"
                        + " drain did not confirm idle); they are left to the process teardown");
            }
            savePipelineCache();
            for (Long ballast : EXPERIMENT_BALLAST) {
                freeMemory(this.device, ballast.longValue());
            }
            EXPERIMENT_BALLAST.clear();
            for (CommandLane lane : this.commandLanes) {
                if (lane.pool != this.commandPool) {
                    vkDestroyCommandPool(this.device, lane.pool, null);
                }
            }
            this.commandLanes.clear();
            if (this.commandPool != VK_NULL_HANDLE) {
                vkDestroyCommandPool(this.device, this.commandPool, null);
                this.commandPool = VK_NULL_HANDLE;
            }
            // The slab pools' device memory goes with the device: every slab is freed here (one
            // vkFreeMemory per slab through the census-counted path), before the device itself is destroyed.
            for (SlabAllocator allocator : this.deviceLocalSlabsByType.values()) {
                allocator.delete();
            }
            this.deviceLocalSlabsByType.clear();
            for (SlabAllocator allocator : this.hostVisibleSlabsByType.values()) {
                allocator.delete();
            }
            this.hostVisibleSlabsByType.clear();
            for (SlabAllocator allocator : this.deviceLocalImageSlabsByType.values()) {
                allocator.delete();
            }
            this.deviceLocalImageSlabsByType.clear();
            for (SlabAllocator allocator : this.frameTargetImageSlabsByType.values()) {
                allocator.delete();
            }
            this.frameTargetImageSlabsByType.clear();
            // Stage 2's device children die with the drains above complete and before the device itself:
            // the ring's buffers first (they are ordinary allocations), then the timeline semaphore.
            // The timeline dies last of the three groups because slab collection reads the completed
            // timeline value (the merged completion currency).
            if (this.frameLinearRing != null) {
                this.frameLinearRing.delete();
                this.frameLinearRing = null;
            }
            if (this.asyncComputeQueue != null) {
                this.asyncComputeQueue.delete(ringDrained);
                this.asyncComputeQueue = null;
            }
            if (this.frameTimeline != null) {
                this.frameTimeline.delete();
                this.frameTimeline = null;
            }
            vkDestroyDevice(this.device, null);
            this.device = null;
        }
        this.queue = null;
        this.physicalDevice = null;
        if (this.memoryProperties != null) {
            this.memoryProperties.free();
            this.memoryProperties = null;
        }
        if (this.instance != null) {
            if (this.debugMessenger != VK_NULL_HANDLE) {
                ValidationBridge.destroy(this, this.instance, this.debugMessenger);
                this.debugMessenger = VK_NULL_HANDLE;
            }
            vkDestroyInstance(this.instance, null);
            this.instance = null;
        }
        this.queueFamilyIndex = -1;
        this.computeQueueFamilyIndex = -1;
        this.dedicatedComputeQueueRequested = false;
        this.pendingGraphicsWaitTimelineSemaphore = VK_NULL_HANDLE;
        this.pendingGraphicsWaitTimelineValue = 0L;
        this.pendingGraphicsWaitTimelineStageMask = 0;
        this.deviceName = null;
        this.deviceUuid = null;
    }

    // The per-device pipeline cache registry lives in VulkanPipelineCache (#449 split); these delegate so
    // existing callers and PipelineCacheRegistryTest keep the VulkanContext surface.
    static void registerPipelineCache(long deviceAddress, long cacheHandle) {
        VulkanPipelineCache.register(deviceAddress, cacheHandle);
    }

    /** The pipeline cache created on {@code deviceAddress}, or {@code VK_NULL_HANDLE} if it has none. */
    static long pipelineCacheFor(long deviceAddress) {
        return VulkanPipelineCache.cacheFor(deviceAddress);
    }

    /** Removes the entry for {@code deviceAddress} if it still names {@code cacheHandle}. */
    static void unregisterPipelineCache(long deviceAddress, long cacheHandle) {
        VulkanPipelineCache.unregister(deviceAddress, cacheHandle);
    }

    /** Removes whatever entry {@code deviceAddress} has; for teardown paths that must not serve the device again. */
    static void dropPipelineCache(long deviceAddress) {
        VulkanPipelineCache.drop(deviceAddress);
    }

    /**
     * Creates graphics pipelines through the cache of the device they are created on, and times it: a pipeline the cache does not hold is compiled
     * on the thread that asked, which is the client thread for every pipeline a new draw state needs - a hitch the
     * first time an effect appears. Each creation over 2 ms is logged (bounded by the log limiter) with the running
     * totals, which {@link #pipelineCreationSummary()} also reports.
     */
    public static int createGraphicsPipelines(org.lwjgl.vulkan.VkDevice device,
            org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo.Buffer info, java.nio.LongBuffer pipelines) {
        return createGraphicsPipelines(device, info, pipelines, "unspecified");
    }

    /**
     * As {@link #createGraphicsPipelines(org.lwjgl.vulkan.VkDevice, org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo.Buffer, java.nio.LongBuffer)},
     * plus the identity record item 414 found missing: until now a creation left only its duration and the running
     * totals, so when the summary moved (the measured burst was generations 39-45, inside two milliseconds) nothing
     * anywhere said which shader stages, vertex bindings, render pass or layout any of those generations was built
     * from, and the two hypotheses that turned on it could not be separated. Every creation now prints one
     * {@code FACET_PIPELINE_CREATE} line - generation, the calling site's name for its family, the created handle,
     * and the identity read out of the create info itself - and leaves the same binding in the breadcrumb ring.
     * The tag is exempt from the log limiter (creations are one per distinct state, not per frame), and reading the
     * identity is defensive: a struct this code cannot read must never change whether the pipeline is created.
     *
     * @param site the creating family's name, from the call site ({@code terrain}, {@code immediate-item}, ...)
     */
    public static int createGraphicsPipelines(org.lwjgl.vulkan.VkDevice device,
            org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo.Buffer info, java.nio.LongBuffer pipelines, String site) {
        long start = System.nanoTime();
        int result = vkCreateGraphicsPipelines(device, pipelineCacheFor(device.address()), info, null, pipelines);
        long took = System.nanoTime() - start;
        long generation = ++pipelineCreations;
        pipelineCreationNanos += took;
        if (took > pipelineCreationWorstNanos) {
            pipelineCreationWorstNanos = took;
        }
        if (PipelineCreateCensus.ENABLED) {
            int created = result == VK_SUCCESS ? Math.min(info.remaining(), pipelines.remaining()) : 0;
            PipelineCreateCensus.noteGraphics(site, created, took);
        }
        if (result == VK_SUCCESS) {
            int count = Math.min(info.remaining(), pipelines.remaining());
            if (count > 1) {
                // Generations are per pipeline, not per call, so a multi-create call takes the whole span.
                pipelineCreations += count - 1;
            }
            for (int i = 0; i < count; i++) {
                long handle = pipelines.get(pipelines.position() + i);
                long renderPass = pipelineRenderPass(info, i);
                if (VulkanDiagnostics.enabled()) {
                    System.out.println("[Facet] FACET_PIPELINE_CREATE generation=" + (generation + i)
                            + " site=" + site + " pipeline=0x" + Long.toHexString(handle)
                            + " " + pipelineIdentity(info, i) + " ms=" + took / 1_000_000L
                            + " cache=0x" + Long.toHexString(pipelineCacheFor(device.address())));
                }
                if (CrashBreadcrumbs.enabled()) {
                    CrashBreadcrumbs.note3(CrashBreadcrumbs.PIPELINE_CREATE, generation + i, handle, renderPass);
                }
            }
        }
        if (took > 2_000_000L) {
            FacetLogLimiter.emit("[Facet] FACET_PIPELINE_SLOW ms=" + took / 1_000_000L + " thread="
                    + Thread.currentThread().getName() + " " + pipelineCreationSummary());
        }
        return result;
    }

    /** {@return the render pass the {@code index}-th create info names}, or 0 when it cannot be read. */
    private static long pipelineRenderPass(org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo.Buffer info, int index) {
        try {
            return info.get(info.position() + index).renderPass();
        } catch (RuntimeException | LinkageError unreadable) {
            return 0L;
        }
    }

    /**
     * {@return the identity of one create info as log fields}: render pass, layout, stage count, input topology and
     * vertex binding/attribute counts - the fields that separate one generation from the next in a log. Any field
     * that cannot be read is left out rather than guessed; a wholly unreadable struct answers {@code identity=unreadable}.
     */
    private static String pipelineIdentity(org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo.Buffer info, int index) {
        try {
            org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo one = info.get(info.position() + index);
            StringBuilder identity = new StringBuilder(96);
            identity.append("renderPass=0x").append(Long.toHexString(one.renderPass()));
            identity.append(" layout=0x").append(Long.toHexString(one.layout()));
            identity.append(" stages=").append(one.stageCount());
            org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo assembly = one.pInputAssemblyState();
            if (assembly != null) {
                identity.append(" topology=").append(assembly.topology());
            }
            org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo vertexInput = one.pVertexInputState();
            if (vertexInput != null) {
                identity.append(" bindings=").append(vertexInput.vertexBindingDescriptionCount());
                identity.append(" attributes=").append(vertexInput.vertexAttributeDescriptionCount());
            }
            return identity.toString();
        } catch (RuntimeException | LinkageError unreadable) {
            return "identity=unreadable";
        }
    }

    /** {@return pipeline creations so far} (the counter {@link #pipelineCreationSummary()} reports). */
    static long pipelineCreationsTotal() {
        return pipelineCreations;
    }

    /** {@return the pipeline creations so far}: count, total and worst milliseconds. */
    public static String pipelineCreationSummary() {
        String summary = "pipelineCreations=" + pipelineCreations + " pipelineCreationMs=" + pipelineCreationNanos / 1_000_000L
                + " pipelineCreationWorstMs=" + pipelineCreationWorstNanos / 1_000_000L;
        return PipelineCreateCensus.ENABLED ? summary + " " + PipelineCreateCensus.summaryLine() : summary;
    }

    /**
     * Allocates device memory and counts it. Intel's driver hands every live allocation to the kernel on each
     * {@code vkQueueSubmit}, so the number of live allocations is a per-frame cost there (leg intel-prof-1: queue submit
     * was the client thread's largest native cost on UHD 630, where Facet measured 1.68x Celeritas). The live count,
     * its peak and the live bytes are reported by {@link #memoryAllocationSummary()}.
     */
    public static int allocateMemory(org.lwjgl.vulkan.VkDevice device, org.lwjgl.vulkan.VkMemoryAllocateInfo info,
            java.nio.LongBuffer memory) {
        return allocateMemory(device, info, memory, "unspecified");
    }

    /**
     * {@link #allocateMemory} with the allocating site named, so the census can attribute its
     * live and peak counts per site (ported from experimental/new-arch 6c46a687f, Stage 0 of the
     * A-to-B overhaul). The Phase 1 gate leg measured a live peak of 19,630 against a limit of
     * 24 on the new architecture - whose device-local buffers already sub-allocate from fixed
     * slabs - but the single aggregate number could not say which of the remaining direct
     * {@code vkAllocateMemory} paths (mirrored textures, host buffers, uniform buffers,
     * readback staging, frame targets, the post chain) scaled with the world. The per-site
     * peaks in {@link #memoryAllocationSummary()} are that measurement.
     */
    public static int allocateMemory(org.lwjgl.vulkan.VkDevice device, org.lwjgl.vulkan.VkMemoryAllocateInfo info,
            java.nio.LongBuffer memory, String site) {
        int result = vkAllocateMemory(device, info, null, memory);
        if (result == VK_SUCCESS) {
            long size = info.allocationSize();
            Long handle = Long.valueOf(memory.get(memory.position()));
            LIVE_ALLOCATIONS.put(handle, Long.valueOf(size));
            ALLOCATION_SITES.put(handle, site);
            long[] counts = SITE_ALLOCATION_COUNTS.computeIfAbsent(site, key -> new long[2]);
            synchronized (counts) {
                counts[0]++;
                if (counts[0] > counts[1]) {
                    counts[1] = counts[0];
                }
            }
            long live = LIVE_ALLOCATIONS.size();
            if (live > peakAllocations) {
                peakAllocations = live;
            }
            allocationsMade++;
            if (EXPERIMENT_ALLOCATIONS > 0 && !experimentBallastDone) {
                allocateExperimentBallast(device, info.memoryTypeIndex());
            }
        }
        return result;
    }

    /**
     * Frees device memory allocated through {@link #allocateMemory}; a null handle is ignored as Vulkan ignores it.
     * <p>
     * A free slower than 50 ms - the frame boundary's slow threshold, the {@code FACET_BOUNDARY_SLOW} line's -
     * prints one {@code FACET_FREE_MEMORY_SLOW} line with the freed allocation's size ({@code -1} when the handle
     * was not tracked by {@link #allocateMemory}) and the running slow totals. Item 675's desk separation put a
     * same-JVM re-entry stall inside this call, after {@code settleGpu} had already waited the device idle, with the
     * client thread's CPU barely advancing across a 66 s thread-dump interval: the block is inside the native call,
     * not in any fence wait of ours, and until now nothing in the log said which free, or how large, or how many.
     * The timing itself is two {@code nanoTime} reads around the native call, paid on every free; the print is
     * bounded per tag by {@code FacetLogLimiter} like every other {@code [Facet]} line.
     */
    public static void freeMemory(org.lwjgl.vulkan.VkDevice device, long memory) {
        Long size = null;
        if (memory != VK_NULL_HANDLE) {
            size = LIVE_ALLOCATIONS.remove(Long.valueOf(memory));
            String site = ALLOCATION_SITES.remove(Long.valueOf(memory));
            if (site != null) {
                long[] counts = SITE_ALLOCATION_COUNTS.get(site);
                if (counts != null) {
                    synchronized (counts) {
                        counts[0]--;
                    }
                }
            }
        }
        long started = System.nanoTime();
        vkFreeMemory(device, memory, null);
        long took = System.nanoTime() - started;
        if (took > SLOW_FREE_MEMORY_NANOS) {
            slowFreeMemoryCalls++;
            slowFreeMemoryNanos += took;
            if (took > slowFreeMemoryWorstNanos) {
                slowFreeMemoryWorstNanos = took;
            }
            FacetLogLimiter.emit("[Facet] FACET_FREE_MEMORY_SLOW millis=" + (took / 1_000_000L)
                    + " size=" + (size == null ? -1L : size.longValue())
                    + " slowCalls=" + slowFreeMemoryCalls
                    + " slowTotalMillis=" + (slowFreeMemoryNanos / 1_000_000L)
                    + " slowWorstMillis=" + (slowFreeMemoryWorstNanos / 1_000_000L));
        }
    }

    /** {@return the device memory allocations}: live now, peak, made in total, live bytes in MiB, and the per-site live/peak census. */
    public static String memoryAllocationSummary() {
        long bytes = 0L;
        for (Long size : LIVE_ALLOCATIONS.values()) {
            bytes += size.longValue();
        }
        StringBuilder summary = new StringBuilder();
        summary.append("memoryAllocationsLive=").append(LIVE_ALLOCATIONS.size())
                .append(" memoryAllocationsPeak=").append(peakAllocations)
                .append(" memoryAllocationsMade=").append(allocationsMade)
                .append(" memoryLiveMiB=").append(bytes >> 20)
                .append(" memoryAllocationsBySite=[");
        java.util.List<java.util.Map.Entry<String, long[]>> sites =
                new java.util.ArrayList<java.util.Map.Entry<String, long[]>>(SITE_ALLOCATION_COUNTS.entrySet());
        sites.sort((left, right) -> Long.compare(right.getValue()[1], left.getValue()[1]));
        boolean first = true;
        for (java.util.Map.Entry<String, long[]> site : sites) {
            if (!first) {
                summary.append(' ');
            }
            first = false;
            long[] counts = site.getValue();
            long live;
            long peak;
            synchronized (counts) {
                live = counts[0];
                peak = counts[1];
            }
            summary.append(site.getKey()).append(":live=").append(live).append(",peak=").append(peak);
        }
        summary.append(']');
        return summary.toString();
    }

    /**
     * Experiment only: {@code -Dfacet.debug.extraAllocations=N} holds N extra 64 KiB allocations of the first
     * allocation's memory type for the device's life, to measure whether the live allocation count alone changes frame
     * time on a driver (Intel's hands every live allocation to each submit). Off (0) by default.
     */
    private static final int EXPERIMENT_ALLOCATIONS = org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.debug.extraAllocations", 0).intValue();
    private static final java.util.List<Long> EXPERIMENT_BALLAST = new java.util.ArrayList<Long>();
    private static boolean experimentBallastDone;

    private static void allocateExperimentBallast(org.lwjgl.vulkan.VkDevice device, int memoryType) {
        experimentBallastDone = true;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryAllocateInfo info = VkMemoryAllocateInfo.calloc(stack).sType$Default()
                    .allocationSize(64L * 1024L).memoryTypeIndex(memoryType);
            java.nio.LongBuffer handle = stack.mallocLong(1);
            for (int i = 0; i < EXPERIMENT_ALLOCATIONS; i++) {
                if (allocateMemory(device, info, handle) != VK_SUCCESS) {
                    break;
                }
                EXPERIMENT_BALLAST.add(Long.valueOf(handle.get(0)));
            }
        }
        System.out.println("[Facet] FACET_ALLOCATION_EXPERIMENT extra=" + EXPERIMENT_BALLAST.size()
                + " memoryType=" + memoryType);
    }

    private static final java.util.Map<Long, Long> LIVE_ALLOCATIONS =
            new java.util.concurrent.ConcurrentHashMap<Long, Long>();
    /** The site label of each live allocation, for the per-site census (Stage 0 port from experimental). */
    private static final java.util.Map<Long, String> ALLOCATION_SITES =
            new java.util.concurrent.ConcurrentHashMap<Long, String>();
    /** Per-site {live, peak} counts, guarded by synchronizing on the array itself. */
    private static final java.util.Map<String, long[]> SITE_ALLOCATION_COUNTS =
            new java.util.concurrent.ConcurrentHashMap<String, long[]>();
    private static volatile long peakAllocations;
    private static volatile long allocationsMade;

    /** A {@link #freeMemory} call slower than this prints; the frame boundary's slow threshold. */
    private static final long SLOW_FREE_MEMORY_NANOS = 50_000_000L;
    private static long slowFreeMemoryCalls;
    private static long slowFreeMemoryNanos;
    private static long slowFreeMemoryWorstNanos;

    private static long pipelineCreations;
    private static long pipelineCreationNanos;
    private static long pipelineCreationWorstNanos;
    private final VulkanPipelineCache pipelineCacheStore = new VulkanPipelineCache();

    private void createPipelineCache() {
        this.pipelineCacheStore.create(this.device, PIPELINE_CACHE_DISABLED);
    }

    /** Writes the cache back (atomically) and destroys it; called before the device is destroyed. */
    private void savePipelineCache() {
        this.pipelineCacheStore.saveAndDestroy(this.device);
    }

    private void initialize(String applicationName, GlDeviceIdentity openGl) {
        this.interopPath = openGl != null;
        createInstance(applicationName);
        openPresentProbe();
        try {
            matchPhysicalDevice(openGl);
            createLogicalDevice();
        } finally {
            closePresentProbe();
        }
        createQueueAndCommandPool();
        createPipelineCache();
        reportDeviceContractIfReady();
        this.memoryProperties = VkPhysicalDeviceMemoryProperties.calloc();
        vkGetPhysicalDeviceMemoryProperties(this.physicalDevice, this.memoryProperties);
        this.sharedQuadIndexBuffer = new SharedQuadIndexBuffer(this);
    }

    /** {@return the shared quad index buffer created at startup; never null on a created context}. */
    public SharedQuadIndexBuffer sharedQuadIndexBuffer() {
        return this.sharedQuadIndexBuffer;
    }

    /**
     * Registers the backend's pipeline prewarm for teardown ordering (see the field). Called
     * once by the terrain backend when it wires the startup warm set; a later registration
     * replaces an earlier one (the earlier prewarm's owner closes it on its own teardown).
     */
    public void facet$setPipelinePrewarm(PipelinePrewarm prewarm) {
        this.pipelinePrewarm = prewarm;
    }

    /** {@return the registered pipeline prewarm, or null when no backend wired one}. */
    public PipelinePrewarm facet$pipelinePrewarm() {
        return this.pipelinePrewarm;
    }

    /**
     * Stops the registered prewarm's background compiler and waits (bounded) for a compile in
     * flight to finish. The fixed head of the teardown order: no pipeline creation may still be
     * running when render passes and the device are destroyed below. A wait that times out is
     * reported and teardown proceeds - hanging the process exit on a stuck compile would be
     * worse than the bounded risk it leaves.
     */
    private void closePipelinePrewarm() {
        PipelinePrewarm prewarm = this.pipelinePrewarm;
        if (prewarm == null) {
            return;
        }
        this.pipelinePrewarm = null;
        prewarm.close();
        try {
            // Only a compile in flight can still touch the device; keys still queued after
            // close() will never run, so they are not waited for.
            if (!prewarm.awaitCompilesIdle(5000L)) {
                System.err.println("[Facet] FACET_PREWARM_TEARDOWN pipeline prewarm still had a compile"
                        + " in flight after 5 s at context teardown; proceeding with device destruction");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** Select supported instance extensions for the desktop platforms handled by VulkanSwapchain. */
    static List<String> presentationInstanceExtensions(java.util.Set<String> available) {
        return presentationInstanceExtensions(available, false);
    }

    /** As {@link #presentationInstanceExtensions(java.util.Set, boolean, boolean)} with no Android path. */
    static List<String> presentationInstanceExtensions(java.util.Set<String> available, boolean macintosh) {
        return presentationInstanceExtensions(available, macintosh, false);
    }

    /**
     * As {@link #presentationInstanceExtensions(java.util.Set)}, with the macOS additions when
     * {@code macintosh} holds and the Android addition when {@code android} holds. macOS presentation runs
     * through a Metal surface, and a portability implementation (MoltenVK) keeps its devices out of
     * {@code vkEnumeratePhysicalDevices} until the portability enumeration extension is enabled together
     * with its instance-create flag (see {@link #instanceCreateFlags(List)}). Both extensions are
     * requested only on macOS and only when the loader advertises them: anywhere else the request list is
     * exactly what it was before macOS had a path, even if a loader there happens to advertise the names.
     * The Android addition follows the same rule for the same reason: {@code VK_KHR_android_surface} is
     * requested only on Android and only when advertised, because the Android surface path in
     * VulkanSwapchain cannot create its surface without the extension enabled at instance creation. The
     * two gates are independent - no runtime is both.
     */
    static List<String> presentationInstanceExtensions(java.util.Set<String> available, boolean macintosh,
                                                       boolean android) {
        List<String> selected = new ArrayList<String>();
        for (String candidate : new String[] {
                "VK_KHR_surface", "VK_KHR_xlib_surface", "VK_KHR_wayland_surface", "VK_KHR_win32_surface"}) {
            if (available.contains(candidate)) {
                selected.add(candidate);
            }
        }
        if (macintosh) {
            for (String candidate : new String[] {
                    org.lwjgl.vulkan.EXTMetalSurface.VK_EXT_METAL_SURFACE_EXTENSION_NAME,
                    org.lwjgl.vulkan.KHRPortabilityEnumeration
                            .VK_KHR_PORTABILITY_ENUMERATION_EXTENSION_NAME}) {
                if (available.contains(candidate)) {
                    selected.add(candidate);
                }
            }
        }
        if (android && available.contains(
                org.lwjgl.vulkan.KHRAndroidSurface.VK_KHR_ANDROID_SURFACE_EXTENSION_NAME)) {
            selected.add(org.lwjgl.vulkan.KHRAndroidSurface.VK_KHR_ANDROID_SURFACE_EXTENSION_NAME);
        }
        return selected;
    }

    /**
     * The instance-create flags the enabled extension list requires. The portability enumeration
     * extension and {@code VK_INSTANCE_CREATE_ENUMERATE_PORTABILITY_BIT_KHR} are a pair: the extension
     * without the flag still enumerates no portability devices, and the flag without the extension is
     * refused by current loaders with {@code VK_ERROR_INCOMPATIBLE_DRIVER}. Deriving the flag from the
     * enabled list itself keeps the two from ever drifting apart.
     */
    static int instanceCreateFlags(List<String> enabledInstanceExtensions) {
        return enabledInstanceExtensions.contains(
                org.lwjgl.vulkan.KHRPortabilityEnumeration.VK_KHR_PORTABILITY_ENUMERATION_EXTENSION_NAME)
                ? org.lwjgl.vulkan.KHRPortabilityEnumeration
                        .VK_INSTANCE_CREATE_ENUMERATE_PORTABILITY_BIT_KHR
                : 0;
    }

    /**
     * Whether creating a device against a device advertising these extensions must enable
     * {@code VK_KHR_portability_subset}. The extension's own specification makes enabling it mandatory
     * exactly when a portability implementation advertises it (MoltenVK is the one that exists); a device
     * that does not advertise it is created with the extension list it had before.
     */
    static boolean portabilitySubsetRequired(java.util.Set<String> advertisedDeviceExtensions) {
        return advertisedDeviceExtensions.contains(
                org.lwjgl.vulkan.KHRPortabilitySubset.VK_KHR_PORTABILITY_SUBSET_EXTENSION_NAME);
    }

    /** macOS detection on the JVM's os.name vocabulary ("Mac OS X"); String-in so it stays testable. */
    static boolean isMacintosh(String osName) {
        return osName != null && osName.toLowerCase(java.util.Locale.ROOT).contains("mac");
    }

    /**
     * Android detection on the JVM's java.vendor vocabulary ("The Android Project"); String-in so it
     * stays testable. os.name cannot carry this signal - an Android JVM reports "Linux", exactly like a
     * desktop Linux JVM - so the vendor string is the first signal and the runtime probe in
     * {@link #androidRuntime()} is the backstop.
     */
    static boolean isAndroid(String javaVendor) {
        return javaVendor != null && javaVendor.toLowerCase(java.util.Locale.ROOT).contains("android");
    }

    /**
     * Android detection on the process environment's zygote vocabulary; String-in so it stays
     * testable. Every Android app process is forked from the zygote with {@code ANDROID_ROOT} and
     * {@code ANDROID_DATA} set, and a JVM the app hosts or forks inherits them. No desktop OS sets
     * either variable, so their presence is an Android signal that does not depend on the JVM
     * build's property vocabulary or on the Android framework being visible to the JVM's class
     * loaders.
     */
    static boolean isAndroidEnvironment(String androidRoot, String androidData) {
        return (androidRoot != null && !androidRoot.isEmpty())
                || (androidData != null && !androidData.isEmpty());
    }

    /**
     * Whether this JVM is running on Android. The signals, in order: the java.vendor vocabulary
     * (an AOSP-bundled JVM names Android there); the process environment's zygote variables (see
     * {@link #isAndroidEnvironment}); and the presence of {@code android.os.Build} (looked up
     * without initialising it) for launchers that put the Android framework on the JVM's class
     * path. The environment signal is the one that carries the launcher family measured on device
     * on 2026-12-03 (Amethyst's hosted GraalVM/OpenJDK 25): its java.vendor is the literal string
     * "N/A" and its class loaders cannot see android.os.Build - the JVM is a standalone Linux JVM
     * created inside the app process - so the first and third signals both read false there while
     * the process environment carries ANDROID_ROOT=/system and ANDROID_DATA=/data. With all three
     * reading false, {@link #presentationInstanceExtensions} never selected
     * VK_KHR_android_surface and the swapchain's Android branch refused every attempt.
     * <p>
     * Package-visible because {@code VulkanSwapchain}'s creation decision needs the same answer (its
     * pre-transform rule differs on the Android path): one detection, two callers, no second reading of
     * the signals that could drift from this one.
     */
    static boolean androidRuntime() {
        if (isAndroid(System.getProperty("java.vendor", ""))) {
            return true;
        }
        if (isAndroidEnvironment(System.getenv("ANDROID_ROOT"), System.getenv("ANDROID_DATA"))) {
            return true;
        }
        try {
            Class.forName("android.os.Build", false, VulkanContext.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError absent) {
            return false;
        }
    }

    private void createInstance(String applicationName) {
        boolean validation = validationRequested();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkApplicationInfo application = VkApplicationInfo.calloc(stack).sType$Default()
                    .pApplicationName(stack.UTF8(applicationName))
                    .applicationVersion(1)
                    .apiVersion(org.lwjgl.vulkan.VK13.VK_API_VERSION_1_3);
            VkInstanceCreateInfo createInfo = VkInstanceCreateInfo.calloc(stack).sType$Default()
                    .pApplicationInfo(application);
            // The platform surface extensions are instance extensions, so they have to be enabled here.
            List<String> enabledInstanceExtensions = new ArrayList<String>();
            // Enabled unconditionally: the window-backend present path creates a swapchain whether or not the
            // frame is presented from the composite, so the surface extensions cannot be gated on the probe or
            // on presentFromComposite. That gate is what made presentFromComposite=false unstartable - the
            // present path retried swapchain creation against a device created without VK_KHR_swapchain until
            // the bounded escalation crashed the run. The selection itself stays capability-checked:
            // presentationInstanceExtensions only returns extensions the instance advertises.
            java.util.Set<String> available = instanceExtensionNames(stack);
            boolean android = androidRuntime();
            enabledInstanceExtensions.addAll(presentationInstanceExtensions(available,
                    isMacintosh(System.getProperty("os.name", "")), android));
            Object messengerInfo = null;
            if (validation) {
                // Validation is a diagnostic, not a requirement: a machine without the layer or the debug-utils
                // extension must still start. The tester's AMD crash was a requested-but-missing layer whose
                // InvocationTargetException surfaced as "validation support is present but could not be reached".
                String unavailable = ValidationBridge.unavailableReason();
                if (unavailable != null) {
                    System.err.println("[Facet] FACET_VALIDATION_UNAVAILABLE reason=" + unavailable
                            + " (continuing without validation)");
                    validation = false;
                } else {
                    try {
                        messengerInfo = ValidationBridge.enable(this, stack, createInfo);
                    } catch (IllegalStateException error) {
                        // The layer is installed but the messenger could not be built (a binding or native-callback
                        // mismatch). Validation is still a diagnostic: start without it and say why.
                        System.err.println("[Facet] FACET_VALIDATION_UNAVAILABLE reason=" + error.getMessage()
                                + " (continuing without validation)");
                        validation = false;
                    }
                }
            }
            if (!enabledInstanceExtensions.isEmpty()) {
                enabledInstanceExtensions.add(0, EXTDebugUtils.VK_EXT_DEBUG_UTILS_EXTENSION_NAME);
                if (!validation) {
                    enabledInstanceExtensions.remove(EXTDebugUtils.VK_EXT_DEBUG_UTILS_EXTENSION_NAME);
                }
                PointerBuffer names = stack.mallocPointer(enabledInstanceExtensions.size());
                for (String name : enabledInstanceExtensions) {
                    names.put(stack.UTF8(name));
                }
                names.flip();
                createInfo.ppEnabledExtensionNames(names);
            }
            // Derived from the enabled list itself, so the portability enumeration extension and its
            // enumeration flag are always set as the pair the loader requires (see instanceCreateFlags).
            createInfo.flags(instanceCreateFlags(enabledInstanceExtensions));
            // One line per instance creation naming the platform verdict and the exact request
            // list: the 2026-12-03 Android failure (no VK_KHR_android_surface selected) was only
            // diagnosable from the swapchain's refusal text, which names the pair jointly and
            // cannot say which half was missing or why.
            System.out.println("[Facet] FACET_INSTANCE_EXTENSIONS android=" + android
                    + " available=" + available.size() + " enabled=" + enabledInstanceExtensions);
            PointerBuffer handle = stack.mallocPointer(1);
            check(vkCreateInstance(createInfo, null, handle), "vkCreateInstance");
            this.instance = new VkInstance(handle.get(0), createInfo);
            this.enabledInstanceExtensions = java.util.Collections.unmodifiableSet(
                    new java.util.HashSet<String>(enabledInstanceExtensions));
            if (validation) {
                this.debugMessenger = ValidationBridge.createMessenger(this, messengerInfo);
            }
        }
    }

    /**
     * BH-19: opens the present probe selection reads from - a surface for the window the frames will
     * reach, created by the swapchain's own platform dispatch so the probe asks about the same surface
     * the swapchain will be built on. Best-effort by design: no resolvable window (headless, harness and
     * probe contexts) or a surface that cannot be created leaves selection unprobed, which is the
     * historical behaviour exactly; the swapchain's own build-time check remains the guard there. The
     * surface is selection-only and is destroyed before {@link #initialize} returns.
     */
    private void openPresentProbe() {
        long window;
        try {
            window = VulkanSwapchain.currentWindowHandle();
        } catch (RuntimeException | LinkageError ignored) {
            return;
        }
        if (window == 0L) {
            return;
        }
        List<String> reasons = new ArrayList<String>();
        long surface;
        try {
            surface = VulkanSwapchain.createProbeSurface(this, window, reasons);
        } catch (RuntimeException | LinkageError error) {
            System.out.println("[Facet] BH-19 present probe unavailable (" + describe(error)
                    + "); device selection proceeds unprobed");
            return;
        }
        if (surface == VK_NULL_HANDLE) {
            System.out.println("[Facet] BH-19 present probe unavailable (" + String.join("; ", reasons)
                    + "); device selection proceeds unprobed");
            return;
        }
        this.presentProbeSurface = surface;
    }

    private void closePresentProbe() {
        if (this.presentProbeSurface != VK_NULL_HANDLE) {
            vkDestroySurfaceKHR(this.instance, this.presentProbeSurface, null);
            this.presentProbeSurface = VK_NULL_HANDLE;
        }
    }

    /** One candidate's queue families as selection reads them, with the probe's answers when probed. */
    private static final class QueueProbe {
        int[] flags;
        int[] counts;
        /** Per-family present knowledge in {@link QueueFamilySelection}'s tri-state; null when unprobed. */
        int[] present;
    }

    private QueueProbe probeQueues(VkPhysicalDevice candidate) {
        QueueProbe probe = new QueueProbe();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.ints(0);
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, count, null);
            probe.flags = new int[count.get(0)];
            probe.counts = new int[count.get(0)];
            if (count.get(0) > 0) {
                VkQueueFamilyProperties.Buffer families = VkQueueFamilyProperties.calloc(count.get(0), stack);
                vkGetPhysicalDeviceQueueFamilyProperties(candidate, count, families);
                for (int i = 0; i < count.get(0); i++) {
                    probe.flags[i] = families.get(i).queueFlags();
                    probe.counts[i] = families.get(i).queueCount();
                }
            }
        }
        if (this.presentProbeSurface != VK_NULL_HANDLE && probe.flags.length > 0) {
            probe.present = probePresentSupport(candidate, probe.flags.length);
        }
        return probe;
    }

    /**
     * Present support of every queue family of {@code candidate} against the probe surface. The
     * synthetic BH-19 hook answers in the driver's place: with
     * {@code -Dfacet.vulkan.assumeNoPresentSupport=true} every family reports unsupported, so the
     * selection refusal path is exercised on machines whose families all present. A failed query is
     * {@link QueueFamilySelection#PRESENT_UNKNOWN}, not a "no": it is not evidence against the family.
     */
    private int[] probePresentSupport(VkPhysicalDevice candidate, int familyCount) {
        int[] present = new int[familyCount];
        if (VulkanSwapchain.assumeNoPresentSupport()) {
            java.util.Arrays.fill(present, QueueFamilySelection.PRESENT_UNSUPPORTED);
            return present;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer supported = stack.mallocInt(1);
            for (int i = 0; i < familyCount; i++) {
                int result = vkGetPhysicalDeviceSurfaceSupportKHR(candidate, i, this.presentProbeSurface, supported);
                present[i] = result != VK_SUCCESS
                        ? QueueFamilySelection.PRESENT_UNKNOWN
                        : supported.get(0) == VK_TRUE
                                ? QueueFamilySelection.PRESENT_SUPPORTED
                                : QueueFamilySelection.PRESENT_UNSUPPORTED;
            }
        }
        return present;
    }

    /** Counts and names a BH-19 selection refusal: no enumerated candidate can present to the surface. */
    private void notePresentSelectionRefusal(String detail) {
        VulkanSwapchain.notePresentSupportRefusal();
        System.out.println("[Facet] FACET_PRESENT_SELECTION_REFUSED " + detail
                + (VulkanSwapchain.assumeNoPresentSupport()
                        ? " (forced by -Dfacet.vulkan.assumeNoPresentSupport=true; not a device result)" : ""));
    }

    /**
     * Matches the physical device by GL device UUID. The rules are the ones {@link VulkanBootstrap} proves on the
     * target GPUs: a CPU device and a device without Vulkan 1.3 are rejected, the UUID must equal one of the GL
     * device UUIDs, and there is no fallback to a different GPU. The first match wins.
     */
    private void matchPhysicalDevice(GlDeviceIdentity openGl) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.ints(0);
            check(vkEnumeratePhysicalDevices(this.instance, count, null), "vkEnumeratePhysicalDevices(count)");
            if (count.get(0) == 0) {
                throw new IllegalStateException("No Vulkan physical device is present.");
            }
            PointerBuffer devices = stack.mallocPointer(count.get(0));
            check(vkEnumeratePhysicalDevices(this.instance, count, devices), "vkEnumeratePhysicalDevices");
            java.util.List<VkPhysicalDevice> glLessCandidates = new java.util.ArrayList<VkPhysicalDevice>();
            java.util.List<QueueProbe> glLessProbes = new java.util.ArrayList<QueueProbe>();
            java.util.List<Integer> glLessPushLimits = new java.util.ArrayList<Integer>();
            java.util.List<DeviceSelection.Candidate> glLessDescriptors =
                    new java.util.ArrayList<DeviceSelection.Candidate>();
            java.util.List<Integer> glLessApiVersions = new java.util.ArrayList<Integer>();
            for (int i = 0; i < count.get(0); i++) {
                VkPhysicalDevice candidate = new VkPhysicalDevice(devices.get(i), this.instance);
                VkPhysicalDeviceIDProperties ids = VkPhysicalDeviceIDProperties.calloc(stack).sType$Default();
                VkPhysicalDeviceProperties2 properties = VkPhysicalDeviceProperties2.calloc(stack).sType$Default()
                        .pNext(ids.address());
                vkGetPhysicalDeviceProperties2(candidate, properties);
                String uuid = GlDeviceIdentity.hex(ids.deviceUUID());
                if (openGl != null && !openGl.deviceUuids.contains(uuid)) {
                    continue;
                }
                if (properties.properties().deviceType() == VK_PHYSICAL_DEVICE_TYPE_CPU
                        && !ALLOW_CPU_DEVICE) {
                    // A CPU device is never chosen by default: on a real system a software ICD sits alongside the
                    // GPUs, and falling back to it would render slowly rather than report the failure. Test legs
                    // that intend it (a host with no DRM device at all) opt in explicitly.
                    continue;
                }
                int apiVersion = properties.properties().apiVersion();
                if (VK_VERSION_MAJOR(apiVersion) < REQUIRED_API_MAJOR
                        || (VK_VERSION_MAJOR(apiVersion) == REQUIRED_API_MAJOR
                        && VK_VERSION_MINOR(apiVersion) < REQUIRED_API_MINOR)) {
                    continue;
                }
                // Audit B02: the fd-sharing extensions are part of the *interop* contract, not of the native one. A
                // candidate is now skipped for lacking them only when this context has an OpenGL identity to share
                // images with; in the GL-less configuration there is no other end of a fd, so requiring them excluded
                // otherwise valid devices (and tied the path to Linux fd semantics). The check moved into the loop
                // for the same audit item: "choose first, then refuse the capability" turned a device that does not
                // satisfy the contract into a failure after selection instead of a candidate that is passed over.
                if (this.interopPath) {
                    Set<String> candidateExtensions = deviceExtensionNames(stack, candidate);
                    if (!candidateExtensions.contains(VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME)
                            || !candidateExtensions.contains(VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME)) {
                        if (this.skippedForInteropExtensions == null) {
                            this.skippedForInteropExtensions = new ArrayList<String>();
                        }
                        this.skippedForInteropExtensions.add(properties.properties().deviceNameString());
                        continue;
                    }
                }
                // The push-constant budget is part of the device contract, and it is checked here so a device that
                // cannot carry it is *passed over at selection* with its own number rather than failing later inside
                // pipeline creation. Vulkan guarantees only 128 bytes (1.0-1.3; 256 from 1.4), and the renderer's
                // full form spends PUSH_CONSTANT_BYTES_USED per immediate draw - but a device in the 128..255 window
                // is no longer skipped for it: the immediate pipelines are built in the narrow form there (the
                // colour and bindless-array fragments take their fog through flat varyings and the item range caps
                // at 128; see facet$pushFallbackFor). Only a device below the guaranteed 128 itself is skipped,
                // because neither form fits it.
                int candidatePushLimit = properties.properties().limits().maxPushConstantsSize();
                if (candidatePushLimit < PUSH_CONSTANT_BYTES_MINIMUM) {
                    if (this.skippedForPushConstants == null) {
                        this.skippedForPushConstants = new ArrayList<String>();
                    }
                    this.skippedForPushConstants.add(properties.properties().deviceNameString()
                            + "(maxPushConstantsSize=" + candidatePushLimit + " < " + PUSH_CONSTANT_BYTES_MINIMUM + ")");
                    continue;
                }
                // BH-19: present support is part of the candidate contract when it was probed, checked
                // here for the same reason the interop and push-constant checks live in this loop - a
                // device that cannot present to the window's surface is a candidate passed over, not a
                // failure discovered after selection. The exception is the interop path: its device is
                // pinned by GL UUID and falling to another GPU would break the sharing contract, so the
                // pinned device is still chosen and createLogicalDevice makes the present-aware family
                // choice, refusing there when no family of the pinned device can present either.
                QueueProbe queueProbe = probeQueues(candidate);
                if (queueProbe.present != null
                        && QueueFamilySelection.chooseQueueFamily(queueProbe.flags, queueProbe.counts,
                                queueProbe.present) < 0
                        && openGl == null) {
                    if (this.skippedForPresentSupport == null) {
                        this.skippedForPresentSupport = new ArrayList<String>();
                    }
                    this.skippedForPresentSupport.add(properties.properties().deviceNameString());
                    continue;
                }
                if (openGl == null) {
                    // Issue #1881: on the GL-less path the choice must not depend on
                    // enumeration order, so every eligible candidate is collected and the
                    // deterministic DeviceSelection ranking picks afterwards (below).
                    glLessCandidates.add(candidate);
                    glLessProbes.add(queueProbe);
                    glLessPushLimits.add(Integer.valueOf(candidatePushLimit));
                    glLessDescriptors.add(new DeviceSelection.Candidate(
                            properties.properties().deviceNameString(), uuid,
                            properties.properties().deviceType()));
                    glLessApiVersions.add(Integer.valueOf(apiVersion));
                    continue;
                }
                this.chosenQueueProbe = queueProbe;
                this.physicalDevice = candidate;
                this.maxPushConstantsSize = candidatePushLimit;
                // Register it with the depth-format contract here, where a device first exists: the terrain pipeline and
                // the render-pass builder are static callers that need a depth format whether or not a frame target
                // exists, and only the GL-less frame target used to choose one.
                org.soutalab.facet.vulkan.VulkanDepthFormat.noteDevice(candidate);
                // The same number, for the mod-program lowering: glLinkProgram reaches the translator through a static
                // registry with no context in scope, and the translator used to refuse every block above the 128-byte
                // Vulkan minimum - including the 192-byte fixed-function emulation program GLSM generates. The device
                // that got this far carries at least the guaranteed 128, so its own limit is the honest ceiling.
                org.soutalab.facet.vulkan.shader.ModPushConstantLimit.noteDevice(candidatePushLimit);
                this.deviceName = properties.properties().deviceNameString();
                this.deviceUuid = uuid;
                this.deviceApiVersion = apiVersion;
                this.deviceType = properties.properties().deviceType();
                break;
            }
            if (this.physicalDevice == null && !glLessCandidates.isEmpty()) {
                String preference = gpuDevicePreference();
                java.util.List<DeviceSelection.Candidate> ranked =
                        DeviceSelection.rank(preference, glLessDescriptors);
                DeviceSelection.Candidate chosen = ranked.get(0);
                int chosenIndex = glLessDescriptors.indexOf(chosen);
                if (!DeviceSelection.isAutoOrBlank(preference)
                        && !DeviceSelection.preferenceMatched(preference, glLessDescriptors)) {
                    System.err.println("[Facet] FACET_GPU_DEVICE_PREFERENCE_UNMATCHED preference=\""
                            + preference + "\" matched no enumerated device; falling back to auto ranking");
                }
                System.out.println("[Facet] FACET_DEVICE_RANKING preference="
                        + (preference == null ? "auto" : preference) + " order=" + ranked);
                this.chosenQueueProbe = glLessProbes.get(chosenIndex);
                this.physicalDevice = glLessCandidates.get(chosenIndex);
                this.maxPushConstantsSize = glLessPushLimits.get(chosenIndex).intValue();
                org.soutalab.facet.vulkan.VulkanDepthFormat.noteDevice(this.physicalDevice);
                org.soutalab.facet.vulkan.shader.ModPushConstantLimit.noteDevice(this.maxPushConstantsSize);
                this.deviceName = chosen.name();
                this.deviceUuid = chosen.uuid();
                this.deviceApiVersion = glLessApiVersions.get(chosenIndex).intValue();
                this.deviceType = chosen.deviceType();
            }
            if (this.physicalDevice == null) {
                if (this.skippedForPresentSupport != null && this.skippedForInteropExtensions == null
                        && this.skippedForPushConstants == null) {
                    // Present is the only reason every candidate was passed over: this refusal is
                    // BH-19's, and it is counted as one.
                    notePresentSelectionRefusal("no enumerated device can present to the window surface: "
                            + String.join(", ", this.skippedForPresentSupport));
                }
                String skipped = (this.skippedForInteropExtensions == null ? ""
                        : " Candidates skipped for lacking the interop fd extensions: "
                                + String.join(", ", this.skippedForInteropExtensions) + ".")
                        + (this.skippedForPushConstants == null ? ""
                                : " Candidates skipped for a push-constant budget below " + PUSH_CONSTANT_BYTES_MINIMUM
                                        + " bytes: " + String.join(", ", this.skippedForPushConstants)
                                        + " (even the narrow immediate form spends the 128 bytes Vulkan"
                                        + " guarantees).")
                        + (this.skippedForPresentSupport == null ? ""
                                : " Candidates skipped because no graphics+transfer queue family can present"
                                        + " to the window surface (BH-19): "
                                        + String.join(", ", this.skippedForPresentSupport) + ".");
                throw new IllegalStateException(openGl == null
                        ? "No Vulkan physical device satisfies the requirements (no OpenGL identity to match against, which"
                                + " is the no-bridge case)." + skipped
                        : "No Vulkan physical device matches the OpenGL device UUID "
                                + String.join(", ", openGl.deviceUuids)
                                + ". A different driver or a software Vulkan device is not used instead." + skipped);
            }
            if (openGl == null) {
                System.out.println("[Facet] device chosen without matching an OpenGL device: " + this.deviceName
                        + " (" + this.deviceUuid + ")");
            }
            // The authoritative device line, printed once the choice is made and before anything can fail later: the
            // harness gates --require-gpu on this rather than on the GL renderer string, which in the GL-less
            // configuration is the stub's own name and therefore says nothing about which GPU is actually rendering.
            // `matchedOpenGl=false` is the honest form of "no GL identity was available to pin the choice", i.e. the
            // first capable device was taken - a run in that state is a measurement of whatever device this names.
            matchedOpenGlDevice = openGl != null ? 1 : 0;
            System.out.println("[Facet] FACET_NATIVE_DEVICE name=\"" + this.deviceName + "\" uuid="
                    + this.deviceUuid + " matchedOpenGl=" + (openGl != null));
            Set<String> extensions = deviceExtensionNames(stack, this.physicalDevice);
            // Audit B02: on the interop path the fd extensions are still the contract, and a device that lacked them
            // was already skipped above - so this check can only fire if the device list changed under us. On the
            // native (GL-less) path nothing is required of them, and the line below says what the contract is instead.
            if (this.interopPath) {
                List<String> missing = new ArrayList<String>();
                if (!extensions.contains(VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME)) {
                    missing.add(VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME);
                }
                if (!extensions.contains(VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME)) {
                    missing.add(VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME);
                }
                if (!missing.isEmpty()) {
                    throw new IllegalStateException("The matched Vulkan device " + this.deviceName
                            + " is missing required interop device extensions: " + String.join(", ", missing) + ".");
                }
            }
            this.advertisedDeviceExtensions = extensions;
        }
    }

    /** Devices passed over because the interop path requires the fd-sharing extensions and they lack them. */
    private List<String> skippedForInteropExtensions;
    /** Candidates passed over because their push-constant limit cannot carry what the renderer spends per draw. */
    private List<String> skippedForPushConstants;
    /** Candidates passed over because no graphics+transfer queue family can present to the probe surface (BH-19). */
    private List<String> skippedForPresentSupport;
    /** The chosen device's queue families and probe answers, carried from selection to device creation (BH-19). */
    private QueueProbe chosenQueueProbe;
    /** The BH-19 probe surface: created for selection only, destroyed before initialize returns. */
    private long presentProbeSurface = VK_NULL_HANDLE;
    /** The extensions the chosen device advertised, kept until the contract line can be printed with the queue. */
    private Set<String> advertisedDeviceExtensions;
    /** The device extensions this context actually enabled, named in the contract line rather than implied. */
    private List<String> enabledDeviceExtensions = new ArrayList<String>();
    /** Whether dynamic rendering (Vulkan 1.3 core) was enabled on the device, which the shaderpack path builds pipelines on. */
    private boolean dynamicRenderingSupported;
    /** Whether synchronization2 (Vulkan 1.3 core) was enabled on the device: the barrier2 surface the frame executor is built on. */
    private boolean synchronization2Supported;
    /** Whether this device is an Intel GPU ({@code vendorID == 0x8086}). */
    private boolean intelGpu;
    /** Whether this device is an NVIDIA GPU ({@code vendorID == 0x10DE}). */
    private boolean nvidiaGpu;
    /** Whether this device is an AMD GPU ({@code vendorID == 0x1002}). */
    private boolean amdGpu;
    /** The selected device's PCI vendor ID (0 until the device properties are read). */
    private int vendorId;
    /** Whether subgroupSizeControl (Vulkan 1.3 core) was reported and enabled on the device. */
    private boolean subgroupSizeControlSupported;
    private int minSubgroupSize;
    private int maxSubgroupSize;
    private int requiredSubgroupSizeStages;
    /** Whether depthBounds (core VkPhysicalDeviceFeatures) was reported and enabled on the device. */
    private boolean depthBoundsSupported;
    /** Whether this Intel GPU supports fragment-stage {@code requiredSubgroupSize = 16}. */
    private boolean intelFragmentSimd16Preferred;
    /** The memory profile the frame's upload path is built against (UMA zero-copy / ReBAR / staged). */
    private org.soutalab.facet.vulkan.hal.VulkanMemoryProfile memoryProfile;

    /**
     * Slab size for the context slab pools on a UMA device (memred-m1, issue #4619 PREREG-B):
     * 16 MiB instead of the standard 64 MiB. The memprofhd1 census (issue #4619) showed the
     * pools' entire 664,350,720-byte free reservation sitting inside ordinary and fixed-page
     * slabs that held only 140,955,648 bytes used between them: size-band segregation gives
     * every band its own slab, so at 64 MiB per slab each sparsely used band strands most of a
     * slab. Quarter-size slabs bound that per-band tail waste to under 16 MiB while the slab
     * cap is scaled by the same factor of four (see {@link #facet$slabCap(int)}), so each
     * pool's total capacity ceiling is unchanged. Discrete devices keep the standard sizing:
     * their pools back VRAM, where the reservation costs no system RAM.
     */
    static final long UMA_SLAB_SIZE_BYTES = 16L * 1024 * 1024;

    /** How much the slab cap grows when the slab size shrinks to {@link #UMA_SLAB_SIZE_BYTES}. */
    static final int UMA_SLAB_CAP_MULTIPLIER = 4;

    /** {@return whether this context's slab pools use the UMA sizing of memred-m1}. */
    boolean facet$umaSlabSizing() {
        return this.memoryProfile
                == org.soutalab.facet.vulkan.hal.VulkanMemoryProfile.UMA_ZERO_COPY;
    }

    /** {@return the slab size for a context slab pool on this device}. */
    long facet$slabSizeBytes() {
        return facet$umaSlabSizing() ? UMA_SLAB_SIZE_BYTES : SlabAllocator.DEFAULT_SLAB_SIZE;
    }

    /**
     * {@return the slab cap for a context slab pool whose standard-profile cap is
     * {@code baseCap}}: scaled by {@link #UMA_SLAB_CAP_MULTIPLIER} under UMA sizing, so the
     * pool's capacity ceiling (cap x slab size) is the same on every profile.
     */
    int facet$slabCap(int baseCap) {
        return facet$umaSlabSizing() ? baseCap * UMA_SLAB_CAP_MULTIPLIER : baseCap;
    }
    /** {@code VkPhysicalDeviceVulkan11Features.shaderDrawParameters}: gl_DrawID in shaders, Vulkan 1.1. */
    private boolean shaderDrawParametersSupported;
    /** Whether the device can index one sampled-image array from the draw (section 11.6). */
    private boolean textureArraySupported;
    private org.soutalab.facet.vulkan.bindless.BindlessCapabilities bindlessCapabilities =
            org.soutalab.facet.vulkan.bindless.BindlessCapabilities.DISABLED;

    /** {@return whether one sampled-image array can be indexed from the draw: the shared-descriptor design's precondition}. */
    public boolean textureArraySupported() {
        return this.textureArraySupported;
    }

    /** {@return the probed descriptor-indexing tier and effective array capacity for this device}. */
    public org.soutalab.facet.vulkan.bindless.BindlessCapabilities bindlessCapabilities() {
        return this.bindlessCapabilities;
    }

    /** {@return whether dynamic rendering is enabled on this device}. */
    public boolean dynamicRenderingSupported() {
        return dynamicRenderingSupported;
    }

    /** {@return whether synchronization2 is enabled on this device}. */
    public boolean synchronization2Supported() {
        return synchronization2Supported;
    }

    /** {@return whether this device is an Intel GPU ({@code vendorID == 0x8086})}. */
    public boolean isIntelGpu() {
        return intelGpu;
    }

    /** {@return whether this device is an NVIDIA GPU ({@code vendorID == 0x10DE})}. */
    public boolean isNvidiaGpu() {
        return nvidiaGpu;
    }

    /** {@return whether this device is an AMD GPU ({@code vendorID == 0x1002})}. */
    public boolean isAmdGpu() {
        return amdGpu;
    }

    /** {@return the selected device's PCI vendor ID (0 if not yet read)}. */
    public int vendorId() {
        return vendorId;
    }

    /** {@return whether Vulkan 1.3 subgroupSizeControl is enabled on this device}. */
    public boolean subgroupSizeControlSupported() {
        return subgroupSizeControlSupported;
    }

    /** {@return whether Vulkan 1.3 subgroupSizeControl is enabled on this device}. */
    public boolean subgroupSizeControlEnabled() {
        return subgroupSizeControlSupported;
    }

    /** {@return VkPhysicalDeviceVulkan13Properties.minSubgroupSize, or 0 if unavailable}. */
    public int minSubgroupSize() {
        return minSubgroupSize;
    }

    /** {@return VkPhysicalDeviceVulkan13Properties.maxSubgroupSize, or 0 if unavailable}. */
    public int maxSubgroupSize() {
        return maxSubgroupSize;
    }

    /** {@return VkPhysicalDeviceVulkan13Properties.requiredSubgroupSizeStages bitmask}. */
    public int requiredSubgroupSizeStages() {
        return requiredSubgroupSizeStages;
    }

    /** {@return whether VkPhysicalDeviceFeatures.depthBounds is enabled on this device}. */
    public boolean depthBoundsEnabled() {
        return depthBoundsSupported;
    }

    /**
     * {@return whether this device is an Intel GPU supporting Vulkan 1.3 {@code subgroupSizeControl}
     * with {@code requiredSubgroupSize = 16} on fragment stages}.
     */
    public boolean intelFragmentSimd16Preferred() {
        return intelFragmentSimd16Preferred;
    }

    private boolean probeIntelFragmentSimd16() {
        if (!this.subgroupSizeControlSupported || !this.intelGpu) {
            return false;
        }
        boolean fragAllowed = (this.requiredSubgroupSizeStages
                & org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT) != 0;
        return fragAllowed && this.minSubgroupSize <= 16 && this.maxSubgroupSize >= 16;
    }

    /** {@return the memory profile selected for this device at creation}. */
    public org.soutalab.facet.vulkan.hal.VulkanMemoryProfile memoryProfile() {
        return memoryProfile;
    }

    /** Whether multiDrawIndirect was reported by the device and therefore enabled at creation. */
    private boolean multiDrawIndirectSupported;
    private boolean shaderInt64Supported;
    /** Whether shaderFloat16 (VkPhysicalDeviceShaderFloat16Int8Features) was reported and enabled. */
    private boolean shaderFloat16Supported;

    /** {@return whether shaderFloat16 was reported by the device and enabled at creation}. */
    public boolean shaderFloat16Supported() {
        return this.shaderFloat16Supported;
    }
    /** Whether shaderClipDistance was reported by the device and therefore enabled at creation. */
    private boolean shaderClipDistanceSupported;
    /** Whether shaderCullDistance was reported by the device and therefore enabled at creation. */
    private boolean shaderCullDistanceSupported;
    /** Whether vertexPipelineStoresAndAtomics was reported by the device and therefore enabled at creation. */
    private boolean vertexPipelineStoresAndAtomicsSupported;
    /** Whether fragmentStoresAndAtomics was reported by the device and therefore enabled at creation. */
    private boolean fragmentStoresAndAtomicsSupported;
    /** Whether geometryShader was reported by the device and therefore enabled at creation. */
    private boolean geometryShaderSupported;

    /** {@return whether geometry shaders were reported by the device and enabled at creation}. */
    public boolean geometryShaderSupported() {
        return this.geometryShaderSupported;
    }

    /** Whether textureCompressionBC was reported by the device and therefore enabled at creation. */
    private boolean textureCompressionBCSupported;

    /**
     * {@return whether BC block-compressed texture formats were reported by the device
     * and enabled at creation}: the direct-GL converter's sampled images may only be
     * created in a BC format when this holds - sampling one on a device created
     * without the feature is a validation error, however well the format properties
     * read.
     */
    public boolean textureCompressionBCSupported() {
        return this.textureCompressionBCSupported;
    }

    /** Whether independentBlend was reported by the device and therefore enabled at creation. */
    private boolean independentBlendSupported;
    /** Whether logicOp was reported by the device and therefore enabled at creation. */
    private boolean logicOpSupported;
    /** Whether fillModeNonSolid was reported by the device and therefore enabled at creation. */
    private boolean fillModeNonSolidSupported;
    /** Whether wideLines was reported by the device and therefore enabled at creation. */
    private boolean wideLinesSupported;
    /** Whether largePoints was reported by the device and therefore enabled at creation. */
    private boolean largePointsSupported;
    /** Whether pipelineStatisticsQuery was reported by the device and therefore enabled at creation. */
    private boolean pipelineStatisticsQuerySupported;
    private boolean memoryBudgetSupported;
    /**
     * Whether samplerAnisotropy was reported by the device and therefore enabled at creation (BH-32).
     * Anisotropy is the one sampler feature the engine never asked for: every sampler was built with
     * it disabled whatever the game recorded in {@code GL_TEXTURE_MAX_ANISOTROPY_EXT}, so the value a
     * texture asked for could not reach any sampler. It is enabled here under the same rule as the
     * features above - only when the device reports it, because enabling an unsupported one fails
     * vkCreateDevice outright.
     */
    private boolean samplerAnisotropySupported;
    /**
     * Whether {@code VkPhysicalDeviceVulkan12Features.samplerMirrorClampToEdge} was reported and
     * therefore enabled at creation (#2747). A sampler may use
     * {@code VK_SAMPLER_ADDRESS_MODE_MIRROR_CLAMP_TO_EDGE} only where this is true; where it is
     * false (unreported, or a pre-1.2 device) {@code GL_MIRROR_CLAMP_TO_EDGE} keeps the disclosed
     * clamp-to-edge fallback in {@link SamplerWrapMode}, exactly today's behaviour on such a
     * device. The feature is never required: hardware is not excluded over a wrap mode.
     */
    private boolean samplerMirrorClampToEdgeSupported;
    /** VkPhysicalDeviceLimits.maxSamplerAnisotropy, a limit rather than a feature (0 when unreported). */
    private float maxSamplerAnisotropy;
    /**
     * VkPhysicalDeviceLimits.maxSamplerLodBias, the bound a recorded GL_TEXTURE_LOD_BIAS is clamped
     * to (see {@link SamplerLodRange}); 0 when unreported, which resolves every bias to 0.
     */
    private float maxSamplerLodBias;
    private boolean storageImageReadWithoutFormatSupported;
    private boolean storageImageWriteWithoutFormatSupported;
    /** Whether drawIndirectFirstInstance was reported by the device and therefore enabled at creation. */
    private boolean drawIndirectFirstInstanceSupported;
    /** Whether {@code VkPhysicalDeviceVulkan12Features.drawIndirectCount} was reported and enabled (E10). */
    private boolean drawIndirectCountSupported;
    /**
     * Whether {@code VkPhysicalDeviceVulkan12Features.timelineSemaphore} was reported and enabled at creation
     * (Stage 2). Unlike the new architecture's experimental line, the product line does not refuse a device
     * without it: {@link #frameTimeline} stays null and every synchronisation path keeps the fence behaviour it
     * had, so the feature is an acceleration of the existing bookkeeping where it exists, never a new gate.
     */
    private boolean timelineSemaphoreSupported;
    /** Whether VK_KHR_fragment_shading_rate pipelineFragmentShadingRate was reported and enabled (Wave 3B VRS). */
    private boolean pipelineFragmentShadingRateSupported;
    private static final int[] VRS_COMBINER_KEEP = {
            org.lwjgl.vulkan.KHRFragmentShadingRate.VK_FRAGMENT_SHADING_RATE_COMBINER_OP_KEEP_KHR,
            org.lwjgl.vulkan.KHRFragmentShadingRate.VK_FRAGMENT_SHADING_RATE_COMBINER_OP_KEEP_KHR
    };
    /** {@return whether pipeline-level VK_KHR_fragment_shading_rate is enabled on this device}. */
    public boolean pipelineFragmentShadingRateSupported() {
        return this.pipelineFragmentShadingRateSupported;
    }
    /** Issues vkCmdSetFragmentShadingRateKHR(width x height, KEEP, KEEP) on a command buffer. */
    public static void setFragmentShadingRate(org.lwjgl.vulkan.VkCommandBuffer cmd, int width, int height) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkExtent2D size = org.lwjgl.vulkan.VkExtent2D.calloc(stack)
                    .width(width).height(height);
            org.lwjgl.vulkan.KHRFragmentShadingRate.vkCmdSetFragmentShadingRateKHR(cmd, size, VRS_COMBINER_KEEP);
        }
    }
    /** {@return whether {@code VkPhysicalDeviceVulkan12Features.shaderFloat16} was reported and enabled}. */
    public boolean isShaderFloat16Supported() { return this.shaderFloat16Supported; }
    /**
     * The frame timeline (Stage 2): the one timeline semaphore every batched submission signals, or null when
     * the device did not report {@code timelineSemaphore}. Created with the device, deleted before it.
     */
    private org.soutalab.facet.vulkan.hal.FrameTimeline frameTimeline;
    /** Serialises timeline value allocation in {@link #submitBatch}, the one point values are taken. */
    private final Object timelineValueLock = new Object();
    /**
     * The per-frame linear ring (Stage 2), created on first use: frame-lifetime temporaries live here instead
     * of in the persistent-resource allocators. Null until first asked for, and again after {@link #delete()}.
     */
    private int directGlFrameSlot = -1;

    void setDirectGlFrameSlot(int slot) { this.directGlFrameSlot = slot; }
    int directGlFrameSlot() { return this.directGlFrameSlot; }

    /**
     * #1494 K4 instrument hint: the recording frame generation the coordinator is
     * about to queue a frame-slot entry for, set at the submit seat immediately
     * before {@link #facet$submitDeferredFrame}. -1 when no generation is claimed.
     */
    private long entryRecordingFrameHint = -1L;

    void facet$setEntryRecordingFrameHint(long recordingFrameId) {
        this.entryRecordingFrameHint = recordingFrameId;
    }

    /**
     * {@return the frame timeline's current GPU-completed counter value} for the
     * #1494 K10 instrument, or -1 when there is no timeline or the read fails.
     */
    public long facet$frameTimelineCompletedValue() {
        return guardedCompletedValue();
    }

    /** {@return the serial of the most recently submitted batch, or 0 when none has been submitted}. */
    public long facet$lastSubmittedBatchSerial() {
        SharedBatch batch = this.lastSubmittedBatch;
        return batch != null ? batch.serial : 0L;
    }

    private org.soutalab.facet.vulkan.hal.FrameLinearRing frameLinearRing;
    /**
     * The bindless texture binding (Stage 5 stage 3), created on first use: the one descriptor array
     * every registered texture is indexed through. Null until first asked for, null for good when the
     * device cannot index such an array (or the kill switch asks for the per-texture path), and null
     * again after {@link #delete()}.
     */
    private BindlessTextureBinding bindlessBinding;
    /** Whether {@link #bindlessBinding()} has resolved {@link #bindlessBinding} yet (it may resolve to null). */
    private boolean bindlessBindingResolved;
    /** VkPhysicalDeviceLimits.maxDrawIndirectCount, a limit rather than a feature (0 when unreported). */
    private int maxDrawIndirectCount;
    /** VkPhysicalDeviceLimits.maxClipDistances, a limit rather than a feature (0 when unreported). */
    private int maxClipDistances;
    /** VkPhysicalDeviceLimits.maxCullDistances, a limit rather than a feature (0 when unreported). */
    private int maxCullDistances;
    /** VkPhysicalDeviceLimits.maxCombinedClipAndCullDistances, a limit rather than a feature (0 when unreported). */
    private int maxCombinedClipAndCullDistances;
    /**
     * The effective point-size range the converter advertises and clamps to, derived from
     * VkPhysicalDeviceLimits.pointSizeRange at creation: with {@code largePoints} enabled it is
     * [max(1.0, deviceMin), deviceMax]; without it the only size Vulkan rasterizes is 1.0, so the
     * range collapses to [1.0, 1.0]. Both read 1.0 before a device is created, which is also the
     * answer the queries gave before this supply existed.
     */
    private float pointSizeRangeMin = 1.0f;
    private float pointSizeRangeMax = 1.0f;
    /** VkPhysicalDeviceLimits.pointSizeGranularity, the device's step between point sizes (1.0 before creation). */
    private float pointSizeGranularity = 1.0f;
    /**
     * The selected device's {@code maxPushConstantsSize}, recorded at selection (0 before a device is chosen).
     * The immediate pipelines read it through {@link #facet$pushConstantFallback()} when they are built, which
     * is always after selection, to pick the full or the narrow push form.
     */
    private int maxPushConstantsSize;
    /** {@return whether the device was created with {@code multiDrawIndirect} enabled}. */
    public boolean multiDrawIndirectEnabled() {
        return this.multiDrawIndirectSupported;
    }

    /** {@return whether the device was created with {@code shaderClipDistance} enabled}. */
    public boolean shaderClipDistanceEnabled() {
        return this.shaderClipDistanceSupported;
    }

    /** {@return whether the device was created with {@code shaderCullDistance} enabled}. */
    public boolean shaderCullDistanceEnabled() {
        return this.shaderCullDistanceSupported;
    }

    /** {@return whether the device was created with {@code VkPhysicalDeviceVulkan12Features.shaderFloat16} enabled}. */
    public boolean shaderFloat16Enabled() {
        return this.shaderFloat16Supported;
    }

    /** {@return whether the device was created with {@code vertexPipelineStoresAndAtomics} enabled}. */
    public boolean vertexPipelineStoresAndAtomicsEnabled() {
        return this.vertexPipelineStoresAndAtomicsSupported;
    }

    /** {@return whether the device was created with {@code fragmentStoresAndAtomics} enabled}. */
    public boolean fragmentStoresAndAtomicsEnabled() {
        return this.fragmentStoresAndAtomicsSupported;
    }

    /** {@return whether the device was created with {@code independentBlend} enabled}. */
    public boolean independentBlendEnabled() {
        return this.independentBlendSupported;
    }

    /** {@return whether the device was created with {@code logicOp} enabled}. */
    public boolean logicOpEnabled() {
        return this.logicOpSupported;
    }

    /** {@return whether the device was created with {@code fillModeNonSolid} enabled}. */
    public boolean fillModeNonSolidEnabled() {
        return this.fillModeNonSolidSupported;
    }

    /** {@return whether the device was created with {@code wideLines} enabled}. */
    public boolean wideLinesEnabled() {
        return this.wideLinesSupported;
    }

    /** {@return whether the device was created with {@code samplerAnisotropy} enabled (BH-32)}. */
    public boolean samplerAnisotropyEnabled() {
        return this.samplerAnisotropySupported;
    }

    /**
     * Whether {@code VK_EXT_custom_border_color} was advertised and both
     * {@code customBorderColors} and {@code customBorderColorWithoutFormat} were reported
     * and enabled at creation (#2760). The without-format half is required, not optional:
     * this engine's samplers are shared across image formats, and the format-specific form
     * would need the sampled image's format in every sampler key. A device that reports
     * only the first half keeps the disclosed transparent-black border.
     */
    private boolean customBorderColorSupported;

    /** {@return whether the device was created with custom border colour enabled (#2760)}. */
    public boolean customBorderColorEnabled() {
        return this.customBorderColorSupported;
    }

    /** {@return whether the device was created with {@code samplerMirrorClampToEdge} enabled (#2747)}. */
    public boolean samplerMirrorClampToEdgeEnabled() {
        return this.samplerMirrorClampToEdgeSupported;
    }

    /** {@return the device's {@code maxSamplerAnisotropy}}; 0 means the limit was never read (BH-32). */
    public float maxSamplerAnisotropy() {
        return this.maxSamplerAnisotropy;
    }

    /** {@return the device's {@code maxSamplerLodBias}}; 0 means the limit was never read. */
    public float maxSamplerLodBias() {
        return this.maxSamplerLodBias;
    }

    /** {@return whether the device was created with {@code largePoints} enabled}. */
    public boolean largePointsEnabled() {
        return this.largePointsSupported;
    }

    /** {@return the smallest point size the converter advertises and clamps to}. */
    public float pointSizeRangeMin() {
        return this.pointSizeRangeMin;
    }

    /** {@return the largest point size the converter advertises and clamps to}. */
    public float pointSizeRangeMax() {
        return this.pointSizeRangeMax;
    }

    /** {@return the device's point-size granularity, the step the queries answer}. */
    public float pointSizeGranularity() {
        return this.pointSizeGranularity;
    }

    /** {@return whether the device was created with {@code timelineSemaphore} enabled (Stage 2)}. */
    public boolean timelineSemaphoreSupported() {
        return this.timelineSemaphoreSupported;
    }

    /**
     * {@return the frame timeline}, or null when the device did not report {@code timelineSemaphore} - every
     * caller must treat null as "keep the fence path", which is the product line's fallback contract.
     */
    public org.soutalab.facet.vulkan.hal.FrameTimeline frameTimeline() {
        return this.frameTimeline;
    }

    /**
     * {@return the batch the token names} - the batch whose {@link SharedBatch#serial} equals {@code token} -
     * or null when the token is 0 or no tracked entry rides in it. The one matching rule both token
     * resolutions below share (R-56): a token is a batch serial, never a handle, so it is resolved against
     * the tracked entries, in submission order.
     */
    static SharedBatch facet$batchForToken(java.util.ArrayDeque<DeferredSubmit> entries, long token) {
        if (token == VK_NULL_HANDLE) {
            return null;
        }
        for (DeferredSubmit entry : entries) {
            if (entry.batch != null && entry.batch.serial == token) {
                return entry.batch;
            }
        }
        return null;
    }

    /**
     * {@return the timeline value the batch that carries {@code token} will signal}, or 0 when no tracked
     * batch carries the token, the batch has not been submitted yet or the timeline is absent. The frame-slot
     * wait reads this after flushing: the batch a slot rode in is the submission whose completion the wait
     * actually needs, and its timeline value is that completion stated on the counter. (Before R-56 this
     * resolved a fence handle; the token migration re-points it at the batch serial the submit returned.)
     */
    public synchronized long facet$timelineValueForDeferredToken(long token) {
        if (this.frameTimeline == null || token == VK_NULL_HANDLE) {
            return 0L;
        }
        SharedBatch batch = facet$batchForToken(this.deferredSubmits, token);
        return batch == null ? 0L : batch.timelineValue;
    }

    /**
     * {@return the fence the batch that carries {@code token} armed}, or {@code VK_NULL_HANDLE} when no
     * tracked batch carries the token or the batch is a timeline batch (which carries no fence). Only the
     * fallback path resolves this: on a device without a timeline the slot wait and the slot poll still query
     * and wait on the batch's real fence, and the token they hold is not it (R-56).
     */
    public synchronized long facet$fenceForDeferredToken(long token) {
        if (token == VK_NULL_HANDLE) {
            return VK_NULL_HANDLE;
        }
        SharedBatch batch = facet$batchForToken(this.deferredSubmits, token);
        return batch == null ? VK_NULL_HANDLE : batch.fence;
    }

    /**
     * {@return the per-frame linear ring (Stage 2)}, creating it on first use against this context's device.
     * Render thread only, like the submissions whose temporaries it stages.
     */
    public org.soutalab.facet.vulkan.hal.FrameLinearRing facet$frameLinearRing() {
        if (this.frameLinearRing == null) {
            if (this.device == null) {
                throw new IllegalStateException("frame linear ring asked for before the device exists");
            }
            this.frameLinearRing = new org.soutalab.facet.vulkan.hal.FrameLinearRing(this);
        }
        return this.frameLinearRing;
    }

    /**
     * {@return the per-frame linear ring when one has been created, without creating it} - the
     * diagnostics peek: a summary line must be able to say "absent" without spending the ring's
     * two slot buffers to do so.
     */
    public org.soutalab.facet.vulkan.hal.FrameLinearRing facet$frameLinearRingOrNull() {
        return this.frameLinearRing;
    }

    /**
     * Resets one frame slot's linear-ring slice. Called only from the backend's slot-confirmation tail
     * ({@code FrameCoordinator.facet$noteSlotConfirmed}) - the one method every confirmation
     * route (the slot wait, the completion poll, the deferred submits' reclaim, a device-wide idle) runs
     * through once the slot's submission is confirmed complete, which is the ring's reuse gate - so a
     * reset can never hand the CPU bytes the GPU still reads. A context whose ring was never created has
     * nothing to reset.
     */
    public void facet$resetFrameLinearSlot(int slot) {
        if (this.frameLinearRing != null) {
            this.frameLinearRing.reset(slot);
        }
    }

    /**
     * {@return the bindless texture binding}, creating it on first use against this context's device,
     * or null when the device cannot index a texture array - every caller must
     * treat null as "keep the per-texture path", the same fallback contract as the frame timeline. Its
     * retirements are stamped on the merged slab-completion currency ({@link #facet$slabReleaseValue()}),
     * the one counter the slab allocator already retires on, so the binding introduces no currency of
     * its own. Render thread only.
     */
    public BindlessTextureBinding bindlessBinding() {
        if (!this.bindlessBindingResolved) {
            this.bindlessBindingResolved = true;
            if (this.device != null) {
                this.bindlessBinding = BindlessTextureBinding.create(this, this::facet$slabReleaseValue);
            }
        }
        return this.bindlessBinding;
    }

    /**
     * {@return the bindless texture binding when it already exists}, without creating it - for
     * diagnostics and completion drains, which must not bring the binding into being as a side effect.
     */
    public BindlessTextureBinding facet$bindlessBindingOrNull() {
        return this.bindlessBinding;
    }

    /** {@return whether the device was created with {@code pipelineStatisticsQuery} enabled}. */
    public boolean pipelineStatisticsQuerySupported() {
        return this.pipelineStatisticsQuerySupported;
    }

    /** {@return whether the device was created with {@code VK_EXT_memory_budget} enabled} (R1). */
    public boolean memoryBudgetSupported() {
        return this.memoryBudgetSupported;
    }

    /** Both Vulkan formatless storage-image capabilities were queried and enabled at logical-device creation. */
    public boolean facet$storageImagesWithoutFormat() {
        return this.storageImageReadWithoutFormatSupported && this.storageImageWriteWithoutFormatSupported;
    }

    /**
     * {@return whether the device was created with {@code drawIndirectFirstInstance} enabled}.
     * <p>
     * The terrain indirect path keeps {@code firstInstance = 0} either way, so this is reported rather than required;
     * it is what a path that wanted to instance across sections would need.
     */
    public boolean drawIndirectFirstInstanceEnabled() {
        return this.drawIndirectFirstInstanceSupported;
    }

    /**
     * {@return whether the device was created with {@code drawIndirectCount} enabled}.
     * <p>
     * E10's premise (design section 4): {@code vkCmdDrawIndexedIndirectCount} is Vulkan 1.2
     * core, but the call is illegal unless the feature was enabled at device creation, which
     * is what the query-and-enable block in device creation now does.
     */
    public boolean drawIndirectCountEnabled() {
        return this.drawIndirectCountSupported;
    }

    /** {@return the device's {@code maxDrawIndirectCount}}; 0 means the limit was never read (OPT-09's clamp). */
    public int maxDrawIndirectCount() {
        return this.maxDrawIndirectCount;
    }

    /** {@return the device's {@code maxClipDistances}}; 0 means the limit was never read. */
    public int maxClipDistances() {
        return this.maxClipDistances;
    }

    /** {@return the device's {@code maxCullDistances}}; 0 means the limit was never read. */
    public int maxCullDistances() {
        return this.maxCullDistances;
    }

    /** {@return the device's {@code maxCombinedClipAndCullDistances}}; 0 means the limit was never read. */
    public int maxCombinedClipAndCullDistances() {
        return this.maxCombinedClipAndCullDistances;
    }

    /** {@return the selected device's {@code maxPushConstantsSize}}; 0 means no device has been selected yet. */
    public int facet$maxPushConstantsSize() {
        return this.maxPushConstantsSize;
    }

    /**
     * {@return whether a device with this push-constant limit takes the immediate path's narrow form}: below
     * {@link #PUSH_CONSTANT_BYTES_USED} the widest declared range does not fit, so the colour and bindless-array
     * fragments receive their fog through flat varyings instead of the push range and the item range caps at the
     * guaranteed 128. At or above it the full form runs unchanged.
     */
    static boolean facet$pushFallbackFor(int maxPushConstantsSize) {
        return maxPushConstantsSize < PUSH_CONSTANT_BYTES_USED;
    }

    /** {@return whether the selected device takes the narrow push form}; false before selection. */
    public boolean facet$pushConstantFallback() {
        return this.maxPushConstantsSize > 0 && facet$pushFallbackFor(this.maxPushConstantsSize);
    }
    /** The frame target's colour format and sample count: two of the native contract's fixed terms. */
    private static final String COLOR_FORMAT_NAME = "R8G8B8A8_UNORM";
    private static final int REQUIRED_SAMPLES = 1;
    /**
     * The largest push-constant block the immediate path uses: the lit ITEM layout's 256 bytes
     * ({@code VulkanImmediateItemRecordsPipeline.PUSH_CONSTANT_BYTES_LIT}) - the shared 128, the five-vec4 lighting payload,
     * the light-map coordinate pair at 208 and the fog block at 224/240. The fog-carrying POSITION layout spends 208.
     * <p>
     * This number names the largest block any family declares in the full form. It is no longer the selection
     * floor: a device below it is selected and runs the narrow form instead ({@link #PUSH_CONSTANT_BYTES_MINIMUM}
     * is the floor), because the ranges are only declared as wide as the form in use spends. It used to read 208 while the lit layout already
     * declared 216, so a device in that 8-byte window would have been selected and then failed; the number now names
     * the largest block any family declares.
     */
    private static final int PUSH_CONSTANT_BYTES_USED = 256;

    /**
     * The push budget the narrow form needs: the 128 bytes every Vulkan 1.0-1.3 device guarantees. On a device
     * below {@link #PUSH_CONSTANT_BYTES_USED} the immediate pipelines are built in that form (see
     * {@link #facet$pushFallbackFor(int)}), so this - not 256 - is the selection floor: a device below even
     * the guaranteed minimum cannot host either form and is still skipped at selection.
     */
    static final int PUSH_CONSTANT_BYTES_MINIMUM = 128;

    /**
     * Prints the device contract this run was selected under, once, as {@code FACET_DEVICE_CONTRACT}.
     * <p>
     * The audit's B02 asked for the native contract to be named rather than implied: the swapchain, a queue that can
     * do graphics and transfer, the colour and depth formats, the API version, and the limits the renderer actually
     * uses - instead of the retired interop extensions. The line carries both sides: what was required and which of it
     * the device has, plus whether the fd extensions are part of the contract at all (they are not, on this path).
     */
    private void reportDeviceContract(MemoryStack stack, Set<String> extensions) {
        VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.calloc(stack);
        vkGetPhysicalDeviceProperties(this.physicalDevice, properties);
        List<String> required = new ArrayList<String>();
        required.add("api>=" + REQUIRED_API_MAJOR + "." + REQUIRED_API_MINOR);
        required.add("queue=graphics+transfer");
        if (this.interopPath) {
            required.add(VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME);
            required.add(VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME);
        }
        // The swapchain extension is enabled unconditionally (see createLogicalDevice), so the contract
        // names it unconditionally too.
        required.add(VK_KHR_SWAPCHAIN_EXTENSION_NAME);
        // Choosing it here is the same device the renderer will use, and it makes the contract line name the format
        // instead of "unresolved" (the chooser is idempotent and registers the device on first use).
        int depthFormat = VulkanDepthFormat.chosen(this.physicalDevice);
        required.add("color=" + COLOR_FORMAT_NAME + " depth=" + VulkanDepthFormat.chosenName()
                + "(0x" + Integer.toHexString(depthFormat) + ")"
                + " samples=" + REQUIRED_SAMPLES);
        int pushConstantLimit = properties.limits().maxPushConstantsSize();
        // Kept for glGetIntegerv(GL_MAX_TEXTURE_SIZE): the stub answered a fixed 16384, which is wrong on a device whose
        // limit is lower - a mod sizing a texture from that answer asked for an image this device cannot create.
        this.maxImageDimension2D = properties.limits().maxImageDimension2D();
        // The requirement is named, not assumed: the floor is the narrow form's budget, the same constant the
        // selection gate tests, so the contract line and the code cannot drift apart.
        required.add("pushConstants>=" + PUSH_CONSTANT_BYTES_MINIMUM);
        System.out.println("[Facet] FACET_DEVICE_CONTRACT name=\"" + this.deviceName + "\" uuid=" + this.deviceUuid
                + " deviceType=" + properties.deviceType()
                + " apiVersion=" + VK_VERSION_MAJOR(properties.apiVersion()) + "."
                + VK_VERSION_MINOR(properties.apiVersion())
                + " queueFamily=" + this.queueFamilyIndex
                + " required=[" + String.join(", ", required) + "]"
                + " fdInterop=" + this.interopPath
                + " enabledDeviceExtensions=[" + String.join(", ", this.enabledDeviceExtensions) + "]"
                // Available, not enabled: whether the animated-sprite path could write the atlas from the host without a
                // command buffer per sprite (the warm-window profile puts that path at ~1/5 of the client tick).
                + " hostImageCopyAvailable=" + facet$deviceOffers("VK_EXT_host_image_copy")
                + " limits=[maxPushConstantsSize=" + pushConstantLimit + " immediatePushBytes="
                + (facet$pushFallbackFor(pushConstantLimit) ? PUSH_CONSTANT_BYTES_MINIMUM : PUSH_CONSTANT_BYTES_USED)
                + " maxImageDimension2D=" + properties.limits().maxImageDimension2D() + "]"
                + " indirect=[multiDrawIndirect=" + this.multiDrawIndirectSupported
                + " drawIndirectFirstInstance=" + this.drawIndirectFirstInstanceSupported
                + " drawIndirectCount=" + this.drawIndirectCountSupported
                + " maxDrawIndirectCount=" + this.maxDrawIndirectCount + "]"
                + " advertised=[externalMemoryFd="+ extensions.contains(VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME)
                + " externalSemaphoreFd=" + extensions.contains(VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME)
                + " swapchain=" + extensions.contains(VK_KHR_SWAPCHAIN_EXTENSION_NAME) + "]"
                + (this.skippedForInteropExtensions == null ? ""
                        : " skippedForInteropExtensions=[" + String.join(", ", this.skippedForInteropExtensions) + "]")
                + (this.skippedForPushConstants == null ? ""
                        : " skippedForPushConstants=[" + String.join(", ", this.skippedForPushConstants) + "]"));
        reportDriverInfo(stack);
    }

    /**
     * Whether the selected device was pinned by an OpenGL identity, i.e. the {@code matchedOpenGl=} field of
     * {@code FACET_NATIVE_DEVICE}. Static because the F3 section asks the question before a world exists and must
     * not create a context to answer it; -1 is "no device has been selected yet", which is not the same as false.
     */
    private static volatile int matchedOpenGlDevice = -1;

    /**
     * {@return whether the selected device was pinned by an OpenGL identity}, from the same value
     * {@code FACET_NATIVE_DEVICE ... matchedOpenGl=} prints; {@code null} before any device is selected.
     * <p>
     * Null rather than false on purpose: "no device yet" and "selected without a GL identity" are different answers,
     * and the F3 section shows them differently.
     */
    public static Boolean matchedOpenGlDevice() {
        int recorded = matchedOpenGlDevice;
        return recorded < 0 ? null : Boolean.valueOf(recorded != 0);
    }

    /** {@return the driver-info summary}; delegates to {@link VulkanContextDriverInfo}. */
    public static String driverSummary() {
        return VulkanContextDriverInfo.driverSummary();
    }

    /** {@return the driver's own name} ({@code driverName}), or "unavailable". */
    public static String driverName() {
        return VulkanContextDriverInfo.driverName();
    }

    /** {@return the live device's {@code VkDriverId}, or -1 before the driver info has been queried}. */
    public static int driverId() {
        return VulkanContextDriverInfo.driverId();
    }

    /** {@return whether the live device is driven by Mesa AMD RADV ({@code VK_DRIVER_ID_MESA_RADV_KHR})}. */
    public static boolean isRadvDriver() {
        return VulkanContextDriverInfo.isRadvDriver();
    }

    /** {@return the rendering device and its API version}, or "unavailable". */
    public static String deviceSummary() {
        return VulkanContextDriverInfo.deviceSummary();
    }

    /** {@return the Vulkan loader's version, or "unavailable"}. */
    public static String loaderVersion() {
        return VulkanContextDriverInfo.loaderVersion();
    }

    private void reportDriverInfo(MemoryStack stack) {
        VulkanContextDriverInfo.report(stack, this.physicalDevice, this.deviceName,
                this.deviceApiVersion, this.deviceType, this.deviceUuid);
    }

    /** Prints the device contract once the queue family is chosen, so the line can name it. */
    private void reportDeviceContractIfReady() {
        if (this.advertisedDeviceExtensions == null) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            reportDeviceContract(stack, this.advertisedDeviceExtensions);
            this.advertisedDeviceExtensions = null;
        }
    }

    private void createLogicalDevice() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.ints(0);
            vkGetPhysicalDeviceQueueFamilyProperties(this.physicalDevice, count, null);
            if (count.get(0) == 0) {
                throw new IllegalStateException("The matched Vulkan device " + this.deviceName
                        + " reports no queue families at all.");
            }
            VkQueueFamilyProperties.Buffer families = VkQueueFamilyProperties.calloc(count.get(0), stack);
            vkGetPhysicalDeviceQueueFamilyProperties(this.physicalDevice, count, families);
            int[] queueFlags = new int[count.get(0)];
            int[] queueCounts = new int[count.get(0)];
            for (int i = 0; i < count.get(0); i++) {
                queueFlags[i] = families.get(i).queueFlags();
                queueCounts[i] = families.get(i).queueCount();
            }
            // The choice is QueueFamilySelection's (BH-19): both bits are required - this class submits
            // transfers on the same queue it records graphics work for, exactly like the bootstrap
            // contract check - and when selection probed present support for this device, a family that
            // cannot present to the window surface is passed over for one that can. Unprobed, the result
            // is the historical first fit. The probe answers are the ones matchPhysicalDevice read for
            // this device against the same surface, carried over rather than re-queried.
            int[] presentSupport = this.chosenQueueProbe == null ? null : this.chosenQueueProbe.present;
            this.queueFamilyIndex = QueueFamilySelection.chooseQueueFamily(queueFlags, queueCounts, presentSupport);
            if (this.queueFamilyIndex < 0) {
                if (presentSupport != null) {
                    notePresentSelectionRefusal("device " + this.deviceName
                            + " has no graphics+transfer queue family that can present to the window surface");
                    throw new IllegalStateException("The matched Vulkan device " + this.deviceName
                            + " has no queue family that supports both graphics and transfer and can present"
                            + " to the window surface (BH-19).");
                }
                throw new IllegalStateException("The matched Vulkan device " + this.deviceName
                        + " has no queue family that supports both graphics and transfer.");
            }
            // #1878: the direct property wins, the probes token is the fallback - the key is
            // registered in FacetDebugFlags.REGISTERED_PROPERTIES, so a standalone
            // -Dfacet.vulkan.asyncCompute=false is honoured (probeString alone never saw it).
            String asyncComputeDirect = System.getProperty("facet.vulkan.asyncCompute");
            String asyncComputeProbe = asyncComputeDirect != null ? asyncComputeDirect
                    : org.soutalab.facet.core.FacetDebugFlags.probeString("facet.vulkan.asyncCompute");
            int dedicatedComputeCandidate = QueueFamilySelection.chooseDedicatedComputeQueueFamily(
                    queueFlags, queueCounts, this.queueFamilyIndex);
            this.dedicatedComputeQueueRequested = dedicatedComputeCandidate >= 0
                    && QueueFamilySelection.isAsyncComputeEnabledFlag(asyncComputeProbe);
            this.computeQueueFamilyIndex = this.dedicatedComputeQueueRequested
                    ? dedicatedComputeCandidate
                    : this.queueFamilyIndex;
            VkDeviceQueueCreateInfo.Buffer queues = VkDeviceQueueCreateInfo.calloc(
                    this.dedicatedComputeQueueRequested ? 2 : 1, stack);
            queues.get(0).sType$Default()
                    .queueFamilyIndex(this.queueFamilyIndex)
                    .pQueuePriorities(stack.floats(1.0f));
            if (this.dedicatedComputeQueueRequested) {
                queues.get(1).sType$Default()
                        .queueFamilyIndex(this.computeQueueFamilyIndex)
                        .pQueuePriorities(stack.floats(1.0f));
            }
            List<String> deviceExtensions = new ArrayList<String>();
            // Audit B02: the fd-sharing extensions are enabled only on the interop path. With a GL identity there is a
            // GL image and a GL semaphore to share by fd, and the two extensions are the contract for that; without
            // one (the GL-less configuration) enabling them asks the driver for a capability this path never uses, and
            // on a device that does not advertise them the unconditional enable would have failed the device creation
            // for a path that does not need it.
            if (this.interopPath) {
                deviceExtensions.add(VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME);
                deviceExtensions.add(VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME);
            }
            // The swapchain functions live in a device extension, so a surface alone is not enough: without it
            // enabled the loader table has no vkCreateSwapchainKHR and LWJGL's own capability check reports a
            // NullPointerException on the missing function pointer, which is exactly what the first probes hit.
            // Enabled whenever the device advertises it, independently of the probe and of
            // presentFromComposite: the window-backend present path creates a swapchain on either setting of
            // that flag, so gating the extension on it left presentFromComposite=false with a present path
            // that could never create its swapchain.
            Set<String> available = deviceExtensionNames(stack, this.physicalDevice);
            if (available.contains(VK_KHR_SWAPCHAIN_EXTENSION_NAME)) {
                deviceExtensions.add(VK_KHR_SWAPCHAIN_EXTENSION_NAME);
            }
            // Dynamic rendering, for the shaderpack path: a pack's fragment stage writes however many colour attachments
            // its DRAWBUFFERS line asks for, and a VkPipeline has to be created against render targets whose formats
            // match. Since the v0.4.0 S1-a stage the instance is created at API 1.3 and the feature itself is enabled
            // through the VkPhysicalDeviceVulkan13Features struct below (the core query there is the authority for
            // dynamicRenderingSupported); the KHR extension stays enabled when advertised, so the KHR entry points
            // remain addressable beside the core ones.
            Set<String> advertised = deviceExtensionNames(stack, this.physicalDevice);
            if (advertised.contains(org.lwjgl.vulkan.KHRDynamicRendering.VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME)) {
                deviceExtensions.add(org.lwjgl.vulkan.KHRDynamicRendering.VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME);
            }
            // Portability subset: a device advertising it is a portability implementation, and the
            // extension's specification makes enabling it mandatory in exactly that case - creating the
            // device without it is outside the contract the driver promises (see
            // portabilitySubsetRequired). It is advertised nowhere else, so every other device keeps
            // the extension list it had.
            if (portabilitySubsetRequired(advertised)) {
                deviceExtensions.add(
                        org.lwjgl.vulkan.KHRPortabilitySubset.VK_KHR_PORTABILITY_SUBSET_EXTENSION_NAME);
            }
            // VK_EXT_memory_budget (R1, q-facet-v040-0302): enabled whenever advertised, because the
            // heapUsage/heapBudget query is only valid on a device created with the extension, and the
            // instrument that reads it (MemoryBudgetReport) must not discover at frame 200 that the
            // device was created without it. Enabling it changes no rendering behaviour on its own.
            this.memoryBudgetSupported = advertised.contains(
                    org.lwjgl.vulkan.EXTMemoryBudget.VK_EXT_MEMORY_BUDGET_EXTENSION_NAME);
            if (this.memoryBudgetSupported) {
                deviceExtensions.add(org.lwjgl.vulkan.EXTMemoryBudget.VK_EXT_MEMORY_BUDGET_EXTENSION_NAME);
            }
            // VK_EXT_custom_border_color (#2760): enabled whenever advertised, so the
            // feature query below can ask for it; the feature itself is enabled only when
            // the device reports both halves (see customBorderColorSupported). Enabling
            // the extension alone changes no rendering behaviour. The extension has no
            // Vulkan 1.2 core form, so this is the only seat that can serve it.
            boolean customBorderColorAdvertised = advertised.contains(
                    org.lwjgl.vulkan.EXTCustomBorderColor.VK_EXT_CUSTOM_BORDER_COLOR_EXTENSION_NAME);
            if (customBorderColorAdvertised) {
                deviceExtensions.add(
                        org.lwjgl.vulkan.EXTCustomBorderColor.VK_EXT_CUSTOM_BORDER_COLOR_EXTENSION_NAME);
            }
            // VK_KHR_fragment_shading_rate is strictly opt-in (-Dfacet.vulkan.vrs=true)
            // so native 1x1 shading sharpness is always preserved by default.
            boolean vrsEnabled = "true".equals(org.soutalab.facet.core.FacetDebugFlags.probeString("facet.vulkan.vrs"));
            if (vrsEnabled && advertised.contains(
                    org.lwjgl.vulkan.KHRFragmentShadingRate.VK_KHR_FRAGMENT_SHADING_RATE_EXTENSION_NAME)) {
                org.lwjgl.vulkan.VkPhysicalDeviceFragmentShadingRateFeaturesKHR fsrQuery =
                        org.lwjgl.vulkan.VkPhysicalDeviceFragmentShadingRateFeaturesKHR.calloc(stack)
                                .sType$Default();
                org.lwjgl.vulkan.VkPhysicalDeviceFeatures2 fsrFeat2 =
                        org.lwjgl.vulkan.VkPhysicalDeviceFeatures2.calloc(stack)
                                .sType$Default()
                                .pNext(fsrQuery.address());
                org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceFeatures2(this.physicalDevice, fsrFeat2);
                if (fsrQuery.pipelineFragmentShadingRate()) {
                    this.pipelineFragmentShadingRateSupported = true;
                    deviceExtensions.add(
                            org.lwjgl.vulkan.KHRFragmentShadingRate.VK_KHR_FRAGMENT_SHADING_RATE_EXTENSION_NAME);
                }
            }
            System.out.println("[Facet] FACET_VRS pipelineFragmentShadingRate="
                    + this.pipelineFragmentShadingRateSupported);
            PointerBuffer names = stack.mallocPointer(deviceExtensions.size());
            for (String extension : deviceExtensions) {
                names.put(stack.UTF8(extension));
            }
            names.flip();
            this.enabledDeviceExtensions = new ArrayList<String>(deviceExtensions);
            // Optional features are opt-in at device creation: a VkDeviceCreateInfo with no pEnabledFeatures enables
            // none of them, so a call that requires one is illegal however well the driver advertises it -
            // vkCmdDrawIndexedIndirect needs multiDrawIndirect, for instance (OPT-09's "query AND enable"). Each
            // feature is enabled only when the device reports it, because enabling an unsupported one fails
            // vkCreateDevice outright, which would leave no renderer at all.
            org.lwjgl.vulkan.VkPhysicalDeviceFeatures supportedFeatures = org.lwjgl.vulkan.VkPhysicalDeviceFeatures.calloc(stack);
            vkGetPhysicalDeviceFeatures(this.physicalDevice, supportedFeatures);
            org.lwjgl.vulkan.VkPhysicalDeviceFeatures enabledFeatures = org.lwjgl.vulkan.VkPhysicalDeviceFeatures.calloc(stack);
            this.multiDrawIndirectSupported = supportedFeatures.multiDrawIndirect();
            // Lane 1's terrain shaders declare the Int64 capability by design (the section
            // descriptor carries 64-bit slab offsets and the light cluster masks are 64-bit
            // words); creating their modules without the feature is a validation error
            // (VUID-VkShaderModuleCreateInfo-pCode-08740, measured at Gate G1).
            this.shaderInt64Supported = supportedFeatures.shaderInt64();
            // Pack shaders may declare the ClipDistance / CullDistance capabilities
            // (gl_ClipDistance is part of the GLSL interface a pack is written
            // against); a module declaring one on a device created without the
            // matching feature is the same illegality as Int64 above
            // (VUID-VkShaderModuleCreateInfo-pCode-08740), and ANV answered it with
            // a SIGSEGV inside vkCreateGraphicsPipelines (PACK-CONFIRM3). The pack
            // pipeline factory gates declarations against these answers and the
            // limits read below before anything reaches the driver.
            this.shaderClipDistanceSupported = supportedFeatures.shaderClipDistance();
            this.shaderCullDistanceSupported = supportedFeatures.shaderCullDistance();
            // The geometry seat of the same family (hunt H4-03): the pack
            // compiler gates geometry sources against the published capability
            // below, and a module declaring the Geometry capability on a device
            // created without the feature is the same VUID-08740 illegality as
            // ClipDistance above - so the supported bit is enabled here too,
            // and the published capability then states what the device will
            // actually accept, not merely what it reports.
            this.geometryShaderSupported = supportedFeatures.geometryShader();
            // Pack programs declare blend state per colour attachment (the pack
            // format's blend.<program>.colortexN directives: Complementary blends
            // gbuffers_water as a program and turns blending off for its colortex4
            // and colortex8 buffers), and a pipeline whose attachments differ is
            // illegal on a device created without independentBlend
            // (VUID-VkPipelineColorBlendStateCreateInfo-pAttachments-00605,
            // measured in PACK-CONFIRM7). The pack pipeline factory serves the
            // declared states as-is where this is enabled and flattens to
            // attachment 0 where it is not.
            this.independentBlendSupported = supportedFeatures.independentBlend();
            // The DirectGL fixed-state features the converter's pipelines name: a pipeline
            // that sets logicOpEnable without logicOp enabled is invalid
            // (VUID-VkPipelineColorBlendStateCreateInfo-logicOpEnable-00607), LINE/POINT
            // polygon modes require fillModeNonSolid, and a dynamic line width above 1
            // requires wideLines. None of the three was ever queried or enabled, so the
            // sink set all three unconditionally; they now follow the same
            // query-and-enable discipline as every feature above, and the sink gates its
            // use of each on the published answer.
            this.logicOpSupported = supportedFeatures.logicOp();
            this.fillModeNonSolidSupported = supportedFeatures.fillModeNonSolid();
            this.wideLinesSupported = supportedFeatures.wideLines();
            // The point-size supply (R-239 A-6): a converted program whose vertex shader writes
            // gl_PointSize != 1.0 is only legal when largePoints was enabled at creation
            // (VUID-RuntimeSpirv-largePoints-06332). It was never queried or enabled, so the
            // translator had to pin the size to the constant 1.0; it now follows the same
            // query-and-enable discipline, and the limits read below publishes the range the
            // sink clamps the pushed value to and the queries advertise.
            this.largePointsSupported = supportedFeatures.largePoints();
            this.drawIndirectFirstInstanceSupported = supportedFeatures.drawIndirectFirstInstance();
            this.storageImageReadWithoutFormatSupported = supportedFeatures.shaderStorageImageReadWithoutFormat();
            this.storageImageWriteWithoutFormatSupported = supportedFeatures.shaderStorageImageWriteWithoutFormat();
            this.pipelineStatisticsQuerySupported = supportedFeatures.pipelineStatisticsQuery();
            // BH-32: anisotropic filtering is a sampler feature like the ones above - a sampler
            // built with anisotropyEnable(true) on a device created without it is a validation
            // error, so the recorded GL_TEXTURE_MAX_ANISOTROPY_EXT values the mirrors read had
            // nowhere legal to go until the feature was enabled here.
            this.samplerAnisotropySupported = supportedFeatures.samplerAnisotropy();
            // BC-compressed sampled images (the converter's R-356 seat) need the feature
            // enabled at creation like every other optional feature here: a BC format's
            // properties can read usable on a device whose creation never enabled it,
            // and sampling it there is still illegal.
            this.textureCompressionBCSupported = supportedFeatures.textureCompressionBC();
            // Pack shadow programs store into images from the vertex stage
            // (Complementary's colored-lighting voxelization writes voxel_img /
            // puddle_img inside shadow.vsh): a vertex-stage storage image that
            // is not decorated NonWritable is only legal on a device created
            // with vertexPipelineStoresAndAtomics enabled
            // (VUID-RuntimeSpirv-NonWritable-06341, measured in the Run 4-2
            // chain). The feature was never queried or enabled, so every such
            // program met a device created without it; it now follows the same
            // query-and-enable discipline as every feature above, and the pack
            // pipeline factory refuses writable vertex-stage storage where
            // this answer is no. fragmentStoresAndAtomics rides the same form
            // for the fragment-stage mirror of the family.
            this.vertexPipelineStoresAndAtomicsSupported = supportedFeatures.vertexPipelineStoresAndAtomics();
            this.fragmentStoresAndAtomicsSupported = supportedFeatures.fragmentStoresAndAtomics();
            this.depthBoundsSupported = supportedFeatures.depthBounds();
            enabledFeatures.multiDrawIndirect(this.multiDrawIndirectSupported);
            enabledFeatures.shaderInt64(this.shaderInt64Supported);
            enabledFeatures.shaderClipDistance(this.shaderClipDistanceSupported);
            enabledFeatures.shaderCullDistance(this.shaderCullDistanceSupported);
            enabledFeatures.geometryShader(this.geometryShaderSupported);
            enabledFeatures.independentBlend(this.independentBlendSupported);
            enabledFeatures.logicOp(this.logicOpSupported);
            enabledFeatures.fillModeNonSolid(this.fillModeNonSolidSupported);
            enabledFeatures.wideLines(this.wideLinesSupported);
            enabledFeatures.largePoints(this.largePointsSupported);
            enabledFeatures.drawIndirectFirstInstance(this.drawIndirectFirstInstanceSupported);
            enabledFeatures.shaderStorageImageReadWithoutFormat(this.storageImageReadWithoutFormatSupported);
            enabledFeatures.shaderStorageImageWriteWithoutFormat(this.storageImageWriteWithoutFormatSupported);
            enabledFeatures.pipelineStatisticsQuery(this.pipelineStatisticsQuerySupported);
            enabledFeatures.samplerAnisotropy(this.samplerAnisotropySupported);
            enabledFeatures.textureCompressionBC(this.textureCompressionBCSupported);
            enabledFeatures.vertexPipelineStoresAndAtomics(this.vertexPipelineStoresAndAtomicsSupported);
            enabledFeatures.fragmentStoresAndAtomics(this.fragmentStoresAndAtomicsSupported);
            enabledFeatures.depthBounds(this.depthBoundsSupported);
            org.lwjgl.vulkan.VkPhysicalDeviceProperties deviceProperties =
                    org.lwjgl.vulkan.VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(this.physicalDevice, deviceProperties);
            this.maxDrawIndirectCount = deviceProperties.limits().maxDrawIndirectCount();
            this.maxClipDistances = deviceProperties.limits().maxClipDistances();
            this.maxCullDistances = deviceProperties.limits().maxCullDistances();
            this.maxCombinedClipAndCullDistances = deviceProperties.limits().maxCombinedClipAndCullDistances();
            this.maxSamplerAnisotropy = deviceProperties.limits().maxSamplerAnisotropy();
            this.maxSamplerLodBias = deviceProperties.limits().maxSamplerLodBias();
            // The point-size range the A-6 supply advertises and clamps to: the device's own
            // range with its minimum lifted to 1.0 (GL point sizes start at 1) when largePoints
            // is enabled; the collapsed [1.0, 1.0] when it is not, because 1.0 is then the only
            // size the device rasterizes. The granularity is the device's step as reported.
            if (this.largePointsSupported) {
                this.pointSizeRangeMin = Math.max(1.0f, deviceProperties.limits().pointSizeRange(0));
                this.pointSizeRangeMax = deviceProperties.limits().pointSizeRange(1);
            } else {
                this.pointSizeRangeMin = 1.0f;
                this.pointSizeRangeMax = 1.0f;
            }
            this.pointSizeGranularity = deviceProperties.limits().pointSizeGranularity();
            // The pack compiler's copy of these device facts, published once for
            // the compile seats that hold no device handle (hunt H4-03, the
            // GlComputeLimits pattern below): the runtime's activation used to
            // compile against the specification floor unconditionally, so the
            // clip/cull trim and the geometry-source gate ran on defaults that
            // need not be this device's.
            // The compute capability answers GL queries give (GlComputeLimits): the same limits
            // read, published once for the query routers, which have no device handle of their own.
            GlComputeLimits.publish(
                    new int[]{deviceProperties.limits().maxComputeWorkGroupCount(0),
                            deviceProperties.limits().maxComputeWorkGroupCount(1),
                            deviceProperties.limits().maxComputeWorkGroupCount(2)},
                    new int[]{deviceProperties.limits().maxComputeWorkGroupSize(0),
                            deviceProperties.limits().maxComputeWorkGroupSize(1),
                            deviceProperties.limits().maxComputeWorkGroupSize(2)},
                    deviceProperties.limits().maxComputeWorkGroupInvocations(),
                    deviceProperties.limits().maxComputeSharedMemorySize(),
                    deviceProperties.limits().maxPerStageDescriptorUniformBuffers(),
                    deviceProperties.limits().maxPerStageDescriptorSampledImages(),
                    deviceProperties.limits().maxPerStageDescriptorStorageImages(),
                    deviceProperties.limits().maxPerStageDescriptorStorageBuffers());
            // The general device limits the converter's state queries answer
            // (GlDeviceLimits): published beside the compute limits from the same read,
            // replacing the tracker's fixed claims (16384 / 32 / 16 and a viewport width
            // standing in for GL_MAX_VIEWPORT_DIMS).
            GlDeviceLimits.publish(
                    deviceProperties.limits().maxImageDimension2D(),
                    deviceProperties.limits().maxViewportDimensions(0),
                    deviceProperties.limits().maxViewportDimensions(1),
                    deviceProperties.limits().maxVertexInputAttributes(),
                    deviceProperties.limits().maxPerStageDescriptorSampledImages(),
                    this.pointSizeRangeMin, this.pointSizeRangeMax, this.pointSizeGranularity,
                    deviceProperties.limits().lineWidthRange(0),
                    deviceProperties.limits().lineWidthRange(1),
                    this.wideLinesSupported);
            // The anisotropy cap GL queries give (GlAnisotropyCap): the same limits read,
            // published once for the same routers. The feature bit is the ENABLED one - the
            // device as created, not as reported - so the answer states what this device
            // will actually serve: where nothing above enables samplerAnisotropy the cap
            // stays 1, and an enablement added to the block above (BH-32) composes here
            // without this call changing.
            GlAnisotropyCap.publish(enabledFeatures.samplerAnisotropy(),
                    deviceProperties.limits().maxSamplerAnisotropy());

            // What a shared-descriptor design (architecture section 11.6) can build here: the array sizes the device
            // promises and whether it can index them non-uniformly. Logged once per device because the answer decides
            // whether a window can bind one set for every group, and it differs per driver.
            {
                org.lwjgl.vulkan.VkPhysicalDeviceDescriptorIndexingFeatures indexing =
                        org.lwjgl.vulkan.VkPhysicalDeviceDescriptorIndexingFeatures.calloc(stack).sType$Default();
                org.lwjgl.vulkan.VkPhysicalDeviceFeatures2 query =
                        org.lwjgl.vulkan.VkPhysicalDeviceFeatures2.calloc(stack).sType$Default()
                                .pNext(indexing.address());
                org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceFeatures2(this.physicalDevice, query);
                org.lwjgl.vulkan.VkPhysicalDeviceLimits limits = deviceProperties.limits();
                System.out.println("[Facet] FACET_DEVICE_DESCRIPTOR_LIMITS maxSampledPerStage="
                        + limits.maxPerStageDescriptorSampledImages() + " maxSampledPerSet="
                        + limits.maxDescriptorSetSampledImages() + " maxStoragePerStage="
                        + limits.maxPerStageDescriptorStorageBuffers() + " maxStoragePerSet="
                        + limits.maxDescriptorSetStorageBuffers() + " nonUniformSampledArray="
                        + indexing.shaderSampledImageArrayNonUniformIndexing() + " runtimeArray="
                        + indexing.runtimeDescriptorArray() + " updateAfterBindSampled="
                        + indexing.descriptorBindingSampledImageUpdateAfterBind());
            }
            VkDeviceCreateInfo createInfo = VkDeviceCreateInfo.calloc(stack).sType$Default()
                    .pQueueCreateInfos(queues)
                    .ppEnabledExtensionNames(names)
                    .pEnabledFeatures(enabledFeatures);
            // The Vulkan 1.3 core pair the HAL is built on (v0.4.0 S1-a): dynamic rendering (the
            // render-pass-less frame structure) and synchronization2 (the barrier2 surface). Both are
            // queried through VkPhysicalDeviceVulkan13Features and enabled through the same struct -
            // a pNext chain may not also carry the KHR dynamic-rendering features struct beside it
            // (VUID-VkDeviceCreateInfo-pNext-06521 family), which is why the KHR struct that used to
            // sit here is gone. Each field is set to exactly what the device reported: enabling an
            // unreported feature fails vkCreateDevice. A device that reports neither is created
            // without the struct, exactly as a pre-1.3 device was.
            org.lwjgl.vulkan.VkPhysicalDeviceVulkan13Features vulkan13Features = null;
            {
                org.lwjgl.vulkan.VkPhysicalDeviceVulkan13Features supported13 =
                        org.lwjgl.vulkan.VkPhysicalDeviceVulkan13Features.calloc(stack).sType$Default();
                org.lwjgl.vulkan.VkPhysicalDeviceFeatures2 features2 =
                        org.lwjgl.vulkan.VkPhysicalDeviceFeatures2.calloc(stack).sType$Default()
                                .pNext(supported13.address());
                org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceFeatures2(this.physicalDevice, features2);
                this.dynamicRenderingSupported = supported13.dynamicRendering();
                this.synchronization2Supported = supported13.synchronization2();
                this.subgroupSizeControlSupported = supported13.subgroupSizeControl();
                org.lwjgl.vulkan.VkPhysicalDeviceVulkan13Properties props13 =
                        org.lwjgl.vulkan.VkPhysicalDeviceVulkan13Properties.calloc(stack).sType$Default();
                org.lwjgl.vulkan.VkPhysicalDeviceProperties2 props2 =
                        org.lwjgl.vulkan.VkPhysicalDeviceProperties2.calloc(stack).sType$Default()
                                .pNext(props13.address());
                org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceProperties2(this.physicalDevice, props2);
                this.minSubgroupSize = props13.minSubgroupSize();
                this.maxSubgroupSize = props13.maxSubgroupSize();
                this.requiredSubgroupSizeStages = props13.requiredSubgroupSizeStages();
                if (!this.dynamicRenderingSupported) {
                    throw new IllegalStateException("The selected Vulkan device (" + this.deviceName
                            + ") does not support Vulkan 1.3 dynamicRendering, which Facet requires.");
                }
                this.vendorId = deviceProperties.vendorID();
                this.intelGpu = deviceProperties.vendorID() == 0x8086;
                this.nvidiaGpu = deviceProperties.vendorID() == 0x10DE;
                this.amdGpu = deviceProperties.vendorID() == 0x1002;
                this.intelFragmentSimd16Preferred = probeIntelFragmentSimd16();
                if (this.dynamicRenderingSupported || this.synchronization2Supported
                        || this.subgroupSizeControlSupported) {
                    vulkan13Features = org.lwjgl.vulkan.VkPhysicalDeviceVulkan13Features.calloc(stack)
                            .sType$Default()
                            .dynamicRendering(this.dynamicRenderingSupported)
                            .synchronization2(this.synchronization2Supported)
                            .subgroupSizeControl(this.subgroupSizeControlSupported);
                    createInfo.pNext(vulkan13Features.address());
                }
            }
            // gl_DrawID is the mechanism the per-group data merge is built on: one command draws many groups and the
            // shader indexes the group's block by gl_DrawID. It needs the Vulkan 1.1 shaderDrawParameters feature, so the
            // device is asked for it here and the answer is reported - a device without it can still render, it just
            // cannot take that path, and the report is what keeps that difference visible instead of inferred.
            boolean askDrawParameters = deviceProperties.apiVersion() >= org.lwjgl.vulkan.VK11.VK_API_VERSION_1_1;
            org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features drawParametersFeatures = null;
            if (askDrawParameters) {
                org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features supported =
                        org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features.calloc(stack).sType$Default();
                org.lwjgl.vulkan.VkPhysicalDeviceFeatures2 features2 = org.lwjgl.vulkan.VkPhysicalDeviceFeatures2
                        .calloc(stack).sType$Default().pNext(supported.address());
                org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceFeatures2(this.physicalDevice, features2);
                this.shaderDrawParametersSupported = supported.shaderDrawParameters();
                if (this.shaderDrawParametersSupported) {
                    drawParametersFeatures = org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features.calloc(stack)
                            .sType$Default().shaderDrawParameters(true);
                    // The chain already carries the dynamic-rendering features on some devices, so this one is appended
                    // to the end of it rather than replacing it.
                    if (createInfo.pNext() != 0L) {
                        org.lwjgl.system.MemoryUtil.memPutLong(drawParametersFeatures.address() + 8L, createInfo.pNext());
                    }
                    createInfo.pNext(drawParametersFeatures.address());
                }
            }
            // Type-level FP16 pack shaders (q-facet-v040-0388): a fragment module carrying real
            // OpTypeFloat 16 values declares the Float16 capability, which is only legal on a
            // device created with shaderFloat16 enabled. On Vulkan 1.2+, shaderFloat16 is promoted
            // into VkPhysicalDeviceVulkan12Features, and chaining both that struct and standalone
            // VkPhysicalDeviceShaderFloat16Int8Features violates VUID-VkDeviceCreateInfo-pNext-02830
            // (same rule as DescriptorIndexingFeatures below). Therefore, only query and chain the
            // standalone struct on pre-1.2 devices; 1.2+ devices query, enable, and publish
            // shaderFloat16 via the single VkPhysicalDeviceVulkan12Features block below.
            if (deviceProperties.apiVersion() < org.lwjgl.vulkan.VK12.VK_API_VERSION_1_2) {
                org.lwjgl.vulkan.VkPhysicalDeviceShaderFloat16Int8Features supported =
                        org.lwjgl.vulkan.VkPhysicalDeviceShaderFloat16Int8Features.calloc(stack).sType$Default();
                org.lwjgl.vulkan.VkPhysicalDeviceFeatures2 features2 =
                        org.lwjgl.vulkan.VkPhysicalDeviceFeatures2.calloc(stack).sType$Default()
                                .pNext(supported.address());
                org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceFeatures2(this.physicalDevice, features2);
                this.shaderFloat16Supported = supported.shaderFloat16();
                org.soutalab.facet.shader.features.Fp16DeviceCap.publish(this.shaderFloat16Supported);
                if (this.shaderFloat16Supported) {
                    org.lwjgl.vulkan.VkPhysicalDeviceShaderFloat16Int8Features enable =
                            org.lwjgl.vulkan.VkPhysicalDeviceShaderFloat16Int8Features.calloc(stack)
                                    .sType$Default().shaderFloat16(true);
                    if (createInfo.pNext() != 0L) {
                        org.lwjgl.system.MemoryUtil.memPutLong(enable.address() + 8L, createInfo.pNext());
                    }
                    createInfo.pNext(enable.address());
                }
            }
            // One descriptor set for every texture a window draws (architecture section 11.6): the shaders index an
            // array of sampled images with a value that comes from the draw itself, which is why the array needs
            // non-uniform indexing, a runtime-sized binding and update-after-bind - descriptors are written as textures
            // are registered while recorded buffers may still reference the set. All three are optional, so each is
            // asked for separately and reported; a device without them keeps the per-group sets.
            // The query runs here, BEFORE the Vulkan 1.2 block below, not after it (R-44): on a 1.2+ device the
            // indexing fields are promoted into VkPhysicalDeviceVulkan12Features, and a pNext chain that holds
            // both that struct and the standalone VkPhysicalDeviceDescriptorIndexingFeatures is exactly what
            // VUID-VkDeviceCreateInfo-pNext-02830 rejects. The answer is therefore computed first and folded
            // into the single Vulkan12 struct below; the standalone struct is still created further down, but
            // only for a pre-1.2 device, where no Vulkan12 struct can join the chain.
            {
                org.lwjgl.vulkan.VkPhysicalDeviceDescriptorIndexingFeatures supported =
                        org.lwjgl.vulkan.VkPhysicalDeviceDescriptorIndexingFeatures.calloc(stack).sType$Default();
                org.lwjgl.vulkan.VkPhysicalDeviceFeatures2 features2 = org.lwjgl.vulkan.VkPhysicalDeviceFeatures2
                        .calloc(stack).sType$Default().pNext(supported.address());
                org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceFeatures2(this.physicalDevice, features2);
                org.lwjgl.vulkan.VkPhysicalDeviceDescriptorIndexingProperties indexingProps =
                        org.lwjgl.vulkan.VkPhysicalDeviceDescriptorIndexingProperties.calloc(stack).sType$Default();
                org.lwjgl.vulkan.VkPhysicalDeviceProperties2 props2 =
                        org.lwjgl.vulkan.VkPhysicalDeviceProperties2.calloc(stack).sType$Default()
                                .pNext(indexingProps.address());
                org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceProperties2(this.physicalDevice, props2);
                boolean nonUniform = supported.shaderSampledImageArrayNonUniformIndexing();
                boolean runtimeArray = supported.runtimeDescriptorArray();
                boolean afterBind = supported.descriptorBindingSampledImageUpdateAfterBind();
                boolean partiallyBound = supported.descriptorBindingPartiallyBound();
                // Writing a new array index while earlier frames that bound the set are still executing is only legal
                // with UPDATE_UNUSED_WHILE_PENDING; the model instances register textures at exactly that time.
                boolean unusedWhilePending = supported.descriptorBindingUpdateUnusedWhilePending();
                long maxPerStageUabSampled = Integer.toUnsignedLong(
                        indexingProps.maxPerStageDescriptorUpdateAfterBindSampledImages());
                long maxSetUabSampled = Integer.toUnsignedLong(
                        indexingProps.maxDescriptorSetUpdateAfterBindSampledImages());
                long maxPerStageUabSamplers = Integer.toUnsignedLong(
                        indexingProps.maxPerStageDescriptorUpdateAfterBindSamplers());
                long maxSetUabSamplers = Integer.toUnsignedLong(
                        indexingProps.maxDescriptorSetUpdateAfterBindSamplers());
                this.bindlessCapabilities = "false".equals(System.getProperty("facet.vulkan.bindless"))
                        ? org.soutalab.facet.vulkan.bindless.BindlessCapabilities.DISABLED
                        : org.soutalab.facet.vulkan.bindless.BindlessCapabilities.evaluate(
                                nonUniform, runtimeArray, afterBind, partiallyBound, unusedWhilePending,
                                maxPerStageUabSampled, maxSetUabSampled, maxPerStageUabSamplers, maxSetUabSamplers);
                this.textureArraySupported = this.bindlessCapabilities.supported();
                System.out.println("[Facet] FACET_BINDLESS_CAPABILITIES tier="
                        + this.bindlessCapabilities.tier()
                        + " effectiveCapacity=" + this.bindlessCapabilities.effectiveCapacity()
                        + " maxPerStageUabSampled=" + maxPerStageUabSampled
                        + " maxSetUabSampled=" + maxSetUabSampled
                        + " maxPerStageUabSamplers=" + maxPerStageUabSamplers
                        + " maxSetUabSamplers=" + maxSetUabSamplers);
            }
            // E10's premise (design section 4.2): vkCmdDrawIndexedIndirectCount is Vulkan 1.2 core, but the call is
            // only legal when the device was created with the drawIndirectCount feature enabled, and the pNext chain
            // carried no Vulkan12Features struct at all - so the feature was neither queried nor enabled, on any
            // device. The block follows the Vulkan11 draw-parameters shape above exactly: asked only when the
            // device's API version can answer, enabled only when reported (enabling an unreported feature fails
            // vkCreateDevice), and appended to the end of the chain rather than replacing its head.
            boolean askIndirectCount = deviceProperties.apiVersion() >= org.lwjgl.vulkan.VK12.VK_API_VERSION_1_2;
            org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features indirectCountFeatures = null;
            if (askIndirectCount) {
                org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features supported12 =
                        org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features.calloc(stack).sType$Default();
                org.lwjgl.vulkan.VkPhysicalDeviceFeatures2 features12 = org.lwjgl.vulkan.VkPhysicalDeviceFeatures2
                        .calloc(stack).sType$Default().pNext(supported12.address());
                org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceFeatures2(this.physicalDevice, features12);
                this.drawIndirectCountSupported = supported12.drawIndirectCount();
                // Stage 2's timelineSemaphore is queried in the same pass and carried by the same struct: a
                // pNext chain may not hold two VkPhysicalDeviceVulkan12Features, so the two features share
                // one, each field set to exactly what the device reported. Unlike drawIndirectCount the
                // timeline is not required - a device that does not report it keeps the fence synchronisation
                // it has today (see timelineSemaphoreSupported's contract) - so its absence refuses nothing.
                this.timelineSemaphoreSupported = supported12.timelineSemaphore();
                this.shaderFloat16Supported = supported12.shaderFloat16();
                org.soutalab.facet.shader.features.Fp16DeviceCap.publish(this.shaderFloat16Supported);
                // #2747: samplerMirrorClampToEdge rides the same struct, set to exactly what the
                // device reported. Where it is not reported the wrap mapping keeps its disclosed
                // clamp-to-edge fallback; the feature is never required.
                this.samplerMirrorClampToEdgeSupported = supported12.samplerMirrorClampToEdge();
                if (this.drawIndirectCountSupported || this.timelineSemaphoreSupported
                        || this.shaderFloat16Supported || this.textureArraySupported
                        || this.samplerMirrorClampToEdgeSupported) {
                    indirectCountFeatures = org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features.calloc(stack)
                            .sType$Default()
                            .drawIndirectCount(this.drawIndirectCountSupported)
                            .timelineSemaphore(this.timelineSemaphoreSupported)
                            .shaderFloat16(this.shaderFloat16Supported)
                            .samplerMirrorClampToEdge(this.samplerMirrorClampToEdgeSupported)
                            // Promoted descriptor-indexing fields (R-44, VUID-02830): on a 1.2+
                            // device these live on this struct, never on a second standalone
                            // indexing struct in the same chain. Each is set to exactly the
                            // textureArraySupported verdict the query above computed - the same
                            // all-or-nothing set the standalone struct used to carry - so the
                            // enabled feature set is unchanged on every device.
                            .shaderSampledImageArrayNonUniformIndexing(this.textureArraySupported)
                            .runtimeDescriptorArray(this.textureArraySupported)
                            .descriptorBindingSampledImageUpdateAfterBind(this.textureArraySupported)
                            .descriptorBindingPartiallyBound(this.textureArraySupported)
                            .descriptorBindingUpdateUnusedWhilePending(this.textureArraySupported)
                            // Fixed-size array per device; never enable variableDescriptorCount unchecked.
                            .descriptorBindingVariableDescriptorCount(false);
                    if (createInfo.pNext() != 0L) {
                        org.lwjgl.system.MemoryUtil.memPutLong(indirectCountFeatures.address() + 8L, createInfo.pNext());
                    }
                    createInfo.pNext(indirectCountFeatures.address());
                }
                if (this.shaderFloat16Supported && isRadvDriver()) {
                    PackCompilerCapabilities.publishDevice(
                            PackCompilerCapabilities.deviceOrDefault().withRadvFp16(true));
                }
            }
            org.lwjgl.vulkan.VkPhysicalDeviceDescriptorIndexingFeatures indexingFeatures = null;
            {
                // Only a pre-1.2 device still gets the standalone struct (R-44): the query moved
                // above the Vulkan 1.2 block, and on a 1.2+ device the fields were folded into
                // the single VkPhysicalDeviceVulkan12Features there - a second struct in the
                // same chain is the exact shape VUID-VkDeviceCreateInfo-pNext-02830 rejects.
                // Pre-1.2 no Vulkan12 struct can join the chain, so the standalone form stays
                // both legal and necessary there.
                if (!askIndirectCount && this.textureArraySupported) {
                    indexingFeatures = org.lwjgl.vulkan.VkPhysicalDeviceDescriptorIndexingFeatures.calloc(stack)
                            .sType$Default()
                            .shaderSampledImageArrayNonUniformIndexing(true)
                            .runtimeDescriptorArray(true)
                            .descriptorBindingSampledImageUpdateAfterBind(true)
                            .descriptorBindingPartiallyBound(true)
                            .descriptorBindingUpdateUnusedWhilePending(true)
                            .descriptorBindingVariableDescriptorCount(false);
                    if (createInfo.pNext() != 0L) {
                        org.lwjgl.system.MemoryUtil.memPutLong(indexingFeatures.address() + 8L, createInfo.pNext());
                    }
                    createInfo.pNext(indexingFeatures.address());
                }
            }
            org.lwjgl.vulkan.VkPhysicalDeviceFragmentShadingRateFeaturesKHR fsrEnable = null;
            if (this.pipelineFragmentShadingRateSupported) {
                fsrEnable = org.lwjgl.vulkan.VkPhysicalDeviceFragmentShadingRateFeaturesKHR.calloc(stack)
                        .sType$Default()
                        .pipelineFragmentShadingRate(true);
                if (createInfo.pNext() != 0L) {
                    org.lwjgl.system.MemoryUtil.memPutLong(fsrEnable.address() + 8L, createInfo.pNext());
                }
                createInfo.pNext(fsrEnable.address());
            }
            // Custom border colour (#2760), the same query-and-enable shape: asked only
            // when the extension is advertised, enabled exactly as reported, and only
            // when both halves are reported - a device without the without-format half
            // keeps the disclosed transparent-black border instead of failing creation.
            if (customBorderColorAdvertised) {
                org.lwjgl.vulkan.VkPhysicalDeviceCustomBorderColorFeaturesEXT supportedBorder =
                        org.lwjgl.vulkan.VkPhysicalDeviceCustomBorderColorFeaturesEXT.calloc(stack)
                                .sType$Default();
                org.lwjgl.vulkan.VkPhysicalDeviceFeatures2 borderFeatures2 =
                        org.lwjgl.vulkan.VkPhysicalDeviceFeatures2.calloc(stack)
                                .sType$Default().pNext(supportedBorder.address());
                org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceFeatures2(this.physicalDevice, borderFeatures2);
                this.customBorderColorSupported = supportedBorder.customBorderColors()
                        && supportedBorder.customBorderColorWithoutFormat();
                if (this.customBorderColorSupported) {
                    org.lwjgl.vulkan.VkPhysicalDeviceCustomBorderColorFeaturesEXT borderEnable =
                            org.lwjgl.vulkan.VkPhysicalDeviceCustomBorderColorFeaturesEXT.calloc(stack)
                                    .sType$Default()
                                    .customBorderColors(true)
                                    .customBorderColorWithoutFormat(true);
                    if (createInfo.pNext() != 0L) {
                        org.lwjgl.system.MemoryUtil.memPutLong(borderEnable.address() + 8L, createInfo.pNext());
                    }
                    createInfo.pNext(borderEnable.address());
                }
            }
            PointerBuffer handle = stack.mallocPointer(1);
            int createResult = vkCreateDevice(this.physicalDevice, createInfo, null, handle);
            if (createResult != VK_SUCCESS) {
                // Not the generic check() (item 529, candidate (a)): a creation refusal during a renderer
                // reload reached the user as a bare "returned VkResult -3" in a crash report, while the
                // device loss that caused it sat in a different file (the device-lost log), and joining
                // the two cost a reporter round-trip. The failure therefore carries its own context: the
                // parameters it was asked with, and the loss this process already reported, when it did.
                throw new IllegalStateException(facet$deviceCreationFailure(createResult, this.deviceName,
                        deviceExtensions,
                        "multiDrawIndirect=" + this.multiDrawIndirectSupported
                                + " drawIndirectFirstInstance=" + this.drawIndirectFirstInstanceSupported
                                + " shaderStorageImageReadWithoutFormat="
                                + this.storageImageReadWithoutFormatSupported
                                + " shaderStorageImageWriteWithoutFormat="
                                + this.storageImageWriteWithoutFormatSupported
                                + " pipelineStatisticsQuery=" + this.pipelineStatisticsQuerySupported
                                + " drawIndirectCount=" + this.drawIndirectCountSupported
                                + " samplerMirrorClampToEdge=" + this.samplerMirrorClampToEdgeSupported
                                + " timelineSemaphore=" + this.timelineSemaphoreSupported
                                + " shaderDrawParameters=" + this.shaderDrawParametersSupported
                                + " dynamicRendering=" + this.dynamicRenderingSupported
                                + " synchronization2=" + this.synchronization2Supported
                                + " customBorderColor=" + this.customBorderColorSupported
                                + " textureArray=" + this.textureArraySupported,
                        lastDeviceLossReport));
            }
            this.device = new VkDevice(handle.get(0), this.physicalDevice, createInfo);
            PackCompilerCapabilities.publishDevice(PackCompilerCapabilities.forDevice(
                    this.geometryShaderSupported,
                    this.maxClipDistances, this.maxCullDistances,
                    this.maxCombinedClipAndCullDistances,
                    this.shaderClipDistanceSupported, this.shaderCullDistanceSupported)
                    .withShaderFloat16(this.shaderFloat16Supported, deviceProperties.vendorID()));
            this.memoryProfile = org.soutalab.facet.vulkan.hal.VulkanMemoryProfile.fromDevice(
                    this.physicalDevice);
            System.out.println("[Facet] FACET_MEMORY_PROFILE profile=" + this.memoryProfile
                    + " zeroCopyUploads=" + this.memoryProfile.zeroCopyUploads());
            if (this.timelineSemaphoreSupported) {
                // Stage 2: the frame timeline is born with the device and dies just before it (delete()).
                this.frameTimeline = new org.soutalab.facet.vulkan.hal.FrameTimeline(this.device);
            }
            if (this.dedicatedComputeQueueRequested && !this.timelineSemaphoreSupported) {
                // Cross-queue async compute requires timeline semaphores; fall back to single-queue cleanly.
                this.dedicatedComputeQueueRequested = false;
                this.computeQueueFamilyIndex = this.queueFamilyIndex;
            }
            System.out.println("[Facet] FACET_ASYNC_COMPUTE mode="
                    + (this.dedicatedComputeQueueRequested ? "dedicated" : "fallback")
                    + " graphicsFamily=" + this.queueFamilyIndex
                    + " computeFamily=" + this.computeQueueFamilyIndex
                    + " timelineSemaphore=" + this.timelineSemaphoreSupported
                    + " reason=" + QueueFamilySelection.asyncComputeFallbackReason(
                            dedicatedComputeCandidate, this.timelineSemaphoreSupported, asyncComputeProbe));
            System.out.println("[Facet] FACET_DEVICE_FEATURES shaderDrawParameters="
                    + this.shaderDrawParametersSupported + " multiDrawIndirect=" + this.multiDrawIndirectSupported
                    + " drawIndirectCount=" + this.drawIndirectCountSupported
                    + " maxDrawIndirectCount=" + this.maxDrawIndirectCount
                    + " timelineSemaphore=" + this.timelineSemaphoreSupported
                    + " shaderFloat16=" + this.shaderFloat16Supported
                    + " customBorderColor=" + this.customBorderColorSupported
                    + " textureArray=" + this.textureArraySupported
                    + " pipelineStatisticsQuery=" + this.pipelineStatisticsQuerySupported
                    + " dynamicRendering=" + this.dynamicRenderingSupported
                    + " synchronization2=" + this.synchronization2Supported
                    + " shaderClipDistance=" + this.shaderClipDistanceSupported
                    + " shaderCullDistance=" + this.shaderCullDistanceSupported
                    + " maxClipDistances=" + this.maxClipDistances
                    + " maxCullDistances=" + this.maxCullDistances
                    + " maxCombinedClipAndCullDistances=" + this.maxCombinedClipAndCullDistances);
        }
    }

    private void createQueueAndCommandPool() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer handle = stack.mallocPointer(1);
            vkGetDeviceQueue(this.device, this.queueFamilyIndex, 0, handle);
            this.queue = new VkQueue(handle.get(0), this.device);
            this.presentEngine = new PresentEngine(this.device, this.queue, this.queueAccess);
            this.commandPool = facet$createCommandPool();
            if (this.dedicatedComputeQueueRequested) {
                PointerBuffer computeHandle = stack.mallocPointer(1);
                vkGetDeviceQueue(this.device, this.computeQueueFamilyIndex, 0, computeHandle);
                VkQueue computeQueue = new VkQueue(computeHandle.get(0), this.device);
                this.asyncComputeQueue = new org.soutalab.facet.vulkan.hal.AsyncComputeQueue(
                        this.device, computeQueue, this.computeQueueFamilyIndex);
            } else {
                this.asyncComputeQueue = null;
            }
        }
    }

    /**
     * Test-only switch that hides the two interop fd extensions from the advertised set, so the "device without them"
     * configuration can be exercised on a device that has them (audit B02's acceptance asks for exactly that profile).
     * It removes them from the *enumeration* rather than skipping the check, so both directions are exercised by the
     * same code: on the interop path such a device is now skipped as a candidate, and on the GL-less path it is
     * selected and the contract line reports the fd extensions as not required and not enabled.
     */
    private static final String HIDE_FD_EXTENSIONS_PROPERTY = "facet.vulkan.hideExternalFdExtensions";

    private static Set<String> deviceExtensionNames(MemoryStack stack, VkPhysicalDevice device) {
        IntBuffer count = stack.ints(0);
        check(vkEnumerateDeviceExtensionProperties(device, (String) null, count, null),
                "vkEnumerateDeviceExtensionProperties(count)");
        Set<String> names = new HashSet<String>();
        if (count.get(0) == 0) {
            return names;
        }
        try (VkExtensionProperties.Buffer properties = VkExtensionProperties.calloc(count.get(0))) {
            check(vkEnumerateDeviceExtensionProperties(device, (String) null, count, properties),
                    "vkEnumerateDeviceExtensionProperties");
            for (int i = 0; i < count.get(0); i++) {
                names.add(properties.get(i).extensionNameString());
            }
        }
        if (HIDE_FD_EXTENSIONS) {
            names.remove(VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME);
            names.remove(VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME);
        }
        return names;
    }

    static Set<String> instanceExtensionNames(MemoryStack stack) {
        IntBuffer count = stack.ints(0);
        check(vkEnumerateInstanceExtensionProperties((String) null, count, null),
                "vkEnumerateInstanceExtensionProperties(count)");
        Set<String> names = new HashSet<String>();
        if (count.get(0) == 0) {
            return names;
        }
        try (VkExtensionProperties.Buffer properties = VkExtensionProperties.calloc(count.get(0))) {
            check(vkEnumerateInstanceExtensionProperties((String) null, count, properties),
                    "vkEnumerateInstanceExtensionProperties");
            for (int i = 0; i < count.get(0); i++) {
                names.add(properties.get(i).extensionNameString());
            }
        }
        return names;
    }

    static Set<String> instanceLayerNames(MemoryStack stack) {
        IntBuffer count = stack.ints(0);
        check(vkEnumerateInstanceLayerProperties(count, null), "vkEnumerateInstanceLayerProperties(count)");
        Set<String> names = new HashSet<String>();
        if (count.get(0) == 0) {
            return names;
        }
        try (VkLayerProperties.Buffer layers = VkLayerProperties.calloc(count.get(0))) {
            check(vkEnumerateInstanceLayerProperties(count, layers), "vkEnumerateInstanceLayerProperties");
            for (int i = 0; i < count.get(0); i++) {
                names.add(layers.get(i).layerNameString());
            }
        }
        return names;
    }

    /**
     * Makes the cached staging buffer at least {@code bytes} large, growing it geometrically. The previous contents
     * are never needed: every upload that used them waited for the queue to go idle before it returned, so the old
     * buffer can be unmapped and destroyed here.
     */
    private void ensureStagingCapacity(long bytes) {
        if (bytes <= this.stagingCapacityBytes) {
            return;
        }
        if (bytes > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("A single staging upload of " + bytes
                    + " bytes exceeds the maximum staging buffer size.");
        }
        long target = Math.max(bytes, Math.max(this.stagingCapacityBytes * 2L, STAGING_MINIMUM_BYTES));
        target = alignUp4(target);
        destroyStaging();
        createStagingBuffer(target);
    }

    private void createStagingBuffer(long bytes) {
        long buffer = VK_NULL_HANDLE;
        long memory = VK_NULL_HANDLE;
        long mapped = 0L;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo createInfo = VkBufferCreateInfo.calloc(stack).sType$Default()
                    .size(bytes)
                    .usage(VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer bufferHandle = stack.mallocLong(1);
            check(vkCreateBuffer(this.device, createInfo, null, bufferHandle),
                    "vkCreateBuffer(staging, " + bytes + " bytes)");
            buffer = bufferHandle.get(0);
            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(this.device, buffer, requirements);
            int memoryType = memoryTypeIndex(requirements.memoryTypeBits(),
                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                    "a host-visible, host-coherent staging buffer of " + bytes + " bytes");
            VkMemoryAllocateInfo allocate = VkMemoryAllocateInfo.calloc(stack).sType$Default()
                    .allocationSize(requirements.size())
                    .memoryTypeIndex(memoryType);
            LongBuffer memoryHandle = stack.mallocLong(1);
            if (org.soutalab.facet.vulkan.VulkanAllocationFault.shouldFail("VulkanContext:883")) {
                throw new IllegalStateException("injected allocation failure: VulkanContext:883");
            }
            check(VulkanContext.allocateMemory(this.device, allocate, memoryHandle, "contextStaging"),
                    "vkAllocateMemory(staging, " + requirements.size() + " bytes)");
            memory = memoryHandle.get(0);
            check(vkBindBufferMemory(this.device, buffer, memory, 0), "vkBindBufferMemory(staging)");
            PointerBuffer mappedAddress = stack.mallocPointer(1);
            // The mapping is kept forever: host-coherent memory needs no flush, and the staging buffer is only
            // touched between queue submissions.
            check(vkMapMemory(this.device, memory, 0L, VK_WHOLE_SIZE, 0, mappedAddress), "vkMapMemory(staging)");
            mapped = mappedAddress.get(0);
        } catch (RuntimeException | Error error) {
            if (mapped != 0L) {
                vkUnmapMemory(this.device, memory);
            }
            if (buffer != VK_NULL_HANDLE) {
                vkDestroyBuffer(this.device, buffer, null);
            }
            if (memory != VK_NULL_HANDLE) {
                VulkanContext.freeMemory(this.device, memory);
            }
            throw error;
        }
        this.stagingBuffer = buffer;
        this.stagingMemory = memory;
        this.stagingMappedAddress = mapped;
        this.stagingCapacityBytes = bytes;
    }

    /**
     * Releases the upload ring.
     * <p>
     * This method does not wait: a batch still in flight reads the ring's staging bytes, so destroying the ring
     * under it is exactly the use-after-free the batch's fence exists to prevent. The only caller, {@link #delete()},
     * calls this solely after a device-wide wait that postdates the teardown flush confirmed the queue idle - the
     * one point where "no batch is reading the ring" is a fact. When that confirmation fails, delete() leaves the
     * ring to the process teardown instead of calling this.
     */
    private void destroyUploadRing() {
        this.uploadDroppedCopies += this.pendingUploads.size();
        this.pendingUploads.clear();

        if (this.uploadRingMapped != 0L) {
            vkUnmapMemory(this.device, this.uploadRingMemory);
            this.uploadRingMapped = 0L;
        }
        if (this.uploadRingBuffer != VK_NULL_HANDLE) {
            vkDestroyBuffer(this.device, this.uploadRingBuffer, null);
            this.uploadRingBuffer = VK_NULL_HANDLE;
        }
        if (this.uploadRingMemory != VK_NULL_HANDLE) {
            VulkanContext.freeMemory(this.device, this.uploadRingMemory);
            this.uploadRingMemory = VK_NULL_HANDLE;
        }
        this.uploadRingCapacity = 0L;
        for (int slot = 0; slot < this.uploadSlotCursor.length; slot++) {
            this.uploadSlotCursor[slot] = 0L;
            this.uploadSlotFree[slot] = true;
        }
        this.uploadSlot = -1;
    }

    private void destroyStaging() {
        if (this.stagingMappedAddress != 0L) {
            vkUnmapMemory(this.device, this.stagingMemory);
            this.stagingMappedAddress = 0L;
        }
        if (this.stagingBuffer != VK_NULL_HANDLE) {
            vkDestroyBuffer(this.device, this.stagingBuffer, null);
            this.stagingBuffer = VK_NULL_HANDLE;
        }
        if (this.stagingMemory != VK_NULL_HANDLE) {
            VulkanContext.freeMemory(this.device, this.stagingMemory);
            this.stagingMemory = VK_NULL_HANDLE;
        }
        this.stagingCapacityBytes = 0L;
    }

    /**
     * Zeroes the padding that the 4-byte copy alignment adds, so the destination never receives bytes that were
     * never written by the caller.
     */
    private void zeroStagingTail(long length, long paddedLength) {
        for (long i = length; i < paddedLength; i++) {
            MemoryUtil.memPutByte(this.stagingMappedAddress + i, (byte) 0);
        }
    }

    /**
     * Reserves {@code bytes} of the staging ring for one copy of the frame's pending batch.
     *
     * @return the byte offset to write at inside the ring's mapped memory, or -1 when the copy is larger than a slot
     *         (the caller then uses the one-copy path)
     */
    private long facet$reserveUploadSlot(long bytes) {
        long reserveStarted = System.nanoTime();
        try {
            return facet$reserveUploadSlotTimed(bytes);
        } finally {
            this.uploadReserveNanos += System.nanoTime() - reserveStarted;
        }
    }

    private long facet$reserveUploadSlotTimed(long bytes) {
        if (bytes > UPLOAD_SLOT_BYTES) {
            return -1L;
        }
        // The ring's one-time creation lands inside this first reserve's bracket; time it into its own
        // counter (only when this call actually creates it) so it can be split back out (item 363).
        boolean ringAbsent = this.uploadRingBuffer == VK_NULL_HANDLE;
        long ringInitStarted = System.nanoTime();
        facet$ensureUploadRing();
        if (ringAbsent) {
            this.uploadRingInitNanos += System.nanoTime() - ringInitStarted;
        }
        int slot = facet$writableSlot(bytes);
        if (slot < 0 && !this.pendingUploads.isEmpty()) {
            // The batch being recorded has filled the ring. It goes out now (one submission, no wait) and its slots
            // become the in-flight set until its fence confirms them, which is what the loop below reclaims.
            // Measured without this: a frame with more than four slots' worth of copies sent every further copy down
            // the settled one-copy path - 1546 of 2419 copies on the layered leg, each paying its own submission and
            // fence wait, which is exactly the cost this unit exists to remove.
            this.uploadEarlyFlushesForRingPressure++;
            long flushWaitStarted = System.nanoTime();
            flushUploads();
            this.uploadReserveWaitNanos += System.nanoTime() - flushWaitStarted;
            slot = facet$writableSlot(bytes);
        }
        if (slot < 0) {
            // Every slot is owned by a batch that has been submitted. A batch whose fence has already signalled frees
            // its slots for the cost of one fence query, so the queue is polled before anything is waited for - the
            // wait below is then only for a batch the GPU is genuinely still reading.
            long pollWaitStarted = System.nanoTime();
            int reclaimed = facet$pollDeferredSubmits();
            this.uploadReserveWaitNanos += System.nanoTime() - pollWaitStarted;
            if (reclaimed > 0) {
                this.uploadRingPressurePollsReclaimed += reclaimed;
                slot = facet$writableSlot(bytes);
            }
        }
        while (slot < 0 && !this.deferredSubmits.isEmpty()) {
            // Still no slot: waiting on the OLDEST outstanding submission - the head of the deferred queue - is the
            // cheapest wait that can open one, because the queue completes in submission order. Counted separately
            // from the polls above, so a leg can say which of the two the ring needed.
            this.uploadRingPressureWaits++;
            long awaitWaitStarted = System.nanoTime();
            facet$awaitOldestDeferredSubmit("upload ring pressure");
            this.uploadReserveWaitNanos += System.nanoTime() - awaitWaitStarted;
            slot = facet$writableSlot(bytes);
        }
        if (slot < 0) {
            // Even after a flush and a drain no slot can take this copy: it is larger than the room the ring has, so
            // it takes the settled one-copy path (counted by the caller).
            return -1L;
        }
        long offset = slot * UPLOAD_SLOT_BYTES + this.uploadSlotCursor[slot];
        this.uploadSlotCursor[slot] += bytes;
        this.uploadSlot = slot;
        return offset;
    }

    /**
     * Updates upload-ring slot ownership after a {@link #flushUploads()} attempt.
     * <p>
     * Only slots actually written by this batch ({@code usedSlotMask}) transition to closed when the batch is
     * enqueued (or stay free if submission failed). Slots already owned by an earlier in-flight batch
     * ({@code slotFree[slot] == false}) are NEVER reopened here — only fence reclamation may reopen them.
     * Previously, setting {@code slotFree[slot] = !enqueued || (usedSlotMask & (1L << slot)) == 0L} reopened
     * every slot owned by an earlier in-flight batch whenever a subsequent batch did not use that slot, allowing
     * the CPU to overwrite staging bytes while the GPU was still executing {@code vkCmdCopyBuffer} from them
     * (issue #422).
     */
    static void facet$releaseUploadSlotsAfterFlush(boolean[] slotFree, long[] slotCursor,
            long usedSlotMask, boolean enqueued) {
        for (int slot = 0; slot < slotCursor.length; slot++) {
            boolean usedByThisBatch = (usedSlotMask & (1L << slot)) != 0L;
            if (usedByThisBatch) {
                slotCursor[slot] = 0L;
                slotFree[slot] = !enqueued;
            } else if (slotFree[slot]) {
                slotCursor[slot] = 0L;
            }
        }
    }

    /** {@return a ring slot with room for {@code bytes} that no in-flight batch owns, or -1 when there is none}. */
    private int facet$writableSlot(long bytes) {
        return facet$selectWritableSlot(this.uploadSlot, this.uploadSlotFree, this.uploadSlotCursor,
                UPLOAD_SLOT_BYTES, bytes);
    }

    /**
     * Packs consecutive copies of the same unsubmitted batch into the current slot before advancing
     * to the next free slot. Advancing {@code uploadSlot + 1} on every copy spread 16 small copies
     * across all 16 slots, marking every slot in-flight on a single {@code flushUploads()} and
     * forcing synchronous {@code uploadRingPressureWaits} on the very next frame.
     */
    static int facet$selectWritableSlot(int currentSlot, boolean[] slotFree, long[] slotCursor,
            long slotBytes, long bytes) {
        int count = slotFree.length;
        int start = currentSlot >= 0 && currentSlot < count ? currentSlot : 0;
        for (int i = 0; i < count; i++) {
            int candidate = (start + i) % count;
            if (slotFree[candidate] && slotCursor[candidate] + bytes <= slotBytes) {
                return candidate;
            }
        }
        return -1;
    }

    /** Creates the staging ring on first use: one host-visible buffer, {@link #UPLOAD_SLOT_COUNT} slots inside it. */
    private void facet$ensureUploadRing() {
        if (this.uploadRingBuffer != VK_NULL_HANDLE) {
            return;
        }
        long bytes = UPLOAD_SLOT_COUNT * UPLOAD_SLOT_BYTES;
        long buffer = VK_NULL_HANDLE;
        long memory = VK_NULL_HANDLE;
        long mapped = 0L;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo createInfo = VkBufferCreateInfo.calloc(stack).sType$Default()
                    .size(bytes)
                    .usage(VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer bufferHandle = stack.mallocLong(1);
            check(vkCreateBuffer(this.device, createInfo, null, bufferHandle),
                    "vkCreateBuffer(upload ring, " + bytes + " bytes)");
            buffer = bufferHandle.get(0);
            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(this.device, buffer, requirements);
            int memoryType = memoryTypeIndex(requirements.memoryTypeBits(),
                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                    "a host-visible, host-coherent upload ring of " + bytes + " bytes");
            VkMemoryAllocateInfo allocate = VkMemoryAllocateInfo.calloc(stack).sType$Default()
                    .allocationSize(requirements.size())
                    .memoryTypeIndex(memoryType);
            LongBuffer memoryHandle = stack.mallocLong(1);
            check(VulkanContext.allocateMemory(this.device, allocate, memoryHandle, "uploadRing"),
                    "vkAllocateMemory(upload ring, " + requirements.size() + " bytes)");
            memory = memoryHandle.get(0);
            if (vkBindBufferMemory(this.device, buffer, memory, 0L) != VK_SUCCESS) {
                vkDestroyBuffer(this.device, buffer, null);
                VulkanContext.freeMemory(this.device, memory);
                throw new IllegalStateException("vkBindBufferMemory(upload ring) failed");
            }
            org.lwjgl.PointerBuffer pointer = stack.mallocPointer(1);
            if (vkMapMemory(this.device, memory, 0L, bytes, 0, pointer) != VK_SUCCESS) {
                vkDestroyBuffer(this.device, buffer, null);
                VulkanContext.freeMemory(this.device, memory);
                throw new IllegalStateException("vkMapMemory(upload ring) failed");
            }
            mapped = pointer.get(0);
        }
        this.uploadRingBuffer = buffer;
        this.uploadRingMemory = memory;
        this.uploadRingMapped = mapped;
        this.uploadRingCapacity = bytes;
    }

    /** Zeroes the padding bytes of one ring copy, so a copy never publishes uninitialised staging bytes. */
    private void facet$zeroUploadTail(long stagingOffset, long length, long paddedLength) {
        if (length < paddedLength) {
            MemoryUtil.memSet(this.uploadRingMapped + stagingOffset + length, 0, paddedLength - length);
        }
    }

    /** The one-copy path: copy into the single staging buffer, submit one command buffer and wait for it. */
    private void facet$immediateStagingCopy(long destination, long destinationOffset, long sourceAddress,
            long length, long paddedLength) {
        ensureStagingCapacity(paddedLength);
        MemoryUtil.memCopy(sourceAddress, this.stagingMappedAddress, length);
        zeroStagingTail(length, paddedLength);
        recordStagingCopy(destination, destinationOffset, paddedLength);
    }

    /** The {@link ByteBuffer} half of {@link #facet$immediateStagingCopy}. */
    private void facet$immediateStagingCopy(long destination, long destinationOffset, ByteBuffer source,
            long paddedLength) {
        ensureStagingCapacity(paddedLength);
        ByteBuffer staging = MemoryUtil.memByteBuffer(this.stagingMappedAddress, (int) paddedLength);
        MemoryUtil.memCopy(source.duplicate(), staging);
        zeroStagingTail(source.remaining(), paddedLength);
        recordStagingCopy(destination, destinationOffset, paddedLength);
    }

    /**
     * Turns every copy the frame has recorded into one command buffer, one submission and one fence wait (OPT-07).
     * <p>
     * Before this, each copy submitted its own command buffer and waited for its own fence - measured on the
     * user-shaped leg at 11,303 submissions and 465 ms of CPU fence wait for one run, 3,265 of them inside the cold
     * window. The batch is submitted as a whole and waited for as a whole, so the copies are complete before the
     * caller's own submission reads them, which is the ordering the per-copy wait used to provide. The staging slot is
     * freed by that fence and by nothing else.
     * <p>
     * Render thread only. A caller that is about to submit work reading a destination of a pending copy must call this
     * first: the frame's own submission does, at its start.
     */
    public void flushUploads() {
        facet$flushUploads(true);
    }

    /** A late terrain update may already be inside dynamic rendering. Submit its copies
     * ahead of the frame without recording transfer commands in the rendering scope. */
    public void flushTerrainUploadsDuringRendering() {
        facet$flushUploads(false);
    }

    /**
     * The flush itself. {@code allowFramePrelude} is also false for {@link #settleUploads()}, whose callers
     * wait for the copies to complete: a copy recorded into a frame buffer that has not been submitted yet
     * cannot be waited on by the settle, so that path always takes the standalone submit.
     */
    private synchronized void facet$flushUploads(boolean allowFramePrelude) {
        if (this.pendingUploads.isEmpty()) {
            // Nothing to copy, so no ring slot is needed here. The poll below used to run anyway, on every frame
            // command submission: vkGetFenceStatus is a kernel ioctl on RADV, and in the warm window of the
            // Supersymmetry KPI scene this poll was the client thread's largest fence cost (19 of 1111 samples,
            // profile wp1-cel, 2026-11-06). Reclaim still runs where it is needed: the frame-slot wait, the ring's
            // own pressure path and beginCommands' command-buffer pressure all poll.
            return;
        }
        // Reclaim confirmed batches first: their ring slots are what the copies below may need, and a poll is the
        // only CPU cost confirmation asks for - the waits the ring-pressure path still pays stay bounded by the
        // oldest outstanding batch rather than by whatever else the queue holds.
        long pollStarted = System.nanoTime();
        facet$pollDeferredSubmits();
        this.uploadPollNanos += System.nanoTime() - pollStarted;
        if (this.pendingUploads.isEmpty()) {
            return;
        }
        boolean trace = UPLOAD_TRACE;
        long started = System.nanoTime();
        if (allowFramePrelude && UNIFIED_TRANSFER_PRELUDE) {
            // Final-form Step 3 (Transfer Prelude): the unified frame buffer is recording, so the copies join
            // it at this flush point - at the frame's head when beginFrame calls this, at the terrain sync
            // point when Lane 1 does - under one pipeline barrier 2, and the frame's own submit carries them.
            // No upload command buffer of its own, no extra vkQueueSubmit.
            VkCommandBuffer frameBuffer = facet$openFrameBuffer();
            if (frameBuffer != null) {
                facet$flushUploadsIntoFrame(frameBuffer, started, trace);
                return;
            }
        }
        VkCommandBuffer commandBuffer = beginCommands();
        int copies = 0;
        long recordedBytes = 0L;
        long uploadSlotMask = 0L;
        try {
            long[] recorded = facet$recordPendingUploadBatch(commandBuffer, false);
            copies = (int) recorded[0];
            recordedBytes = recorded[1];
            uploadSlotMask = recorded[2];
        } finally {
            this.uploadRecordNanos += System.nanoTime() - started;
            // The batch joins the deferred queue rather than being waited on the spot: the fence is what frees this
            // command buffer and re-opens the ring slots it read, and both happen at the next poll or at the bounded
            // wait the ring-pressure path pays when every slot is still owned. This is the change that removes the
            // render thread's per-pass GPU round trip - measured here as one fence wait and one full queue drain of
            // everything submitted before it, ~10 times a frame on the legs this project runs. The batch is cleared
            // whatever the submit did, because re-recording it later would copy from slots whose contents have been
            // overwritten by newer copies - a wrong picture rather than a failed one.
            boolean enqueued = false;
            try {
                long submitStarted = System.nanoTime();
                facet$submitDeferred(commandBuffer, uploadSlotMask);
                this.uploadSubmitNanos += System.nanoTime() - submitStarted;
                enqueued = true;
            } finally {
                this.uploadCopiesFlushed += this.pendingUploads.size();
                if (recordedBytes > 0L) {
                    // S3R-1 accounting: the bytes this flush actually recorded, charged to the current
                    // budget window. Judgment only - nothing is deferred or dropped here. The key is
                    // mirrored into uploadBudgetFlushedKey so the layer-2 drain can read the window's
                    // bytes back (facet$uploadBudgetWindowBytes).
                    long windowKey = facet$uploadBudgetWindowKey();
                    facet$uploadBudget().noteFlushed(windowKey, recordedBytes);
                    this.uploadBudgetFlushedKey = windowKey;
                }
                recyclePendingUploads();
                facet$releaseUploadSlotsAfterFlush(this.uploadSlotFree, this.uploadSlotCursor,
                        uploadSlotMask, enqueued);
            }
        }
        // The batch is bound into a submission queue-ordered ahead of the next frame
        // submission, so that submission's sequence covers the copies (contract UO-2,
        // see StagedRetirement). A submit that threw never reaches this line: its
        // registrations stay pending and the next flush stamps them, which is late,
        // never early.
        facet$stampStagedRetirements();
        this.uploadFlushes++;
        long millis = (System.nanoTime() - started) / 1_000_000L;
        this.uploadFlushMillis += millis;
        if (millis > this.uploadFlushWorstMillis) {
            this.uploadFlushWorstMillis = millis;
        }
        if (trace) {
            System.out.println("[Facet] FACET_UPLOAD_FLUSH copies=" + copies + " flush=" + this.uploadFlushes
                    + " millis=" + millis);
        }
        // The slots the batch owns stay closed until its fence confirms it; the rest are reusable now.
    }

    /**
     * The Transfer Prelude flush (final-form Step 3): the pending copies are recorded into the open frame
     * buffer at the caller's flush point, and their ring slots change owner instead of being submitted -
     * {@link #facet$releaseUploadSlotsAfterFlush} marks them in flight and the mask accumulates into
     * {@link #framePreludeUploadSlotMask}, which the frame's own deferred entry drains at submit and frees
     * at reclaim. The accounting mirrors the standalone flush exactly, so the budget ledger and the flush
     * census read the same whichever vehicle carried the copies.
     */
    private void facet$flushUploadsIntoFrame(VkCommandBuffer frameBuffer, long started, boolean trace) {
        long[] recorded = facet$recordPendingUploadBatch(frameBuffer, true);
        int copies = (int) recorded[0];
        long recordedBytes = recorded[1];
        long uploadSlotMask = recorded[2];
        this.uploadRecordNanos += System.nanoTime() - started;
        this.uploadCopiesFlushed += this.pendingUploads.size();
        if (recordedBytes > 0L) {
            long windowKey = facet$uploadBudgetWindowKey();
            facet$uploadBudget().noteFlushed(windowKey, recordedBytes);
            this.uploadBudgetFlushedKey = windowKey;
        }
        recyclePendingUploads();
        facet$releaseUploadSlotsAfterFlush(this.uploadSlotFree, this.uploadSlotCursor, uploadSlotMask, true);
        this.framePreludeUploadSlotMask |= uploadSlotMask;
        // The copies now ride this frame's own submission: stamp the staged chunks'
        // retirements with its sequence (contract UO-2, see StagedRetirement).
        facet$stampStagedRetirements();
        this.preludeFlushes++;
        this.preludeCopies += copies;
        this.uploadFlushes++;
        long millis = (System.nanoTime() - started) / 1_000_000L;
        this.uploadFlushMillis += millis;
        if (millis > this.uploadFlushWorstMillis) {
            this.uploadFlushWorstMillis = millis;
        }
        if (trace) {
            System.out.println("[Facet] FACET_UPLOAD_FLUSH copies=" + copies + " flush=" + this.uploadFlushes
                    + " millis=" + millis + " prelude=1");
        }
    }

    /**
     * Records every pending upload copy into {@code commandBuffer}: the pre-copy barrier, the copies
     * regrouped by destination (UO-1), and the closing barrier that makes the writes visible to every
     * later reader. {@code framePrelude} selects the barrier flavour only - the standalone flush keeps its
     * Vulkan 1.0 barriers, a prelude recording inside the frame buffer uses the single
     * {@code vkCmdPipelineBarrier2} pair the final form prescribes, with the same stage/access coverage
     * expressed in synchronization-2 flags. {@return {copies, recordedBytes, uploadSlotMask}}
     */
    private long[] facet$recordPendingUploadBatch(VkCommandBuffer commandBuffer, boolean framePrelude) {
        int copies = 0;
        long recordedBytes = 0L;
        long uploadSlotMask = 0L;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Write-after-read and write-after-write: an arena range freed by a rebuild or a translucent re-sort
            // is handed out again at once, and frames already submitted may still be reading or copying into the
            // old range (four frames can be in flight). Also make prior host writes into the upload ring
            // explicitly visible to TRANSFER_READ (defensive against Windows AMD LLPC/AMDVLK staging cache
            // visibility, issue #422).
            if (framePrelude) {
                facet$recordPreludeBarrier2(commandBuffer, stack, PRELUDE_PRE_MASKS);
            } else {
                org.lwjgl.vulkan.VkMemoryBarrier.Buffer preCopyBarrier =
                        org.lwjgl.vulkan.VkMemoryBarrier.calloc(1, stack);
                preCopyBarrier.get(0).sType$Default()
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_HOST_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT);
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(commandBuffer,
                        VK_PIPELINE_STAGE_ALL_GRAPHICS_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT
                                | VK_PIPELINE_STAGE_HOST_BIT,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, 0, preCopyBarrier, null, null);
            }
            int maxBatchRegions = Math.min(64, this.pendingUploads.size());
            VkBufferCopy.Buffer copyRegions = VkBufferCopy.calloc(maxBatchRegions, stack);
            // D-2 (q-facet-v040-0162): regroup the pending copies by destination before recording.
            // Producers interleave destinations - a terrain section upload enqueues general, then
            // axis, then aux, section after section - so the old consecutive-only batching split
            // every section into one vkCmdCopyBuffer per column (48 calls for 16 sections where 3
            // suffice). Copies into different buffers are independent: each reads a distinct ring
            // range and writes a disjoint destination buffer, so reordering across destinations
            // changes nothing observable. Within one destination the original record order is
            // preserved, so overlapping writes to the same buffer still land in order. The
            // destinations are visited in first-appearance order.
            int pendingCount = this.pendingUploads.size();
            uploadScratch = uploadScratch.ensureCapacity(pendingCount);
            long[] destinations = uploadScratch.destinations;
            long[] sources = uploadScratch.sources;
            for (int i = 0; i < pendingCount; i++) {
                // Resolved here, not at record time: a growth between the two replaced the handle, and the offset
                // stayed valid, so the copy belongs in the buffer the object has now. A destination that is gone
                // resolves to VK_NULL_HANDLE - the arena or the world it belonged to was released, nothing reads
                // it any more - and the copy is skipped rather than submitted against a dead handle.
                destinations[i] = this.pendingUploads.get(i).target.buffer();
                if (destinations[i] == VK_NULL_HANDLE) {
                    this.uploadSkippedDeletedDestinations++;
                }
                // The copy's source: the upload ring for staged copies, or the producer's own
                // buffer for buffer-to-buffer copies (final-form Step 5's staging chunks). A
                // vkCmdCopyBuffer names exactly one source, so the destination grouping below
                // is refined by source within each destination - never across destinations,
                // and a destination's copies keep their record order within each source
                // group. Ring copies and chunk copies into one destination always write
                // disjoint ranges (an upload travels one path or the other), so the
                // refinement cannot reorder overlapping writes (contract UO-1).
                long namedSource = this.pendingUploads.get(i).sourceBuffer;
                sources[i] = namedSource != VK_NULL_HANDLE ? namedSource : this.uploadRingBuffer;
            }
            long[] distinctDestinations = uploadScratch.distinctDestinations;
            int distinctCount = 0;
            for (int i = 0; i < pendingCount; i++) {
                long destination = destinations[i];
                if (destination == VK_NULL_HANDLE) {
                    continue;
                }
                boolean seen = false;
                for (int j = 0; j < distinctCount; j++) {
                    if (distinctDestinations[j] == destination) {
                        seen = true;
                        break;
                    }
                }
                if (!seen) {
                    distinctDestinations[distinctCount++] = destination;
                }
            }
            long[] distinctSources = uploadScratch.distinctSources;
            for (int d = 0; d < distinctCount; d++) {
                long batchDestination = distinctDestinations[d];
                int sourceCount = 0;
                for (int i = 0; i < pendingCount; i++) {
                    if (destinations[i] != batchDestination) {
                        continue;
                    }
                    long source = sources[i];
                    boolean seen = false;
                    for (int j = 0; j < sourceCount; j++) {
                        if (distinctSources[j] == source) {
                            seen = true;
                            break;
                        }
                    }
                    if (!seen) {
                        distinctSources[sourceCount++] = source;
                    }
                }
                for (int s = 0; s < sourceCount; s++) {
                    long batchSource = distinctSources[s];
                    int batchCount = 0;
                    for (int i = 0; i < pendingCount; i++) {
                        if (destinations[i] != batchDestination || sources[i] != batchSource) {
                            continue;
                        }
                        PendingUpload pending = this.pendingUploads.get(i);
                        boolean overlaps = false;
                        long pStart = pending.destinationOffset;
                        long pEnd = pStart + pending.size;
                        for (int k = 0; k < batchCount; k++) {
                            long kStart = copyRegions.get(k).dstOffset();
                            long kEnd = kStart + copyRegions.get(k).size();
                            if (pStart < kEnd && kStart < pEnd) {
                                overlaps = true;
                                break;
                            }
                        }
                        if (batchCount == maxBatchRegions || overlaps) {
                            copyRegions.position(0).limit(batchCount);
                            vkCmdCopyBuffer(commandBuffer, batchSource, batchDestination, copyRegions);
                            batchCount = 0;
                            if (overlaps) {
                                org.lwjgl.vulkan.VkMemoryBarrier.Buffer waw =
                                        org.lwjgl.vulkan.VkMemoryBarrier.calloc(1, stack);
                                waw.get(0).sType$Default()
                                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                                        .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                                BackendCallCounters.noteBarrier();
                                vkCmdPipelineBarrier(commandBuffer,
                                        VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                                        0, waw, null, null);
                            }
                        }
                        copyRegions.limit(maxBatchRegions);
                        copyRegions.get(batchCount).srcOffset(pending.stagingOffset)
                                .dstOffset(pending.destinationOffset)
                                .size(pending.size);
                        batchCount++;
                        copies++;
                        recordedBytes += pending.size;
                        if (batchSource == this.uploadRingBuffer) {
                            // Only ring copies own a ring slot; a chunk copy's source
                            // range is the chunk pool's business, retired by timeline.
                            uploadSlotMask |= 1L << (int) (pending.stagingOffset / UPLOAD_SLOT_BYTES);
                        }
                    }
                    if (batchCount > 0) {
                        copyRegions.position(0).limit(batchCount);
                        vkCmdCopyBuffer(commandBuffer, batchSource, batchDestination, copyRegions);
                    }
                }
            }
            // The copies are transfer writes; making them available to every later stage here means the caller's
            // submission needs no barrier of its own. One barrier per batch, not per copy.
            if (framePrelude) {
                facet$recordPreludeBarrier2(commandBuffer, stack, PRELUDE_POST_MASKS);
            } else {
                org.lwjgl.vulkan.VkMemoryBarrier.Buffer barrier = org.lwjgl.vulkan.VkMemoryBarrier.calloc(1, stack);
                barrier.get(0).sType$Default()
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT | VK_ACCESS_INDEX_READ_BIT
                                | VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_UNIFORM_READ_BIT
                                | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT
                                | VK_ACCESS_MEMORY_READ_BIT);
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, barrier, null, null);
            }
        }
        // Both callers consume all fields immediately under the same monitor.
        uploadResult[0] = copies;
        uploadResult[1] = recordedBytes;
        uploadResult[2] = uploadSlotMask;
        return uploadResult;
    }

    /**
     * The prelude's pre-copy barrier in synchronization-2 flags: {srcStage, srcAccess, dstStage, dstAccess}.
     * The same coverage as the standalone flush's Vulkan 1.0 barrier - prior transfer and host writes into
     * the ring (and any earlier reader of a recycled destination range) complete before the copies read.
     */
    static long[] facet$preludePreBarrier2() {
        return PRELUDE_PRE_MASKS.clone();
    }

    private static final long[] PRELUDE_PRE_MASKS = {
                VK13.VK_PIPELINE_STAGE_2_ALL_GRAPHICS_BIT | VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT
                        | VK13.VK_PIPELINE_STAGE_2_HOST_BIT,
                VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT | VK13.VK_ACCESS_2_HOST_WRITE_BIT,
                VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT,
                VK13.VK_ACCESS_2_TRANSFER_READ_BIT | VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT};

    /**
     * The prelude's closing barrier in synchronization-2 flags: {srcStage, srcAccess, dstStage, dstAccess}.
     * The copies' transfer writes become visible to every later stage in the same buffer - the pairing the
     * standalone flush's closing barrier provides (UO-4), so no consumer recorded after a flush point needs
     * a barrier of its own.
     */
    static long[] facet$preludePostBarrier2() {
        return PRELUDE_POST_MASKS.clone();
    }

    private static final long[] PRELUDE_POST_MASKS = {
                VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT,
                VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                VK13.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT,
                VK13.VK_ACCESS_2_VERTEX_ATTRIBUTE_READ_BIT | VK13.VK_ACCESS_2_INDEX_READ_BIT
                        | VK13.VK_ACCESS_2_SHADER_READ_BIT | VK13.VK_ACCESS_2_UNIFORM_READ_BIT
                        | VK13.VK_ACCESS_2_TRANSFER_READ_BIT | VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT
                        | VK13.VK_ACCESS_2_MEMORY_READ_BIT};

    /** Records one global memory barrier through vkCmdPipelineBarrier2. */
    private static void facet$recordPreludeBarrier2(VkCommandBuffer commandBuffer, MemoryStack stack,
            long[] masks) {
        VkMemoryBarrier2.Buffer barriers = VkMemoryBarrier2.calloc(1, stack);
        barriers.get(0).sType$Default()
                .srcStageMask(masks[0])
                .srcAccessMask(masks[1])
                .dstStageMask(masks[2])
                .dstAccessMask(masks[3]);
        BackendCallCounters.noteBarrier();
        VK13.vkCmdPipelineBarrier2(commandBuffer,
                VkDependencyInfo.calloc(stack).sType$Default().pMemoryBarriers(barriers));
    }

    /**
     * Waits for any upload work that is still in flight.
     * <p>
     * The deferred shape made it real again: {@link #flushUploads()} submits without waiting, so a caller that needs
     * the copies complete - a readback, a teardown, a buffer growth - pays the bounded wait here, on the oldest
     * outstanding batch first because the queue confirms in submission order.
     */
    public void awaitUploads() {
        facet$settleDeferredSubmits();
    }

    /**
     * Buffers whose replacement has already been created but that a recording may still reference.
     * <p>
     * A buffer that grows while a frame recording is open cannot be destroyed yet: the open command buffer holds the
     * old handle, and the driver invalidates the whole recording when a bound buffer dies (measured on the E2E 1.93a
     * pack with the unified frame buffer: "VkCommandBuffer ... is now in an invalid state ... VkBuffer ... was
     * destroyed, VkDescriptorSet ... was destroyed or updated without UPDATE_AFTER_BIND"). The growth path hands the
     * old objects here instead of destroying them, and {@link #facet$destroyRetiredBuffers()} frees them at a point
     * where no recording can name them any more.
     */
    private final java.util.ArrayList<long[]> retiredBuffers = new java.util.ArrayList<long[]>();
    private int retiredBuffersDestroyed;
    private int retiredBuffersOutstanding;

    /** Whether the renderer currently holds an open recording that could name a buffer or descriptor set. */
    private java.util.function.BooleanSupplier recordingOpenProbe;

    /** Installs the probe a deleter consults before destroying anything (the backend knows its recording state). */
    public void facet$setRecordingOpenProbe(java.util.function.BooleanSupplier probe) {
        this.recordingOpenProbe = probe;
    }

    /**
     * The frame coordinator's currently recording unified frame command buffer, for the Transfer Prelude
     * (final-form Step 3): {@link #flushUploads()} records into it when the probe is on. Null whenever no
     * frame buffer is recording - menus, the loading present and teardown all read as null, which is what
     * keeps those seats on the legacy upload submit.
     */
    private java.util.function.Supplier<VkCommandBuffer> openFrameBufferSupplier;

    /** Installs the open-frame-buffer source (the frame coordinator owns the buffer). */
    public void facet$setOpenFrameBufferSupplier(java.util.function.Supplier<VkCommandBuffer> supplier) {
        this.openFrameBufferSupplier = supplier;
    }

    /** The open frame buffer a prelude flush may record into, or null when none is recording. */
    private VkCommandBuffer facet$openFrameBuffer() {
        java.util.function.Supplier<VkCommandBuffer> supplier = this.openFrameBufferSupplier;
        return supplier == null ? null : supplier.get();
    }

    /**
     * The terrain geometry entry of {@link #facet$slabPoolSummary()}, supplied by the terrain backend:
     * the geometry slab allocator belongs to the terrain host, not to this context, so the context cannot
     * read its numbers itself - the backend that owns the host registers this source and the summary
     * appends what it returns (BO convergence design §5.1). Null until the backend registers it.
     */
    private java.util.function.Supplier<String> terrainSlabSummarySource;

    /** Installs the terrain geometry slab summary source (the terrain backend owns the allocator). */
    public void facet$setTerrainSlabSummarySource(java.util.function.Supplier<String> source) {
        this.terrainSlabSummarySource = source;
    }

    private int pipelineDestroyLogs;
    private int pipelineDestroysWhileRecording;

    /**
     * Records that a pipeline is about to be destroyed while a recording may have bound it.
     * <p>
     * The OPT-07 invalidation list ended in one VkPipeline destroyed while a recording lived, and this probe named its
     * sites (leg uniEB: immediatepipeline and immediateitempipeline), the same way the descriptor-pool probe named
     * texture.delete.
     */
    public void facet$notePipelineDestroy(String site) {
        if (!facet$recordingOpen()) {
            return;
        }
        this.pipelineDestroysWhileRecording++;
        if (this.pipelineDestroyLogs < 12) {
            this.pipelineDestroyLogs++;
            System.out.println("[Facet] FACET_PIPELINE_DESTROYED_WHILE_RECORDING site=" + site
                    + " count=" + this.pipelineDestroysWhileRecording);
        }
    }

    /** {@return how many pipelines were destroyed while a recording could have bound them}. */
    public int facet$pipelineDestroysWhileRecording() {
        return this.pipelineDestroysWhileRecording;
    }

    private int descriptorDestroyLogs;
    private int descriptorDestroysWhileRecording;
    /**
     * Records that a descriptor pool is about to be destroyed while a recording may name its sets.
     * <p>
     * This is the second half of OPT-07 and the reason the unified frame buffer is still opt-in: the E2E 1.93a
     * validation text after the buffer retirement work names only "VkDescriptorSet ... was destroyed or updated
     * without UPDATE_AFTER_BIND" (legs uniE5). Destroying a pool whose sets an open recording bound invalidates that
     * recording, so this counter and its bounded lines name the site doing it instead of guessing.
     */
    public void facet$noteDescriptorDestroy(String site) {
        if (!facet$recordingOpen()) {
            return;
        }
        this.descriptorDestroysWhileRecording++;
        if (this.descriptorDestroyLogs < 8) {
            this.descriptorDestroyLogs++;
            System.out.println("[Facet] FACET_DESC_POOL_DESTROYED_WHILE_RECORDING site=" + site
                    + " count=" + this.descriptorDestroysWhileRecording);
        }
    }

    /** Deferred destroy actions for resources an open recording may still name, with the sequence they retired at. */
    private static final class RetiredCleanup {
        final long sequence;
        final Runnable destroy;
        final String site;

        RetiredCleanup(long sequence, String site, Runnable destroy) {
            this.sequence = sequence;
            this.site = site;
            this.destroy = destroy;
        }
    }

    private Runnable vanillaPostTeardown;
    private Runnable directGlTeardown;

    void setDirectGlTeardown(Runnable teardown) {
        this.directGlTeardown = teardown;
    }

    void setVanillaPostTeardown(Runnable teardown) {
        this.vanillaPostTeardown = teardown;
    }

    private final java.util.ArrayList<RetiredCleanup> retiredCleanups = new java.util.ArrayList<RetiredCleanup>();
    private int retiredCleanupsRan;
    private int retiredCleanupFailures;
    private int retiredCleanupLogs;

    /**
     * A staging chunk's retirement, registered before its copies are recorded and
     * stamped by the flush that binds those copies into a submission (contract UO-2).
     * The stamp cannot be named at record time: which submission carries the copies
     * is only decided when a flush consumes the pending batch - an early flush can
     * spend the next sequence on another batch and leave these copies to a later
     * submission - so the flush stamps every registered retirement with the sequence
     * of the submission the copies ride (the Transfer Prelude shape) or are
     * queue-ordered ahead of (the standalone shape): {@code currentSubmitSequence() + 1}
     * at the flush, in both shapes.
     */
    public interface StagedRetirement {
        /** Retires the chunk under {@code submitSequence}, the submission carrying its copies. */
        void retireAt(long submitSequence);
    }

    private final java.util.ArrayList<StagedRetirement> pendingStagedRetirements =
            new java.util.ArrayList<StagedRetirement>();
    private int stagedRetirementsStamped;
    private int stagedRetirementFailures;

    /**
     * Registers a staged chunk's retirement ahead of its copies being recorded; the
     * flush that consumes the pending batch stamps it. Registering the same instance
     * twice is a no-op. Render thread only, like the recordings it precedes.
     */
    public synchronized void facet$registerStagedRetirement(StagedRetirement retirement) {
        if (retirement == null) {
            throw new IllegalArgumentException("retirement must not be null");
        }
        if (this.pendingUploads.isEmpty()) {
            long stamp = currentSubmitSequence() + 1L;
            try {
                retirement.retireAt(stamp);
                this.stagedRetirementsStamped++;
            } catch (RuntimeException | LinkageError failure) {
                this.stagedRetirementFailures++;
            }
            return;
        }
        for (int i = 0, n = this.pendingStagedRetirements.size(); i < n; i++) {
            if (this.pendingStagedRetirements.get(i) == retirement) {
                return;
            }
        }
        this.pendingStagedRetirements.add(retirement);
    }

    /**
     * Cancels a registration whose copies were never recorded (a refused upload):
     * the chunk returns to its pool unused instead of retiring.
     *
     * @return whether the registration was still pending
     */
    public synchronized boolean facet$cancelStagedRetirement(StagedRetirement retirement) {
        for (int i = 0, n = this.pendingStagedRetirements.size(); i < n; i++) {
            if (this.pendingStagedRetirements.get(i) == retirement) {
                this.pendingStagedRetirements.remove(i);
                return true;
            }
        }
        return false;
    }

    /**
     * Stamps every registered staged retirement with the carrying submission's
     * sequence. Called by both flush shapes once the pending batch is bound. A
     * failing retirement is counted, never allowed to break the flush - the chunk
     * then simply stays checked out, which is a leak, not a corruption.
     */
    private void facet$stampStagedRetirements() {
        if (this.pendingStagedRetirements.isEmpty()) {
            return;
        }
        long stamp = currentSubmitSequence() + 1L;
        for (int i = 0, n = this.pendingStagedRetirements.size(); i < n; i++) {
            try {
                this.pendingStagedRetirements.get(i).retireAt(stamp);
                this.stagedRetirementsStamped++;
            } catch (RuntimeException | LinkageError failure) {
                this.stagedRetirementFailures++;
            }
        }
        this.pendingStagedRetirements.clear();
    }

    /** {@return how many staged retirements flushes stamped and how many failed}. */
    public int[] facet$stagedRetirementCounts() {
        return new int[] {this.stagedRetirementsStamped, this.stagedRetirementFailures};
    }

    /** Submission sequence sources, so a deferred destroy can prove the recording that named it has completed. */
    private java.util.function.LongSupplier submitSequenceSource;
    private java.util.function.LongSupplier completedSequenceSource;

    /** Installs the frame scheduler's sequence numbers for the retirement contract. */
    public void facet$setSequenceSources(java.util.function.LongSupplier submitSequence,
            java.util.function.LongSupplier completedSequence) {
        this.submitSequenceSource = submitSequence;
        this.completedSequenceSource = completedSequence;
    }

    private long currentSubmitSequence() {
        java.util.function.LongSupplier source = this.submitSequenceSource;
        return source == null ? 0L : source.getAsLong();
    }

    private long currentCompletedSequence() {
        java.util.function.LongSupplier source = this.completedSequenceSource;
        return source == null ? 0L : source.getAsLong();
    }

    /**
     * Defers a destroy action until the recording that could name the resource has completed.
     * <p>
     * The measured case is a pipeline or pool being torn down while the unified frame buffer still records, or while
     * the submission that read it is still pending: the driver reports VUID-vkCmd*-commandBuffer-recording (recording
     * case) or VUID-vkDestroyPipeline-pipeline-00765 / VUID-vkDestroyDescriptorPool-descriptorPool-00303 (pending use
     * case). Tagging the action with the submission sequence at retirement and running it only once that sequence has
     * been confirmed covers both without adding a wait.
     *
     * @param site     who retired it, for the bounded log line
     * @param destroy  the destruction to run later
     */
    public void facet$retireCleanup(String site, Runnable destroy) {
        this.retiredCleanups.add(new RetiredCleanup(currentSubmitSequence(), site, destroy));
        if (this.retiredCleanupLogs < 8) {
            this.retiredCleanupLogs++;
            System.out.println("[Facet] FACET_CLEANUP_RETIRED site=" + site + " outstanding="
                    + this.retiredCleanups.size() + " sequence=" + currentSubmitSequence());
        }
    }

    /**
     * Runs the deferred destroys whose submission sequence has been confirmed.
     *
     * @return how many ran
     */
    public int facet$runRetiredCleanups() {
        if (this.retiredCleanups.isEmpty()) {
            return 0;
        }
        long completed = currentCompletedSequence();
        int ran = 0;
        java.util.Iterator<RetiredCleanup> it = this.retiredCleanups.iterator();
        while (it.hasNext()) {
            RetiredCleanup cleanup = it.next();
            // The recording that could name the resource is submitted after it retired, so the confirmation of the
            // sequence that was current at retirement is not enough; wait for one more.
            if (cleanup.sequence >= completed) {
                continue;
            }
            it.remove();
            try {
                cleanup.destroy.run();
                this.retiredCleanupsRan++;
                ran++;
            } catch (RuntimeException | LinkageError failure) {
                this.retiredCleanupFailures++;
            }
        }
        return ran;
    }

    /** {@return how many deferred destroys ran and how many failed}. */
    public int[] facet$retiredCleanupCounts() {
        return new int[] {this.retiredCleanupsRan, this.retiredCleanupFailures};
    }

    /** {@return how many descriptor pools were destroyed while a recording could name them}. */
    public int facet$descriptorDestroysWhileRecording() {
        return this.descriptorDestroysWhileRecording;
    }

    /** {@return whether an open recording could still name a resource, so destruction has to be deferred}. */
    public boolean facet$recordingOpen() {
        java.util.function.BooleanSupplier probe = this.recordingOpenProbe;
        if (probe == null) {
            return false;
        }
        try {
            return probe.getAsBoolean();
        } catch (RuntimeException | LinkageError failure) {
            // A probe that cannot answer must not leak: prefer the deferred path (it only delays the free).
            return true;
        }
    }

    /**
     * The device-local slab pools {@link VulkanBuffer} allocates from: fixed 64 MiB slabs, sub-allocated, so a
     * buffer no longer owns a {@code vkAllocateMemory} of its own. One pool per memory type, keyed by type
     * index, because a slab can only bind to a buffer whose requirements name the pool's type; pools are
     * created lazily, the first time a buffer's requirements pick their type.
     */
    private final java.util.Map<Integer, SlabAllocator> deviceLocalSlabsByType =
            new java.util.concurrent.ConcurrentHashMap<Integer, SlabAllocator>();
    /**
     * The host-visible slab pools {@link VulkanHostBuffer} allocates from: same fixed-slab shape as the
     * device-local pools, but host-visible/coherent and persistently mapped, so a host buffer no longer owns
     * a {@code vkAllocateMemory} of its own either. One pool per memory type, created lazily.
     */
    private final java.util.Map<Integer, SlabAllocator> hostVisibleSlabsByType =
            new java.util.concurrent.ConcurrentHashMap<Integer, SlabAllocator>();
    /**
     * The device-local slab pools mirrored-texture <em>images</em> allocate from. Separate from the buffer
     * pools above on purpose: a {@code VkDeviceMemory} that backs both buffers and images must keep buffer
     * and image ranges apart by the device's {@code bufferImageGranularity}, which the shared ledger does
     * not model. An image-only pool never mixes kinds, so the question does not arise. One pool per memory
     * type, created lazily.
     */
    private final java.util.Map<Integer, SlabAllocator> deviceLocalImageSlabsByType =
            new java.util.concurrent.ConcurrentHashMap<Integer, SlabAllocator>();
    /**
     * The device-local slab pools the GL-less frame target's <em>chain pair</em> images and shared depth
     * images allocate from (prescription (f)). That population is driven by a shader pack's framebuffer
     * identities and no count bounds it - a pair is held per identity until the pack's owner deletes the
     * framebuffer - so it is kept apart from {@link #deviceLocalImageSlabsByType}: its growth cannot
     * refuse the shared image pool's bounded tenants (the frame's own images, the default pair, the
     * mirrored textures), and a refusal names this pool, so the holding is attributable on sight. One
     * pool per memory type, created lazily. The ordinary cap of 48 slabs (3.0 GiB) is a ceiling, not a
     * reservation - slabs only grow under demand - and reaching it is an escalation, not a number to
     * chase: it is the exhaustion detector for this population. The cap stands at the plateau the
     * diagnosis leg measured on the BSL scene (40 slabs live, build completed) with a 1.2 margin.
     */
    private final java.util.Map<Integer, SlabAllocator> frameTargetImageSlabsByType =
            new java.util.concurrent.ConcurrentHashMap<Integer, SlabAllocator>();
    /**
     * One slab-backed buffer handed to the deferred list by {@link #facet$retireSlabBuffer}: the handle to
     * destroy, the sub-allocation to hand back, and the submission sequence current when it retired. The
     * sequence is the destruction gate the gated drain ({@link #facet$drainRetiredSlabBuffers()}) reads:
     * the recording that could name the buffer is submitted after it retired, so the entry may only be
     * destroyed once the completed sequence has passed the tagged one - the same rule
     * {@link #facet$runRetiredCleanups()} applies to its deferred destroys. Tags are non-decreasing in
     * list order (the retire point clamps each new tag to the previous one), so the entries a drain may
     * destroy are always a prefix of the list.
     */
    static final class RetiredSlabBuffer {
        final long handle;
        final SlabAllocator.SlabAllocation allocation;
        final long sequence;
        final long retiredNanos;

        RetiredSlabBuffer(long handle, SlabAllocator.SlabAllocation allocation, long sequence,
                long retiredNanos) {
            this.handle = handle;
            this.allocation = allocation;
            this.sequence = sequence;
            this.retiredNanos = retiredNanos;
        }
    }

    /** Slab-backed buffers handed to the deferred list by {@link #facet$retireSlabBuffer}. */
    private final java.util.ArrayList<RetiredSlabBuffer> retiredSlabBuffers =
            new java.util.ArrayList<RetiredSlabBuffer>();
    /** The newest tag handed to a retired slab entry, so a later tag can be clamped monotone. */
    private long lastRetiredSlabSequence;
    /** How many gated drains destroyed at least one entry, and how many entries they destroyed in total. */
    private long retiredSlabGatedDrains;
    private long retiredSlabGatedFreed;
    /**
     * The fallback slab completion currency, for a device without a frame timeline. The primary currency is
     * the frame timeline (Stage 2): a deferred slab release is keyed on the timeline's last allocated value
     * when the release is recorded ({@link #facet$slabReleaseValue()}), and collection reads the timeline's
     * GPU-confirmed counter ({@link #facet$slabCompletedValue()}). A device that did not report
     * {@code timelineSemaphore} has no timeline - Stage 2 keeps the fence behaviour there - so this serial
     * counts retired-buffer drains instead: a release keyed on the serial becomes reusable once a later drain
     * has completed, because the drain's only call site runs where the queue is idle - the GPU has finished
     * everything submitted - which is the completion fact a release needs. Collection uses one behind the
     * release serial, so a range is never collected by the same drain cycle that recorded it. Which currency
     * a context runs on is fixed at device creation (the timeline is born with the device); the ledgers take
     * a monotone {@code long} and do not change either way.
     */
    private long slabReleaseSerial = 1L;

    /** The site tags of the deferrals, and their count, so a leg can say which path needed the list. */
    private final java.util.ArrayList<String> retiredBufferSites = new java.util.ArrayList<String>();

    /** Hands a replaced buffer to the deferred list instead of destroying it while a recording may hold it. */
    public void facet$retireBuffer(long handle, long memory) {
        facet$retireBuffer(handle, memory, "growth");
    }

    /**
     * Hands a resource to the deferred list instead of destroying it while a recording may hold it.
     *
     * @param site who deferred it, for the bounded log line
     */
    public void facet$retireBuffer(long handle, long memory, String site) {
        if (handle == VK_NULL_HANDLE) {
            return;
        }
        synchronized (this.retiredSlabBuffers) {
            this.retiredBuffers.add(new long[] {handle, memory});
            this.retiredBuffersOutstanding = this.retiredBuffers.size();
            if (this.retiredBufferSites.size() < 8) {
                this.retiredBufferSites.add(site);
                System.out.println("[Facet] FACET_BUFFER_RETIRED site=" + site + " outstanding="
                        + this.retiredBuffersOutstanding + " total=" + (this.retiredBuffersDestroyed + this.retiredBuffers.size()));
            }
        }
    }

    /**
     * Destroys every deferred buffer. Only called where nothing can be recording: a recording that still names one of
     * these would be invalidated by the destruction, which is the bug this list exists to avoid.
     *
     * @return how many buffers were freed
     */
    public int facet$destroyRetiredBuffers() {
        facet$collectSlabReleases();
        VkDevice device = this.device;
        int freed = 0;
        synchronized (this.retiredSlabBuffers) {
            for (int i = 0; i < this.retiredBuffers.size(); i++) {
                long[] entry = this.retiredBuffers.get(i);
                if (device != null) {
                    vkDestroyBuffer(device, entry[0], null);
                    if (entry[1] != VK_NULL_HANDLE) {
                        VulkanContext.freeMemory(device, entry[1]);
                    }
                }
                freed++;
            }
            this.retiredBuffers.clear();
            // The slab form: destroy the buffer, then hand the sub-allocation back to its pool as a deferred
            // release keyed on the current completion currency. This drain point is where nothing can be
            // recording and the queue is idle, and the release itself only becomes reusable once the currency
            // passes the keyed value - the same completion fact the raw path's vkFreeMemory here relied on,
            // stated through the currency instead (see slabReleaseSerial).
            for (int i = 0; i < this.retiredSlabBuffers.size(); i++) {
                RetiredSlabBuffer entry = this.retiredSlabBuffers.get(i);
                if (device != null) {
                    vkDestroyBuffer(device, entry.handle, null);
                }
                entry.allocation.owner().release(entry.allocation, facet$slabReleaseValue());
                freed++;
            }
            this.retiredSlabBuffers.clear();
            this.retiredBuffersDestroyed += freed;
            this.retiredBuffersOutstanding = 0;
        }
        // The drain ran under the caller's queue-idle guarantee, so every release keyed on the current
        // serial is provably GPU-dead from here on: advancing the serial is what lets the next collection
        // (the next drain, or an allocator's collect-on-allocate retry) reuse those ranges. On a timeline
        // device the serial is never read - the timeline counter is the currency - and this advance is
        // inert bookkeeping for the fallback path only.
        this.slabReleaseSerial++;
        return freed;
    }

    /** {@return how many deferred buffers are waiting to be freed, and how many have been freed so far}. */
    public int[] facet$retiredBufferCounts() {
        return new int[] {this.retiredBuffersOutstanding, this.retiredBuffersDestroyed};
    }

    /**
     * {@return how many slab-backed buffers currently sit in the deferred retire
     * list} - the list a host buffer's delete escapes into while a recording is
     * open. A gate-passed teardown (T3 design section 5.2) reads it before and
     * after its destroys: growth across them means a destroy took the deferred
     * route despite the gate, which is a defect of the gate, not of the buffer.
     */
    public int facet$retiredSlabBufferCount() {
        return this.retiredSlabBuffers.size();
    }

    /** {@return {@code current} clamped so a retire tag never goes below the newest tag already handed out}. */
    static long facet$clampRetireSequence(long lastTag, long current) {
        return current < lastTag ? lastTag : current;
    }

    /**
     * Destroys the prefix of {@code entries} whose retire tag the completed sequence has passed, handing
     * each destroyed entry to {@code destroyer} in list order. An entry is eligible exactly when its tag is
     * strictly below {@code completedSequence}: the submission that was current at its retirement, and the
     * one after it (the recording that could name the buffer), must both be confirmed. Tags are
     * non-decreasing, so the first ineligible entry ends the prefix.
     *
     * @return how many entries were destroyed
     */
    static int facet$drainEligibleSlabPrefix(java.util.List<RetiredSlabBuffer> entries,
            long completedSequence, java.util.function.Consumer<RetiredSlabBuffer> destroyer) {
        int drained = 0;
        java.util.Iterator<RetiredSlabBuffer> it = entries.iterator();
        while (it.hasNext()) {
            RetiredSlabBuffer entry = it.next();
            if (entry.sequence >= completedSequence) {
                break;
            }
            it.remove();
            destroyer.accept(entry);
            drained++;
        }
        return drained;
    }

    /**
     * Destroys the retired slab buffers whose naming submissions have been confirmed, and hands their
     * sub-allocations back as deferred releases. This is the per-frame drive point the retire list was
     * missing: its only other exit, {@link #facet$destroyRetiredBuffers()}, hangs off
     * {@code waitForIdle()}, which no frame boundary calls - so while steady rendering ran, a burst's
     * worth of retired host buffers (21,672 of 21,697 live allocations in the measured leg) sat in this
     * list un-drained for over 99 seconds, the pools stayed exhausted with zero pending deferred
     * releases, and the refusal propagated as a crash on the cloud draw. The caller is the frame
     * boundary, where no recording is open; the sequence gate below covers the submissions that are
     * still in flight there, which the boundary is not. This drain is also the per-frame drive
     * point for {@link #facet$collectSlabReleases()} itself: direct slab releases (texture,
     * frame-target, host and uniform deletes, dedicated oversized slabs) have no other per-frame
     * collector, so the collect runs unconditionally, before the empty check below - gating it on
     * this list being non-empty starved those releases until a pool refusal or
     * {@code waitForIdle()} whenever no slab buffer happened to retire that frame.
     * <p>
     * Releases are keyed on the already-completed value ({@link #facet$slabCompletedValue()}), not on
     * {@link #facet$slabReleaseValue()}: a gate-passed entry is provably GPU-dead, so its range may be
     * collected at the next collection point. Keying on the release value instead would stall the range
     * until the next idle drain on a timeline-less device, and advancing the drain serial here to unstall
     * it would break the serial's contract - it only advances where the queue is idle, and the many
     * direct releases keyed on it (buffer/texture/host-buffer deletes) rely on exactly that.
     * <p>
     * For the ranges this drain itself releases, the next collection point is this call's own tail: when
     * anything was freed, a closing {@link #facet$collectSlabReleases()} runs before returning, so the
     * ranges re-enter the ledgers in the same frame they were drained in. Without it they would wait for
     * the next frame boundary's head-of-drain collect, and a burst arriving inside that frame would grow
     * fresh slabs for ranges that are already GPU-dead - a one-frame lag on the slab peak that the drain
     * fix's own measurement (a backlog-dominated peak) showed the burst pattern cannot afford.
     *
     * @return how many buffers were destroyed
     */
    public int facet$drainRetiredSlabBuffers() {
        // Collect first, unconditionally (see the method documentation):
        // direct deferred releases must not wait for a slab buffer to
        // retire before their ranges become reusable again.
        facet$collectSlabReleases();
        final VkDevice device = this.device;
        final int freed;
        synchronized (this.retiredSlabBuffers) {
            if (this.retiredSlabBuffers.isEmpty()) {
                return 0;
            }
            final long completedValue = facet$slabCompletedValue();
            freed = facet$drainEligibleSlabPrefix(this.retiredSlabBuffers, currentCompletedSequence(),
                    entry -> {
                        if (device != null) {
                            vkDestroyBuffer(device, entry.handle, null);
                        }
                        entry.allocation.owner().release(entry.allocation, completedValue);
                    });
        }
        if (freed > 0) {
            this.retiredSlabGatedDrains++;
            this.retiredSlabGatedFreed += freed;
            this.retiredBuffersDestroyed += freed;
            // Drain-tail collect: the releases stacked above are keyed on the already-completed value,
            // so they are collectable in this same pass. Collecting here returns their ranges to the
            // ledgers now instead of at the next frame boundary's head-of-drain collect (see the method
            // documentation for the one-frame peak lag that removes).
            facet$collectSlabReleases();
        }
        return freed;
    }

    /**
     * {@return the slab retire list's state and the gated drain's totals}: how many entries are waiting,
     * the age of the oldest one, and how much the gated drain has destroyed. The pool summary beside it
     * counts a retired range as live until a drain releases it, so without this line a leg cannot tell a
     * pool held by live objects from one held by retire backlog.
     */
    public String facet$slabDrainSummary() {
        int waiting;
        long oldestAgeMillis;
        synchronized (this.retiredSlabBuffers) {
            waiting = this.retiredSlabBuffers.size();
            oldestAgeMillis = waiting == 0 ? 0L
                    : (System.nanoTime() - this.retiredSlabBuffers.get(0).retiredNanos) / 1000000L;
        }
        return "slabDrain=[waiting=" + waiting + ",oldestAgeMillis=" + oldestAgeMillis
                + ",gatedDrains=" + this.retiredSlabGatedDrains + ",gatedFreed=" + this.retiredSlabGatedFreed
                + "]";
    }

    /**
     * {@return the device-local slab pool serving buffers whose memory requirements carry
     * {@code memoryTypeBits}}, created on first use.
     * <p>
     * The pool's memory type is the one {@link #memoryTypeIndex} picks from the caller's own requirement bits,
     * so a slab is only ever bound to a buffer that names the pool's type. There is no fallback to an allocation
     * of the buffer's own: the slab migration has no per-buffer {@code vkAllocateMemory} to fall back to, and
     * a device with no device-local type in the bits fails in {@code memoryTypeIndex}, as it did before.
     */
    public SlabAllocator facet$deviceLocalSlabs(int memoryTypeBits) {
        int type = memoryTypeIndex(memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT,
                "the device-local slab pool");
        // Both threads may ask for the first pool of a type; two pools for one type would strand the loser's memory.
        return this.deviceLocalSlabsByType.computeIfAbsent(Integer.valueOf(type),
                key -> new SlabAllocator(this, "deviceLocal", type,
                        facet$slabSizeBytes(), facet$slabCap(8), false));
    }

    /**
     * {@return the host-visible slab pool serving host buffers whose memory requirements carry
     * {@code memoryTypeBits}}, created on first use. The pool's type is the host-visible coherent type
     * {@link #memoryTypeIndex} picks from the caller's own requirement bits, exactly as
     * {@link VulkanHostBuffer} picked it for its private allocation before. Ordinary slabs are capped at
     * 8 per type, so the live {@code vkAllocateMemory} count for all host buffers combined is bounded by
     * the slab cap (plus one dedicated slab per live oversized &gt;64 MiB request), not by the buffer count.
     */
    public SlabAllocator facet$hostVisibleSlabs(int memoryTypeBits) {
        int type = memoryTypeIndexPreferring(memoryTypeBits,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_HOST_CACHED_BIT,
                "the host-visible slab pool");
        return this.hostVisibleSlabsByType.computeIfAbsent(Integer.valueOf(type),
                key -> new SlabAllocator(this, "hostVisible", type,
                        facet$slabSizeBytes(), facet$slabCap(8), true));
    }

    /**
     * {@return the device-local image slab pool serving images whose memory requirements carry
     * {@code memoryTypeBits}}, created on first use. Kept apart from {@link #facet$deviceLocalSlabs}
     * (the buffer pools) so no slab ever mixes buffer and image ranges; see the field's documentation.
     * Ordinary slabs are capped at 8 per type, so the live {@code vkAllocateMemory} count for all mirrored
     * textures combined is bounded by the slab caps of the image pools they use (plus one dedicated slab
     * per live oversized image), not by the texture count.
     */
    public SlabAllocator facet$deviceLocalImageSlabs(int memoryTypeBits) {
        int type = memoryTypeIndex(memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT,
                "the device-local image slab pool");
        return this.deviceLocalImageSlabsByType.computeIfAbsent(Integer.valueOf(type),
                key -> new SlabAllocator(this, "deviceLocalImage", type,
                        facet$slabSizeBytes(), facet$slabCap(8), false));
    }

    /**
     * {@return the frame-target image slab pool serving images whose memory requirements carry
     * {@code memoryTypeBits}}, created on first use. The dedicated pool of prescription (f): only the
     * GL-less frame target's chain-pair and shared-depth images allocate here (see {@link GllessFrameTarget});
     * every other image stays in {@link #facet$deviceLocalImageSlabs}, whose bounded tenants this
     * population must not be able to starve. Ordinary slabs are capped at 48 per type, so the live
     * {@code vkAllocateMemory} count for the chain-pair population is bounded by the cap (plus one
     * dedicated slab per live oversized image) - the cap is the exhaustion detector, and reaching it
     * escalates rather than degrading silently.
     */
    public SlabAllocator facet$frameTargetImageSlabs(int memoryTypeBits) {
        int type = memoryTypeIndex(memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT,
                "the frame-target image slab pool");
        return this.frameTargetImageSlabsByType.computeIfAbsent(Integer.valueOf(type),
                key -> new SlabAllocator(this, "frameTargetImage", type,
                        facet$slabSizeBytes(), facet$slabCap(48), false));
    }

    /**
     * {@return per-pool live bytes for every slab pool, for the memory allocation summary}. The r7 Phase 1 leg
     * died with a host pool at 512 MiB live (8 of 8 slabs, 135,168 bytes free) and the summary could only report
     * the process-wide total, so nothing said which pool - host-visible staging, device-local buffers or images -
     * held the memory. Each entry names the pool kind and memory type and gives its used and free bytes, its
     * largest free run and its live slab count against the cap, so the next leg can attribute the holding and
     * tell a full pool from a fragmented one. Each entry also splits the ordinary and fixed-page ledgers:
     * the r10 leg's refusing pool was one of these allocators, but its ordinary ledger sat at the cap with a
     * 16384-byte largest free run while the aggregated entry showed slabs=16 and a 15.3 MB largest free run
     * from the fixed ledger, so the aggregate alone could not attribute the refusal. Each entry also names
     * every oversized slab's size, and the terrain geometry allocator's entry (registered by the terrain
     * backend, which owns it) closes the bracket: without it the summary's slab counts could not be set
     * against the terrain ledger's own numbers, which is the comparison the BO convergence measurement
     * turns on (BO convergence design §5.1).
     */
    public String facet$slabPoolSummary() {
        StringBuilder summary = new StringBuilder("slabPools=[");
        boolean first = true;
        first = appendSlabPoolSummary(summary, "deviceLocal", this.deviceLocalSlabsByType, first);
        first = appendSlabPoolSummary(summary, "hostVisible", this.hostVisibleSlabsByType, first);
        first = appendSlabPoolSummary(summary, "deviceLocalImage", this.deviceLocalImageSlabsByType, first);
        first = appendSlabPoolSummary(summary, "frameTargetImage", this.frameTargetImageSlabsByType, first);
        java.util.function.Supplier<String> terrainSource = this.terrainSlabSummarySource;
        String terrainEntry = terrainSource == null ? null : terrainSource.get();
        if (terrainEntry != null && !terrainEntry.isEmpty()) {
            if (!first) {
                summary.append(' ');
            }
            summary.append(terrainEntry);
        }
        return summary.append(']').toString();
    }

    private static boolean appendSlabPoolSummary(StringBuilder summary, String kind,
            java.util.Map<Integer, SlabAllocator> poolsByType, boolean first) {
        for (SlabAllocator allocator : poolsByType.values()) {
            if (!first) {
                summary.append(' ');
            }
            first = false;
            summary.append(kind).append("(type=").append(allocator.memoryTypeIndex())
                    .append("):usedBytes=").append(allocator.usedBytes())
                    .append(",freeBytes=").append(allocator.freeBytes())
                    .append(",largestFreeRun=").append(allocator.largestFreeRun())
                    .append(",slabs=").append(allocator.liveSlabCount())
                    // Ledger split (r10 follow-up): the aggregates above mix the ordinary and fixed-page
                    // ledgers, and in r10 the fixed ledger's free runs made an exhausted ordinary ledger
                    // (8 of 8 slabs, largest free run 16384) read as a healthy pool with slabs=16 and a
                    // multi-megabyte largest free run. The split keeps each ledger attributable on its own.
                    .append(",ordinarySlabs=").append(allocator.ordinarySlabCount())
                    .append(",ordinaryUsedBytes=").append(allocator.ordinaryUsedBytes())
                    .append(",ordinaryFreeBytes=").append(allocator.ordinaryFreeBytes())
                    .append(",ordinaryLargestFreeRun=").append(allocator.ordinaryLargestFreeRun())
                    .append(",fixedSlabs=").append(allocator.fixedSlabCount())
                    .append(",fixedUsedBytes=").append(allocator.fixedUsedBytes())
                    .append(",fixedFreeBytes=").append(allocator.fixedFreeBytes())
                    .append(",fixedLargestFreeRun=").append(allocator.fixedLargestFreeRun())
                    .append(",bandServes=").append(allocator.slabBandServeSummary())
                    .append(",fixedServes=").append(allocator.fixedPageServeCount())
                    .append(",oversizedSlabs=").append(allocator.oversizedSlabCount())
                    .append(",siteCensus=").append(allocator.siteCensusSummary())
                    .append(",oversizedSlabSizes=")
                    .append(oversizedSlabSizesText(allocator.oversizedSlabSizes()));
        }
        return first;
    }

    /** {@return slab sizes formatted as {@code [a,b,c]} for the pool summary's oversized size list}. */
    static String oversizedSlabSizesText(long[] sizes) {
        StringBuilder text = new StringBuilder("[");
        for (int i = 0; i < sizes.length; i++) {
            if (i > 0) {
                text.append(',');
            }
            text.append(sizes[i]);
        }
        return text.append(']').toString();
    }

    /** {@return live slab count across the host-visible pools, for the host-buffer census}. */
    public int facet$hostVisibleSlabCount() {
        int total = 0;
        for (SlabAllocator allocator : this.hostVisibleSlabsByType.values()) {
            total += allocator.liveSlabCount();
        }
        return total;
    }

    /**
     * {@return the value a deferred slab release recorded now must be keyed on}: on a timeline device, the
     * frame timeline's last allocated value - every submission that could still reference the released range
     * carries a value at or below it, and the timeline counter passing it is exactly the fact that those
     * submissions have completed. On a device without a timeline, the current drain serial (see
     * {@link #slabReleaseSerial}).
     */
    public long facet$slabReleaseValue() {
        return this.frameTimeline != null ? this.frameTimeline.lastAllocatedValue() : this.slabReleaseSerial;
    }

    /**
     * {@return the value slab collection may use now}: on a timeline device, the timeline's GPU-confirmed
     * counter, so a release is only collected once the GPU has completed the submissions it was keyed
     * against. On a device without a timeline, one behind the release serial, so a release is only collected
     * after a drain that ran later than the release's own recording has completed.
     */
    public long facet$slabCompletedValue() {
        return this.frameTimeline != null ? this.frameTimeline.completedValue() : this.slabReleaseSerial - 1L;
    }

    /**
     * {@return the frame submission sequence a dedicated-slab release recorded now must be keyed on}:
     * the frame scheduler's current submit sequence, installed through
     * {@link #facet$setSequenceSources}. 0 when no scheduler is installed.
     */
    public long facet$slabFrameReleaseSequence() {
        return currentSubmitSequence();
    }

    /**
     * {@return the frame scheduler's GPU-confirmed submit sequence}: the second half of the merged
     * completion currency for dedicated slab frees (see {@link #facet$dedicatedSlabFreeGatePassed}).
     */
    public long facet$slabFrameCompletedSequence() {
        return currentCompletedSequence();
    }

    /**
     * The merged-currency gate for freeing a dedicated (oversized) slab (#1626). A dedicated free is a
     * {@code vkFreeMemory}: it unmaps the VA, so it may only run once <em>every</em> submission that could
     * still sample the slab has completed. The timeline currency alone does not prove that: submissions
     * that never allocate a timeline value (composed present, standalone deferred batches) and
     * fence-confirmed direct frame slots can still be executing while the timeline counter has already
     * been advanced past the release key by other submissions - the font-atlas Apply fault was a shader
     * texture read of exactly such an unmapped VA. The frame half therefore mirrors the retired-slab
     * drain's prefix rule ({@link #facet$drainEligibleSlabPrefix}): the frame sequence keyed at release
     * time, and the submission after it (the recording that could name the texture), must both be
     * confirmed, i.e. {@code keyedFrameSequence < completedFrameSequence}. Both halves must pass;
     * either one alone is insufficient.
     *
     * @return true when a dedicated slab keyed on {@code keyedTimelineValue} and
     *         {@code keyedFrameSequence} may be freed against the two completed values
     */
    public static boolean facet$dedicatedSlabFreeGatePassed(long keyedTimelineValue, long completedTimelineValue,
            long keyedFrameSequence, long completedFrameSequence) {
        return keyedTimelineValue <= completedTimelineValue && keyedFrameSequence < completedFrameSequence;
    }

    /**
     * Makes slab ranges whose deferred releases the completion currency has already passed reusable again,
     * by asking every pool to collect against {@link #facet$slabCompletedValue()}. Drive points: the
     * frame-boundary retired-slab drain ({@link #facet$drainRetiredSlabBuffers()}, unconditionally, so
     * direct releases collect even when no slab buffer retired), the retired buffer drain
     * ({@link #facet$destroyRetiredBuffers()}) and the allocators' collect-on-allocate retry, because
     * collection that only runs when a retired buffer happens to drain lets per-frame staging churn hold
     * whole slabs hostage for as long as the drain stays uncalled.
     */
    public void facet$collectSlabReleases() {
        if (this.deviceLocalSlabsByType.isEmpty() && this.hostVisibleSlabsByType.isEmpty()
                && this.deviceLocalImageSlabsByType.isEmpty() && this.frameTargetImageSlabsByType.isEmpty()) {
            return;
        }
        long completed = facet$slabCompletedValue();
        for (SlabAllocator allocator : this.deviceLocalSlabsByType.values()) {
            allocator.collectCompleted(completed);
        }
        for (SlabAllocator allocator : this.hostVisibleSlabsByType.values()) {
            allocator.collectCompleted(completed);
        }
        for (SlabAllocator allocator : this.deviceLocalImageSlabsByType.values()) {
            allocator.collectCompleted(completed);
        }
        for (SlabAllocator allocator : this.frameTargetImageSlabsByType.values()) {
            allocator.collectCompleted(completed);
        }
    }

    /**
     * Hands a slab-backed buffer to the deferred list, the slab form of {@link #facet$retireBuffer(long, long,
     * String)}: the buffer is destroyed and its sub-allocation released at the same safe point, instead of a
     * {@code vkFreeMemory} the slab must never receive.
     */
    public void facet$retireSlabBuffer(long handle, SlabAllocator.SlabAllocation allocation, String site) {
        if (handle == VK_NULL_HANDLE) {
            return;
        }
        if (allocation == null) {
            // No slab range to return (a create that failed before its allocation): the handle alone is
            // retired through the raw list, whose drain destroys it without freeing any memory.
            facet$retireBuffer(handle, VK_NULL_HANDLE, site);
            return;
        }
        synchronized (this.retiredSlabBuffers) {
            long sequence = facet$clampRetireSequence(this.lastRetiredSlabSequence, currentSubmitSequence());
            this.lastRetiredSlabSequence = sequence;
            this.retiredSlabBuffers.add(new RetiredSlabBuffer(handle, allocation, sequence, System.nanoTime()));
            if (this.retiredBufferSites.size() < 8) {
                this.retiredBufferSites.add(site);
                System.out.println("[Facet] FACET_BUFFER_RETIRED site=" + site + " slab=true outstanding="
                        + this.retiredSlabBuffers.size());
            }
        }
    }

    /**
     * Submits every pending copy and waits for it and every other outstanding deferred submission to
     * complete. The flush is forced onto the standalone submit even with the Transfer Prelude probe on:
     * the wait below covers only what has actually been submitted, and a copy recorded into an open frame
     * buffer has not - its callers (buffer growth, readbacks) need the completion this method promises.
     */
    public void settleUploads() {
        synchronized (this) {
        facet$flushUploads(false);
        facet$settleDeferredSubmits();
            }
    }

    /**
     * The canonical reserve figure (item 363 caveat 2, adjudicated in ITEM363-AUDIT §2.6): the reserve
     * bracket's pure booking cost - slot selection and cursor updates - per 1,000 copies. The raw cumulative
     * {@code uploadPhaseMicros[reserve]} mixes three things that move independently (run length, copy count,
     * ring-pressure fence waits) plus the one-time ring creation, which is why cross-record comparisons of
     * the raw value kept failing to reproduce; the two non-booking parts are timed separately
     * ({@code uploadRingInitNanos}, {@code uploadReserveWaitNanos}) and subtracted here. Reservation calls
     * are exactly {@code uploadCopiesBatched + uploadFallbackCopies}: every reserve ends in one or the other.
     * Nanoseconds per copy is the same number as microseconds per 1,000 copies.
     *
     * @return the derived figure, or 0 when no copy has been reserved yet
     */
    static long facet$reserveBookMicrosPerKCopy(long reserveNanos, long ringInitNanos,
            long reserveWaitNanos, long copies) {
        if (copies <= 0L) {
            return 0L;
        }
        return (reserveNanos - ringInitNanos - reserveWaitNanos) / copies;
    }

    /** {@return the batched upload path's census, for the run report}. */
    public String uploadBatchSummary() {
        UploadBudgetLedger budget = facet$uploadBudget();
        return "commandBufferAllocations=" + commandBufferAllocations + " commandBufferReuses=" + commandBufferReuses
                + " uploadCopiesBatched=" + this.uploadCopiesBatched + " uploadCopiesFlushed=" + this.uploadCopiesFlushed
                + " uploadFlushes=" + this.uploadFlushes + " uploadFlushMillis=" + this.uploadFlushMillis
                + " preludeFlushes=" + this.preludeFlushes + " preludeCopies=" + this.preludeCopies
                + " texturePreludeBatches=" + this.texturePreludeBatches
                + " flushBatchedSubmitCallers=[present=" + this.flushBatchedSubmitCallers[FlushSubmitCaller.PRESENT.ordinal()]
                + " textureStandalone=" + this.flushBatchedSubmitCallers[FlushSubmitCaller.TEXTURE_STANDALONE.ordinal()]
                + " hizSeed=" + this.flushBatchedSubmitCallers[FlushSubmitCaller.HIZ_SEED.ordinal()]
                + " readback=" + this.flushBatchedSubmitCallers[FlushSubmitCaller.READBACK.ordinal()]
                + " directGl=" + this.flushBatchedSubmitCallers[FlushSubmitCaller.DIRECT_GL.ordinal()]
                + " other=" + this.flushBatchedSubmitCallers[FlushSubmitCaller.OTHER.ordinal()] + "]"
                + " queueSubmitByPath=[" + queueSubmitByPathSummary() + "]"
                + " uploadFlushWorstMillis=" + this.uploadFlushWorstMillis
                + " uploadBytesByKind=[arena=" + this.uploadBytesByKind[0] + " copies=" + this.uploadCopiesByKind[0]
                + " buffer=" + this.uploadBytesByKind[1] + " copies=" + this.uploadCopiesByKind[1] + "]"
                + " uploadPhaseMicros=[reserve=" + (this.uploadReserveNanos / 1000L)
                + " copy=" + (this.uploadCopyNanos / 1000L)
                + " poll=" + (this.uploadPollNanos / 1000L)
                + " record=" + (this.uploadRecordNanos / 1000L)
                + " submit=" + (this.uploadSubmitNanos / 1000L) + "]"
                + " uploadPhaseMillisTotal=" + ((this.uploadReserveNanos + this.uploadCopyNanos + this.uploadPollNanos
                        + this.uploadRecordNanos + this.uploadSubmitNanos) / 1000000L)
                + " reserveBookMicrosPerKCopy=" + facet$reserveBookMicrosPerKCopy(this.uploadReserveNanos,
                        this.uploadRingInitNanos, this.uploadReserveWaitNanos,
                        this.uploadCopiesBatched + this.uploadFallbackCopies)
                + " uploadCopyBytesTotal=" + this.uploadCopyBytes
                + " uploadPendingCopies=" + this.pendingUploads.size()
                + " uploadRingBytes=" + this.uploadRingCapacity
                + " uploadRingSlots=" + UPLOAD_SLOT_COUNT
                + " uploadRingPressurePollsReclaimed=" + this.uploadRingPressurePollsReclaimed
                + " uploadFallbackCopies=" + this.uploadFallbackCopies
                + " uploadDroppedCopies=" + this.uploadDroppedCopies
                + " uploadSkippedDeletedDestinations=" + this.uploadSkippedDeletedDestinations
                + " uploadEarlyFlushesForRingPressure=" + this.uploadEarlyFlushesForRingPressure
                + " uploadRingPressureWaits=" + this.uploadRingPressureWaits
                + " textureStampWaits=" + this.textureStampWaits
                + " textureStampWaitMillis=" + this.textureStampWaitMillis
                + " textureStampWaitWorstMillis=" + this.textureStampWaitWorstMillis
                + " uploadBudgetBytes=" + budget.budgetBytes()
                + " uploadBudgetDeferredBytes=" + budget.deferredTotalBytes()
                + " uploadBudgetDeferredCount=" + budget.deferredCount()
                + " uploadBudgetOverrunBytes=" + budget.totalOverrunBytes()
                + " uploadBudgetDeferredCapForce=" + budget.deferredCapForce()
                + facet$describeDeferred();
    }

    /**
     * Records the staged copy and submits it. Queue submission is the implicit memory dependency that makes the
     * host writes to the coherent staging memory visible to the transfer read; no explicit barrier is needed.
     */
    private void recordStagingCopy(long destination, long destinationOffset, long length) {
        VkCommandBuffer commandBuffer = beginCommands();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // The same write-after-read / write-after-write dependency as the batched path (flushUploads): earlier
            // frames may still read or write the destination range, and host writes to staging must be visible.
            org.lwjgl.vulkan.VkMemoryBarrier.Buffer preCopy = org.lwjgl.vulkan.VkMemoryBarrier.calloc(1, stack);
            preCopy.get(0).sType$Default()
                    .srcAccessMask(VK_ACCESS_HOST_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commandBuffer,
                    VK_PIPELINE_STAGE_HOST_BIT | VK_PIPELINE_STAGE_ALL_GRAPHICS_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, 0, preCopy, null, null);
            VkBufferCopy.Buffer copy = VkBufferCopy.calloc(1, stack);
            copy.get(0).srcOffset(0L).dstOffset(destinationOffset).size(length);
            vkCmdCopyBuffer(commandBuffer, this.stagingBuffer, destination, copy);
            org.lwjgl.vulkan.VkMemoryBarrier.Buffer postCopy = org.lwjgl.vulkan.VkMemoryBarrier.calloc(1, stack);
            postCopy.get(0).sType$Default()
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT | VK_ACCESS_INDEX_READ_BIT
                            | VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT
                            | VK_ACCESS_TRANSFER_WRITE_BIT);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_VERTEX_INPUT_BIT | VK_PIPELINE_STAGE_ALL_GRAPHICS_BIT
                            | VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0, postCopy, null, null);
        }
        endCommands(commandBuffer);
    }

    private void requireUploadArguments(long destination, long destinationOffset, long length) {
        requireUsable();
        if (destination == VK_NULL_HANDLE) {
            throw new IllegalArgumentException("destination must be a VkBuffer handle");
        }
        if (length < 0L) {
            throw new IllegalArgumentException("length must not be negative, was " + length);
        }
        if (destinationOffset < 0L) {
            throw new IllegalArgumentException("destinationOffset must not be negative, was " + destinationOffset);
        }
        if (destinationOffset % COPY_ALIGNMENT != 0L) {
            throw new IllegalArgumentException("destinationOffset must be a multiple of " + COPY_ALIGNMENT
                    + " for a Vulkan buffer copy, was " + destinationOffset);
        }
    }

    private void requireUsable() {
        if (this.device == null || this.commandPool == VK_NULL_HANDLE) {
            throw new IllegalStateException("This VulkanContext has been deleted.");
        }
        if (!this.usable) {
            // A submission timed out: the queue may still be executing work whose fence never signalled, so the
            // device's state is unknown. Refusing here is the other half of quarantining the resources - a context
            // that keeps submitting after that is how a stall turns into a validation error storm (audit A02).
            throw new IllegalStateException("This VulkanContext is unusable: a Vulkan submission failed, "
                    + "the device was lost, or a fence wait timed out; further GPU work is disabled "
                    + "(submitWithSemaphores timeouts=" + submitTimeouts + ")");
        }
    }

    private static void requireLoader() {
        int loaderVersion;
        try {
            loaderVersion = VK.getInstanceVersionSupported();
        } catch (RuntimeException | LinkageError error) {
            throw new IllegalStateException("The LWJGL Vulkan bindings or the Vulkan loader are unavailable: "
                    + describe(error), error);
        }
        if (loaderVersion < org.lwjgl.vulkan.VK13.VK_API_VERSION_1_3) {
            throw new IllegalStateException("The Vulkan loader supports " + versionString(loaderVersion)
                    + ", but Facet requires 1.3 or newer.");
        }
    }

    /**
     * Reports that there is no OpenGL device identity.
     * <p>
     * The identity existed for one reason - to pick the Vulkan device that is the <em>same</em> device, so that textures
     * could be shared between the two APIs - and there is no GL surface to share with: the window is GLFW_NO_API and
     * every GL query is answered by the stub, whose strings say "Facet" rather than a driver. Device selection
     * proceeds by requirements alone.
     */
    private static GlDeviceIdentity inspectOpenGl() {
        System.out.println("[Facet] starting without an OpenGL device identity: no device matching, no interop");
        return null;
    }

    private static String versionString(int version) {
        return VK_VERSION_MAJOR(version) + "." + VK_VERSION_MINOR(version) + "." + VK_VERSION_PATCH(version);
    }

    private static String describe(Throwable error) {
        return error.getClass().getSimpleName() + ": " + String.valueOf(error.getMessage());
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " returned VkResult " + result);
        }
    }
}
