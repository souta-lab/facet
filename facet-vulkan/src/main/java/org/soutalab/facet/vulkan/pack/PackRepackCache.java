/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkMemoryBarrier2;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.soutalab.facet.core.FacetDebugFlags;
import org.soutalab.facet.core.shader.PackVertexRepack;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.lwjgl.vulkan.VK13.*;

/**
 * Two-tier cache for repacked Lane 2 vertex buffers:
 * <ol>
 *   <li><b>Intra-frame cache</b>: deduplicates identical captured draws within the same frame
 *       (for example vanilla fancy clouds' two-pass depth+color submission, or shadow-to-main
 *       shared geometry) by pointing directly at the already-staged {@code (buffer, offset)}
 *       span with zero repack work and zero extra staging bytes.</li>
 *   <li><b>Cross-frame persistent GPU cache</b>: retains repacked vertex bytes in dedicated
 *       persistent {@link PackGpuBuffer} entries (LRU-bounded, retired with {@code framesInFlight}
 *       delay) for draws whose captured vertex stream repeats unchanged across frames (sky dome,
 *       stars, sun/moon, static clouds, static TESRs).</li>
 * </ol>
 *
 * <p>Equality is always verified with full byte-level {@link Arrays#equals(byte[], byte[])}
 * after a fast O(1) sampled 64-bit hash lookup so a hash collision can never return stale
 * geometry, and dynamic streams miss in O(1) without scanning their full payload.
 */
final class PackRepackCache implements AutoCloseable {

    static final int DEFAULT_MIN_PERSISTENT_VERTICES = 16;
    static final long DEFAULT_MAX_PERSISTENT_BYTES = 16L * 1024L * 1024L;
    static final int DEFAULT_MAX_PERSISTENT_ENTRIES = 64;

    /**
     * Controls the cross-frame persistent tier of {@link PackRepackCache} for A/B attribution
     * of gbuffers GPU cost (q-0417 / q-0482).
     * <ul>
     *   <li>{@code host} (default): persistent {@code HOST_VISIBLE | HOST_COHERENT} vertex buffers (existing behavior).</li>
     *   <li>{@code off}: disables the persistent tier (intra-frame deduplication only).</li>
     *   <li>{@code device_local}: allocates persistent vertex buffers in {@code DEVICE_LOCAL} VRAM and uploads
     *       them via a deferred copy at the head of the next frame outside any render pass.</li>
     * </ul>
     */
    public static final String PERSISTENT_MODE_PROPERTY = "facet.pack.repackCachePersistent";

    enum PersistentMode {
        HOST_VISIBLE("host"),
        DISABLED("off"),
        DEVICE_LOCAL("device_local");

        private final String wireName;

        PersistentMode(String wireName) {
            this.wireName = wireName;
        }

        String wireName() {
            return wireName;
        }

        static PersistentMode parse(String raw) {
            if (raw == null) {
                return HOST_VISIBLE;
            }
            String norm = raw.trim().toLowerCase(Locale.ROOT);
            if (norm.isEmpty()) {
                return HOST_VISIBLE;
            }
            return switch (norm) {
                case "off", "false", "none", "disabled", "disable", "intra", "intra_only", "intra-only" -> DISABLED;
                case "device_local", "device-local", "devicelocal", "device", "vram" -> DEVICE_LOCAL;
                default -> HOST_VISIBLE;
            };
        }
    }

    static PersistentMode resolvePersistentMode() {
        String direct = System.getProperty(PERSISTENT_MODE_PROPERTY);
        if (direct != null && !direct.isEmpty()) {
            return PersistentMode.parse(direct);
        }
        return PersistentMode.parse(FacetDebugFlags.probeString(PERSISTENT_MODE_PROPERTY));
    }

    static String formatModeLine(PersistentMode mode) {
        return "[Facet] FACET_PACK_REPACK_CACHE_MODE mode=" + mode.wireName();
    }

    record Hit(long buffer, long offset, int vertexCount, boolean persistent) {
    }

    /**
     * Fast-hash lookup key. Equality verifies exact byte identity so hash collisions
     * never alias different vertex streams.
     */
    static final class CacheKey {
        final int fastHash;
        final int byteLength;
        final int formatId;
        final int drawMode;
        final int entityId;
        final int attrHash;
        final List<PackVertexRepack.Attribute> attributes;
        final float[] constColor;
        final float[] constTex;
        final float[] constLightmap;
        final byte[] sourceBytes;

