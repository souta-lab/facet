package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

/**
 * The adjudication of q-facet-v040-0994, pinned as a contract (lane facet-h1gate-1210,
 * record ~/workspace/night-queue/H1GATE-0994-ADJUDICATION-2026-12-10.md).
 * <p>
 * The GATEREAD-0994 leg (agera HD 620, terrain, vanilla) read zero take-test gate
 * refusals across all 18 steady windows (fastPathAppended total 11,574, fastPathRefused
 * zero everywhere). The only nameable refusals sat in the single cold window:
 * targetNotMain=187 (98.4% of all refusals) and replaying=3.
 * <p>
 * targetNotMain is a by-design fallback seat, not a defect: the fast path's
 * StateSnapshot fixes the main target's identity and viewport at offer time and the
 * executor drains into the main target at world/GUI end, so an offer aimed at a
 * non-main target (an offscreen FBO during the load/menu phase that fills the cold
 * window) cannot be taken. The refusal costs only the foregone fast-path saving on
 * those batches in one transient window; the batch is drawn correctly by the recorder
 * path the submit seat falls through to. Steady-state cost is zero, so there is no
 * gate correction to make on the HD side - this test pins that semantics so a future
 * reader of the counter does not re-open the seat as a defect.
 * <p>
 * Execution half: the refusal seats' counting and the target registry's
 * main/non-main answer the take test reads are driven directly below (each
 * seat counts only itself, snapshots are isolated copies, gate names are
 * distinct and in seat order, a non-main bind answers non-main until the
 * main target binds again). The source pins are the structural remainder
 * per AGENTS.md: the take test itself needs a live recorder/device state.
 */
class FastPathTargetNotMainFallbackContractTest {

    private static final String RECORDER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";

    @Test
    @DisplayName("targetNotMain refusal is counted at its seat and returns false from the take test")
    void targetNotMainIsARefusalSeat() throws IOException {
        String recorder = read(RECORDER);
        assertTrue(recorder.contains("if (!this.targetRegistry.currentIsMain())"),
                "the take test refuses offers whose target is not the main target");
        assertTrue(recorder.contains("facet$noteFastPathGateRefusal(FP_GATE_TARGET_NOT_MAIN);"),
                "the non-main refusal is counted at the targetNotMain seat");
    }

    @Test
    @DisplayName("a take-test refusal falls through to the recorder path at the submit seat")
    void refusalFallsBackToRecorderPath() throws IOException {
        String recorder = read(RECORDER);
        assertTrue(recorder.contains("if (facet$tryVanillaFastPath(vertexStride, formatId, vertexAddress, vertexCount, drawMode))"),
                "the submit seat offers every batch to the fast path first");
        assertTrue(recorder.contains("boolean accepted = submitGeometryBatch(vertexFormat, vertexStride,"),
                "a batch the fast path refuses is submitted to the recorder path, not dropped");
    }

    @Test
    @DisplayName("replaying is likewise a counted refusal seat, not a silent skip")
    void replayingIsARefusalSeat() throws IOException {
        String recorder = read(RECORDER);
        assertTrue(recorder.contains("facet$noteFastPathGateRefusal(FP_GATE_REPLAYING);"),
                "the replaying refusal (3 in the cold window) is counted at its own seat");
    }

