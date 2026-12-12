package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.core.geometry.PackedAxisQuad;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * prepareFrame monitor shrink (RESIDUAL-1001 section 4-B): stageDescriptors
 * used to take the store monitor on every frame just to re-read slotHighWater
 * and the per-layer quad maxima, and uploadFrameDescriptors took it on every
 * pass just to discover the slot had already synced the current mutation
 * sequence. The shrink rests on one store invariant: every change to
 * slotHighWater / maxAxisLayerQuads / maxGeneralLayerQuads is followed, as
 * the last write of the same critical section, by a slotMutationSeq bump, and
 * the sequence is volatile - so an unchanged lock-free sequence read proves
 * the monitor-held sync would re-read identical values and may be skipped.
 * These tests pin the invariant behaviourally on a host-backed store and pin
 * the frontend wiring by source contract (the frontend seats are
 * device-bound).
 * <p>
 * Structural pin note (AGENTS.md): the frontend source pins below cover
 * device-bound staging seats; the store invariant they rely on is executed
 * directly, including the volatile/lock-free shape by reflection.
 */
class Lane1StageMonitorShrinkContractTest {

    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";
    private static final String STORE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainSectionStore.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    private TerrainSectionStore newStore() {
        return new TerrainSectionStore(new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 16));
    }

    private static PackedAxisQuad quad(int x) {
        return PackedAxisQuad.of(x, 0, 0, 1, false, 1, 1, 3, 0, 0, 15, 15, 255, 0, 0, 0, 0);
    }

    private static SectionGeometry geometry(int axisQuads) {
        List<PackedAxisQuad> solid = new ArrayList<>();
        for (int i = 0; i < axisQuads; i++) {
            solid.add(quad(i));
        }
        float[] positions = new float[12];
        return new SectionGeometry(solid, List.of(), List.of(),
                List.of(new GeneralQuad(positions, 1, 0, 0, 0)), List.of(), List.of(), new short[0]);
    }

    @Test
    void volatileSequenceAgreesWithTheMonitorRead() {
        TerrainSectionStore store = newStore();
        assertEquals(store.slotMutationSeq(), store.slotMutationSeqVolatile());
        store.upload(1, 0, 0, geometry(2), 1L);
        assertEquals(store.slotMutationSeq(), store.slotMutationSeqVolatile());
        store.remove(1, 0, 0, 2L);
        assertEquals(store.slotMutationSeq(), store.slotMutationSeqVolatile());
    }

    @Test
    void everyHighWaterOrMaximaChangeBumpsTheSequence() {
        TerrainSectionStore store = newStore();
        long seq = store.slotMutationSeqVolatile();
        int highWater = store.slotHighWater();
        int maxAxis = store.maxAxisLayerQuads();
        int maxGeneral = store.maxGeneralLayerQuads();

        // Upload that grows the high-water and the axis maximum.
        store.upload(0, 0, 0, geometry(4), 1L);
        assertTrue(store.slotHighWater() != highWater || store.maxAxisLayerQuads() != maxAxis
                        || store.maxGeneralLayerQuads() != maxGeneral,
                "the test geometry must actually move a stage value");
        assertTrue(store.slotMutationSeqVolatile() > seq,
                "a stage-value change must come with a sequence bump");
        seq = store.slotMutationSeqVolatile();
        highWater = store.slotHighWater();

        // Removal of the only section drops the high-water back to zero.
        store.remove(0, 0, 0, 2L);
        assertEquals(0, store.slotHighWater());
        assertTrue(store.slotMutationSeqVolatile() > seq,
                "the high-water change on removal must bump the sequence");
    }

    @Test
    void unchangedSequenceMeansUnchangedStageValues() {
        TerrainSectionStore store = newStore();
        store.upload(2, 0, 0, geometry(3), 1L);
        store.upload(5, 0, 0, geometry(1), 1L);
        long seq = store.slotMutationSeqVolatile();
        int highWater = store.slotHighWater();
        int maxAxis = store.maxAxisLayerQuads();
        int maxGeneral = store.maxGeneralLayerQuads();
        // Repeated lock-free polls while nothing mutates: the values a
        // monitor-held sync would read are the captured ones.
        for (int i = 0; i < 8; i++) {
            assertEquals(seq, store.slotMutationSeqVolatile());
            assertEquals(highWater, store.slotHighWater());
            assertEquals(maxAxis, store.maxAxisLayerQuads());
            assertEquals(maxGeneral, store.maxGeneralLayerQuads());
        }
        // And collectDirtySlots agrees the sequence stands for "no change".
        assertEquals(0, store.collectDirtySlots(seq, new int[16]));
    }

    @Test
    void sequenceFieldIsVolatileAndVolatileAccessorIsNotSynchronized() throws Exception {
        java.lang.reflect.Field field = TerrainSectionStore.class.getDeclaredField("slotMutationSeq");
        assertTrue(java.lang.reflect.Modifier.isVolatile(field.getModifiers()),
                "the lock-free change check needs a volatile sequence");
        assertFalse(java.lang.reflect.Modifier.isSynchronized(
                        TerrainSectionStore.class.getMethod("slotMutationSeqVolatile").getModifiers()),
                "the volatile accessor must not take the store monitor");
        assertTrue(java.lang.reflect.Modifier.isSynchronized(
                        TerrainSectionStore.class.getMethod("slotMutationSeq").getModifiers()),
                "the monitor read stays synchronized for the locked sync");
    }

    @Test
    void sequenceIsMonotonicAcrossUploadRemoveAndReupload() {
        TerrainSectionStore store = newStore();
        long seq = store.slotMutationSeqVolatile();
        store.upload(0, 0, 0, geometry(2), 1L);
        long afterUpload = store.slotMutationSeqVolatile();
        assertTrue(afterUpload > seq);
        store.remove(0, 0, 0, 2L);
        long afterRemove = store.slotMutationSeqVolatile();
        assertTrue(afterRemove > afterUpload);
        store.upload(0, 0, 0, geometry(5), 3L);
        assertTrue(store.slotMutationSeqVolatile() > afterRemove,
                "re-uploading a removed section is a new mutation, never a sequence reuse");
        assertEquals(store.slotMutationSeq(), store.slotMutationSeqVolatile());
    }

    @Test
    void collectDirtySlotsReportsChangeOnlyAfterAMutation() {
        TerrainSectionStore store = newStore();
        store.upload(1, 0, 0, geometry(2), 1L);
        long seq = store.slotMutationSeqVolatile();
        assertEquals(0, store.collectDirtySlots(seq, new int[16]),
                "an unchanged sequence collects nothing");
        store.upload(4, 0, 0, geometry(1), 1L);
        int dirty = store.collectDirtySlots(seq, new int[16]);
        assertTrue(dirty != 0, "a mutation after the captured sequence must be reported");
        assertEquals(0, store.collectDirtySlots(store.slotMutationSeqVolatile(), new int[16]));
    }

    @Test
    void storeSequenceFieldIsVolatileAndAccessorIsLockFree() throws IOException {
        String src = read(STORE);
        assertTrue(src.contains("private volatile long slotMutationSeq;"),
                "slotMutationSeq must be volatile for the lock-free change check");
        int accessorAt = src.indexOf("public long slotMutationSeqVolatile()");
        assertTrue(accessorAt >= 0, "the lock-free accessor must exist");
        assertTrue(src.indexOf("public synchronized long slotMutationSeqVolatile()") < 0,
                "the volatile accessor must not take the store monitor");
    }

    @Test
    void stageDescriptorsSkipsTheMonitorWhenTheSequenceStands() throws IOException {
        String src = read(FRONTEND);
        int methodAt = src.indexOf("private void stageDescriptors()");
        int fastPathAt = src.indexOf("stagedStoreSeq == store.slotMutationSeqVolatile()", methodAt);
        int lockAt = src.indexOf("synchronized (store)", methodAt);
        assertTrue(fastPathAt > methodAt && lockAt > fastPathAt,
                "stageDescriptors must check the cached sequence before taking the store monitor");
        int cacheWriteAt = src.indexOf("stagedStoreSeq = store.slotMutationSeq();", lockAt);
        assertTrue(cacheWriteAt > lockAt,
                "the locked sync must record the sequence it synced");
    }

    @Test
    void uploadFrameDescriptorsSkipsTheMonitorWhenTheSlotStands() throws IOException {
        String src = read(FRONTEND);
        int methodAt = src.indexOf("private void uploadFrameDescriptors(int slot)");
        int fastPathAt = src.indexOf("syncedDescSeq[slot] == store.slotMutationSeqVolatile()", methodAt);
        int lockAt = src.indexOf("synchronized (store)", methodAt);
        assertTrue(fastPathAt > methodAt && lockAt > fastPathAt,
                "uploadFrameDescriptors must check the slot's synced sequence before the monitor");
    }

    @Test
    void invalidationResetsTheStageSequenceCache() throws IOException {
        String src = read(FRONTEND);
        int methodAt = src.indexOf("private void invalidateSlotSync()");
        int resetAt = src.indexOf("this.stagedStoreSeq = -1L;", methodAt);
        int methodEnd = src.indexOf("\n    }", methodAt);
        assertTrue(resetAt > methodAt && resetAt < methodEnd,
                "invalidateSlotSync must reset stagedStoreSeq so a store swap or staging "
                        + "rebuild can never be mistaken for an unchanged sequence");
    }
}
