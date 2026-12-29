package org.soutalab.facet.vulkan;

import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

import java.nio.LongBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * One device's Vulkan pipeline cache: its on-disk persistence and the per-device registry of live caches,
 * split out of {@code VulkanContext} (#449). Behaviour is unchanged from the in-context original.
 */
final class VulkanPipelineCache {

    private long handle = VK_NULL_HANDLE;

    /**
     * The pipeline caches of every live device, keyed by device address.
     * <p>
     * Every pipeline used to be created with no cache: each first use of a state combination compiled from scratch, in
     * every session, on the frame that needed it. The cache is seeded from {@code facet/pipeline-cache.bin} under the
     * game directory and written back when the device is destroyed; the driver validates the header (vendor, device,
     * cache UUID) and ignores data from another device or driver version, so a stale file costs nothing.
     * <p>
     * A pipeline cache is a child object of the device that created it, so the registry is keyed by device: this used
     * to be a single static slot holding the most recently created context's cache, and the static pipeline creation
     * below paired it with whatever device the caller passed. With two contexts alive (the window backend beside a
     * world backend, or a second terrain backend, which gets its own device) one device's pipelines were created
     * through the other device's cache - a validation violation and undefined behaviour (BH10-06). Entries are
     * registered at creation and removed on every teardown path, so a destroyed or device-lost context's cache is
     * never served again, not even to a successor device that reuses the address.
     */
    /**
     * Primitive form of the registry above (perf seat 115 under #1822):
     * {@code cacheFor} runs on every graphics pipeline creation, and the boxed
     * {@code ConcurrentHashMap<Long, Long>} allocated a {@code Long} for the
     * device address on every probe and another for the handle on every hit.
     * The table holds one entry per live device, so a monitor-guarded
     * {@code Long2LongOpenHashMap} keeps the same answers with no boxing: an
     * absent device reads the map's default {@code 0}, which is exactly
     * {@code VK_NULL_HANDLE}, and the conditional unregister keeps its
     * remove-only-if-it-still-names-this-cache meaning under the same lock
     * (a registered {@code 0} handle is told from an absent entry by
     * {@code containsKey}, as the boxed form told it by a non-null value).
     * The lock is the table itself; no caller holds it across a call back in.
     * <p>
     * The monitor on every lookup was the regression in that seat (all-seats
     * audit, seat 115: 0.290x against the old lock-free
     * {@code ConcurrentHashMap} get, with normally exactly one live device),
     * so the most recently registered device also sits in a volatile slot in
     * front of the table: one immutable {device, handle} pair, replaced
     * whole under the lock by register and cleared under the same lock by an
     * unregister or drop that removes that device's entry. {@code cacheFor}
     * reads the slot once - a hit needs no monitor, and the pair can never
     * tear, so a device is never handed another device's cache. A miss
     * (another device, or no slot) falls through to the table under the
     * lock, exactly as before, and never writes the slot, so rotating
     * devices pay no volatile write per lookup. A lookup racing a teardown
     * linearizes at its slot read, the same answer the locked table gave a
     * lookup that won the lock first; once unregister/drop returns, the
     * slot no longer names the removed device, so a successor device that
     * reuses the address is never served the dead cache.
     */
    private static final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap CACHES_BY_DEVICE =
            new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();

    /** The last registered {deviceAddress, cacheHandle} pair, or null. Written only under the table lock. */
    private static volatile long[] lastRegistered;

    static void register(long deviceAddress, long cacheHandle) {
        synchronized (CACHES_BY_DEVICE) {
            CACHES_BY_DEVICE.put(deviceAddress, cacheHandle);
            lastRegistered = new long[] {deviceAddress, cacheHandle};
        }
    }

    /** The pipeline cache created on {@code deviceAddress}, or {@code VK_NULL_HANDLE} if it has none. */
    static long cacheFor(long deviceAddress) {
        long[] last = lastRegistered;
        if (last != null && last[0] == deviceAddress) {
            return last[1];
        }
        synchronized (CACHES_BY_DEVICE) {
            return CACHES_BY_DEVICE.get(deviceAddress);
        }
    }

    /** Removes the entry for {@code deviceAddress} if it still names {@code cacheHandle}. */
    static void unregister(long deviceAddress, long cacheHandle) {
        synchronized (CACHES_BY_DEVICE) {
            if (CACHES_BY_DEVICE.containsKey(deviceAddress)
                    && CACHES_BY_DEVICE.get(deviceAddress) == cacheHandle) {
                CACHES_BY_DEVICE.remove(deviceAddress);
                long[] last = lastRegistered;
                if (last != null && last[0] == deviceAddress) {
                    lastRegistered = null;
                }
            }
        }
    }

    /** Removes whatever entry {@code deviceAddress} has; for teardown paths that must not serve the device again. */
    static void drop(long deviceAddress) {
        synchronized (CACHES_BY_DEVICE) {
            CACHES_BY_DEVICE.remove(deviceAddress);
            long[] last = lastRegistered;
            if (last != null && last[0] == deviceAddress) {
                lastRegistered = null;
            }
        }
    }

    private static final java.nio.file.Path PIPELINE_CACHE_FILE = resolvePipelineCacheFile();

    private static java.nio.file.Path resolvePipelineCacheFile() {
        String configured = org.soutalab.facet.core.FacetDebugFlags.probeString("facet.vulkan.pipelineCacheFile");
        return configured != null ? java.nio.file.Paths.get(configured)
                : java.nio.file.Paths.get(System.getProperty("user.dir"), "facet", "pipeline-cache.bin");
    }

    private static java.nio.file.Path pipelineCacheFile() {
        return PIPELINE_CACHE_FILE;
    }

    void create(org.lwjgl.vulkan.VkDevice device, boolean disabled) {
        if (disabled) {
            return;
        }
        byte[] seed = null;
        try {
            java.nio.file.Path file = pipelineCacheFile();
            if (java.nio.file.Files.isRegularFile(file)) {
                seed = java.nio.file.Files.readAllBytes(file);
            }
        } catch (java.io.IOException | RuntimeException error) {
            System.out.println("[Facet] FACET_PIPELINE_CACHE unreadable, starting empty: " + error);
        }
        java.nio.ByteBuffer initial = seed == null || seed.length == 0 ? null : MemoryUtil.memAlloc(seed.length);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (initial != null) {
                initial.put(seed).flip();
            }
            org.lwjgl.vulkan.VkPipelineCacheCreateInfo info = org.lwjgl.vulkan.VkPipelineCacheCreateInfo.calloc(stack)
                    .sType$Default().pInitialData(initial);
            LongBuffer handle = stack.mallocLong(1);
            int result = org.lwjgl.vulkan.VK10.vkCreatePipelineCache(device, info, null, handle);
            if (result != VK_SUCCESS && initial != null) {
                // A rejected seed is not a reason to have no cache at all.
                info.pInitialData(null);
                result = org.lwjgl.vulkan.VK10.vkCreatePipelineCache(device, info, null, handle);
            }
            if (result == VK_SUCCESS) {
                this.handle = handle.get(0);
                register(device.address(), this.handle);
                System.out.println("[Facet] FACET_PIPELINE_CACHE created seedBytes=" + (seed == null ? 0 : seed.length));
            }
        } finally {
            if (initial != null) {
                MemoryUtil.memFree(initial);
            }
        }
    }

    /** Writes the cache back (atomically) and destroys it; called before the device is destroyed. */
    void saveAndDestroy(org.lwjgl.vulkan.VkDevice device) {
        if (this.handle == VK_NULL_HANDLE) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.PointerBuffer size = stack.mallocPointer(1);
            if (org.lwjgl.vulkan.VK10.vkGetPipelineCacheData(device, this.handle, size, null) == VK_SUCCESS
                    && size.get(0) > 0) {
                java.nio.ByteBuffer data = MemoryUtil.memAlloc((int) size.get(0));
                try {
                    if (org.lwjgl.vulkan.VK10.vkGetPipelineCacheData(device, this.handle, size, data)
                            == VK_SUCCESS) {
                        byte[] bytes = new byte[(int) size.get(0)];
                        data.get(bytes);
                        java.nio.file.Path file = pipelineCacheFile();
                        java.nio.file.Files.createDirectories(file.getParent());
                        java.nio.file.Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
                        java.nio.file.Files.write(temporary, bytes);
                        java.nio.file.Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                                java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                    }
                } finally {
                    MemoryUtil.memFree(data);
                }
            }
        } catch (java.io.IOException | RuntimeException error) {
            System.out.println("[Facet] FACET_PIPELINE_CACHE not saved: " + error);
        } finally {
            org.lwjgl.vulkan.VK10.vkDestroyPipelineCache(device, this.handle, null);
            unregister(device.address(), this.handle);
            this.handle = VK_NULL_HANDLE;
        }
    }

}
