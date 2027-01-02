package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VkDevice;
import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.core.geometry.PackedAxisQuad;
import org.soutalab.facet.core.geometry.SectionDesc;
import org.soutalab.facet.core.shader.TerrainVertexRequirements;
import org.soutalab.facet.vulkan.TestInstances;
import org.soutalab.facet.vulkan.VulkanBuffer;
import org.soutalab.facet.vulkan.VulkanContext;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Perf contract for the terrain upload write seats: every upload configured and cleared reusable
 * store-owned writer/IO objects instead of allocating a fresh {@code LegacyUploadIO},
 * {@code StagedUploadIO}, or anonymous layer/light writer per call, and the face-bucketing
 * counting sort reuses two store-owned {@code int[6]} scratch arrays reset per use.
 * <p>
 * The object and raw paths run device-free over {@link HostSlabSpace}; the staged path runs
 * against a fake {@link DeviceLocalSlabSpace}/{@link VulkanContext} pair whose
 * {@code uploadFromBuffer} records the copy plan, so the recorded copies can be replayed into
 * host byte arrays and compared byte-for-byte with the legacy path. The staged write seats are
 * device-bound in production, hence the structural pin that the store constructs one seat per
 * path and clears every carrier/chunk reference in a finally block.
 */
class TerrainSectionStoreUploadIOReuseTest {

    private static final String STORE_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainSectionStore.java";
    private static final TerrainVertexRequirements ALL_COLUMNS =
            new TerrainVertexRequirements(true, false, false, true, true);