        CacheKey(byte[] sourceBytes, int formatId, int drawMode, int entityId,
                 PackVertexRepack.DrawConstants constants,
                 List<PackVertexRepack.Attribute> attributes, int attrHash) {
            this.sourceBytes = sourceBytes;
            this.byteLength = sourceBytes.length;
            this.formatId = formatId;
            this.drawMode = drawMode;
            this.entityId = entityId;
            this.attrHash = attrHash;
            this.attributes = attributes;
            this.constColor = constants != null ? constants.color() : null;
            this.constTex = constants != null ? constants.texCoord() : null;
            this.constLightmap = constants != null ? constants.lightmap() : null;
            this.fastHash = computeFastHash(sourceBytes, formatId, drawMode, entityId,
                    this.constColor, this.constTex, this.constLightmap, attrHash);
        }

        private CacheKey copyForPersistence() {
            return new CacheKey(
                    Arrays.copyOf(sourceBytes, sourceBytes.length),
                    formatId, drawMode, entityId,
                    new PackVertexRepack.DrawConstants(
                            constColor != null ? Arrays.copyOf(constColor, constColor.length) : null,
                            constTex != null ? Arrays.copyOf(constTex, constTex.length) : null,
                            constLightmap != null ? Arrays.copyOf(constLightmap, constLightmap.length) : null),
                    List.copyOf(attributes), attrHash);
        }

        @Override
        public int hashCode() {
            return fastHash;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(otherMatch(o))) {
                return false;
            }
            CacheKey other = (CacheKey) o;
            return Arrays.equals(this.sourceBytes, other.sourceBytes);
        }