    @Test
    @DisplayName("each refusal seat counts only itself and snapshots are isolated")
    void refusalSeatsCountIndependently() throws Exception {
        Lane2ImmediateRecorder recorder = TestInstances.allocate(Lane2ImmediateRecorder.class);
        Field refusals = Lane2ImmediateRecorder.class.getDeclaredField("fastPathGateRefusals");
        refusals.setAccessible(true);
        refusals.set(recorder, new long[Lane2ImmediateRecorder.FP_GATE_COUNT]);
        Method note = Lane2ImmediateRecorder.class.getDeclaredMethod(
                "facet$noteFastPathGateRefusal", int.class);
        note.setAccessible(true);
        note.invoke(recorder, Lane2ImmediateRecorder.FP_GATE_TARGET_NOT_MAIN);
        note.invoke(recorder, Lane2ImmediateRecorder.FP_GATE_TARGET_NOT_MAIN);
        note.invoke(recorder, Lane2ImmediateRecorder.FP_GATE_REPLAYING);
        long[] snapshot = recorder.vanillaFastPathGateRefusals();
        assertEquals(Lane2ImmediateRecorder.FP_GATE_COUNT, snapshot.length);
        assertEquals(2L, snapshot[Lane2ImmediateRecorder.FP_GATE_TARGET_NOT_MAIN],
                "targetNotMain refusals land on their own seat");
        assertEquals(1L, snapshot[Lane2ImmediateRecorder.FP_GATE_REPLAYING],
                "replaying refusals land on theirs, not targetNotMain's");
        long total = 0L;
        for (long count : snapshot) {
            total += count;
        }
        assertEquals(3L, total, "no other seat moved");
        snapshot[Lane2ImmediateRecorder.FP_GATE_TARGET_NOT_MAIN] = 99L;
        assertEquals(2L, recorder.vanillaFastPathGateRefusals()
                        [Lane2ImmediateRecorder.FP_GATE_TARGET_NOT_MAIN],
                "the snapshot is a copy; mutating it cannot rewrite the census");
    }

    @Test
    @DisplayName("gate names are distinct, in seat order, and name the two adjudicated seats")
    void gateNamesNameEverySeatOnce() {
        assertEquals(Lane2ImmediateRecorder.FP_GATE_COUNT,
                Lane2ImmediateRecorder.FAST_PATH_GATE_NAMES.length);
        Set<String> names = new HashSet<>();
        for (String name : Lane2ImmediateRecorder.FAST_PATH_GATE_NAMES) {
            assertTrue(names.add(name), "duplicate gate name: " + name);
        }
        assertEquals("targetNotMain",
                Lane2ImmediateRecorder.FAST_PATH_GATE_NAMES[
                        Lane2ImmediateRecorder.FP_GATE_TARGET_NOT_MAIN]);
        assertEquals("replaying",
                Lane2ImmediateRecorder.FAST_PATH_GATE_NAMES[
                        Lane2ImmediateRecorder.FP_GATE_REPLAYING]);
        assertArrayEquals(new String[]{"replaying", "fontPending", "targetNotMain"},
                java.util.Arrays.copyOf(Lane2ImmediateRecorder.FAST_PATH_GATE_NAMES, 3),
                "seat order is the report order");
    }

    @Test
    @DisplayName("the registry answers non-main for an offscreen bind and main again on rebind")
    void registryAnswersTheTakeTestQuestion() {
        RenderTargetRegistry registry = new RenderTargetRegistry();
        assertTrue(registry.currentIsMain(), "before any bind the current target reads as main");
        assertEquals(RenderTargetRegistry.ImageSlot.MAIN, registry.noteBind(4242L, true, "main"));
        assertTrue(registry.currentIsMain());
        assertEquals(4242L, registry.mainIdentity());
        assertEquals(RenderTargetRegistry.ImageSlot.CHAIN_PAIR,
                registry.noteBind(7777L, false, "offscreen"),
                "a non-main identity routes to the chain pair, not the frame image");
        assertFalse(registry.currentIsMain(),
                "the take test's question answers non-main for the offscreen offer");
        assertEquals(4242L, registry.mainIdentity(),
                "the main identity stays fixed while another target is bound");
        assertEquals(RenderTargetRegistry.ImageSlot.MAIN, registry.noteBind(4242L, true, "main"));
        assertTrue(registry.currentIsMain(), "rebinding main answers main again");
        assertEquals(RenderTargetRegistry.ImageSlot.DEFAULT_PAIR,
                registry.noteBind(0L, false, "default"));
        assertFalse(registry.currentIsMain());
    }

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        return direct;
    }
}