    private static TerrainSectionStore newStore() {
        TerrainSectionStore store = new TerrainSectionStore(
                new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 16));
        store.setRequirements(ALL_COLUMNS, 0L);
        return store;
    }

    private static PackedAxisQuad axisQuad(int seed) {
        return PackedAxisQuad.of(seed % 18, (seed * 3) % 18, (seed * 7) % 18, seed % 3,
                seed % 2 == 0, 1 + seed % 8, 1 + (seed * 5) % 8, 100 + seed,
                seed % 256, (seed * 11) % 256, seed % 16, (seed * 3) % 16, (seed * 37) % 256,
                (seed * 13) % 256, (seed * 17) % 256, (seed * 19) % 256, seed % 2);
    }

    private static GeneralQuad generalQuad(int seed) {
        float[] positions = new float[12];
        for (int i = 0; i < 12; i++) {
            positions[i] = seed * 0.5f + i * 0.25f;
        }
        int[] uv = {GeneralQuad.packUv(0.0f, 0.0f), GeneralQuad.packUv(0.5f, 0.25f),
                GeneralQuad.packUv(1.0f, 1.0f), GeneralQuad.packUv(0.75f, 0.5f)};
        return new GeneralQuad(positions, 7 + seed, 0x1234 + seed,
                GeneralQuad.packNormal(0.0f, 1.0f, 0.0f), seed % 4, uv);
    }

    private static SectionGeometry richGeometry(int seed) {
        int[] axisCounts = {4, 2, 2};
        int[] generalCounts = {2, 1, 1};
        List<List<PackedAxisQuad>> axis = new ArrayList<>();
        List<List<GeneralQuad>> general = new ArrayList<>();
        for (int layer = 0; layer < TerrainSectionStore.LAYER_COUNT; layer++) {
            List<PackedAxisQuad> layerAxis = new ArrayList<>();
            for (int i = 0; i < axisCounts[layer]; i++) {
                layerAxis.add(axisQuad(seed + layer * 7 + i));
            }
            axis.add(layerAxis);
            List<GeneralQuad> layerGeneral = new ArrayList<>();
            for (int i = 0; i < generalCounts[layer]; i++) {
                layerGeneral.add(generalQuad(seed + layer * 5 + i));
            }
            general.add(layerGeneral);
        }
        int total = 4 + 2 + 2 + 2 + 1 + 1;
        short[] ids = new short[total];
        for (int i = 0; i < total; i++) {
            ids[i] = (short) (10 + i);
        }
        int[] light = new int[total * 2];
        for (int i = 0; i < light.length; i++) {
            light[i] = 1000 + i * 7;
        }
        float[] mid = new float[total * 2];
        for (int i = 0; i < mid.length; i++) {
            mid[i] = 0.05f * i;
        }
        int[] midBlock = new int[total * 4];
        for (int i = 0; i < midBlock.length; i++) {
            midBlock[i] = 500 + i * 3;
        }
        return new SectionGeometry(axis.get(0), axis.get(1), axis.get(2),
                general.get(0), general.get(1), general.get(2), ids, light, mid, midBlock);
    }

    private static SectionGeometryRaw rawOf(SectionGeometry geometry) {
        return rawOf(geometry, null);
    }

    private static SectionGeometryRaw rawOf(SectionGeometry geometry, int[] preparedFaceCounts) {
        int layers = TerrainSectionStore.LAYER_COUNT;
        int[][] axisWords = new int[layers][];
        int[] axisCounts = new int[layers];
        short[][] axisAux = new short[layers][];
        float[][] generalPositions = new float[layers][];
        int[][] generalMeta = new int[layers][];
        int[] generalCounts = new int[layers];
        short[][] generalAux = new short[layers][];
        short[] ids = geometry.mcEntityIds();
        int axisIdCursor = 0;
        int generalIdCursor = geometry.axisQuadCount();
        for (int layer = 0; layer < layers; layer++) {
            List<PackedAxisQuad> axis = geometry.axisLayer(layer);
            axisCounts[layer] = axis.size();
            int[] words = new int[axis.size() * 4];
            for (int i = 0; i < axis.size(); i++) {
                PackedAxisQuad quad = axis.get(i);
                words[i * 4] = quad.word0();
                words[i * 4 + 1] = quad.word1();
                words[i * 4 + 2] = quad.word2();
                words[i * 4 + 3] = quad.word3();
            }
            axisWords[layer] = words;
            short[] aux = new short[axis.size()];
            System.arraycopy(ids, axisIdCursor, aux, 0, axis.size());
            axisIdCursor += axis.size();
            axisAux[layer] = aux;

            List<GeneralQuad> quads = geometry.generalLayer(layer);
            generalCounts[layer] = quads.size();
            float[] positions = new float[quads.size() * 12];
            int[] meta = new int[quads.size() * 9];
            short[] gAux = new short[quads.size()];
            for (int i = 0; i < quads.size(); i++) {
                GeneralQuad quad = quads.get(i);
                System.arraycopy(quad.positions(), 0, positions, i * 12, 12);
                meta[i * 9] = quad.textureIndex();
                meta[i * 9 + 1] = quad.lightWord();
                meta[i * 9 + 2] = quad.normalPacked();
                meta[i * 9 + 3] = quad.flags();
                System.arraycopy(quad.uvPacked(), 0, meta, i * 9 + 4, 4);
                meta[i * 9 + 8] = quad.shade() | (quad.alpha() << 8);
            }
            generalPositions[layer] = positions;
            generalMeta[layer] = meta;
            System.arraycopy(ids, generalIdCursor, gAux, 0, quads.size());
            generalIdCursor += quads.size();
            generalAux[layer] = gAux;
        }
        int[] column = geometry.cornerLight();
        int[][] axisLight = new int[layers][];
        int[][] generalLight = new int[layers][];
        int lightCursor = 0;
        for (int layer = 0; layer < layers; layer++) {
            axisLight[layer] = Arrays.copyOfRange(column, lightCursor,
                    lightCursor + axisCounts[layer] * 2);
            lightCursor += axisCounts[layer] * 2;
        }
        for (int layer = 0; layer < layers; layer++) {
            generalLight[layer] = Arrays.copyOfRange(column, lightCursor,
                    lightCursor + generalCounts[layer] * 2);
            lightCursor += generalCounts[layer] * 2;
        }
        float[] midColumn = geometry.midTexCoords();
        float[][] axisMid = new float[layers][];
        float[][] generalMid = new float[layers][];
        int midCursor = 0;
        for (int layer = 0; layer < layers; layer++) {
            axisMid[layer] = Arrays.copyOfRange(midColumn, midCursor,
                    midCursor + axisCounts[layer] * 2);
            midCursor += axisCounts[layer] * 2;
        }
        for (int layer = 0; layer < layers; layer++) {
            generalMid[layer] = Arrays.copyOfRange(midColumn, midCursor,
                    midCursor + generalCounts[layer] * 2);
            midCursor += generalCounts[layer] * 2;
        }
        int[] midBlockColumn = geometry.midBlock();
        int[][] axisMidBlock = new int[layers][];
        int[][] generalMidBlock = new int[layers][];
        int midBlockCursor = 0;
        for (int layer = 0; layer < layers; layer++) {
            axisMidBlock[layer] = Arrays.copyOfRange(midBlockColumn, midBlockCursor,
                    midBlockCursor + axisCounts[layer] * 4);
            midBlockCursor += axisCounts[layer] * 4;
        }
        for (int layer = 0; layer < layers; layer++) {
            generalMidBlock[layer] = Arrays.copyOfRange(midBlockColumn, midBlockCursor,
                    midBlockCursor + generalCounts[layer] * 4);
            midBlockCursor += generalCounts[layer] * 4;
        }
        return new SectionGeometryRaw(axisWords, axisCounts, axisAux, true,
                generalPositions, generalMeta, generalCounts, axisLight, generalLight,
                axisMid, generalMid, true, generalAux, axisMidBlock, generalMidBlock, true,
                null, null, preparedFaceCounts, 0, null);
    }

    private static int faceOf(PackedAxisQuad quad) {
        int word0 = quad.word0();
        int axis = (word0 >>> 18) & 3;
        int neg = (word0 >>> 20) & 1;
        return Math.min(5, axis * 2 + neg);
    }

    private static int[] bucketOrder(List<PackedAxisQuad> quads) {
        List<List<Integer>> buckets = new ArrayList<>(6);
        for (int i = 0; i < 6; i++) {
            buckets.add(new ArrayList<>());
        }
        for (int i = 0; i < quads.size(); i++) {
            buckets.get(faceOf(quads.get(i))).add(i);
        }
        int[] order = new int[quads.size()];
        int cursor = 0;
        for (List<Integer> bucket : buckets) {
            for (int index : bucket) {
                order[cursor++] = index;
            }
        }
        return order;
    }

    /**
     * The geometry a raw carrier must hold to match the object path's face-bucketed output:
     * solid and cutout axis quads are stably sorted by face, and every per-axis-quad column
     * (ids, corner light, mid-texcoord, mid-block) is permuted in lockstep with them.
     */
    private static SectionGeometry bucketedGeometry(SectionGeometry geometry) {
        List<List<PackedAxisQuad>> reorderedAxis = new ArrayList<>();
        short[] ids = geometry.mcEntityIds().clone();
        int[] light = geometry.cornerLight().clone();
        float[] mid = geometry.midTexCoords().clone();
        int[] midBlock = geometry.midBlock().clone();
        int axisStart = 0;
        for (int layer = 0; layer < TerrainSectionStore.LAYER_TRANSLUCENT; layer++) {
            List<PackedAxisQuad> source = geometry.axisLayer(layer);
            int[] order = bucketOrder(source);
            List<PackedAxisQuad> sorted = new ArrayList<>(source.size());
            for (int index : order) {
                sorted.add(source.get(index));
            }
            reorderedAxis.add(sorted);
            short[] idsCopy = ids.clone();
            int[] lightCopy = light.clone();
            float[] midCopy = mid.clone();
            int[] midBlockCopy = midBlock.clone();
            for (int dst = 0; dst < order.length; dst++) {
                int src = order[dst];
                ids[axisStart + dst] = idsCopy[axisStart + src];
                for (int word = 0; word < 2; word++) {
                    light[(axisStart + dst) * 2 + word] = lightCopy[(axisStart + src) * 2 + word];
                }
                if (mid.length >= (axisStart + order.length) * 2) {
                    for (int word = 0; word < 2; word++) {
                        mid[(axisStart + dst) * 2 + word] = midCopy[(axisStart + src) * 2 + word];
                    }
                }
                if (midBlock.length >= (axisStart + order.length) * 4) {
                    for (int word = 0; word < 4; word++) {
                        midBlock[(axisStart + dst) * 4 + word] =
                                midBlockCopy[(axisStart + src) * 4 + word];
                    }
                }
            }
            axisStart += source.size();
        }
        return new SectionGeometry(reorderedAxis.get(0), reorderedAxis.get(1),
                geometry.axisLayer(TerrainSectionStore.LAYER_TRANSLUCENT),
                geometry.generalLayer(0), geometry.generalLayer(1), geometry.generalLayer(2),
                ids, light, mid, midBlock);
    }

    private static int[][] packedGeneralWords(SectionGeometryRaw raw) {
        int layers = TerrainSectionStore.LAYER_COUNT;
        if (raw.generalWords() != null) {
            return raw.generalWords();
        }
        int[][] words = new int[layers][];
        for (int layer = 0; layer < layers; layer++) {
            int count = raw.generalCounts()[layer];
            int[] layerWords = new int[count * GeneralQuad.WORD_COUNT];
            float[] positions = raw.generalPositions()[layer];
            int[] meta = raw.generalMeta()[layer];
            for (int quad = 0; quad < count; quad++) {
                int base = quad * GeneralQuad.WORD_COUNT;
                for (int i = 0; i < 12; i++) {
                    layerWords[base + i] = Float.floatToRawIntBits(positions[quad * 12 + i]);
                }
                System.arraycopy(meta, quad * 9, layerWords, base + 12, 9);
            }
            words[layer] = layerWords;
        }
        return words;
    }

    private static StagedSectionUpload stageInto(SectionGeometryRaw raw, StagingChunk chunk,
                                                int[] preparedFaceCounts) {
        MemorySegment segment = chunk.segment();
        long base = chunk.offset();
        long cursor = 0L;
        long[] axisRunOffsets = new long[TerrainSectionStore.LAYER_COUNT];
        for (int layer = 0; layer < TerrainSectionStore.LAYER_COUNT; layer++) {
            axisRunOffsets[layer] = base + cursor;
            int count = raw.axisCounts()[layer];
            if (count > 0) {
                MemorySegment.copy(raw.axisWords()[layer], 0, segment, ValueLayout.JAVA_INT,
                        cursor, count * 4);
            }
            cursor += (long) count * PackedAxisQuad.BYTE_SIZE;
        }
        int[][] generalWords = packedGeneralWords(raw);
        long[] generalRunOffsets = new long[TerrainSectionStore.LAYER_COUNT];
        for (int layer = 0; layer < TerrainSectionStore.LAYER_COUNT; layer++) {
            generalRunOffsets[layer] = base + cursor;
            int count = raw.generalCounts()[layer];
            if (count > 0) {
                MemorySegment.copy(generalWords[layer], 0, segment, ValueLayout.JAVA_INT,
                        cursor, count * GeneralQuad.WORD_COUNT);
            }
            cursor += (long) count * GeneralQuad.BYTE_SIZE;
        }
        long[] lightRunOffsets = new long[TerrainSectionStore.LAYER_COUNT * 2];
        for (int run = 0; run < TerrainSectionStore.LAYER_COUNT * 2; run++) {
            lightRunOffsets[run] = base + cursor;
            boolean axis = run < TerrainSectionStore.LAYER_COUNT;
            int layer = axis ? run : run - TerrainSectionStore.LAYER_COUNT;
            int count = axis ? raw.axisCounts()[layer] : raw.generalCounts()[layer];
            int[] light = axis ? raw.axisLight()[layer] : raw.generalLight()[layer];
            if (count > 0) {
                MemorySegment.copy(light, 0, segment, ValueLayout.JAVA_INT, cursor, count * 2);
            }
            cursor += (long) count * 8L;
        }
        short[] auxIds = raw.concatenatedAux();
        long auxRunOffset = base + cursor;
        long auxPaddedLength = (auxIds.length * 2L + 3L) & ~3L;
        if (auxIds.length > 0) {
            MemorySegment.copy(auxIds, 0, segment, ValueLayout.JAVA_SHORT, cursor, auxIds.length);
        }
        for (long offset = auxIds.length * 2L; offset < auxPaddedLength; offset++) {
            segment.set(ValueLayout.JAVA_BYTE, cursor + offset, (byte) 0);
        }
        cursor += auxPaddedLength;
        float[] midValues = raw.midTexCoords();
        long midRunOffset = base + cursor;
        if (midValues.length > 0) {
            MemorySegment.copy(midValues, 0, segment, ValueLayout.JAVA_FLOAT, cursor, midValues.length);
        }
        cursor += midValues.length * 4L;
        int[] midBlockValues = raw.midBlockColumn();
        long midBlockRunOffset = base + cursor;
        if (midBlockValues.length > 0) {
            MemorySegment.copy(midBlockValues, 0, segment, ValueLayout.JAVA_INT, cursor, midBlockValues.length);
        }
        cursor += midBlockValues.length * 4L;
        TerrainSectionStore.TranslucentMeta translucentMeta = TerrainSectionStore.reducePackedTranslucent(
                raw.axisWords()[TerrainSectionStore.LAYER_TRANSLUCENT],
                raw.axisCounts()[TerrainSectionStore.LAYER_TRANSLUCENT],
                generalWords[TerrainSectionStore.LAYER_TRANSLUCENT],
                raw.generalCounts()[TerrainSectionStore.LAYER_TRANSLUCENT]);
        return new StagedSectionUpload(chunk, raw.axisCounts(), raw.generalCounts(),
                axisRunOffsets, generalRunOffsets, lightRunOffsets,
                auxRunOffset, auxPaddedLength, midRunOffset, midBlockRunOffset,
                auxIds, midValues, midBlockValues, translucentMeta,
                preparedFaceCounts, raw.sectionFlags(), -1L, 0);
    }

    private static byte[] rangeBytes(SlabSpace space, long offset, long bytes) {
        if (bytes == 0L) {
            return new byte[0];
        }
        return space.segment(offset, bytes).toArray(ValueLayout.JAVA_BYTE);
    }

    private static long auxAllocBytes(int quadCount) {
        long raw = quadCount * 2L;
        return (raw + 3L) & ~3L;
    }

    private static byte[][] columnBytes(TerrainSectionStore store, SectionDesc desc) {
        int quads = desc.totalQuadCount();
        return new byte[][]{
                rangeBytes(store.axisSpace(), desc.axisSlabOffset(),
                        (long) desc.axisQuadCount() * PackedAxisQuad.BYTE_SIZE),
                rangeBytes(store.generalSpace(), desc.generalSlabOffset(),
                        (long) desc.generalQuadCount() * GeneralQuad.BYTE_SIZE),
                rangeBytes(store.auxSpace(), (long) desc.lightDataBase() * 4L, (long) quads * 8L),
                desc.hasAuxiliaryColumn()
                        ? rangeBytes(store.auxSpace(), (long) desc.mcEntityBase() * 2L,
                        auxAllocBytes(quads))
                        : new byte[0],
                desc.hasMidTexCoordColumn()
                        ? rangeBytes(store.auxSpace(), (long) desc.midTexCoordBase() * 8L,
                        (long) quads * 8L)
                        : new byte[0],
                desc.hasMidBlockColumn()
                        ? rangeBytes(store.auxSpace(), (long) desc.midBlockBase() * 4L,
                        (long) quads * 16L)
                        : new byte[0]
        };
    }

    private static int[] faceCounts(TerrainSectionStore store, int x, int y, int z) {
        int slot = store.slotOf(x, y, z);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate((long) (slot + 1) * 12L * Integer.BYTES);
            store.writeSlotFaceCounts(slot, out);
            return out.asSlice((long) slot * 12L * Integer.BYTES, 12L * Integer.BYTES)
                    .toArray(ValueLayout.JAVA_INT);
        }
    }

    private static void assertColumnsEqual(TerrainSectionStore expectedStore, int ex, int ey, int ez,
                                           TerrainSectionStore actualStore, int ax, int ay, int az,
                                           String label) {
        SectionDesc expectedDesc = expectedStore.descriptor(ex, ey, ez);
        SectionDesc actualDesc = actualStore.descriptor(ax, ay, az);
        assertEquals(expectedDesc, actualDesc, label + " descriptor");
        assertArrayEquals(expectedStore.layerRanges(ex, ey, ez),
                actualStore.layerRanges(ax, ay, az), label + " layer ranges");
        assertArrayEquals(faceCounts(expectedStore, ex, ey, ez),
                faceCounts(actualStore, ax, ay, az), label + " face counts");
        assertArrayEquals(expectedStore.translucentCentroidsRef(ex, ey, ez),
                actualStore.translucentCentroidsRef(ax, ay, az), 0.0f, label + " centroids");
        byte[][] expectedColumns = columnBytes(expectedStore, expectedDesc);
        byte[][] actualColumns = columnBytes(actualStore, actualDesc);
        for (int i = 0; i < expectedColumns.length; i++) {
            assertArrayEquals(expectedColumns[i], actualColumns[i], label + " column " + i);
        }
    }

    private static Object field(Object target, String name) throws ReflectiveOperationException {
        Field field = findField(target.getClass(), name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static Object residentOf(TerrainSectionStore store, int x, int y, int z)
            throws ReflectiveOperationException {
        Long2ObjectOpenHashMap<?> sections =
                (Long2ObjectOpenHashMap<?>) field(store, "sections");
        return sections.get(TerrainSectionStore.sectionKey(x, y, z));
    }

    /**
     * Seeds the fake context's upload ring so a requirements-change materialization can
     * enqueue its {@code uploadToBuffer} copies without touching Vulkan: the ring memory is
     * a test arena segment and every slot starts free.
     */
    private static void seedUploadRing(VulkanContext context, long mappedAddress, long capacity)
            throws ReflectiveOperationException {
        setField(context, "uploadRingBuffer", 1L);
        setField(context, "uploadRingCapacity", capacity);
        setField(context, "uploadRingMapped", mappedAddress);
        boolean[] slotFree = new boolean[16];
        Arrays.fill(slotFree, true);
        setField(context, "uploadSlotFree", slotFree);
        setField(context, "uploadSlotCursor", new long[16]);
    }

    private static long longField(Object target, String name) throws ReflectiveOperationException {
        return ((Number) field(target, name)).longValue();
    }

    private static void setField(Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = findField(target.getClass(), name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // walk up to Object
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static void assertSeatCleared(Object seat, String... fields) throws ReflectiveOperationException {
        for (String name : fields) {
            assertNull(field(seat, name), name + " must be cleared after upload");
        }
    }

    private static void poison(int[] scratch, int value) {
        Arrays.fill(scratch, value);
    }

    private static VulkanContext fakeContext() throws ReflectiveOperationException {
        VulkanContext context = TestInstances.allocate(VulkanContext.class);
        setField(context, "device", TestInstances.allocate(VkDevice.class));
        setField(context, "commandPool", 1L);
        setField(context, "usable", true);
        setField(context, "pendingUploads", new ArrayList<>());
        setField(context, "pendingUploadPool", new ArrayDeque<>());
        setField(context, "uploadCopiesByKind", new long[2]);
        setField(context, "uploadBytesByKind", new long[2]);
        return context;
    }

    private static VulkanBuffer fakeBuffer(long handle, long size) throws ReflectiveOperationException {
        VulkanBuffer buffer = TestInstances.allocate(VulkanBuffer.class);
        setField(buffer, "handle", handle);
        setField(buffer, "size", size);
        return buffer;
    }

    private static DeviceLocalSlabSpace fakeDeviceSpace(VulkanContext context, VulkanBuffer buffer,
                                                       long capacity) throws ReflectiveOperationException {
        DeviceLocalSlabSpace space = TestInstances.allocate(DeviceLocalSlabSpace.class);
        setField(space, "context", context);
        setField(space, "deviceBuffer", buffer);
        setField(space, "capacity", capacity);
        return space;
    }

    private static String readSource(String repoRelative) throws IOException {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return Files.readString(direct);
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return Files.readString(fromModule);
        }
        throw new IllegalStateException("cannot locate " + repoRelative);
    }

    private static int occurrences(String haystack, String needle) {
        int count = 0;
        int index = haystack.indexOf(needle);
        while (index >= 0) {
            count++;
            index = haystack.indexOf(needle, index + needle.length());
        }
        return count;
    }

    @Test
    void objectAndRawUploadsReuseSeatsAndScratchAndMatch() throws ReflectiveOperationException {
        SectionGeometry geometry = richGeometry(3);

        TerrainSectionStore objectStore = newStore();
        Object objectLegacy = field(objectStore, "legacyUploadIO");
        Object objectWriter = field(objectStore, "geometryWriter");
        int[] objectCounts = (int[]) field(objectStore, "bucketFaceCounts");
        int[] objectOffsets = (int[]) field(objectStore, "bucketFaceOffsets");
        poison(objectCounts, 99);
        poison(objectOffsets, 99);
        objectStore.upload(2, 3, 4, geometry, 1L);
        assertSame(objectLegacy, field(objectStore, "legacyUploadIO"), "legacy IO reused");
        assertSame(objectWriter, field(objectStore, "geometryWriter"), "object writer reused");
        assertSame(objectCounts, field(objectStore, "bucketFaceCounts"), "face counts scratch reused");
        assertSame(objectOffsets, field(objectStore, "bucketFaceOffsets"), "face offsets scratch reused");
        assertSeatCleared(objectLegacy, "lightWriter", "writer", "precomputedClusterBounds",
                "axisSegment", "generalSegment", "lightSegment");
        assertSeatCleared(objectWriter, "geometry", "cornerLight");
        byte[][] objectFirst = columnBytes(objectStore, objectStore.descriptor(2, 3, 4));

        poison(objectCounts, -77);
        poison(objectOffsets, -88);
        objectStore.upload(-1, 0, 7, geometry, 2L);
        assertSame(objectLegacy, field(objectStore, "legacyUploadIO"));
        assertSame(objectWriter, field(objectStore, "geometryWriter"));
        assertSame(objectCounts, field(objectStore, "bucketFaceCounts"));
        assertSame(objectOffsets, field(objectStore, "bucketFaceOffsets"));
        assertSeatCleared(objectWriter, "geometry", "cornerLight");
        byte[][] objectSecond = columnBytes(objectStore, objectStore.descriptor(-1, 0, 7));
        for (int i = 0; i < objectFirst.length; i++) {
            assertArrayEquals(objectFirst[i], objectSecond[i],
                    "object re-upload column " + i + " with poisoned scratch");
        }

        TerrainSectionStore rawStore = newStore();
        Object rawLegacy = field(rawStore, "legacyUploadIO");
        Object rawWriter = field(rawStore, "rawWriter");
        int[] rawCounts = (int[]) field(rawStore, "bucketFaceCounts");
        int[] rawOffsets = (int[]) field(rawStore, "bucketFaceOffsets");
        poison(rawCounts, 55);
        poison(rawOffsets, 66);
        rawStore.uploadRaw(2, 3, 4, rawOf(geometry), 1L);
        assertSame(rawLegacy, field(rawStore, "legacyUploadIO"), "legacy IO reused on raw path");
        assertSame(rawWriter, field(rawStore, "rawWriter"), "raw writer reused");
        assertSame(rawCounts, field(rawStore, "bucketFaceCounts"));
        assertSame(rawOffsets, field(rawStore, "bucketFaceOffsets"));
        assertSeatCleared(rawLegacy, "lightWriter", "writer", "precomputedClusterBounds",
                "axisSegment", "generalSegment", "lightSegment");
        assertSeatCleared(rawWriter, "raw");
        assertColumnsEqual(objectStore, 2, 3, 4, rawStore, 2, 3, 4, "raw vs object");
        byte[][] rawFirst = columnBytes(rawStore, rawStore.descriptor(2, 3, 4));

        poison(rawCounts, -11);
        poison(rawOffsets, -22);
        rawStore.uploadRaw(-1, 0, 7, rawOf(geometry), 2L);
        assertSame(rawLegacy, field(rawStore, "legacyUploadIO"));
        assertSame(rawWriter, field(rawStore, "rawWriter"));
        assertSame(rawCounts, field(rawStore, "bucketFaceCounts"));
        assertSame(rawOffsets, field(rawStore, "bucketFaceOffsets"));
        assertSeatCleared(rawWriter, "raw");
        byte[][] rawSecond = columnBytes(rawStore, rawStore.descriptor(-1, 0, 7));
        for (int i = 0; i < rawFirst.length; i++) {
            assertArrayEquals(rawFirst[i], rawSecond[i],
                    "raw re-upload column " + i + " with poisoned scratch");
        }

        // Replacing a resident section in place still reuses the same cleared seats.
        byte[][] objectBeforeReplace = columnBytes(objectStore, objectStore.descriptor(2, 3, 4));
        objectStore.upload(2, 3, 4, geometry, 4L);
        assertSame(objectLegacy, field(objectStore, "legacyUploadIO"));
        assertSame(objectWriter, field(objectStore, "geometryWriter"));
        assertSeatCleared(objectLegacy, "lightWriter", "writer", "precomputedClusterBounds",
                "axisSegment", "generalSegment", "lightSegment");
        assertSeatCleared(objectWriter, "geometry", "cornerLight");
        byte[][] objectAfterReplace = columnBytes(objectStore, objectStore.descriptor(2, 3, 4));
        for (int i = 0; i < objectBeforeReplace.length; i++) {
            assertArrayEquals(objectBeforeReplace[i], objectAfterReplace[i],
                    "object replacement column " + i);
        }
        byte[][] rawBeforeReplace = columnBytes(rawStore, rawStore.descriptor(2, 3, 4));
        rawStore.uploadRaw(2, 3, 4, rawOf(geometry), 4L);
        assertSame(rawLegacy, field(rawStore, "legacyUploadIO"));
        assertSame(rawWriter, field(rawStore, "rawWriter"));
        assertSeatCleared(rawLegacy, "lightWriter", "writer", "precomputedClusterBounds",
                "axisSegment", "generalSegment", "lightSegment");
        assertSeatCleared(rawWriter, "raw");
        byte[][] rawAfterReplace = columnBytes(rawStore, rawStore.descriptor(2, 3, 4));
        for (int i = 0; i < rawBeforeReplace.length; i++) {
            assertArrayEquals(rawBeforeReplace[i], rawAfterReplace[i],
                    "raw replacement column " + i);
        }

        SectionGeometry empty = new SectionGeometry(List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), new short[0]);
        SectionDesc emptyObject = objectStore.upload(9, 0, 0, empty, 3L);
        SectionDesc emptyRaw = rawStore.uploadRaw(9, 0, 0, rawOf(empty), 3L);
        assertEquals(emptyObject, emptyRaw, "empty section descriptor");
    }

    @Test
    void preparedFaceCountsPathSkipsBucketingAndMatchesObjectUpload() throws ReflectiveOperationException {
        SectionGeometry geometry = richGeometry(3);
        SectionGeometry bucketed = bucketedGeometry(geometry);
        TerrainSectionStore objectStore = newStore();
        objectStore.upload(2, 3, 4, geometry, 1L);
        int[] prepared = faceCounts(objectStore, 2, 3, 4);
        int positiveBuckets = 0;
        for (int count : prepared) {
            if (count > 0) {
                positiveBuckets++;
            }
        }
        assertTrue(positiveBuckets > 2,
                "geometry must exercise several face buckets: " + Arrays.toString(prepared));

        TerrainSectionStore rawStore = newStore();
        int[] scratchCounts = (int[]) field(rawStore, "bucketFaceCounts");
        int[] scratchOffsets = (int[]) field(rawStore, "bucketFaceOffsets");
        poison(scratchCounts, 42);
        poison(scratchOffsets, 43);
        assertNotNull(rawStore.uploadRaw(2, 3, 4, rawOf(bucketed, prepared), 1L));
        assertArrayEquals(new int[]{42, 42, 42, 42, 42, 42}, scratchCounts,
                "prepared counts must skip the bucketing scratch");
        assertArrayEquals(new int[]{43, 43, 43, 43, 43, 43}, scratchOffsets,
                "prepared counts must skip the bucketing scratch");
        assertColumnsEqual(objectStore, 2, 3, 4, rawStore, 2, 3, 4, "prepared raw vs object");
    }

    @Test
    void stagedUploadReusesSeatAndRecordsTheSameSlabBytes() throws ReflectiveOperationException {
        SectionGeometry geometry = richGeometry(3);
        SectionGeometry bucketed = bucketedGeometry(geometry);
        TerrainSectionStore objectStore = newStore();
        objectStore.upload(2, 3, 4, geometry, 1L);
        SectionDesc objectDesc = objectStore.descriptor(2, 3, 4);
        int[] prepared = faceCounts(objectStore, 2, 3, 4);

        VulkanContext context = fakeContext();
        VulkanBuffer axisBuffer = fakeBuffer(0x1001L, 1 << 20);
        VulkanBuffer generalBuffer = fakeBuffer(0x1002L, 1 << 20);
        VulkanBuffer auxBuffer = fakeBuffer(0x1003L, 1 << 16);
        DeviceLocalSlabSpace axisSpace = fakeDeviceSpace(context, axisBuffer, 1 << 20);
        DeviceLocalSlabSpace generalSpace = fakeDeviceSpace(context, generalBuffer, 1 << 20);
        DeviceLocalSlabSpace auxSpace = fakeDeviceSpace(context, auxBuffer, 1 << 16);
        TerrainSectionStore stagedStore = new TerrainSectionStore(axisSpace, generalSpace, auxSpace);
        stagedStore.setRequirements(ALL_COLUMNS, 0L);
        Object stagedSeat = field(stagedStore, "stagedUploadIO");

        try (Arena arena = Arena.ofConfined()) {
            long chunkBytes = 1L << 16;
            MemorySegment mapped = arena.allocate(chunkBytes, 8L);
            StagingChunkPool pool = StagingChunkPool.overMemory(0x5EC0L, mapped, chunkBytes, 1, () -> {
            });
            StagingChunk chunk = pool.acquire();
            StagedSectionUpload staged = stageInto(rawOf(bucketed, prepared), chunk, prepared);
            SectionDesc stagedDesc = stagedStore.uploadStaged(2, 3, 4, staged, 1L);
            assertSame(stagedSeat, field(stagedStore, "stagedUploadIO"), "staged IO reused");
            assertSeatCleared(stagedSeat, "context", "staged", "axisDeviceSpace",
                    "generalDeviceSpace", "auxDeviceSpace");

            assertEquals(objectDesc, stagedDesc, "staged descriptor");
            assertArrayEquals(objectStore.layerRanges(2, 3, 4), stagedStore.layerRanges(2, 3, 4),
                    "staged layer ranges");
            assertArrayEquals(prepared, faceCounts(stagedStore, 2, 3, 4), "staged face counts");
            assertArrayEquals(objectStore.translucentCentroidsRef(2, 3, 4),
                    stagedStore.translucentCentroidsRef(2, 3, 4), 0.0f, "staged centroids");

            List<?> pending = (List<?>) field(context, "pendingUploads");
            assertEquals(6, pending.size(), "one merged copy per non-empty column");
            byte[] axisBytes = new byte[1 << 20];
            byte[] generalBytes = new byte[1 << 20];
            byte[] auxBytes = new byte[1 << 16];
            for (Object entry : pending) {
                VulkanBuffer target = (VulkanBuffer) field(entry, "target");
                long destination = longField(entry, "destinationOffset");
                long source = longField(entry, "stagingOffset");
                long size = longField(entry, "size");
                assertEquals(chunk.bufferHandle(), longField(entry, "sourceBuffer"),
                        "copy names the staging chunk buffer");
                byte[] copy = chunk.segment().asSlice(source - chunk.offset(), size)
                        .toArray(ValueLayout.JAVA_BYTE);
                if (target == axisBuffer) {
                    System.arraycopy(copy, 0, axisBytes, (int) destination, (int) size);
                } else if (target == generalBuffer) {
                    System.arraycopy(copy, 0, generalBytes, (int) destination, (int) size);
                } else {
                    assertSame(auxBuffer, target, "aux destination buffer");
                    System.arraycopy(copy, 0, auxBytes, (int) destination, (int) size);
                }
            }
            byte[] expectedAxis = rangeBytes(objectStore.axisSpace(), 0L,
                    objectStore.axisUsedBytes());
            byte[] expectedGeneral = rangeBytes(objectStore.generalSpace(), 0L,
                    objectStore.generalUsedBytes());
            byte[] expectedAux = rangeBytes(objectStore.auxSpace(), 0L,
                    objectStore.auxUsedBytes());
            assertArrayEquals(expectedAxis, Arrays.copyOf(axisBytes, expectedAxis.length),
                    "staged axis slab bytes");
            assertArrayEquals(expectedGeneral, Arrays.copyOf(generalBytes, expectedGeneral.length),
                    "staged general slab bytes");
            assertArrayEquals(expectedAux, Arrays.copyOf(auxBytes, expectedAux.length),
                    "staged aux slab bytes");

            MemorySegment emptyMapped = arena.allocate(256L, 8L);
            StagingChunkPool emptyPool = StagingChunkPool.overMemory(0x5EC1L, emptyMapped, 256L, 1, () -> {
            });
            StagingChunk emptyChunk = emptyPool.acquire();
            StagedSectionUpload emptyStaged = new StagedSectionUpload(emptyChunk,
                    new int[3], new int[3], new long[3], new long[3], new long[6],
                    -1L, 0L, -1L, -1L,
                    new short[0], new float[0], new int[0],
                    new TerrainSectionStore.TranslucentMeta(new float[0], true),
                    new int[12], 0, -1L, 0);
            pending.clear();
            SectionDesc emptyDesc = stagedStore.uploadStaged(9, 0, 0, emptyStaged, 2L);
            assertEquals(0, emptyDesc.axisQuadCount(), "empty staged section has no axis quads");
            assertEquals(0, emptyDesc.generalQuadCount(), "empty staged section has no general quads");
            assertTrue(pending.isEmpty(), "empty staged section records no copies");
            assertSame(stagedSeat, field(stagedStore, "stagedUploadIO"));
            assertSeatCleared(stagedSeat, "context", "staged", "axisDeviceSpace",
                    "generalDeviceSpace", "auxDeviceSpace");
        }
    }

    @Test
    void stagedUploadAdoptsItsFreshColumnsAndRematerializesRequirementsIdentically()
            throws ReflectiveOperationException {
        SectionGeometry geometry = richGeometry(13);
        SectionGeometry bucketed = bucketedGeometry(geometry);
        TerrainSectionStore objectStore = new TerrainSectionStore(
                new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 16));
        objectStore.upload(2, 3, 4, geometry, 1L);
        SectionDesc objectUnarmed = objectStore.descriptor(2, 3, 4);
        int[] prepared = faceCounts(objectStore, 2, 3, 4);

        VulkanContext context = fakeContext();
        VulkanBuffer axisBuffer = fakeBuffer(0x1011L, 1 << 20);
        VulkanBuffer generalBuffer = fakeBuffer(0x1012L, 1 << 20);
        VulkanBuffer auxBuffer = fakeBuffer(0x1013L, 1 << 16);
        DeviceLocalSlabSpace axisSpace = fakeDeviceSpace(context, axisBuffer, 1 << 20);
        DeviceLocalSlabSpace generalSpace = fakeDeviceSpace(context, generalBuffer, 1 << 20);
        DeviceLocalSlabSpace auxSpace = fakeDeviceSpace(context, auxBuffer, 1 << 16);
        TerrainSectionStore stagedStore = new TerrainSectionStore(axisSpace, generalSpace, auxSpace);
        assertEquals(TerrainVertexRequirements.NONE, stagedStore.requirements());

        try (Arena arena = Arena.ofConfined()) {
            seedUploadRing(context, arena.allocate(1L << 20, 16L).address(), 1L << 20);
            setField(auxSpace, "stagingSegments", new Long2ObjectOpenHashMap<>());
            setField(auxSpace, "shadowArena", arena);
            setField(auxSpace, "shadow", arena.allocate(1L << 16, 16L));

            long chunkBytes = 1L << 16;
            MemorySegment mapped = arena.allocate(chunkBytes, 8L);
            StagingChunkPool pool = StagingChunkPool.overMemory(0x5EC2L, mapped, chunkBytes, 1,
                    () -> {
                    });
            StagingChunk chunk = pool.acquire();
            StagedSectionUpload staged = stageInto(rawOf(bucketed, prepared), chunk, prepared);
            short[] stagedAux = staged.mcEntityIds();
            float[] stagedMid = staged.midTexCoords();
            int[] stagedMidBlock = staged.midBlock();
            short[] expectedAux = stagedAux.clone();
            float[] expectedMid = stagedMid.clone();
            int[] expectedMidBlock = stagedMidBlock.clone();

            // Upload with the columns not requested yet: the resident still retains the
            // staged columns, and must adopt the producer's fresh arrays rather than clone.
            SectionDesc unarmed = stagedStore.uploadStaged(2, 3, 4, staged, 1L);
            assertEquals(objectUnarmed, unarmed, "unarmed staged descriptor equals the object path");
            assertFalse(unarmed.hasAuxiliaryColumn());
            assertFalse(unarmed.hasMidTexCoordColumn());
            assertFalse(unarmed.hasMidBlockColumn());
            Object resident = residentOf(stagedStore, 2, 3, 4);
            assertSame(stagedAux, field(resident, "mcEntityIds"),
                    "resident adopts the staged aux column without cloning");
            assertSame(stagedMid, field(resident, "midTexCoords"),
                    "resident adopts the staged mid-texcoord column without cloning");
            assertSame(stagedMidBlock, field(resident, "midBlock"),
                    "resident adopts the staged mid-block column without cloning");

            // A pack switch materializes all three columns from those adopted arrays:
            // descriptors and materialized slab bytes must equal the object-path reference.
            objectStore.setRequirements(ALL_COLUMNS, 2L);
            stagedStore.setRequirements(ALL_COLUMNS, 2L);
            SectionDesc armed = stagedStore.descriptor(2, 3, 4);
            assertEquals(objectStore.descriptor(2, 3, 4), armed,
                    "requirements materialization descriptor equals the object path");
            assertTrue(armed.hasAuxiliaryColumn());
            assertTrue(armed.hasMidTexCoordColumn());
            assertTrue(armed.hasMidBlockColumn());
            assertEquals(unarmed.axisSlabOffset(), armed.axisSlabOffset(),
                    "requirements changes never move the geometry");
            assertEquals(unarmed.generalSlabOffset(), armed.generalSlabOffset());
            assertEquals(unarmed.lightDataBase(), armed.lightDataBase(),
                    "the light column base never moves");

            assertArrayEquals(expectedAux, stagedAux, "adopted aux column is never mutated");
            assertArrayEquals(expectedMid, stagedMid, "adopted mid column is never mutated");
            assertArrayEquals(expectedMidBlock, stagedMidBlock,
                    "adopted mid-block column is never mutated");
            assertSame(stagedAux, field(resident, "mcEntityIds"));
            assertSame(stagedMid, field(resident, "midTexCoords"));
            assertSame(stagedMidBlock, field(resident, "midBlock"));

            int quads = armed.totalQuadCount();
            byte[][] expectedColumns = columnBytes(objectStore, objectStore.descriptor(2, 3, 4));
            assertArrayEquals(expectedColumns[3],
                    rangeBytes(auxSpace, (long) armed.mcEntityBase() * 2L, auxAllocBytes(quads)),
                    "aux column materialized from the adopted staged column");
            assertArrayEquals(expectedColumns[4],
                    rangeBytes(auxSpace, (long) armed.midTexCoordBase() * 8L, (long) quads * 8L),
                    "mid-texcoord column materialized from the adopted staged column");
            assertArrayEquals(expectedColumns[5],
                    rangeBytes(auxSpace, (long) armed.midBlockBase() * 4L, (long) quads * 16L),
                    "mid-block column materialized from the adopted staged column");

            // Releasing and re-arming the pack keeps the same adopted source arrays and
            // matches the object path again.
            objectStore.setRequirements(TerrainVertexRequirements.NONE, 3L);
            stagedStore.setRequirements(TerrainVertexRequirements.NONE, 3L);
            objectStore.collectCompleted(3L);
            stagedStore.collectCompleted(3L);
            assertEquals(objectStore.descriptor(2, 3, 4), stagedStore.descriptor(2, 3, 4),
                    "requirements release parity");
            objectStore.setRequirements(ALL_COLUMNS, 4L);
            stagedStore.setRequirements(ALL_COLUMNS, 4L);
            assertEquals(objectStore.descriptor(2, 3, 4), stagedStore.descriptor(2, 3, 4),
                    "requirements re-materialization parity");
            assertArrayEquals(expectedAux, stagedAux,
                    "adopted aux column survives requirements release and re-arm");
            assertArrayEquals(expectedMid, stagedMid,
                    "adopted mid column survives requirements release and re-arm");
            assertArrayEquals(expectedMidBlock, stagedMidBlock,
                    "adopted mid-block column survives requirements release and re-arm");
        }
    }

    @Test
    void uploadSeatsAreStoreFieldsAndBucketScratchIsReused() throws IOException {
        String source = readSource(STORE_SOURCE);
        assertEquals(1, occurrences(source, "new LegacyUploadIO("),
                "the store constructs one reusable legacy upload seat");
        assertEquals(1, occurrences(source, "new StagedUploadIO("),
                "the store constructs one reusable staged upload seat");
        assertEquals(1, occurrences(source, "new GeometryUploadWriter()"),
                "the store constructs one reusable object writer");
        assertEquals(1, occurrences(source, "new RawUploadWriter()"),
                "the store constructs one reusable raw writer");
        assertFalse(source.contains("new LayerWriter()"),
                "uploads must not allocate anonymous layer writers");
        assertFalse(source.contains("new LightWriter()"),
                "uploads must not allocate anonymous light writers");
        assertTrue(source.contains("private final int[] bucketFaceCounts = new int[6];"),
                "face-count bucket scratch is a store field");
        assertTrue(source.contains("private final int[] bucketFaceOffsets = new int[6];"),
                "face-offset bucket scratch is a store field");
        assertTrue(source.contains("int[] counts = bucketFaceCounts;"),
                "bucketing uses the shared face-count scratch");
        assertTrue(source.contains("int[] offsets = bucketFaceOffsets;"),
                "bucketing uses the shared face-offset scratch");
        assertTrue(source.contains("Arrays.fill(counts, 0);"),
                "face-count scratch resets per use");
        assertTrue(source.contains("Arrays.fill(offsets, 0);"),
                "face-offset scratch resets per use");
    }
}
