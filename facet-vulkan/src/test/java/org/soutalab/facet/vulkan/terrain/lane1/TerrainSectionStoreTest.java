package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.core.geometry.PackedAxisQuad;
import org.soutalab.facet.core.geometry.SectionDesc;
import org.soutalab.facet.core.shader.TerrainVertexRequirements;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerrainSectionStoreTest {

    private static final TerrainVertexRequirements MC_ENTITY =
            new TerrainVertexRequirements(true, false, false, false);

    private static final TerrainVertexRequirements MID_TEXCOORD =
            new TerrainVertexRequirements(false, false, false, true);

    private static final TerrainVertexRequirements MC_ENTITY_AND_MID =
            new TerrainVertexRequirements(true, false, false, true);

    private static final TerrainVertexRequirements MID_BLOCK =
            new TerrainVertexRequirements(false, false, false, false, true);

    private TerrainSectionStore newStore() {
        return new TerrainSectionStore(new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 16));
    }

    private static PackedAxisQuad quad(int x) {
        return PackedAxisQuad.of(x, 0, 0, 1, false, 1, 1, 3, 0, 0, 15, 15, 255, 0, 0, 0, 0);
    }

    private static GeneralQuad general() {
        float[] positions = new float[12];
        return new GeneralQuad(positions, 1, 0, 0, 0);
    }

    private static SectionGeometry geometry(int axisQuads, short[] ids) {
        java.util.List<PackedAxisQuad> solid = new java.util.ArrayList<>();
        for (int i = 0; i < axisQuads; i++) {
            solid.add(quad(i));
        }
        return new SectionGeometry(solid, List.of(), List.of(),
                List.of(general()), List.of(), List.of(), ids);
    }

    /** Geometry with a mid-texcoord column: axis quads first, then the one general quad. */
    private static SectionGeometry geometryWithMid(int axisQuads, short[] ids, float[] mid) {
        java.util.List<PackedAxisQuad> solid = new java.util.ArrayList<>();
        for (int i = 0; i < axisQuads; i++) {
            solid.add(quad(i));
        }
        return new SectionGeometry(solid, List.of(), List.of(),
                List.of(general()), List.of(), List.of(), ids, new int[0], mid);
    }

    /** Geometry with a mid-block column: axis quads first, then the one general quad. */
    private static SectionGeometry geometryWithMidBlock(int axisQuads, short[] ids, int[] midBlock) {
        java.util.List<PackedAxisQuad> solid = new java.util.ArrayList<>();
        for (int i = 0; i < axisQuads; i++) {
            solid.add(quad(i));
        }
        return new SectionGeometry(solid, List.of(), List.of(),
                List.of(general()), List.of(), List.of(), ids, new int[0], new float[0],
                midBlock);
    }

    private static final byte AUX_PREFILL = (byte) 0x5A;
    private static final int NEUTRAL_LIGHT_WORD = SectionGeometry.NEUTRAL_CORNER_FIELD
            | (SectionGeometry.NEUTRAL_CORNER_FIELD << 16);

    /** Fills the whole auxiliary slab with 0x5A bytes so unwritten padding is visible. */
    private static void prefillAuxSpace(TerrainSectionStore store) {
        MemorySegment aux = store.auxSpace().segment(0L, store.auxSpace().capacity());
        long size = aux.byteSize();
        for (long offset = 0L; offset < size; offset += 2L) {
            aux.set(ValueLayout.JAVA_SHORT, offset, (short) 0x5A5A);
        }
    }

    private static byte auxByteAt(TerrainSectionStore store, long byteOffset) {
        return store.auxSpace().segment(byteOffset, 1L).get(ValueLayout.JAVA_BYTE, 0L);
    }

    private static int auxIntAt(TerrainSectionStore store, long byteOffset) {
        return store.auxSpace().segment(byteOffset, 4L).get(ValueLayout.JAVA_INT, 0L);
    }

    private static void assertAuxSpacePrefilledFrom(TerrainSectionStore store, long fromOffset) {
        MemorySegment aux = store.auxSpace().segment(fromOffset,
                store.auxSpace().capacity() - fromOffset);
        long size = aux.byteSize();
        for (long offset = 0L; offset < size; offset += 2L) {
            assertEquals((short) 0x5A5A, aux.get(ValueLayout.JAVA_SHORT, offset),
                    "aux slab byte at " + (fromOffset + offset) + " was not touched");
        }
    }

    @Test
    void uploadWritesDescriptorAndLayerRanges() {
        TerrainSectionStore store = newStore();
        SectionDesc desc = store.upload(2, 3, 4, geometry(5, new short[0]), 1L);
        assertEquals(2, desc.sectionX());
        assertEquals(5, desc.axisQuadCount());
        assertEquals(1, desc.generalQuadCount());
        assertEquals(0L, desc.axisSlabOffset());
        assertEquals(SectionDesc.NO_AUXILIARY, desc.mcEntityBase(), "pack OFF: no aux column");
        TerrainSectionStore.LayerRange[] ranges = store.layerRanges(2, 3, 4);
        assertEquals(5, ranges[0].axisQuadCount());
        assertEquals(1, ranges[0].generalQuadCount());
        assertEquals(0, ranges[1].axisQuadCount());
        // The slab holds the quads verbatim, readable through the core contract.
        MemorySegment slab = store.axisSpace().segment(0, 5 * 16L);
        assertEquals(quad(3), PackedAxisQuad.readFrom(slab, 3 * 16L));
    }

    @Test
    void replaceDefersTheOldRanges() {
        TerrainSectionStore store = newStore();
        store.upload(0, 0, 0, geometry(4, new short[0]), 1L);
        long usedBefore = store.axisUsedBytes();
        store.upload(0, 0, 0, geometry(4, new short[0]), 5L);
        assertEquals(usedBefore * 2, store.axisUsedBytes(), "old range held until its timeline");
        store.collectCompleted(5L);
        assertEquals(usedBefore, store.axisUsedBytes());
        assertEquals(1, store.sectionCount());
    }

    @Test
    void pressureRecoveryIsKeyedToTheSubmissionWatermark() {
        // The backend stamps uploads and removals with the scheduler's submission ordinal
        // (submitSequence), so a deferred free can only be collected by a value in that same
        // scale: the completed-submission watermark. A count of completion events is a
        // different currency - it advances per confirmed fence wait, not per submission
        // ordinal - and never reaches the stamps, so a slab filled under pressure would
        // never recover if collection were driven by it (R-102).
        TerrainSectionStore store = new TerrainSectionStore(new HostSlabSpace(64L),
                new HostSlabSpace(1 << 16), new HostSlabSpace(1 << 16));
        store.upload(0, 0, 0, geometry(2, new short[0]), 70L);
        store.upload(1, 0, 0, geometry(2, new short[0]), 71L);
        assertEquals(64L, store.axisUsedBytes(), "slab full: two sections of two axis quads");

        assertTrue(store.remove(1, 0, 0, 72L));
        assertEquals(64L, store.axisUsedBytes(),
                "the removed range stays used until its submission stamp is collected");
        assertThrows(IllegalStateException.class,
                () -> store.upload(2, 0, 0, geometry(2, new short[0]), 72L),
                "pressure: no room while the deferred free is uncollected");

        store.collectCompleted(4L);
        assertEquals(64L, store.axisUsedBytes(),
                "a completion-event count is not the stamps' currency: nothing is collected");
        assertThrows(IllegalStateException.class,
                () -> store.upload(2, 0, 0, geometry(2, new short[0]), 72L),
                "still refused after collection in the wrong currency");

        store.collectCompleted(72L);
        assertEquals(32L, store.axisUsedBytes(),
                "the submission watermark collects the deferred free");
        store.upload(2, 0, 0, geometry(2, new short[0]), 72L);
        assertEquals(64L, store.axisUsedBytes());
        assertEquals(2, store.sectionCount());
    }

    @Test
    void removeReleasesTheSection() {
        TerrainSectionStore store = newStore();
        store.upload(1, 1, 1, geometry(2, new short[0]), 1L);
        assertTrue(store.remove(1, 1, 1, 2L));
        assertFalse(store.remove(1, 1, 1, 2L));
        assertNull(store.descriptor(1, 1, 1));
        store.collectCompleted(2L);
        assertEquals(0L, store.axisUsedBytes());
    }

    @Test
    void requirementsChangeRegeneratesOnlyTheAuxColumn() {
        TerrainSectionStore store = newStore();
        // 4 axis + 1 general = 5 quads: the column covers both kinds, axis first.
        short[] ids = {10, 11, 12, 13, 14};
        SectionDesc before = store.upload(0, 0, 0, geometry(4, ids), 1L);
        assertEquals(SectionDesc.NO_AUXILIARY, before.mcEntityBase());

        store.setRequirements(MC_ENTITY, 2L);
        SectionDesc armed = store.descriptor(0, 0, 0);
        assertNotNull(armed);
        assertTrue(armed.hasAuxiliaryColumn(), "column materialized on the pack switch (G-5)");
        assertEquals(before.axisSlabOffset(), armed.axisSlabOffset(), "geometry never moves");
        assertEquals(before.generalSlabOffset(), armed.generalSlabOffset());
        MemorySegment aux = store.auxSpace().segment((long) armed.mcEntityBase() * 2L, 10L);
        for (int i = 0; i < 5; i++) {
            assertEquals(ids[i], aux.get(ValueLayout.JAVA_SHORT, (long) i * 2L));
        }

        store.setRequirements(TerrainVertexRequirements.NONE, 3L);
        SectionDesc disarmed = store.descriptor(0, 0, 0);
        assertEquals(SectionDesc.NO_AUXILIARY, disarmed.mcEntityBase());
        assertEquals(before.axisSlabOffset(), disarmed.axisSlabOffset());
    }

    @Test
    void sectionWithoutIdsStaysUnarmed() {
        TerrainSectionStore store = newStore();
        store.setRequirements(MC_ENTITY, 1L);
        SectionDesc desc = store.upload(0, 0, 0, geometry(3, new short[0]), 1L);
        assertEquals(SectionDesc.NO_AUXILIARY, desc.mcEntityBase(),
                "no source ids: unarmed fallback, never garbage");
    }

    @Test
    void auxColumnUploadZeroesItsAlignmentPadForOddQuadCounts() {
        TerrainSectionStore store = newStore();
        prefillAuxSpace(store);
        store.setRequirements(MC_ENTITY, 1L);
        // 4 axis + 1 general = 5 quads (odd): the 10-byte column lives in a 12-byte aux range.
        short[] ids = {10, 11, 12, 13, 14};
        SectionDesc desc = store.upload(0, 0, 0, geometry(4, ids), 1L);
        assertTrue(desc.hasAuxiliaryColumn());
        long auxBase = (long) desc.mcEntityBase() * 2L;
        MemorySegment column = store.auxSpace().segment(auxBase, 12L);
        for (int i = 0; i < ids.length; i++) {
            assertEquals(ids[i], column.get(ValueLayout.JAVA_SHORT, (long) i * 2L));
        }
        assertEquals((short) 0, column.get(ValueLayout.JAVA_SHORT, 10L),
                "trailing pad short uploads as fallback entity id 0, not prefill garbage");
        assertEquals((byte) 0, column.get(ValueLayout.JAVA_BYTE, 10L));
        assertEquals((byte) 0, column.get(ValueLayout.JAVA_BYTE, 11L));
        assertEquals(NEUTRAL_LIGHT_WORD, auxIntAt(store, (long) desc.lightDataBase() * 4L),
                "the zeroing stops at the allocation's 4-byte boundary");
    }

    @Test
    void auxColumnMaterializedOnRequirementsSwitchZeroesItsAlignmentPad() {
        TerrainSectionStore store = newStore();
        short[] ids = {20, 21, 22, 23, 24};
        SectionDesc before = store.upload(0, 0, 0, geometry(4, ids), 1L);
        assertEquals(SectionDesc.NO_AUXILIARY, before.mcEntityBase());
        prefillAuxSpace(store);

        store.setRequirements(MC_ENTITY, 2L);
        SectionDesc armed = store.descriptor(0, 0, 0);
        assertTrue(armed.hasAuxiliaryColumn());
        long auxBase = (long) armed.mcEntityBase() * 2L;
        MemorySegment column = store.auxSpace().segment(auxBase, 12L);
        for (int i = 0; i < ids.length; i++) {
            assertEquals(ids[i], column.get(ValueLayout.JAVA_SHORT, (long) i * 2L));
        }
        assertEquals((short) 0, column.get(ValueLayout.JAVA_SHORT, 10L),
                "materialized column's pad short is zeroed before the full-range flush");
        assertEquals((byte) 0, column.get(ValueLayout.JAVA_BYTE, 10L));
        assertEquals((byte) 0, column.get(ValueLayout.JAVA_BYTE, 11L));
        assertEquals(AUX_PREFILL, auxByteAt(store, auxBase + 12L));
    }

    @Test
    void evenAuxColumnAndNonAuxSectionsLeaveNeighborBytesUnchanged() {
        TerrainSectionStore store = newStore();
        prefillAuxSpace(store);
        store.setRequirements(MC_ENTITY, 1L);
        // 3 axis + 1 general = 4 quads (even): the 8-byte column needs no pad.
        short[] ids = {30, 31, 32, 33};
        SectionDesc desc = store.upload(0, 0, 0, geometry(3, ids), 1L);
        assertTrue(desc.hasAuxiliaryColumn());
        long auxBase = (long) desc.mcEntityBase() * 2L;
        MemorySegment column = store.auxSpace().segment(auxBase, 8L);
        for (int i = 0; i < ids.length; i++) {
            assertEquals(ids[i], column.get(ValueLayout.JAVA_SHORT, (long) i * 2L));
        }
        assertEquals(NEUTRAL_LIGHT_WORD, auxIntAt(store, (long) desc.lightDataBase() * 4L),
                "even quad count: no byte beyond the 8-byte column is written");
        assertEquals(8L + 4L * 8L, store.auxUsedBytes(), "8 B of entity ids + 32 B of light");

        TerrainSectionStore unarmed = newStore();
        prefillAuxSpace(unarmed);
        unarmed.setRequirements(MC_ENTITY, 1L);
        SectionDesc noIds = unarmed.upload(0, 0, 0, geometry(3, new short[0]), 1L);
        assertEquals(SectionDesc.NO_AUXILIARY, noIds.mcEntityBase(),
                "no source ids: section stays unarmed");
        assertEquals(4L * 8L, unarmed.auxUsedBytes(), "only the corner-light column is written");
        assertAuxSpacePrefilledFrom(unarmed, 4L * 8L);

        TerrainSectionStore off = newStore();
        prefillAuxSpace(off);
        SectionDesc noRequirement = off.upload(0, 0, 0,
                geometry(4, new short[]{40, 41, 42, 43, 44}), 1L);
        assertEquals(SectionDesc.NO_AUXILIARY, noRequirement.mcEntityBase(),
                "requirement off: no aux column is materialized");
        assertEquals(5L * 8L, off.auxUsedBytes(), "only the corner-light column is written");
        assertAuxSpacePrefilledFrom(off, 5L * 8L);
    }

    @Test
    void cornerLightColumnIsUploadedAndAccounted() {
        TerrainSectionStore store = newStore();
        // 3 axis + 1 general = 4 quads, a distinct word per quad in the column.
        int[] column = {10, 11, 20, 21, 30, 31, 40, 41};
        java.util.List<PackedAxisQuad> solid = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            solid.add(quad(i));
        }
        SectionGeometry geometry = new SectionGeometry(solid, List.of(), List.of(),
                List.of(general()), List.of(), List.of(), new short[]{7, 8, 9, 10}, column);
        SectionDesc desc = store.upload(0, 0, 0, geometry, 1L);
        assertEquals(4L * 8L, store.auxUsedBytes(), "8 B of corner light per quad");
        MemorySegment light = store.auxSpace().segment((long) desc.lightDataBase() * 4L, 32L);
        for (int i = 0; i < column.length; i++) {
            assertEquals(column[i], light.get(ValueLayout.JAVA_INT, (long) i * 4L));
        }

        // A second section's column lands right after the first (offset in 4-byte words).
        SectionDesc second = store.upload(1, 0, 0, geometry(2, new short[0]), 1L);
        assertEquals(desc.lightDataBase() + column.length, second.lightDataBase());

        // A requirements change rewrites only the mc_Entity base; the light base is stable.
        store.setRequirements(MC_ENTITY, 2L);
        assertEquals(desc.lightDataBase(), store.descriptor(0, 0, 0).lightDataBase());
        store.setRequirements(TerrainVertexRequirements.NONE, 3L);
        assertEquals(desc.lightDataBase(), store.descriptor(0, 0, 0).lightDataBase());

        // Removal returns the light bytes with the rest of the residency.
        assertTrue(store.remove(0, 0, 0, 4L));
        assertTrue(store.remove(1, 0, 0, 4L));
        store.collectCompleted(4L);
        assertEquals(0L, store.auxUsedBytes());
    }

    @Test
    void descriptorsRoundTripThroughTheBuffer() {
        TerrainSectionStore store = newStore();
        store.upload(1, 0, 0, geometry(1, new short[0]), 1L);
        store.upload(0, 0, 0, geometry(2, new short[0]), 1L);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(SectionDesc.BYTE_SIZE * 4L);
            int count = store.writeDescriptors(out, 0L);
            assertEquals(2, count);
            SectionDesc first = SectionDesc.readFrom(out, 0L);
            SectionDesc second = SectionDesc.readFrom(out, SectionDesc.BYTE_SIZE);
            assertEquals(0, first.sectionX(), "key order: (0,0,0) before (1,0,0)");
            assertEquals(1, second.sectionX());
        }
    }

    @Test
    void layerRangeUploadMatchesDescriptorSlotsAndUsesRelativeQuadOffsets() {
        TerrainSectionStore store = newStore();
        store.upload(5, 0, 0, geometry(2, new short[0]), 1L);
        store.upload(0, 0, 0, new SectionGeometry(
                List.of(), List.of(quad(0)), List.of(quad(1), quad(2)),
                List.of(general()), List.of(general(), general()), List.of(), new short[0]), 1L);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment descriptors = arena.allocate(SectionDesc.BYTE_SIZE * 2L, 8);
            MemorySegment ranges = arena.allocate(96, 4);
            assertEquals(2, store.writeDescriptors(descriptors, 0));
            assertEquals(new TerrainSectionStore.LayerRangeCapacity(2, 2), store.writeLayerRanges(ranges));

            SectionDesc first = SectionDesc.readFrom(descriptors, 0);
            assertEquals(0, first.sectionX());
            assertEquals(32L, first.axisSlabOffset());
            assertEquals(84L, first.generalSlabOffset());
            assertEquals(5, SectionDesc.readFrom(descriptors, SectionDesc.BYTE_SIZE).sectionX());
            assertArrayEquals(new int[]{
                    0, 0, 0, 1,  0, 1, 1, 2,  1, 2, 3, 0,
                    0, 2, 0, 1,  2, 0, 1, 0,  2, 0, 1, 0
            }, ranges.toArray(ValueLayout.JAVA_INT));
        }
    }
    // ------------------------------------------------------------------
    // S2-b-perf CPU-4: the raw upload path and the incremental descriptor index.
    // The pass condition is byte equivalence: the same logical geometry through
    // the object path and through the raw bulk-copy path must leave identical
    // slab bytes, descriptors and layer ranges - not one byte may differ.
    // ------------------------------------------------------------------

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

    private static SectionGeometry richGeometry(int[] axisPerLayer, int[] generalPerLayer,
                                                short[] ids, int seedBase) {
        List<List<PackedAxisQuad>> axis = new ArrayList<>();
        List<List<GeneralQuad>> general = new ArrayList<>();
        for (int layer = 0; layer < TerrainSectionStore.LAYER_COUNT; layer++) {
            List<PackedAxisQuad> layerAxis = new ArrayList<>();
            for (int i = 0; i < axisPerLayer[layer]; i++) {
                layerAxis.add(axisQuad(seedBase + layer * 31 + i));
            }
            axis.add(layerAxis);
            List<GeneralQuad> layerGeneral = new ArrayList<>();
            for (int i = 0; i < generalPerLayer[layer]; i++) {
                layerGeneral.add(generalQuad(seedBase + layer * 17 + i));
            }
            general.add(layerGeneral);
        }
        return new SectionGeometry(axis.get(0), axis.get(1), axis.get(2),
                general.get(0), general.get(1), general.get(2), ids);
    }

    /** The mesher's storage shape for the same logical geometry the object path carries. */
    private static SectionGeometryRaw rawOf(SectionGeometry geometry, boolean auxEnabled) {
        int layers = TerrainSectionStore.LAYER_COUNT;
        int[][] axisWords = new int[layers][];
        int[] axisCounts = new int[layers];
        short[][] axisAux = new short[layers][];
        float[][] generalPositions = new float[layers][];
        int[][] generalMeta = new int[layers][];
        int[] generalCounts = new int[layers];
        short[][] generalAux = new short[layers][];
        short[] ids = geometry.mcEntityIds();
        // The column numbering is every axis quad first, then every general quad: the
        // axis layers consume the ids' head, the general layers their tail.
        int idCursor = 0;
        int generalIdCursor = geometry.axisQuadCount();
        for (int layer = 0; layer < layers; layer++) {
            List<PackedAxisQuad> quads = geometry.axisLayer(layer);
            axisCounts[layer] = quads.size();
            int[] words = new int[quads.size() * 4];
            for (int i = 0; i < quads.size(); i++) {
                PackedAxisQuad quad = quads.get(i);
                words[i * 4] = quad.word0();
                words[i * 4 + 1] = quad.word1();
                words[i * 4 + 2] = quad.word2();
                words[i * 4 + 3] = quad.word3();
            }
            axisWords[layer] = words;
            short[] aux = new short[quads.size()];
            if (auxEnabled) {
                System.arraycopy(ids, idCursor, aux, 0, quads.size());
            }
            idCursor += quads.size();
            axisAux[layer] = aux;
            List<GeneralQuad> quadsGeneral = geometry.generalLayer(layer);
            generalCounts[layer] = quadsGeneral.size();
            float[] positions = new float[quadsGeneral.size() * 12];
            int[] meta = new int[quadsGeneral.size() * 9];
            for (int i = 0; i < quadsGeneral.size(); i++) {
                GeneralQuad quad = quadsGeneral.get(i);
                System.arraycopy(quad.positions(), 0, positions, i * 12, 12);
                meta[i * 9] = quad.textureIndex();
                meta[i * 9 + 1] = quad.lightWord();
                meta[i * 9 + 2] = quad.normalPacked();
                meta[i * 9 + 3] = quad.flags();
                System.arraycopy(quad.uvPacked(), 0, meta, i * 9 + 4, 4);
                // The mesher's storage packs the baked alpha above the shade byte
                // (WATER-02), exactly as the record's shade word carries it.
                meta[i * 9 + 8] = quad.shade() | (quad.alpha() << 8);
            }
            generalPositions[layer] = positions;
            generalMeta[layer] = meta;
            short[] gAux = new short[quadsGeneral.size()];
            if (auxEnabled) {
                System.arraycopy(ids, generalIdCursor, gAux, 0, quadsGeneral.size());
            }
            generalIdCursor += quadsGeneral.size();
            generalAux[layer] = gAux;
        }
        // The geometry's concatenated column, split into the carrier's per-layer runs
        // in the store's layout order (axis layers in order, then general layers).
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
        return new SectionGeometryRaw(axisWords, axisCounts, axisAux, auxEnabled,
                generalPositions, generalMeta, generalCounts, axisLight, generalLight,
                new float[layers][], new float[layers][], false,
                generalAux, new int[layers][], new int[layers][], false);
    }

    private static SectionGeometryRaw packedRawOf(SectionGeometry geometry, boolean auxEnabled) {
        SectionGeometryRaw split = rawOf(geometry, auxEnabled);
        int layers = TerrainSectionStore.LAYER_COUNT;
        int[][] words = new int[layers][];
        for (int layer = 0; layer < layers; layer++) {
            // Extra backing capacity must never get copied into the slab.
            words[layer] = new int[(split.generalCounts()[layer] + 1) * GeneralQuad.WORD_COUNT];
            for (int quad = 0; quad < split.generalCounts()[layer]; quad++) {
                int base = quad * GeneralQuad.WORD_COUNT;
                for (int i = 0; i < 12; i++) {
                    words[layer][base + i] = Float.floatToRawIntBits(split.generalPositions()[layer][quad * 12 + i]);
                }
                System.arraycopy(split.generalMeta()[layer], quad * 9, words[layer], base + 12, 9);
            }
        }
        int translucent = TerrainSectionStore.LAYER_TRANSLUCENT;
        var meta = TerrainSectionStore.reducePackedTranslucent(
                split.axisWords()[translucent], split.axisCounts()[translucent],
                words[translucent], split.generalCounts()[translucent]);
        return new SectionGeometryRaw(split.axisWords(), split.axisCounts(), split.axisAux(),
                auxEnabled, null, null, split.generalCounts(), split.axisLight(), split.generalLight(),
                split.axisMid(), split.generalMid(), split.midEnabled(), split.generalAux(),
                split.axisMidBlock(), split.generalMidBlock(), split.midBlockEnabled(), words, meta);
    }

    private static byte[] rangeBytes(SlabSpace space, long offset, long bytes) {
        if (bytes == 0L) {
            return new byte[0];
        }
        return space.segment(offset, bytes).toArray(ValueLayout.JAVA_BYTE);
    }

    /** The slab bytes one resident section occupies, read through its own descriptor. */
    private static byte[][] sectionBytes(TerrainSectionStore store, SectionDesc desc) {
        return new byte[][]{
                rangeBytes(store.axisSpace(), desc.axisSlabOffset(),
                        desc.axisQuadCount() * PackedAxisQuad.BYTE_SIZE),
                rangeBytes(store.generalSpace(), desc.generalSlabOffset(),
                        desc.generalQuadCount() * GeneralQuad.BYTE_SIZE),
                desc.hasAuxiliaryColumn()
                        ? rangeBytes(store.auxSpace(), (long) desc.mcEntityBase() * 2L,
                                desc.totalQuadCount() * 2L)
                        : new byte[0]};
    }

    @Test
    void rawUploadProducesIdenticalSlabBytesDescriptorsAndRanges() {
        assertRawUploadParity(TerrainSectionStoreTest::rawOf);
        assertRawUploadParity(TerrainSectionStoreTest::packedRawOf);
    }

    private void assertRawUploadParity(
            java.util.function.BiFunction<SectionGeometry, Boolean, SectionGeometryRaw> carrier) {
        TerrainSectionStore objectStore = newStore();
        TerrainSectionStore rawStore = newStore();
        objectStore.setRequirements(MC_ENTITY, 1L);
        rawStore.setRequirements(MC_ENTITY, 1L);

        short[] ids = {10, 11, 12, 13, 14, 15, 16, 17, 18};
        SectionGeometry geometry = richGeometry(new int[]{3, 2, 1}, new int[]{2, 0, 1}, ids, 5);
        SectionDesc viaObjects = objectStore.upload(2, 3, 4, geometry, 1L);
        SectionDesc viaRaw = rawStore.uploadRaw(2, 3, 4, carrier.apply(geometry, true), 1L);
        assertEquals(viaObjects, viaRaw, "descriptor of the raw upload");
        assertTrue(viaRaw.hasAuxiliaryColumn(), "aux armed on both paths");

        SectionGeometry empty = richGeometry(new int[3], new int[3], new short[0], 0);
        assertEquals(objectStore.upload(-1, 0, 7, empty, 1L),
                rawStore.uploadRaw(-1, 0, 7, carrier.apply(empty, false), 1L),
                "empty section through both paths");

        SectionGeometry noAux = richGeometry(new int[]{2, 0, 0}, new int[]{0, 1, 0},
                new short[0], 40);
        assertEquals(objectStore.upload(5, -2, 5, noAux, 1L),
                rawStore.uploadRaw(5, -2, 5, carrier.apply(noAux, false), 1L),
                "section without an auxiliary column through both paths");

        for (int[] coords : new int[][]{{2, 3, 4}, {-1, 0, 7}, {5, -2, 5}}) {
            assertArrayEquals(objectStore.layerRanges(coords[0], coords[1], coords[2]),
                    rawStore.layerRanges(coords[0], coords[1], coords[2]),
                    "layer ranges at " + Arrays.toString(coords));
            assertArrayEquals(objectStore.translucentCentroidsRef(coords[0], coords[1], coords[2]),
                    rawStore.translucentCentroidsRef(coords[0], coords[1], coords[2]));
            byte[][] objectBytes = sectionBytes(objectStore,
                    objectStore.descriptor(coords[0], coords[1], coords[2]));
            byte[][] rawBytes = sectionBytes(rawStore,
                    rawStore.descriptor(coords[0], coords[1], coords[2]));
            assertArrayEquals(objectBytes[0], rawBytes[0],
                    "axis slab bytes at " + Arrays.toString(coords));
            assertArrayEquals(objectBytes[1], rawBytes[1],
                    "general slab bytes at " + Arrays.toString(coords));
            assertArrayEquals(objectBytes[2], rawBytes[2],
                    "auxiliary slab bytes at " + Arrays.toString(coords));
        }
        assertEquals(objectStore.descriptors(), rawStore.descriptors());
        assertEquals(objectStore.axisUsedBytes(), rawStore.axisUsedBytes(), "axis bytes in use");
        assertEquals(objectStore.generalUsedBytes(), rawStore.generalUsedBytes(),
                "general bytes in use");
        assertEquals(objectStore.auxUsedBytes(), rawStore.auxUsedBytes(), "auxiliary bytes in use");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment outObjects = arena.allocate(SectionDesc.BYTE_SIZE * 4L);
            MemorySegment outRaw = arena.allocate(SectionDesc.BYTE_SIZE * 4L);
            assertEquals(objectStore.writeDescriptors(outObjects, 0L),
                    rawStore.writeDescriptors(outRaw, 0L), "descriptor count");
            assertEquals(-1L, outObjects.mismatch(outRaw),
                    "descriptor byte stream");
        }
    }

    @Test
    void incrementalDescriptorsMatchAFreshSortAfterEveryChange() {
        TerrainSectionStore store = newStore();
        TreeMap<Long, SectionDesc> reference = new TreeMap<>();
        Random random = new Random(20261128L);
        int[][] pool = new int[24][];
        for (int i = 0; i < pool.length; i++) {
            pool[i] = new int[]{i % 5 - 2, (i / 5) % 3 - 1, (i * 7) % 9 - 4};
        }
        for (int op = 0; op < 200; op++) {
            int[] coords = pool[random.nextInt(pool.length)];
            long key = TerrainSectionStore.sectionKey(coords[0], coords[1], coords[2]);
            if (random.nextInt(3) == 0) {
                if (store.remove(coords[0], coords[1], coords[2], op + 1L)) {
                    reference.remove(key);
                }
            } else {
                store.upload(coords[0], coords[1], coords[2], richGeometry(
                        new int[]{random.nextInt(4), random.nextInt(3), random.nextInt(2)},
                        new int[]{random.nextInt(3), 0, random.nextInt(2)},
                        new short[0], op), op + 1L);
                reference.put(key, store.descriptor(coords[0], coords[1], coords[2]));
            }
            assertEquals(new ArrayList<>(reference.values()), store.descriptors(),
                    "descriptors() after op " + op);
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment out = arena.allocate(SectionDesc.BYTE_SIZE * (reference.size() + 1L));
                assertEquals(reference.size(), store.writeDescriptors(out, 0L),
                        "writeDescriptors count after op " + op);
                long cursor = 0L;
                for (SectionDesc expected : reference.values()) {
                    assertEquals(expected, SectionDesc.readFrom(out, cursor),
                            "writeDescriptors entry after op " + op);
                    cursor += SectionDesc.BYTE_SIZE;
                }
            }
        }
    }

    @Test
    void midColumnIsUploadedOnlyWhenRequired() {
        // Q8 (ledger D-137): the mid-texcoord column is driven by its own requirement.
        float[] mid = {0.10f, 0.11f, 0.20f, 0.21f, 0.30f, 0.31f, 0.40f, 0.41f, 0.50f, 0.51f};
        TerrainSectionStore store = newStore();
        SectionDesc off = store.upload(0, 0, 0, geometryWithMid(4, new short[0], mid), 1L);
        assertEquals(SectionDesc.NO_MID_TEXCOORD, off.midTexCoordBase(),
                "requirement off: no column is allocated or read");
        assertEquals(5L * 8L, store.auxUsedBytes(), "only the corner-light column is resident");

        TerrainSectionStore armed = newStore();
        armed.setRequirements(MID_TEXCOORD, 1L);
        SectionDesc desc = armed.upload(0, 0, 0, geometryWithMid(4, new short[0], mid), 1L);
        assertTrue(desc.hasMidTexCoordColumn());
        assertTrue(desc.midTexCoordBase() != 0,
                "non-zero base: the corner-light column occupies the aux space first");
        assertEquals(5L * 8L + 5L * 8L, armed.auxUsedBytes(), "light plus mid, 8 B per quad each");
        MemorySegment column = armed.auxSpace().segment((long) desc.midTexCoordBase() * 8L, 40L);
        for (int i = 0; i < mid.length; i++) {
            assertEquals(mid[i], column.get(ValueLayout.JAVA_FLOAT, (long) i * 4L),
                    "axis quads first, then general quads, in layer order");
        }
    }

    @Test
    void midRequirementChangeMaterializesAndReleasesOnlyTheMidColumn() {
        float[] mid = {0.10f, 0.11f, 0.20f, 0.21f, 0.30f, 0.31f, 0.40f, 0.41f, 0.50f, 0.51f};
        short[] ids = {10, 11, 12, 13, 14};
        TerrainSectionStore store = newStore();
        SectionDesc before = store.upload(0, 0, 0, geometryWithMid(4, ids, mid), 1L);
        assertEquals(SectionDesc.NO_MID_TEXCOORD, before.midTexCoordBase());
        assertEquals(SectionDesc.NO_AUXILIARY, before.mcEntityBase());

        store.setRequirements(MID_TEXCOORD, 2L);
        SectionDesc armed = store.descriptor(0, 0, 0);
        assertTrue(armed.hasMidTexCoordColumn(), "column materialized from the retained values");
        assertEquals(SectionDesc.NO_AUXILIARY, armed.mcEntityBase(),
                "the entity column is not dragged in by the mid switch");
        assertEquals(before.axisSlabOffset(), armed.axisSlabOffset(), "geometry never moves");
        assertEquals(before.generalSlabOffset(), armed.generalSlabOffset());
        assertEquals(before.lightDataBase(), armed.lightDataBase(),
                "adding the mid column preserves the light column's base (Q8 / R-107)");
        MemorySegment column = store.auxSpace().segment((long) armed.midTexCoordBase() * 8L, 40L);
        for (int i = 0; i < mid.length; i++) {
            assertEquals(mid[i], column.get(ValueLayout.JAVA_FLOAT, (long) i * 4L));
        }

        // The two requirement-driven columns arm and disarm independently.
        store.setRequirements(MC_ENTITY_AND_MID, 3L);
        SectionDesc both = store.descriptor(0, 0, 0);
        assertTrue(both.hasAuxiliaryColumn());
        assertTrue(both.hasMidTexCoordColumn());
        assertEquals(armed.lightDataBase(), both.lightDataBase());
        store.setRequirements(MC_ENTITY, 4L);
        SectionDesc entityOnly = store.descriptor(0, 0, 0);
        assertTrue(entityOnly.hasAuxiliaryColumn(), "the entity column survives the mid release");
        assertEquals(SectionDesc.NO_MID_TEXCOORD, entityOnly.midTexCoordBase());
        assertEquals(both.lightDataBase(), entityOnly.lightDataBase());

        store.setRequirements(TerrainVertexRequirements.NONE, 5L);
        store.collectCompleted(5L);
        assertEquals(5L * 8L, store.auxUsedBytes(), "only the light column remains");
    }

    @Test
    void sectionWithoutMidValuesStaysUnarmed() {
        TerrainSectionStore store = newStore();
        store.setRequirements(MID_TEXCOORD, 1L);
        SectionDesc desc = store.upload(0, 0, 0, geometry(3, new short[0]), 1L);
        assertEquals(SectionDesc.NO_MID_TEXCOORD, desc.midTexCoordBase(),
                "no source values: unarmed, never garbage");
    }

    @Test
    void midEntityAndLightColumnsCoexist() {
        // Q8's simultaneous-maximum confirmation at section scale: all three aux-space
        // columns resident at once, each readable at its own base, none disturbing the
        // others across a replace.
        float[] mid = {0.10f, 0.11f, 0.20f, 0.21f, 0.30f, 0.31f, 0.40f, 0.41f, 0.50f, 0.51f};
        short[] ids = {10, 11, 12, 13, 14};
        TerrainSectionStore store = newStore();
        store.setRequirements(MC_ENTITY_AND_MID, 1L);
        SectionDesc desc = store.upload(0, 0, 0, geometryWithMid(4, ids, mid), 1L);
        assertTrue(desc.hasAuxiliaryColumn());
        assertTrue(desc.hasMidTexCoordColumn());
        // D-5 aux (q-facet-v040-0189): the entity column is allocated 4-byte aligned
        // with its size rounded up to a 4-byte multiple, so 5 ids occupy 12 bytes,
        // not the raw 10.
        long expected = 5L * 8L + 12L + 5L * 8L;
        assertEquals(expected, store.auxUsedBytes(), "light + entity + mid");
        MemorySegment entity = store.auxSpace().segment((long) desc.mcEntityBase() * 2L, 10L);
        for (int i = 0; i < 5; i++) {
            assertEquals(ids[i], entity.get(ValueLayout.JAVA_SHORT, (long) i * 2L));
        }
        MemorySegment column = store.auxSpace().segment((long) desc.midTexCoordBase() * 8L, 40L);
        for (int i = 0; i < mid.length; i++) {
            assertEquals(mid[i], column.get(ValueLayout.JAVA_FLOAT, (long) i * 4L));
        }

        store.upload(0, 0, 0, geometryWithMid(4, ids, mid), 2L);
        store.collectCompleted(2L);
        assertEquals(expected, store.auxUsedBytes(), "replace returns the old columns' bytes");
        SectionDesc replaced = store.descriptor(0, 0, 0);
        assertTrue(replaced.hasAuxiliaryColumn());
        assertTrue(replaced.hasMidTexCoordColumn());
    }

    @Test
    void entityColumnArmsForAGeneralOnlySection() {
        // D-3 (hunt bundle L-I): the mc_Entity column covers general quads too - a
        // section with no axis quads at all still arms, where the axis-sized column
        // could never materialize for it.
        TerrainSectionStore store = newStore();
        store.setRequirements(MC_ENTITY, 1L);
        SectionGeometry geometry = new SectionGeometry(List.of(), List.of(), List.of(),
                List.of(general(), general()), List.of(), List.of(),
                new short[]{77, 78});
        SectionDesc desc = store.upload(0, 0, 0, geometry, 1L);
        assertTrue(desc.hasAuxiliaryColumn(), "general-only section arms its entity column");
        assertEquals(2L * 8L + 2L * 2L, store.auxUsedBytes(), "light + entity over 2 quads");
        MemorySegment entity = store.auxSpace().segment((long) desc.mcEntityBase() * 2L, 4L);
        assertEquals(77, entity.get(ValueLayout.JAVA_SHORT, 0L));
        assertEquals(78, entity.get(ValueLayout.JAVA_SHORT, 2L));
    }

    @Test
    void midBlockColumnFollowsItsOwnRequirement() {
        // C4-04 (hunt bundle L-I): the at_midBlock column is driven by its own
        // requirement, materializes from retained values on a switch, and releases
        // independently - the mid-texcoord column's discipline, a third time.
        int[] midBlock = new int[20];
        for (int i = 0; i < midBlock.length; i++) {
            midBlock[i] = 1000 + i;
        }
        TerrainSectionStore store = newStore();
        SectionDesc before = store.upload(0, 0, 0,
                geometryWithMidBlock(4, new short[0], midBlock), 1L);
        assertEquals(SectionDesc.NO_MID_BLOCK, before.midBlockBase(),
                "requirement off: no column is allocated or read");
        assertEquals(5L * 8L, store.auxUsedBytes(), "only the corner-light column is resident");

        store.setRequirements(MID_BLOCK, 2L);
        SectionDesc armed = store.descriptor(0, 0, 0);
        assertTrue(armed.hasMidBlockColumn(), "column materialized from the retained values");
        assertEquals(SectionDesc.NO_AUXILIARY, armed.mcEntityBase(),
                "the entity column is not dragged in by the mid-block switch");
        assertEquals(before.lightDataBase(), armed.lightDataBase(),
                "adding the mid-block column preserves the light column's base");
        assertEquals(5L * 8L + 5L * 16L, store.auxUsedBytes(), "light + mid-block, 16 B per quad");
        MemorySegment column = store.auxSpace().segment((long) armed.midBlockBase() * 4L, 80L);
        for (int i = 0; i < midBlock.length; i++) {
            assertEquals(midBlock[i], column.get(ValueLayout.JAVA_INT, (long) i * 4L),
                    "axis quads first, then general quads, four ints per quad");
        }

        store.setRequirements(TerrainVertexRequirements.NONE, 3L);
        SectionDesc disarmed = store.descriptor(0, 0, 0);
        assertEquals(SectionDesc.NO_MID_BLOCK, disarmed.midBlockBase());
        store.collectCompleted(3L);
        assertEquals(5L * 8L, store.auxUsedBytes(), "only the light column remains");
    }

    @Test
    void rawUploadCarriesTheMidColumn() {
        float[] mid = {0.10f, 0.11f, 0.20f, 0.21f, 0.30f, 0.31f, 0.40f, 0.41f, 0.50f, 0.51f};
        TerrainSectionStore store = newStore();
        store.setRequirements(MID_TEXCOORD, 1L);
        SectionGeometryRaw raw = new SectionGeometryRaw(
                new int[][]{new int[16], new int[0], new int[0]},
                new int[]{4, 0, 0},
                new short[][]{new short[0], new short[0], new short[0]},
                false,
                new float[][]{new float[12], new float[0], new float[0]},
                new int[][]{new int[9], new int[0], new int[0]},
                new int[]{1, 0, 0},
                new int[][]{new int[0], new int[0], new int[0]},
                new int[][]{new int[0], new int[0], new int[0]},
                new float[][]{new float[]{0.10f, 0.11f, 0.20f, 0.21f, 0.30f, 0.31f, 0.40f, 0.41f},
                        new float[0], new float[0]},
                new float[][]{new float[]{0.50f, 0.51f}, new float[0], new float[0]},
                true);
        SectionDesc desc = store.uploadRaw(0, 0, 0, raw, 1L);
        assertTrue(desc.hasMidTexCoordColumn());
        MemorySegment column = store.auxSpace().segment((long) desc.midTexCoordBase() * 8L, 40L);
        for (int i = 0; i < mid.length; i++) {
            assertEquals(mid[i], column.get(ValueLayout.JAVA_FLOAT, (long) i * 4L),
                    "raw path: axis layers first, then general layers");
        }
    }

    // ---------------------------------------------------------------
    // W2: resident snapshot, translucent generation, coplanar reduction
    // ---------------------------------------------------------------

    /** An up-facing quad in the y=14 plane: the flat-water shape. */
    private static PackedAxisQuad waterQuad(int minX, int minZ, int extentU, int extentV) {
        return PackedAxisQuad.of(minX, 14, minZ, 1, false, extentU, extentV, 3, 0, 0,
                15, 15, 255, 0, 0, 0, 0);
    }

    private static SectionGeometry translucentGeometry(List<PackedAxisQuad> axis,
                                                       List<GeneralQuad> general) {
        return new SectionGeometry(List.of(), List.of(), axis,
                List.of(), List.of(), general, new short[0]);
    }

    @Test
    void snapshotMarksFlatWaterCoplanarAndCarriesCentroids() {
        TerrainSectionStore store = newStore();
        store.upload(0, 0, 0, translucentGeometry(List.of(
                waterQuad(0, 0, 16, 16), waterQuad(0, 0, 8, 8)), List.of()), 1L);
        TerrainSectionStore.ResidentSnapshot snapshot = store.snapshot();
        assertEquals(1, snapshot.descs().length);
        assertTrue(snapshot.translucentCoplanar()[0],
                "two up-facing quads in one y plane are coplanar");
        assertArrayEquals(new float[]{8f, 14f, 8f, 4f, 14f, 4f},
                snapshot.translucentCentroids()[0], 0.0f);
        assertSame(snapshot, store.snapshot(),
                "an unchanged residency serves the cached snapshot");
    }

    @Test
    void snapshotMarksSteppedWaterNotCoplanar() {
        TerrainSectionStore store = newStore();
        store.upload(0, 0, 0, translucentGeometry(List.of(
                waterQuad(0, 0, 16, 16),
                PackedAxisQuad.of(0, 10, 0, 1, false, 16, 16, 3, 0, 0,
                        15, 15, 255, 0, 0, 0, 0)), List.of()), 1L);
        assertFalse(store.snapshot().translucentCoplanar()[0],
                "quads on two different y planes are not coplanar");
    }

    @Test
    void snapshotMarksFlatGeneralQuadsCoplanar() {
        TerrainSectionStore store = newStore();
        float[] flat = {0f, 14.5f, 0f, 16f, 14.5f, 0f, 16f, 14.5f, 16f, 0f, 14.5f, 16f};
        float[] flatSmall = {0f, 14.5f, 0f, 8f, 14.5f, 0f, 8f, 14.5f, 8f, 0f, 14.5f, 8f};
        store.upload(0, 0, 0, translucentGeometry(List.of(), List.of(
                new GeneralQuad(flat, 1, 0, 0, 0),
                new GeneralQuad(flatSmall, 1, 0, 0, 0))), 1L);
        TerrainSectionStore.ResidentSnapshot snapshot = store.snapshot();
        assertTrue(snapshot.translucentCoplanar()[0],
                "two general quads sharing the y=14.5 plane are coplanar");
        assertArrayEquals(new float[]{8f, 14.5f, 8f, 4f, 14.5f, 4f},
                snapshot.translucentCentroids()[0], 0.0f);
    }

    @Test
    void translucentGenerationMovesOnlyWithTranslucentResidency() {
        TerrainSectionStore store = newStore();
        assertEquals(0L, store.translucentGeneration());
        store.upload(0, 0, 0, geometry(2, new short[0]), 1L);
        assertEquals(0L, store.translucentGeneration(),
                "an opaque-only upload leaves the translucent generation alone");
        store.upload(1, 0, 0, translucentGeometry(List.of(waterQuad(0, 0, 16, 16)),
                List.of()), 1L);
        assertEquals(1L, store.translucentGeneration());
        assertEquals(1L, store.snapshot().translucentGeneration(),
                "the snapshot carries the same translucent generation");
        store.upload(0, 0, 0, geometry(3, new short[0]), 2L);
        assertEquals(1L, store.translucentGeneration(),
                "an opaque-only re-upload leaves it alone too");
        store.remove(0, 0, 0, 3L);
        assertEquals(1L, store.translucentGeneration(),
                "removing an opaque-only section leaves it alone");
        store.remove(1, 0, 0, 3L);
        assertEquals(2L, store.translucentGeneration(),
                "removing a translucent section bumps it");
    }

    @Test
    void cappedUploadIsOneAtomicCapCheckAndUpload() {
        // Issue #446: the frontend's old sectionCount -> contains -> upload
        // sequence (three store-lock acquisitions from inside the frontend's
        // own synchronized method) is one store operation with the same rules:
        // at the cap a NEW section is refused, a resident one still replaces.
        TerrainSectionStore store = newStore();
        assertEquals(TerrainSectionStore.UPLOAD_OK,
                store.uploadCapped(0, 0, 0, geometry(2, new short[0]), 1L, 1));
        assertEquals(TerrainSectionStore.UPLOAD_REFUSED_CAP,
                store.uploadCapped(1, 0, 0, geometry(2, new short[0]), 1L, 1));
        assertEquals(1, store.sectionCount(), "the cap refusal must not upload");
        assertEquals(TerrainSectionStore.UPLOAD_OK,
                store.uploadCapped(0, 0, 0, geometry(3, new short[0]), 2L, 1),
                "replacing a resident section is not a cap refusal");
        assertEquals(3, store.descriptor(0, 0, 0).axisQuadCount());
        assertEquals(TerrainSectionStore.UPLOAD_OK,
                store.uploadRawCapped(5, 0, 0, rawOf(geometry(1, new short[0]), false), 1L, 4));
        assertEquals(TerrainSectionStore.UPLOAD_REFUSED_CAP,
                store.uploadRawCapped(6, 0, 0, rawOf(geometry(1, new short[0]), false), 1L, 2));
    }

    @Test
    void rawUploadDerivesTheSameTranslucentMeta() {
        SectionGeometry geometry = translucentGeometry(List.of(
                waterQuad(0, 0, 16, 16), waterQuad(0, 0, 8, 8)), List.of());
        TerrainSectionStore objectStore = newStore();
        objectStore.upload(0, 0, 0, geometry, 1L);
        TerrainSectionStore rawStore = newStore();
        rawStore.uploadRaw(0, 0, 0, rawOf(geometry, false), 1L);
        TerrainSectionStore.ResidentSnapshot viaObject = objectStore.snapshot();
        TerrainSectionStore.ResidentSnapshot viaRaw = rawStore.snapshot();
        assertEquals(viaObject.translucentCoplanar()[0], viaRaw.translucentCoplanar()[0]);
        assertArrayEquals(viaObject.translucentCentroids()[0],
                viaRaw.translucentCentroids()[0], 0.0f);
    }

    @Test
    void persistentSlotsStayStableAndReportOnlyDirtyDelta() {
        TerrainSectionStore store = newStore();
        store.upload(1, 0, 0, geometry(2, new short[0]), 1L);
        store.upload(0, 0, 0, translucentGeometry(List.of(waterQuad(0, 0, 16, 16)), List.of()), 1L);
        store.upload(2, 0, 0, geometry(3, new short[0]), 1L);

        TerrainSectionStore.SlotView view = store.slotView();
        // Logical regions are the default since final-form Step 1: the three sections
        // share one region, so they take the block's local slots 0, 1, 2 exactly as the
        // flat ledger handed them out - but the high water is the block's watermark
        // (256 slots), not the section count.
        assertEquals(256, view.slotHighWater);
        assertEquals(3, view.activeCount);
        assertEquals(1, view.translucentCount);
        assertEquals(1, view.translucentSlots[0], "section (0,0,0) occupies persistent slot 1");

        long seq = store.slotMutationSeq();
        int[] dirty = new int[16];
        assertEquals(0, store.collectDirtySlots(seq, dirty), "no mutations since seq");

        // Remove slot 0 and verify slot 1 & 2 stay at their exact indices.
        store.remove(1, 0, 0, 2L);
        assertEquals(1, store.collectDirtySlots(seq, dirty));
        assertEquals(0, dirty[0], "only removed slot 0 is dirty");
        assertNull(store.slotView().descs[0], "vacated slot 0 is cleared");
        assertEquals(0, store.slotView().descs[1].sectionX(), "slot 1 stays anchored to (0,0,0)");
        assertEquals(2, store.slotView().descs[2].sectionX(), "slot 2 stays anchored to (2,0,0)");
        seq = store.slotMutationSeq();

        // New upload reuses free-list slot 0 without moving slot 1 or 2.
        store.upload(5, 0, 0, geometry(4, new short[0]), 3L);
        assertEquals(1, store.collectDirtySlots(seq, dirty));
        assertEquals(0, dirty[0], "new upload reused free slot 0");
        assertEquals(5, store.slotView().descs[0].sectionX());
        assertEquals(256, store.slotView().slotHighWater, "highWater did not grow");

        // In-place re-upload of slot 1 without translucent removes it from translucentSlots.
        seq = store.slotMutationSeq();
        store.upload(0, 0, 0, geometry(2, new short[0]), 4L);
        assertEquals(1, store.collectDirtySlots(seq, dirty));
        assertEquals(1, dirty[0], "in-place re-upload updated slot 1 only");
        assertEquals(0, store.slotView().translucentCount, "translucentSlots updated incrementally");
    }
}
