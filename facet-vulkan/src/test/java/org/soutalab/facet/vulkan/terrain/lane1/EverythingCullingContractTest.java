package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract & unit tests for Everything Culling Steps 1-3 (ledger R-19 / R-173):
 * shared Hi-Z pyramid barrier narrowing, CULL_COMPUTE Hi-Z + visibility bitset,
 * OCCLUSION_BOX_COMPUTE batch Lane 2 AABB culling, and OcclusionCullManager
 * zero-stall hysteresis / velocity padding / exemptions / guard reset.
 *
 * <p>Structural pins (AGENTS.md): the source-reading tests pin cross-module
 * wiring (forge122 mixin/driver seats, descriptor-bank indexing, barrier
 * masks in the recording path) that needs a live device and the Minecraft
 * runtime to execute; the manager and shader seats are executed directly.
 */
class EverythingCullingContractTest {

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative);
    }

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static MemorySegment directSegment(int bytes) {
        return MemorySegment.ofBuffer(ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN));
    }

    @Test
    void cullAndBoxShadersCompileToSpirV() {
        byte[] cullSpirV = ModShaderCompiler.compileCompute(Lane1Shaders.CULL_COMPUTE);
        assertTrue(cullSpirV.length > 0 && (cullSpirV.length % 4) == 0,
                "CULL_COMPUTE with Hi-Z UBO and VisibleBits SSBO must compile to valid SPIR-V");
        byte[] boxSpirV = ModShaderCompiler.compileCompute(Lane1Shaders.OCCLUSION_BOX_COMPUTE);
        assertTrue(boxSpirV.length > 0 && (boxSpirV.length % 4) == 0,
                "OCCLUSION_BOX_COMPUTE must compile to valid SPIR-V");
    }

    @Test
    void sectionHysteresisAndProximityExemption() {
        OcclusionCullManager mgr = new OcclusionCullManager();
        mgr.onFrameBegin(1L, true, false, 0.0, 64.0, 0.0);

        long[] keys = new long[40];
        for (int i = 0; i < 40; i++) {
            keys[i] = OcclusionCullManager.sectionKey(100 + i, 4, 0);
        }
        keys[0] = OcclusionCullManager.sectionKey(0, 4, 0);   // camera section (exempt)
        keys[1] = OcclusionCullManager.sectionKey(1, 4, 1);   // adjacent section (exempt)
        keys[35] = OcclusionCullManager.sectionKey(10, 4, 0); // distant section in word 1 (unique)

        // All bits 0 = occluded on GPU.
        MemorySegment bits = directSegment(64);
        mgr.drainSectionVisibility(bits, keys, 40);
        // After 1 occluded verdict (< OCCLUDE_HYSTERESIS=2), still visible.
        assertTrue(mgr.isSectionVisible(10, 4, 0));

        // Second consecutive occluded verdict culls distant section, but camera-adjacent stays visible.
        mgr.drainSectionVisibility(bits, keys, 40);
        assertFalse(mgr.isSectionVisible(10, 4, 0));
        assertTrue(mgr.isSectionVisible(0, 4, 0), "camera section must never be occluded");
        assertTrue(mgr.isSectionVisible(1, 4, 1), "adjacent section must never be occluded");

        // Single visible bit (bit 35 = word 1, bit 3) immediately resets occlusion streak.
        bits.set(ValueLayout.JAVA_INT, 4L, 1 << (35 & 31));
        mgr.drainSectionVisibility(bits, keys, 40);
        assertTrue(mgr.isSectionVisible(10, 4, 0));
    }

    @Test
    void boxVelocityPaddingExemptionsFastBandAndGuardReset() {
        OcclusionCullManager mgr = new OcclusionCullManager();
        mgr.onFrameBegin(1L, true, false, 0.0, 64.0, 0.0);

        // Near-camera box (<= 6 blocks) is exempt and not queued.
        assertTrue(mgr.queryBoxVisible(10L, 2.0, 64.0, 0.0, 3.0, 66.0, 1.0, 0.0, 0.0, 0.0));
        assertEquals(0, mgr.pendingBoxCount());

        // Huge box (> 32 blocks) and infinite box are exempt and not queued.
        assertTrue(mgr.queryBoxVisible(11L, 30.0, 64.0, 0.0, 70.0, 66.0, 1.0, 0.0, 0.0, 0.0));
        assertTrue(mgr.queryBoxVisible(12L, Double.NEGATIVE_INFINITY, 0.0, 0.0, Double.POSITIVE_INFINITY, 1.0, 1.0, 0.0, 0.0, 0.0));
        assertEquals(0, mgr.pendingBoxCount());

        // Distant moving entity is queued with velocity padding: 0.5 + 1.0 * 3.0 = 3.5 blocks.
        long entityKey = 42L;
        assertTrue(mgr.queryBoxVisible(entityKey, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 1.0, 0.0, 0.0));
        assertEquals(1, mgr.pendingBoxCount());

        MemorySegment dstBoxes = directSegment(OcclusionCullManager.BOX_RECORD_BYTES * 4);
        long[] slotKeys = new long[4];
        int staged = mgr.stageBoxQueries(dstBoxes, slotKeys, 10.0, 60.0, 0.0);
        assertEquals(1, staged);
        assertEquals(entityKey, slotKeys[0]);
        // minX = 20 - 3.5 - prevCamX(10) = 6.5; maxX = 21 + 3.5 - 10 = 14.5
        assertEquals(6.5f, dstBoxes.get(ValueLayout.JAVA_FLOAT, 0L), 1e-4f);
        assertEquals(14.5f, dstBoxes.get(ValueLayout.JAVA_FLOAT, 16L), 1e-4f);

        // Two occluded verdicts cull the entity.
        MemorySegment bits = directSegment(16);
        mgr.drainBoxVisibility(bits, slotKeys, 1);
        assertTrue(mgr.queryBoxVisible(entityKey, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0));
        mgr.stageBoxQueries(dstBoxes, slotKeys, 0.0, 64.0, 0.0);
        mgr.drainBoxVisibility(bits, slotKeys, 1);

        // The subject keeps moving at speed 1.0 - the fast band - so even while occluded
        // it retests every frame (issue #429 section 1: fast subjects are exempt from
        // the cadence).
        mgr.onFrameBegin(2L, true, false, 0.0, 64.0, 0.0);
        assertFalse(mgr.queryBoxVisible(entityKey, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 1.0, 0.0, 0.0));
        assertEquals(1, mgr.pendingBoxCount());
        mgr.stageBoxQueries(dstBoxes, slotKeys, 0.0, 64.0, 0.0);

        mgr.onFrameBegin(3L, true, false, 0.0, 64.0, 0.0);
        assertFalse(mgr.queryBoxVisible(entityKey, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 1.0, 0.0, 0.0));
        assertEquals(1, mgr.pendingBoxCount(), "a fast-band subject retests every frame, cadence or not");

        // Camera guard (hiZGuarded = true) immediately resets all occlusion state.
        mgr.onFrameBegin(4L, true, true, 0.0, 64.0, 0.0);
        assertFalse(mgr.isOcclusionActive());
        assertTrue(mgr.queryBoxVisible(entityKey, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0));
    }

    @Test
    void drainDoesNotResurrectBoxRemovedWhileTestInFlight() {
        OcclusionCullManager mgr = new OcclusionCullManager();
        mgr.onFrameBegin(1L, true, false, 0.0, 64.0, 0.0);
        long key = 4242L;
        // Distant subject is queued and staged for the GPU test.
        assertTrue(mgr.queryBoxVisible(key, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0));
        long[] slotKeys = new long[4];
        MemorySegment dstBoxes = directSegment(OcclusionCullManager.BOX_RECORD_BYTES * 4);
        int staged = mgr.stageBoxQueries(dstBoxes, slotKeys, 0.0, 64.0, 0.0);
        assertEquals(1, staged);
        // Before the verdict drains, the subject comes near the camera and the
        // exemption removes it.
        assertTrue(mgr.queryBoxVisible(key, 2.0, 64.0, 0.0, 3.0, 66.0, 1.0, 0.0, 0.0, 0.0));
        // The in-flight occluded verdict must not resurrect the removed subject:
        // a recreated entry carries lastSeen=Long.MIN_VALUE, which prune skips,
        // so it would stay tracked/occluded forever.
        MemorySegment zeroBits = directSegment(16);
        mgr.drainBoxVisibility(zeroBits, slotKeys, staged);
        assertTrue(mgr.censusSummary().contains("trackedBoxes=0"), mgr.censusSummary());
        assertTrue(mgr.censusSummary().contains("occludedBoxes=0"), mgr.censusSummary());
        // A later subject with the same key starts visible and needs the full
        // hysteresis again; it inherits no streak from the dropped verdict.
        mgr.onFrameBegin(2L, true, false, 0.0, 64.0, 0.0);
        assertTrue(mgr.queryBoxVisible(key, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0));
        mgr.stageBoxQueries(dstBoxes, slotKeys, 0.0, 64.0, 0.0);
        mgr.drainBoxVisibility(zeroBits, slotKeys, 1);
        mgr.onFrameBegin(3L, true, false, 0.0, 64.0, 0.0);
        assertTrue(mgr.queryBoxVisible(key, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0),
                "one occluded verdict after reappearing must not cull (no inherited streak)");
        mgr.stageBoxQueries(dstBoxes, slotKeys, 0.0, 64.0, 0.0);
        mgr.drainBoxVisibility(zeroBits, slotKeys, 1);
        mgr.onFrameBegin(4L, true, false, 0.0, 64.0, 0.0);
        assertFalse(mgr.queryBoxVisible(key, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0),
                "two consecutive occluded verdicts still cull (normal hysteresis intact)");
    }

    @Test
    void removeSectionAndTtlPrunePreventStaleStateLeak() {
        OcclusionCullManager mgr = new OcclusionCullManager();
        mgr.onFrameBegin(1L, true, false, 0.0, 64.0, 0.0);

        long[] secKeys = new long[] { OcclusionCullManager.sectionKey(10, 4, 0) };
        MemorySegment zeroBits = directSegment(16);
        mgr.drainSectionVisibility(zeroBits, secKeys, 1);
        mgr.drainSectionVisibility(zeroBits, secKeys, 1);
        assertFalse(mgr.isSectionVisible(10, 4, 0));

        mgr.removeSection(10, 4, 0);
        assertTrue(mgr.isSectionVisible(10, 4, 0), "removed section must clear occlusion streak");

        long staleKey = 99L;
        mgr.queryBoxVisible(staleKey, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0);
        long[] boxKeys = new long[] { staleKey };
        MemorySegment dstBoxes = directSegment(OcclusionCullManager.BOX_RECORD_BYTES);
        mgr.stageBoxQueries(dstBoxes, boxKeys, 0.0, 64.0, 0.0);
        mgr.drainBoxVisibility(zeroBits, boxKeys, 1);
        mgr.drainBoxVisibility(zeroBits, boxKeys, 1);
        assertFalse(mgr.queryBoxVisible(staleKey, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0));

        // Advance past BOX_TTL_FRAMES (128) on a PRUNE_INTERVAL_FRAMES (64) boundary without touching staleKey.
        mgr.onFrameBegin(192L, true, false, 0.0, 64.0, 0.0);
        assertTrue(mgr.queryBoxVisible(staleKey, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0),
                "stale entity/TE key must be pruned after TTL so reused IDs never stay occluded");
    }

    @Test
    void sameFrameDuplicateQueriesDoNotDoubleEnqueueOrBreakHysteresis() {
        OcclusionCullManager mgr = new OcclusionCullManager();
        mgr.onFrameBegin(10L, true, false, 0.0, 64.0, 0.0);
        long key = 999L;
        // Simulate pass 0 and pass 1 querying the same entity/TE in the same frame.
        assertTrue(mgr.queryBoxVisible(key, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0));
        assertTrue(mgr.queryBoxVisible(key, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0));

        long[] boxKeys = new long[4];
        MemorySegment dstBoxes = directSegment(OcclusionCullManager.BOX_RECORD_BYTES * 4);
        int staged = mgr.stageBoxQueries(dstBoxes, boxKeys, 0.0, 64.0, 0.0);
        assertEquals(1, staged, "same-frame duplicate query must enqueue at most once");

        // A single occluded verdict must NOT reach OCCLUDE_HYSTERESIS (2).
        MemorySegment zeroBits = directSegment((int) OcclusionCullManager.BOX_BITS_BYTES);
        mgr.drainBoxVisibility(zeroBits, boxKeys, staged);
        mgr.onFrameBegin(11L, true, false, 0.0, 64.0, 0.0);
        assertTrue(mgr.queryBoxVisible(key, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0),
                "one occluded frame must keep object visible under 2-frame hysteresis");
    }

    /** Stages whatever is pending and drains an all-occluded verdict for the staged keys. */
    private static void stageAndDrainOccluded(OcclusionCullManager mgr) {
        int pending = mgr.pendingBoxCount();
        if (pending <= 0) {
            return;
        }
        MemorySegment dstBoxes = directSegment(OcclusionCullManager.BOX_RECORD_BYTES * pending);
        long[] slotKeys = new long[pending];
        int staged = mgr.stageBoxQueries(dstBoxes, slotKeys, 0.0, 64.0, 0.0);
        MemorySegment zeroBits = directSegment((int) OcclusionCullManager.BOX_BITS_BYTES);
        mgr.drainBoxVisibility(zeroBits, slotKeys, staged);
    }

    @Test
    void boxRetestCadenceFollowsTheSection1TimeDispersion() {
        OcclusionCullManager mgr = new OcclusionCullManager();
        // Two slow entities whose key hashes spread their phases inside the 4-frame
        // interval: key 100 -> phase 0 (retests at +4), key 101 -> phase 1 (retests at +3).
        long keyA = 100L;
        long keyB = 101L;
        mgr.onFrameBegin(1L, true, false, 0.0, 64.0, 0.0);
        assertTrue(mgr.queryBoxVisible(keyA, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0));
        assertTrue(mgr.queryBoxVisible(keyB, 24.0, 64.0, 0.0, 25.0, 66.0, 1.0, 0.0, 0.0, 0.0));
        assertEquals(2, mgr.pendingBoxCount(), "first sight of a subject is always tested");
        mgr.stageBoxQueries(directSegment(OcclusionCullManager.BOX_RECORD_BYTES * 2),
                new long[2], 0.0, 64.0, 0.0);

        for (long frame = 2L; frame <= 3L; frame++) {
            mgr.onFrameBegin(frame, true, false, 0.0, 64.0, 0.0);
            mgr.queryBoxVisible(keyA, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0);
            mgr.queryBoxVisible(keyB, 24.0, 64.0, 0.0, 25.0, 66.0, 1.0, 0.0, 0.0, 0.0);
            assertEquals(0, mgr.pendingBoxCount(),
                    "no retest before either subject's phase-shifted due frame (frame " + frame + ")");
        }
        // Frame 4: only keyB (phase 1) falls due.
        mgr.onFrameBegin(4L, true, false, 0.0, 64.0, 0.0);
        mgr.queryBoxVisible(keyA, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0);
        mgr.queryBoxVisible(keyB, 24.0, 64.0, 0.0, 25.0, 66.0, 1.0, 0.0, 0.0, 0.0);
        assertEquals(1, mgr.pendingBoxCount(), "keyB's phase (1) makes it due one frame before keyA");
        mgr.stageBoxQueries(directSegment(OcclusionCullManager.BOX_RECORD_BYTES),
                new long[1], 0.0, 64.0, 0.0);
        // Frame 5: keyA (phase 0) falls due; from here both run on the plain 4-frame interval.
        mgr.onFrameBegin(5L, true, false, 0.0, 64.0, 0.0);
        mgr.queryBoxVisible(keyA, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0);
        assertEquals(1, mgr.pendingBoxCount(), "keyA retests 4 frames after its first test");
        mgr.stageBoxQueries(directSegment(OcclusionCullManager.BOX_RECORD_BYTES),
                new long[1], 0.0, 64.0, 0.0);
        for (long frame = 6L; frame <= 8L; frame++) {
            mgr.onFrameBegin(frame, true, false, 0.0, 64.0, 0.0);
            mgr.queryBoxVisible(keyA, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0);
            assertEquals(0, mgr.pendingBoxCount(),
                    "an established subject waits out its interval (frame " + frame + ")");
        }
        mgr.onFrameBegin(9L, true, false, 0.0, 64.0, 0.0);
        mgr.queryBoxVisible(keyA, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0);
        assertEquals(1, mgr.pendingBoxCount(), "the interval stays 4 once the phase is established");
    }

    @Test
    void blockEntityCadenceIsSixteenFramesAndDoublesWhileOccluded() {
        OcclusionCullManager mgr = new OcclusionCullManager();
        // The forge driver's block-entity key for BlockPos (320, 64, 320):
        // (1L << 37) | (320 << 38 | 64 << 26 | 320).
        long beKey = OcclusionCullManager.BLOCK_ENTITY_KEY_BIT
                | (320L << 38) | (64L << 26) | 320L;
        java.util.List<Long> testFrames = new java.util.ArrayList<>();
        boolean culled = false;
        for (long frame = 1L; frame <= 40L; frame++) {
            mgr.onFrameBegin(frame, true, false, 0.0, 64.0, 0.0);
            boolean visible = mgr.queryBoxVisible(beKey,
                    320.0, 64.0, 320.0, 321.0, 66.0, 321.0, 0.0, 0.0, 0.0);
            if (culled) {
                assertFalse(visible,
                        "two occluded verdicts cull the block entity (frame " + frame + ")");
            }
            if (mgr.pendingBoxCount() > 0) {
                testFrames.add(frame);
                stageAndDrainOccluded(mgr);
                if (testFrames.size() == 2) {
                    culled = true;
                }
            }
        }
        // First test on sight; the second inside the first 16-frame interval (its exact
        // frame is the key's hash phase); a third may follow 16 frames after the second -
        // it was scheduled before the culling verdict arrived - but once the subject is
        // occluded the interval doubles to 32, so no fourth test lands by frame 40
        // (the earliest possible fourth is 18 + 32 = frame 50).
        assertTrue(testFrames.size() == 2 || testFrames.size() == 3,
                "expected 2-3 tests in 40 frames, got " + testFrames);
        assertEquals(1L, testFrames.get(0).longValue(), "first sight is tested immediately");
        assertTrue(testFrames.get(1) >= 2L && testFrames.get(1) <= 17L,
                "the second test lands inside the first 16-frame interval, was " + testFrames.get(1));
        if (testFrames.size() == 3) {
            assertEquals(testFrames.get(1) + 16L, testFrames.get(2).longValue(),
                    "the third test still runs on the plain interval (scheduled pre-verdict)");
        }
    }

    @Test
    void occludedEntityRetestsAtTwiceItsInterval() {
        OcclusionCullManager mgr = new OcclusionCullManager();
        long key = 100L; // phase 0, as in the cadence test above
        mgr.onFrameBegin(1L, true, false, 0.0, 64.0, 0.0);
        mgr.queryBoxVisible(key, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0);
        stageAndDrainOccluded(mgr); // streak 1
        // Second test at frame 5 (phase 0) culls it.
        for (long frame = 2L; frame <= 5L; frame++) {
            mgr.onFrameBegin(frame, true, false, 0.0, 64.0, 0.0);
            mgr.queryBoxVisible(key, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0);
            stageAndDrainOccluded(mgr);
        }
        // Occluded from here: retests at 9 (scheduled before the culling verdict, on the
        // plain interval) and then every 8 frames - twice the entity interval.
        for (long frame = 6L; frame <= 25L; frame++) {
            mgr.onFrameBegin(frame, true, false, 0.0, 64.0, 0.0);
            assertFalse(mgr.queryBoxVisible(key, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0),
                    "the culled entity stays culled between retests (frame " + frame + ")");
            boolean expectTest = frame == 9L || frame == 17L || frame == 25L;
            assertEquals(expectTest, mgr.pendingBoxCount() > 0,
                    "occluded retests land on the doubled interval (frame " + frame + ")");
            stageAndDrainOccluded(mgr);
        }
    }

    @Test
    void neighborhoodChangePullsAnOccludedBlockEntityDue() {
        OcclusionCullManager mgr = new OcclusionCullManager();
        long beKey = OcclusionCullManager.BLOCK_ENTITY_KEY_BIT
                | (320L << 38) | (64L << 26) | 320L;
        // Cull the block entity with two occluded verdicts, however its phase falls.
        int tests = 0;
        long frame = 1L;
        while (tests < 2 && frame <= 17L) {
            mgr.onFrameBegin(frame, true, false, 0.0, 64.0, 0.0);
            mgr.queryBoxVisible(beKey, 320.0, 64.0, 320.0, 321.0, 66.0, 321.0, 0.0, 0.0, 0.0);
            if (mgr.pendingBoxCount() > 0) {
                tests++;
                stageAndDrainOccluded(mgr);
            }
            frame++;
        }
        assertEquals(2, tests, "the block entity was tested twice inside its first interval");
        // It is occluded now and not due for a long while. A change in another section
        // does not pull it due; a change in its own section (20, 4, 20) does.
        mgr.onFrameBegin(frame, true, false, 0.0, 64.0, 0.0);
        mgr.noteNeighborhoodChanged(0, 0, 0);
        assertFalse(mgr.queryBoxVisible(beKey, 320.0, 64.0, 320.0, 321.0, 66.0, 321.0, 0.0, 0.0, 0.0));
        assertEquals(0, mgr.pendingBoxCount(), "an unrelated section's change does not retest");
        mgr.noteNeighborhoodChanged(20, 4, 20);
        assertFalse(mgr.queryBoxVisible(beKey, 320.0, 64.0, 320.0, 321.0, 66.0, 321.0, 0.0, 0.0, 0.0),
                "the verdict itself only changes through a retest, never through the note");
        assertEquals(1, mgr.pendingBoxCount(),
                "a block change in the subject's section pulls its retest due immediately");
    }

    @Test
    void shadowSupplyNeverConsultsTheMainCameraOcclusionVerdict() throws IOException {
        String mixin = read(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalAnchorMixin.java");
        int entitySweep = mixin.indexOf("private void facet$shadowSupplyEntitySweep");
        assertTrue(entitySweep >= 0);
        String entitySweepBody = mixin.substring(entitySweep,
                Math.min(mixin.length(), entitySweep + 2600));
        assertTrue(entitySweepBody.contains("shadowEntitySupplyCameraOrNull"),
                "the entity shadow sweep is gated by the shadow camera");
        assertFalse(entitySweepBody.contains("isEntityVisible"),
                "the entity shadow sweep must not apply the main-camera occlusion verdict:"
                        + " an entity culled for the main camera still casts a shadow");
        int beSweep = mixin.indexOf("private void facet$shadowSupplySweep");
        assertTrue(beSweep >= 0);
        String beSweepBody = mixin.substring(beSweep, Math.min(mixin.length(), beSweep + 1600));
        assertTrue(beSweepBody.contains("shadowSupplyCameraOrNull"),
                "the block-entity shadow sweep is gated by the shadow camera");
        assertFalse(beSweepBody.contains("isEntityVisible"),
                "the block-entity shadow sweep must not apply the main-camera occlusion verdict");

        String driver = read(
                "forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java");
        int sweeps = driver.indexOf("static final class ShadowSweep");
        assertTrue(sweeps >= 0);
        String sweepBodies = driver.substring(sweeps);
        assertFalse(sweepBodies.contains("facet$queryBoxOcclusionVisible"),
                "neither shadow sweep may run the per-AABB occlusion query");
        assertFalse(sweepBodies.contains("facet$isSectionOcclusionVisible"),
                "neither shadow sweep may run the section occlusion query");
    }

    @Test
    void neighborhoodChangeIsWiredFromSectionChangesToTheManager() throws IOException {
        String backend = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetBackend.java");
        assertTrue(backend.contains("facet$noteOcclusionNeighborhoodChanged"),
                "the backend contract carries the neighborhood-change note");
        String adapter = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java");
        assertTrue(adapter.contains("facet$noteOcclusionNeighborhoodChanged")
                        && adapter.contains("noteOcclusionNeighborhoodChanged"),
                "the adapter delegates the note to the Lane 1 frontend");
        String frontend = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java");
        assertTrue(frontend.contains("occlusionManager.noteNeighborhoodChanged"),
                "the frontend delegates the note to the occlusion manager");
        String driver = read(
                "forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java");
        int markDirty = driver.indexOf("private boolean markDirty(long k)");
        assertTrue(markDirty >= 0);
        String markDirtyBody = driver.substring(markDirty,
                Math.min(driver.length(), markDirty + 1200));
        assertTrue(markDirtyBody.contains("facet$noteOcclusionNeighborhoodChanged"),
                "markDirty - the funnel for section content changes - raises the note");
    }

    @Test
    void nameplatesShareTheEntityVerdictByConstruction() throws IOException {
        String mixin = read(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalAnchorMixin.java");
        // There is no separate nameplate seat in the drive: in 1.12.2 the nameplate is
        // drawn inside the entity's own render, so the single isEntityVisible gate in
        // front of renderEntityStatic is the verdict the nameplate shares (issue #429
        // section 1: attachments share the body's verdict, no separate test).
        assertFalse(mixin.contains("renderName"),
                "no nameplate-specific seat may appear in the entity drive");
        int gate = mixin.indexOf("renderer.isEntityVisible(entity)");
        int draw = mixin.indexOf("this.renderManager.renderEntityStatic");
        assertTrue(gate >= 0 && draw > gate,
                "the main drive's entity draw is gated by the shared occlusion verdict");
    }

    @Test
    void hiZBarriersAreNarrowedAndFrontendAndDriverAreWired() throws IOException {
        String shaders = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1Shaders.java");
        assertTrue(shaders.contains("atomicAnd(visibleBits[slot >> 5u], ~(1u << (slot & 31u)));"),
                "only Hi-Z-occluded sections clear their bit in pre-filled visibleBits");

        String frontend = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java");
        int hiZStart = frontend.indexOf("public synchronized LongConsumer recordHiZBuild");
        assertTrue(hiZStart >= 0);
        // The window spans recordHiZBuild through the barrier setup in
        // recordHiZBuildCore; the #1878 seat-B isUsable guard inside
        // recordHiZBuild shifted that barrier code past the old 4200 window.
        String hiZBody = frontend.substring(hiZStart, Math.min(frontend.length(), hiZStart + 4600));
        assertFalse(hiZBody.contains("VK_PIPELINE_STAGE_ALL_COMMANDS_BIT"),
                "recordHiZBuild must not stall ALL_COMMANDS");
        assertFalse(hiZBody.contains("VK_ACCESS_MEMORY_WRITE_BIT"),
                "recordHiZBuild must use narrow depth/shader access masks instead of MEMORY_WRITE");
        assertTrue(hiZBody.contains("VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT"),
                "recordHiZBuild must synchronize specifically against depth attachment writes");
        assertTrue(hiZBody.contains("VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT"),
                "recordHiZBuild exit barrier must cover subsequent fragment depth reads");

        int packMainStart = frontend.indexOf("private synchronized void recordMainCullDispatchFromWorld");
        assertTrue(packMainStart >= 0);
        String packMainBody = frontend.substring(packMainStart, Math.min(frontend.length(), packMainStart + 1000));
        assertTrue(packMainBody.contains("this.occlusionManager.clearWorld()"),
                "pack main cull path must reset occlusionManager so Pack-OFF -> Pack-ON never leaks state");

        assertTrue(frontend.contains("cullHiZParams") && frontend.contains("cullVisibleBits")
                && frontend.contains("boxCullProgram") && frontend.contains("occlusionManager"));

        String driver = read(
                "forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java");
        assertTrue(driver.contains("facet$isSectionOcclusionVisible"),
                "FacetTerrainDriver must wire coarse section occlusion skip");
        assertTrue(driver.contains("facet$queryBoxOcclusionVisible"),
                "FacetTerrainDriver must wire fine Lane 2 AABB occlusion query");
    }

    @Test
    void frustumOnlyDispatchSkipsSectionVisibilityReset() throws IOException {
        String frontend = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java");
        assertTrue(frontend.contains("if (hiZActive) {\n"
                + "            System.arraycopy(stagedSectionKeys,"));
        assertTrue(frontend.contains("if (this.hiZ) {\n"
                + "                // A Hi-Z-enabled slot keeps frustum-culled sections visible,"));
        assertTrue(frontend.contains("if (this.hiZ) {\n"
                + "                bufferBarrier2(reset.get(resetIdx++), visibleBits,"));
        assertTrue(frontend.contains("1 + (this.hiZ ? 1 : 0) + (boxCount > 0 ? 1 : 0)"));
    }

    @Test
    void bothHiZBuildersRequireTheGpuCullConsumer() throws IOException {
        String frontend = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java");
        for (String builder : new String[]{"LongConsumer recordHiZBuild(", "boolean recordPackHiZBuild("}) {
            int start = frontend.indexOf(builder);
            assertTrue(start >= 0, builder);
            int body = frontend.indexOf('{', start);
            assertTrue(frontend.substring(body).stripLeading().startsWith(
                    "{\n        if (!this.hiZ || !canCull() ||"), builder);
        }
    }

    @Test
    void packAndVanillaHiZBuildsOwnSeparateDescriptorBanks() throws IOException {
        // F-2 (PR #469 leg, RX BSL): the pack build (depthtex0) and the vanilla
        // build (frame depth) record into the same command buffer in one frame.
        // Sharing one per-slot descriptor bank let the second build's
        // vkUpdateDescriptorSets rewrite the level + SPD sets the first build
        // had already bound to that still-recording buffer, invalidating it
        // (VUID-vkEndCommandBuffer-commandBuffer-00059, 8 sets per buffer).
        String frontend = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java");
        assertTrue(frontend.contains("packHiZSlots"),
                "the pack Hi-Z source must own a binding bank separate from hiZSlots");
        assertTrue(frontend.contains("2 * FRAME_SLOTS * MAX_HIZ_LEVELS")
                        && frontend.contains("2 * FRAME_SLOTS,"),
                "both Hi-Z programs must allocate two banks of descriptor sets");
        assertTrue(frontend.contains("(setBank * FRAME_SLOTS + slot) * MAX_HIZ_LEVELS + level")
                        && frontend.contains("hiZSpdProgram.sets[setBank * FRAME_SLOTS + slot]"),
                "descriptor writes and binds must index the caller's bank");
        int packStart = frontend.indexOf("public synchronized boolean recordPackHiZBuild");
        assertTrue(packStart >= 0);
        String packBody = frontend.substring(packStart,
                Math.min(frontend.length(), packStart + 900));
        assertTrue(packBody.contains("frameSlot, true"),
                "recordPackHiZBuild must select the pack bank");
    }

    @Test
    void sectionKeysAreDistinctAcrossCoordinatesAndSigns() {
        long base = OcclusionCullManager.sectionKey(10, 4, 0);
        assertTrue(base != OcclusionCullManager.sectionKey(11, 4, 0), "x moves the key");
        assertTrue(base != OcclusionCullManager.sectionKey(10, 5, 0), "y moves the key");
        assertTrue(base != OcclusionCullManager.sectionKey(10, 4, 1), "z moves the key");
        assertTrue(OcclusionCullManager.sectionKey(-10, 4, 0)
                        != OcclusionCullManager.sectionKey(10, 4, 0),
                "negative coordinates do not alias positive ones");
        assertEquals(base, OcclusionCullManager.sectionKey(10, 4, 0),
                "the key is a pure function of the coordinates");
    }

    @Test
    void clearWorldResetsOcclusionStateAndInactiveManagerNeverCulls() {
        OcclusionCullManager mgr = new OcclusionCullManager();
        // Before any active frame the manager must not cull anything.
        assertFalse(mgr.isOcclusionActive());
        assertTrue(mgr.isSectionVisible(10, 4, 0));
        assertTrue(mgr.queryBoxVisible(7L, 20.0, 64.0, 0.0, 21.0, 66.0, 1.0, 0.0, 0.0, 0.0));

        mgr.onFrameBegin(1L, true, false, 0.0, 64.0, 0.0);
        long[] secKeys = new long[] { OcclusionCullManager.sectionKey(10, 4, 0) };
        MemorySegment zeroBits = directSegment(16);
        mgr.drainSectionVisibility(zeroBits, secKeys, 1);
        mgr.drainSectionVisibility(zeroBits, secKeys, 1);
        assertFalse(mgr.isSectionVisible(10, 4, 0), "two occluded verdicts cull");

        // The pack main cull path's reset seat: a world switch must not leak
        // the previous world's occlusion verdicts into the next.
        mgr.clearWorld();
        assertTrue(mgr.isSectionVisible(10, 4, 0),
                "clearWorld drops every section verdict");
        assertEquals(0, mgr.pendingBoxCount(), "clearWorld drops pending box queries");
    }

    @Test
    void cullShaderClearsOnlyOccludedBitsInTheVisibleBitset() {
        // Executed against the production shader string itself (the same
        // constant the compile test feeds the compiler), not the source file.
        assertTrue(Lane1Shaders.CULL_COMPUTE.contains(
                        "atomicAnd(visibleBits[slot >> 5u], ~(1u << (slot & 31u)));"),
                "only Hi-Z-occluded sections clear their bit in pre-filled visibleBits");
        assertFalse(Lane1Shaders.CULL_COMPUTE.contains("atomicOr(visibleBits"),
                "the cull pass never sets visibility bits back");
    }
}