        private boolean otherMatch(Object o) {
            if (!(o instanceof CacheKey other)) {
                return false;
            }
            return this.fastHash == other.fastHash
                    && this.byteLength == other.byteLength
                    && this.formatId == other.formatId
                    && this.drawMode == other.drawMode
                    && this.entityId == other.entityId
                    && this.attrHash == other.attrHash
                    && floatArrayEquals(this.constColor, other.constColor)
                    && floatArrayEquals(this.constTex, other.constTex)
                    && floatArrayEquals(this.constLightmap, other.constLightmap)
                    && this.attributes.equals(other.attributes);
        }
    }

    private static final class PersistentEntry {
        final PackGpuBuffer buffer;
        final int vertexCount;
        final long byteSize;

        PersistentEntry(PackGpuBuffer buffer, int vertexCount, long byteSize) {
            this.buffer = buffer;
            this.vertexCount = vertexCount;
            this.byteSize = byteSize;
        }
    }

    private record RetiredBuffer(PackGpuBuffer buffer, long retiredAtFrame) {
    }

    private record PendingUpload(CacheKey ownedKey, PackGpuBuffer staging,
                                 PackGpuBuffer deviceBuffer, int vertexCount, long byteSize) {
    }

    private final VkPhysicalDevice physicalDevice;
    private final VkDevice device;
    private final int framesInFlight;
    private final int minPersistentVertices;
    private final long maxPersistentBytes;
    private final int maxPersistentEntries;
    private final PersistentMode persistentMode;

    private final Map<CacheKey, Hit> intraFrame = new HashMap<>(64);
    private final LinkedHashMap<CacheKey, PersistentEntry> persistent =
            new LinkedHashMap<>(64, 0.75f, true);
    private final List<RetiredBuffer> retired = new ArrayList<>();
    private final List<PendingUpload> pendingUploads = new ArrayList<>();
    private final Set<CacheKey> pendingUploadKeys = new HashSet<>();
    private final Map<List<PackVertexRepack.Attribute>, Integer> attrHashCache =
            new java.util.IdentityHashMap<>();
    // Two-hit cross-frame admission filter: only hashes observed on the immediately preceding
    // frame are promoted to persistent GPU buffers, preventing per-frame allocations on
    // dynamic streams (such as moving clouds).
    private java.util.HashSet<Integer> prevFrameHashes = new java.util.HashSet<>(64);
    private java.util.HashSet<Integer> currFrameHashes = new java.util.HashSet<>(64);

    private long persistentBytes;
    private long frameSerial;

    // Telemetry counters
    private long intraFrameHits;
    private long persistentHits;
    private long misses;
    private long evictions;
    private long deviceLocalUploads;

    PackRepackCache(VkPhysicalDevice physicalDevice, VkDevice device, int framesInFlight) {
        this(physicalDevice, device, framesInFlight,
                DEFAULT_MIN_PERSISTENT_VERTICES, DEFAULT_MAX_PERSISTENT_BYTES,
                DEFAULT_MAX_PERSISTENT_ENTRIES, resolvePersistentMode());
    }

    PackRepackCache(VkPhysicalDevice physicalDevice, VkDevice device, int framesInFlight,
                    int minPersistentVertices, long maxPersistentBytes, int maxPersistentEntries) {
        this(physicalDevice, device, framesInFlight, minPersistentVertices, maxPersistentBytes,
                maxPersistentEntries, resolvePersistentMode());
    }

    PackRepackCache(VkPhysicalDevice physicalDevice, VkDevice device, int framesInFlight,
                    int minPersistentVertices, long maxPersistentBytes, int maxPersistentEntries,
                    PersistentMode persistentMode) {
        this.physicalDevice = physicalDevice;
        this.device = device;
        this.framesInFlight = Math.max(1, framesInFlight);
        this.minPersistentVertices = minPersistentVertices;
        this.maxPersistentBytes = maxPersistentBytes;
        this.maxPersistentEntries = maxPersistentEntries;
        this.persistentMode = persistentMode != null ? persistentMode : PersistentMode.HOST_VISIBLE;
        if (this.persistentMode != PersistentMode.HOST_VISIBLE) {
            System.out.println(formatModeLine(this.persistentMode));
        }
    }

    void beginFrame() {
        frameSerial++;
        intraFrame.clear();
        java.util.HashSet<Integer> tmp = prevFrameHashes;
        prevFrameHashes = currFrameHashes;
        tmp.clear();
        currFrameHashes = tmp;
        retired.removeIf(r -> {
            if (frameSerial - r.retiredAtFrame() > framesInFlight) {
                r.buffer().close();
                return true;
            }
            return false;
        });
    }

    CacheKey buildKey(byte[] sourceBytes, int formatId, int drawMode, int entityId,
                      PackVertexRepack.DrawConstants constants,
                      List<PackVertexRepack.Attribute> attributes) {
        Integer cachedHash = attrHashCache.get(attributes);
        int attrHash;
        if (cachedHash != null) {
            attrHash = cachedHash;
        } else {
            attrHash = attributes.hashCode();
            attrHashCache.put(attributes, attrHash);
        }
        return new CacheKey(sourceBytes, formatId, drawMode, entityId, constants, attributes, attrHash);
    }

    Hit lookup(CacheKey key) {
        Hit intra = intraFrame.get(key);
        if (intra != null) {
            intraFrameHits++;
            return intra;
        }
        if (persistentMode != PersistentMode.DISABLED) {
            PersistentEntry entry = persistent.get(key);
            if (entry != null) {
                persistentHits++;
                Hit hit = new Hit(entry.buffer.bufferHandle(), 0L, entry.vertexCount, true);
                intraFrame.put(key, hit);
                return hit;
            }
        }
        misses++;
        return null;
    }

    void recordIntraFrame(CacheKey key, long buffer, long offset, int vertexCount) {
        intraFrame.put(key, new Hit(buffer, offset, vertexCount, false));
    }

    /**
     * Attempts to allocate a persistent GPU buffer for a newly repacked draw so subsequent
     * frames can bind it directly. Returns the allocated buffer's mapped segment (and records
     * the entry in both caches) when eligible, or null when the caller should use the
     * per-frame staging chain instead.
     */
    Hit storePersistentIfAdmitted(CacheKey key, int expandedVertexCount, long byteSize,
                                  MemorySegment repackedSource) {
        if (persistentMode == PersistentMode.DISABLED) {
            return null;
        }
        boolean admitted = prevFrameHashes.contains(key.fastHash);
        currFrameHashes.add(key.fastHash);
        if (!admitted) {
            return null;
        }
        return storePersistent(key, expandedVertexCount, byteSize, repackedSource);
    }

    Hit storePersistent(CacheKey key, int expandedVertexCount, long byteSize,
                        MemorySegment repackedSource) {
        if (persistentMode == PersistentMode.DISABLED
                || physicalDevice == null || device == null
                || expandedVertexCount < minPersistentVertices
                || byteSize <= 0L
                || byteSize > maxPersistentBytes / 2L) {
            return null;
        }
        if (persistentMode == PersistentMode.DEVICE_LOCAL) {
            if (pendingUploadKeys.contains(key)) {
                return null;
            }
            PackGpuBuffer staging = new PackGpuBuffer(physicalDevice, device,
                    byteSize, PackGpuBuffer.USAGE_TRANSFER_SRC);
            MemorySegment.copy(repackedSource, 0L, staging.mapped(), 0L, byteSize);
            PackGpuBuffer deviceBuf = PackGpuBuffer.deviceLocal(physicalDevice, device,
                    byteSize, PackGpuBuffer.USAGE_VERTEX);
            CacheKey ownedKey = key.copyForPersistence();
            pendingUploads.add(new PendingUpload(ownedKey, staging, deviceBuf, expandedVertexCount, byteSize));
            pendingUploadKeys.add(ownedKey);
            // Caller uses the current frame's staged span for this frame; the DEVICE_LOCAL
            // buffer becomes visible in persistent at the head of the next frame after copy.
            return null;
        }
        evictToFit(byteSize);
        PackGpuBuffer gpuBuffer = new PackGpuBuffer(physicalDevice, device,
                byteSize, PackGpuBuffer.USAGE_VERTEX);
        MemorySegment.copy(repackedSource, 0L, gpuBuffer.mapped(), 0L, byteSize);
        CacheKey ownedKey = key.copyForPersistence();
        PersistentEntry entry = new PersistentEntry(gpuBuffer, expandedVertexCount, byteSize);
        PersistentEntry prev = persistent.put(ownedKey, entry);
        if (prev != null) {
            persistentBytes -= prev.byteSize;
            retired.add(new RetiredBuffer(prev.buffer, frameSerial));
        }
        persistentBytes += byteSize;
        Hit hit = new Hit(gpuBuffer.bufferHandle(), 0L, expandedVertexCount, true);
        intraFrame.put(ownedKey, hit);
        return hit;
    }

    /**
     * Flushes deferred {@code DEVICE_LOCAL} persistent buffer uploads outside any render pass,
     * followed by a single {@code COPY -> VERTEX_ATTRIBUTE_INPUT} barrier. No-op in the default
     * {@link PersistentMode#HOST_VISIBLE} and {@link PersistentMode#DISABLED} modes.
     */
    void flushPendingUploads(VkCommandBuffer cmd) {
        if (pendingUploads.isEmpty()) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack);
            for (int i = 0; i < pendingUploads.size(); i++) {
                PendingUpload u = pendingUploads.get(i);
                region.get(0).srcOffset(0L).dstOffset(0L).size(u.byteSize());
                vkCmdCopyBuffer(cmd, u.staging().bufferHandle(), u.deviceBuffer().bufferHandle(), region);
                retired.add(new RetiredBuffer(u.staging(), frameSerial));
                evictToFit(u.byteSize());
                PersistentEntry entry = new PersistentEntry(u.deviceBuffer(), u.vertexCount(), u.byteSize());
                PersistentEntry prev = persistent.put(u.ownedKey(), entry);
                if (prev != null) {
                    persistentBytes -= prev.byteSize;
                    retired.add(new RetiredBuffer(prev.buffer, frameSerial));
                }
                persistentBytes += u.byteSize();
                deviceLocalUploads++;
            }
            VkMemoryBarrier2.Buffer barrier = VkMemoryBarrier2.calloc(1, stack);
            barrier.get(0)
                    .sType$Default()
                    .srcStageMask(VK_PIPELINE_STAGE_2_COPY_BIT)
                    .srcAccessMask(VK_ACCESS_2_TRANSFER_WRITE_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_2_VERTEX_ATTRIBUTE_INPUT_BIT)
                    .dstAccessMask(VK_ACCESS_2_VERTEX_ATTRIBUTE_READ_BIT);
            VkDependencyInfo dep = VkDependencyInfo.calloc(stack)
                    .sType$Default()
                    .pMemoryBarriers(barrier);
            vkCmdPipelineBarrier2(cmd, dep);
            org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
        } finally {
            pendingUploads.clear();
            pendingUploadKeys.clear();
        }
    }

    private void evictToFit(long neededBytes) {
        var it = persistent.entrySet().iterator();
        while (it.hasNext()
                && (persistentBytes + neededBytes > maxPersistentBytes
                || persistent.size() >= maxPersistentEntries)) {
            var oldest = it.next();
            it.remove();
            persistentBytes -= oldest.getValue().byteSize;
            retired.add(new RetiredBuffer(oldest.getValue().buffer, frameSerial));
            evictions++;
        }
    }

    long intraFrameHits() {
        return intraFrameHits;
    }

    long persistentHits() {
        return persistentHits;
    }

    long misses() {
        return misses;
    }

    long evictions() {
        return evictions;
    }

    PersistentMode persistentMode() {
        return persistentMode;
    }

    long deviceLocalUploads() {
        return deviceLocalUploads;
    }

    int pendingUploadCount() {
        return pendingUploads.size();
    }

    @Override
    public void close() {
        intraFrame.clear();
        for (PendingUpload u : pendingUploads) {
            u.staging().close();
            u.deviceBuffer().close();
        }
        pendingUploads.clear();
        pendingUploadKeys.clear();
        for (PersistentEntry entry : persistent.values()) {
            entry.buffer.close();
        }
        persistent.clear();
        persistentBytes = 0L;
        for (RetiredBuffer r : retired) {
            r.buffer().close();
        }
        retired.clear();
    }

    /**
     * Fast O(1) sampled 64-bit-folded hash over head, middle, and tail of {@code bytes}
     * plus metadata. Full byte equality is still checked in {@link CacheKey#equals(Object)}.
     */
    static int computeFastHash(byte[] bytes, int formatId, int drawMode, int entityId,
                               float[] constColor, float[] constTex, float[] constLightmap,
                               int attrHash) {
        long h = 0x9E3779B97F4A7C15L;
        h = mix(h ^ bytes.length);
        h = mix(h ^ ((long) formatId << 32) ^ (drawMode & 0xFFFFFFFFL));
        h = mix(h ^ ((long) entityId << 32) ^ (attrHash & 0xFFFFFFFFL));
        h = mixFloats(h, constColor);
        h = mixFloats(h, constTex);
        h = mixFloats(h, constLightmap);
        int len = bytes.length;
        if (len > 0) {
            // Sample up to 64 bytes at start, 32 bytes at mid, and 32 bytes at end.
            h = hashSlice(h, bytes, 0, Math.min(len, 64));
            if (len > 96) {
                int mid = (len >>> 1) - 16;
                h = hashSlice(h, bytes, mid, 32);
                h = hashSlice(h, bytes, len - 32, 32);
            } else if (len > 64) {
                h = hashSlice(h, bytes, 64, len - 64);
            }
        }
        return (int) (h ^ (h >>> 32));
    }

    private static long hashSlice(long h, byte[] b, int off, int count) {
        int end = off + count;
        int i = off;
        while (i + 8 <= end) {
            long word = ((long) b[i] & 0xFFL)
                    | (((long) b[i + 1] & 0xFFL) << 8)
                    | (((long) b[i + 2] & 0xFFL) << 16)
                    | (((long) b[i + 3] & 0xFFL) << 24)
                    | (((long) b[i + 4] & 0xFFL) << 32)
                    | (((long) b[i + 5] & 0xFFL) << 40)
                    | (((long) b[i + 6] & 0xFFL) << 48)
                    | (((long) b[i + 7] & 0xFFL) << 56);
            h = mix(h ^ word);
            i += 8;
        }
        while (i < end) {
            h = mix(h ^ ((long) b[i] & 0xFFL));
            i++;
        }
        return h;
    }

    private static long mixFloats(long h, float[] arr) {
        if (arr == null) {
            return mix(h ^ 0x55AA55AAL);
        }
        h = mix(h ^ arr.length);
        for (float f : arr) {
            h = mix(h ^ (Float.floatToRawIntBits(f) & 0xFFFFFFFFL));
        }
        return h;
    }

    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static boolean floatArrayEquals(float[] a, float[] b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null || a.length != b.length) {
            return false;
        }
        for (int i = 0; i < a.length; i++) {
            if (Float.floatToRawIntBits(a[i]) != Float.floatToRawIntBits(b[i])) {
                return false;
            }
        }
        return true;
    }
}
