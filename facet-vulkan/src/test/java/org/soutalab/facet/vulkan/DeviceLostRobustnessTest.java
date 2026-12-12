package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK10;

import java.io.IOException;
import java.util.EnumSet;
import java.util.Set;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The two robustness rules of item 416 (issue #425): a device loss must degrade the renderer, not crash it.
 * <p>
 * The reporter's session produced two crash reports from one device loss. The first was the reload teardown:
 * {@code settleGpu}'s {@code vkDeviceWaitIdle} returned {@code VK_ERROR_DEVICE_LOST} and the wait threw, so a
 * scheduled task that only <em>detected</em> the loss died reporting it. The second, three seconds later, was
 * the stall guard: the latch was up, a sky draw was refused, and {@code FacetNativeDraw} threw the refusal
 * into {@code RenderGlobal.renderSky}. Both fixes are decisions over values that exist without a device - the
 * wait's result code, and the latch's state at the draw entry - so the tests execute the wait result handler and
 * the refusal decision. A structural check covers the device-bound draw entry.
 * <p>
 * What these tests prove and what they do not: they prove which results settleGpu absorbs, that settleGpu
 * consults its rule before its throw, and that the draw entry decides a refusal by the latch (a counted
 * skip since DP-02, for live-backend refusals too). They prove nothing about a lost device itself - that
 * the reload now completes and the session degrades is the reporting user's NVIDIA session, which is not
 * runnable here.
 */
class DeviceLostRobustnessTest {

    /** Only the device-loss report is absorbed; every other result keeps settleGpu's existing contract. */
    @Test
    void onlyDeviceLossIsAbsorbedByTheSettle() {
        assertTrue(FrameCoordinator.facet$settleReportsDeviceLoss(VK10.VK_ERROR_DEVICE_LOST),
                "VK_ERROR_DEVICE_LOST (-4) is the report the reporter's teardown died on");
        assertFalse(FrameCoordinator.facet$settleReportsDeviceLoss(VK10.VK_SUCCESS),
                "success is not a failure to absorb (the settle does not consult the rule on success)");
        assertFalse(FrameCoordinator.facet$settleReportsDeviceLoss(VK10.VK_TIMEOUT),
                "a timeout is a busy device, not a gone one: it keeps the throw");
        assertFalse(FrameCoordinator.facet$settleReportsDeviceLoss(VK10.VK_ERROR_OUT_OF_DEVICE_MEMORY),
                "out-of-memory is a different failure with a live device: it keeps the throw");
        assertFalse(FrameCoordinator.facet$settleReportsDeviceLoss(VK10.VK_ERROR_INITIALIZATION_FAILED),
                "an initialization failure is not a lost device: it keeps the throw");
    }

    @Test
    void waitResultControlsTeardownAndLatchesBeforeReportingOrThrowing() {
        var events = new java.util.ArrayList<String>();
        Runnable stall = () -> events.add("stalled");
        assertTrue(FrameCoordinator.acceptIdleResult(VK10.VK_SUCCESS, "resize", stall, events::add));
        assertTrue(events.isEmpty());

        assertFalse(FrameCoordinator.acceptIdleResult(VK10.VK_ERROR_DEVICE_LOST, "resize", stall, events::add));
        assertEquals(2, events.size());
        assertEquals("stalled", events.get(0));
        assertTrue(events.get(1).contains("resize"));
        assertTrue(events.get(1).contains("VK_ERROR_DEVICE_LOST"));

        events.clear();
        var error = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> FrameCoordinator.acceptIdleResult(VK10.VK_TIMEOUT, "reload", stall, events::add));
        assertEquals(java.util.List.of("stalled"), events);
        assertTrue(error.getMessage().contains("reload"));
    }

    /**
     * The native draw entry: a refusal while the latch is up is a counted, skipped draw - and since the
     * drawpath audit's DP-02 disposition, so is a refusal on a live backend. The caller enumeration
     * behind DP-02 showed the entry's one caller sits inside {@code VertexBuffer.drawArrays}, whose
     * vanilla and Forge callers hold no catch, so the live-backend throw this test used to pin was the
     * same propagation shape as the stall crash above it. The no-backend case was the last throw, and
     * it fell the same way: LEG-FP2-B2-REACCEPT-2 (2026-12-02) measured it killing the client at
     * RenderGlobal's sky draw after window renderer creation had failed closed, a designed state
     * whose failure is already reported at the creation seat. It is a counted skip now, checked
     * before any submission happens.
     * <p>
     * Execution split: the no-backend case is executed by
     * {@code FacetNativeDrawNoBackendTest} in forge122 (no backend installed is the
     * test JVM's natural state). The stalled and live-refusal branches stay a
     * structural exception here: the entry gates on
     * {@code instanceof VulkanBackendAdapter}, an adapter cannot be constructed
     * without a device, and a plain {@code FacetBackend} fake never reaches these
     * branches - so no device-free execution can drive them.
     */
    @Test
    void theNativeDrawEntrySkipsWhileStalledAndOnLiveRefusals() throws IOException {
        String source = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/core/FacetNativeDraw.java"));
        int stallCheck = source.indexOf("facet$isGpuStalled()");
        int refusedNote = source.indexOf("NativeDrawSkipCensus.noteRefusedSkip()");
        assertTrue(stallCheck >= 0, "the entry consults the backend's stall latch on a refusal");
        assertTrue(refusedNote > stallCheck,
                "a live-backend refusal is counted as a skip after the stall check, not thrown");
        String skipped = source.substring(stallCheck, refusedNote);
        assertTrue(skipped.contains("NativeDrawSkipCensus.noteStalledSkip()"),
                "the stalled skip is counted in its own population");
        assertTrue(skipped.contains("return true;"),
                "the stalled branch returns handled: the draw is skipped, the caller cancels, "
                        + "and the frame continues degraded (the excursion never takes a stalled refusal)");
        assertFalse(source.contains("native VertexBuffer draw refused"),
                "no refusal throw remains: a refusal degrades to the counted skip (DP-02)");
        assertFalse(source.contains("throw new IllegalStateException"),
                "no throw remains in the entry: every refusal degrades to a counted skip");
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }

    /**
     * The settle itself, executed: success proceeds, the absorbed result is the device-loss report (the
     * call site reads it as "note the stall, return false, release nothing"), and the throw survives for
     * every result the rule does not absorb. The decision function is consulted for every result, so the
     * rule-before-throw order the grep used to pin is the function's own structure.
     */
    @Test
    void theSettleDecidesProceedAbsorbOrThrowPerResult() {
        assertEquals(FrameCoordinator.facet$SettleWaitOutcome.PROCEED,
                FrameCoordinator.facet$settleWaitOutcome(VK10.VK_SUCCESS),
                "a successful wait proceeds to the settle's confirmation bookkeeping");
        assertEquals(FrameCoordinator.facet$SettleWaitOutcome.ABSORB_DEVICE_LOSS,
                FrameCoordinator.facet$settleWaitOutcome(VK10.VK_ERROR_DEVICE_LOST),
                "the device-loss report is absorbed: false return, nothing released");
        assertEquals(FrameCoordinator.facet$SettleWaitOutcome.THROW,
                FrameCoordinator.facet$settleWaitOutcome(VK10.VK_TIMEOUT),
                "a timeout keeps the throw");
        assertEquals(FrameCoordinator.facet$SettleWaitOutcome.THROW,
                FrameCoordinator.facet$settleWaitOutcome(VK10.VK_ERROR_OUT_OF_DEVICE_MEMORY),
                "out-of-memory keeps the throw");
        assertEquals(FrameCoordinator.facet$SettleWaitOutcome.THROW,
                FrameCoordinator.facet$settleWaitOutcome(VK10.VK_ERROR_INITIALIZATION_FAILED),
                "an initialization failure keeps the throw");
        // The two pure functions agree: absorption is exactly the device-loss rule, nothing wider.
        for (int result : new int[] {VK10.VK_SUCCESS, VK10.VK_TIMEOUT, VK10.VK_ERROR_DEVICE_LOST,
                VK10.VK_ERROR_OUT_OF_DEVICE_MEMORY, VK10.VK_ERROR_INITIALIZATION_FAILED}) {
            assertEquals(FrameCoordinator.facet$settleReportsDeviceLoss(result),
                    FrameCoordinator.facet$settleWaitOutcome(result)
                            == FrameCoordinator.facet$SettleWaitOutcome.ABSORB_DEVICE_LOSS,
                    "absorption and the device-loss rule coincide for result " + result);
        }
    }

    /**
     * The native draw entry's refusal decision, executed over its input space: the stall latch decides
     * first (a counted stalled skip, never the excursion - there is no live frame to borrow), the
     * shutter's exit is provenance-scoped to the program owner's own buffer with a frame open, and
     * every other refusal - including a shutter refusal of the game's own buffers, an unclassified
     * buffer, or the owner's buffer with no frame open - is the counted refused skip. No outcome throws:
     * the entry's callers hold no catch, which is the propagation shape both crash reports took.
     */
    @Test
    void theNativeDrawRefusalDecisionCoversItsInputSpace() {
        // Stall first, whatever the other facts are.
        assertEquals(NativeDrawRefusal.Outcome.STALLED_SKIP,
                NativeDrawRefusal.decide(true, false, DrawProvenance.VANILLA, false));
        assertEquals(NativeDrawRefusal.Outcome.STALLED_SKIP,
                NativeDrawRefusal.decide(true, true, DrawProvenance.MOD, true),
                "even a shutter-shaped refusal is a stalled skip while the latch is up");
        // The excursion: shutter refusal, owner's own buffer, frame open - all three required.
        assertEquals(NativeDrawRefusal.Outcome.EXCURSION,
                NativeDrawRefusal.decide(false, true, DrawProvenance.MOD, true));
        assertEquals(NativeDrawRefusal.Outcome.REFUSED_SKIP,
                NativeDrawRefusal.decide(false, true, DrawProvenance.MOD, false),
                "no frame open: the owner's own buffer takes the counted skip (ruling #19233)");
        assertEquals(NativeDrawRefusal.Outcome.REFUSED_SKIP,
                NativeDrawRefusal.decide(false, true, DrawProvenance.VANILLA, true),
                "the game's own buffers are never excused to the converter route");
        assertEquals(NativeDrawRefusal.Outcome.REFUSED_SKIP,
                NativeDrawRefusal.decide(false, true, DrawProvenance.UNKNOWN, true),
                "an unclassified buffer takes the vanilla-safe side");
        // A plain live-backend refusal is the counted skip.
        assertEquals(NativeDrawRefusal.Outcome.REFUSED_SKIP,
                NativeDrawRefusal.decide(false, false, DrawProvenance.MOD, true));
        assertEquals(NativeDrawRefusal.Outcome.REFUSED_SKIP,
                NativeDrawRefusal.decide(false, false, DrawProvenance.VANILLA, false));
    }
    @Test
    void theSettleOutcomeIsExhaustiveOverEveryNamedResultCode() {
        int[] named = {
                VK10.VK_SUCCESS, VK10.VK_NOT_READY, VK10.VK_TIMEOUT, VK10.VK_EVENT_SET,
                VK10.VK_EVENT_RESET, VK10.VK_INCOMPLETE,
                VK10.VK_ERROR_OUT_OF_HOST_MEMORY, VK10.VK_ERROR_OUT_OF_DEVICE_MEMORY,
                VK10.VK_ERROR_INITIALIZATION_FAILED, VK10.VK_ERROR_DEVICE_LOST,
                VK10.VK_ERROR_MEMORY_MAP_FAILED, VK10.VK_ERROR_LAYER_NOT_PRESENT,
                VK10.VK_ERROR_EXTENSION_NOT_PRESENT, VK10.VK_ERROR_FEATURE_NOT_PRESENT,
                VK10.VK_ERROR_INCOMPATIBLE_DRIVER, VK10.VK_ERROR_TOO_MANY_OBJECTS,
                VK10.VK_ERROR_FORMAT_NOT_SUPPORTED, VK10.VK_ERROR_FRAGMENTED_POOL,
                VK10.VK_ERROR_UNKNOWN, VK10.VK_ERROR_VALIDATION_FAILED,
                1000001003, -1000001004, -1000069000, -1000161000, -1000257000, -1000072003,
        };
        int proceed = 0, absorb = 0, throwCount = 0;
        for (int result : named) {
            FrameCoordinator.facet$SettleWaitOutcome outcome =
                    FrameCoordinator.facet$settleWaitOutcome(result);
            assertNotNull(outcome, "outcome for result " + result);
            assertEquals(result == VK10.VK_ERROR_DEVICE_LOST,
                    FrameCoordinator.facet$settleReportsDeviceLoss(result));
            assertEquals(FrameCoordinator.facet$settleReportsDeviceLoss(result),
                    outcome == FrameCoordinator.facet$SettleWaitOutcome.ABSORB_DEVICE_LOSS);
            switch (outcome) {
                case PROCEED -> proceed++;
                case ABSORB_DEVICE_LOSS -> absorb++;
                case THROW -> throwCount++;
            }
        }
        assertEquals(1, proceed);
        assertEquals(1, absorb);
        assertEquals(named.length - 2, throwCount);
    }

    @Test
    void theSettleOutcomeSweepsTheWholeResultSpace() {
        int proceed = 0, absorb = 0;
        for (int result = -1000; result <= 1000; result++) {
            FrameCoordinator.facet$SettleWaitOutcome expected =
                    result == VK10.VK_SUCCESS ? FrameCoordinator.facet$SettleWaitOutcome.PROCEED
                            : result == VK10.VK_ERROR_DEVICE_LOST
                                    ? FrameCoordinator.facet$SettleWaitOutcome.ABSORB_DEVICE_LOSS
                                    : FrameCoordinator.facet$SettleWaitOutcome.THROW;
            assertEquals(expected, FrameCoordinator.facet$settleWaitOutcome(result), "result " + result);
            if (expected == FrameCoordinator.facet$SettleWaitOutcome.PROCEED) proceed++;
            else if (expected == FrameCoordinator.facet$SettleWaitOutcome.ABSORB_DEVICE_LOSS) absorb++;
        }
        assertEquals(1, proceed);
        assertEquals(1, absorb);
        for (int result : new int[] {Integer.MIN_VALUE, Integer.MIN_VALUE + 1, -1000011001,
                -1000001004, 1000001003, Integer.MAX_VALUE - 1, Integer.MAX_VALUE}) {
            assertEquals(FrameCoordinator.facet$SettleWaitOutcome.THROW,
                    FrameCoordinator.facet$settleWaitOutcome(result));
            assertFalse(FrameCoordinator.facet$settleReportsDeviceLoss(result));
        }
    }

    @Test
    void theNativeDrawRefusalDecisionIsExhaustiveOverItsTruthTable() {
        int stalled = 0, excursion = 0, refused = 0;
        for (boolean gpuStalled : new boolean[] {false, true}) {
            for (boolean customProgramRefusal : new boolean[] {false, true}) {
                for (DrawProvenance provenance : DrawProvenance.values()) {
                    for (boolean frameBound : new boolean[] {false, true}) {
                        NativeDrawRefusal.Outcome outcome = NativeDrawRefusal.decide(
                                gpuStalled, customProgramRefusal, provenance, frameBound);
                        assertNotNull(outcome);
                        NativeDrawRefusal.Outcome expected = gpuStalled
                                ? NativeDrawRefusal.Outcome.STALLED_SKIP
                                : customProgramRefusal && provenance == DrawProvenance.MOD && frameBound
                                        ? NativeDrawRefusal.Outcome.EXCURSION
                                        : NativeDrawRefusal.Outcome.REFUSED_SKIP;
                        assertEquals(expected, outcome);
                        switch (outcome) {
                            case STALLED_SKIP -> stalled++;
                            case EXCURSION -> excursion++;
                            case REFUSED_SKIP -> refused++;
                        }
                    }
                }
            }
        }
        assertEquals(12, stalled);
        assertEquals(1, excursion);
        assertEquals(11, refused);
    }

    @Test
    void everyTermOfTheExcursionIsLoadBearing() {
        assertEquals(NativeDrawRefusal.Outcome.EXCURSION,
                NativeDrawRefusal.decide(false, true, DrawProvenance.MOD, true));
        assertEquals(NativeDrawRefusal.Outcome.STALLED_SKIP,
                NativeDrawRefusal.decide(true, true, DrawProvenance.MOD, true));
        assertEquals(NativeDrawRefusal.Outcome.REFUSED_SKIP,
                NativeDrawRefusal.decide(false, false, DrawProvenance.MOD, true));
        assertEquals(NativeDrawRefusal.Outcome.REFUSED_SKIP,
                NativeDrawRefusal.decide(false, true, DrawProvenance.VANILLA, true));
        assertEquals(NativeDrawRefusal.Outcome.REFUSED_SKIP,
                NativeDrawRefusal.decide(false, true, DrawProvenance.UNKNOWN, true));
        assertEquals(NativeDrawRefusal.Outcome.REFUSED_SKIP,
                NativeDrawRefusal.decide(false, true, DrawProvenance.MOD, false));
    }

    @Test
    void aNullProvenanceCannotReachTheExcursion() {
        assertEquals(NativeDrawRefusal.Outcome.REFUSED_SKIP,
                NativeDrawRefusal.decide(false, true, null, true));
        assertEquals(NativeDrawRefusal.Outcome.STALLED_SKIP,
                NativeDrawRefusal.decide(true, true, null, true));
        assertEquals(NativeDrawRefusal.Outcome.REFUSED_SKIP,
                NativeDrawRefusal.decide(false, false, null, false));
    }

    @Test
    void eachCensusPopulationMovesOnlyItsOwnCounter() {
        long stalled = NativeDrawSkipCensus.stalledSkips();
        long refused = NativeDrawSkipCensus.refusedSkips();
        long excursions = NativeDrawSkipCensus.excursions();
        long noBackend = NativeDrawSkipCensus.noBackendSkips();
        NativeDrawSkipCensus.noteStalledSkip();
        NativeDrawSkipCensus.noteRefusedSkip();
        NativeDrawSkipCensus.noteExcursion();
        NativeDrawSkipCensus.noteNoBackendSkip();
        assertEquals(stalled + 1, NativeDrawSkipCensus.stalledSkips());
        assertEquals(refused + 1, NativeDrawSkipCensus.refusedSkips());
        assertEquals(excursions + 1, NativeDrawSkipCensus.excursions());
        assertEquals(noBackend + 1, NativeDrawSkipCensus.noBackendSkips());
        assertEquals("stalled=" + (stalled + 1) + " refused=" + (refused + 1)
                        + " excursions=" + (excursions + 1) + " noBackend=" + (noBackend + 1),
                NativeDrawSkipCensus.summary());
    }

    @Test
    void theOutcomeVocabulariesAreClosed() {
        assertEquals(Set.of(FrameCoordinator.facet$SettleWaitOutcome.PROCEED,
                        FrameCoordinator.facet$SettleWaitOutcome.ABSORB_DEVICE_LOSS,
                        FrameCoordinator.facet$SettleWaitOutcome.THROW),
                EnumSet.allOf(FrameCoordinator.facet$SettleWaitOutcome.class));
        assertEquals(Set.of(NativeDrawRefusal.Outcome.STALLED_SKIP,
                        NativeDrawRefusal.Outcome.EXCURSION,
                        NativeDrawRefusal.Outcome.REFUSED_SKIP),
                EnumSet.allOf(NativeDrawRefusal.Outcome.class));
        assertEquals(Set.of(DrawProvenance.VANILLA, DrawProvenance.MOD, DrawProvenance.UNKNOWN),
                EnumSet.allOf(DrawProvenance.class));
    }

    @Test
    void neitherDecisionCarriesStateBetweenCalls() {
        assertEquals(FrameCoordinator.facet$SettleWaitOutcome.ABSORB_DEVICE_LOSS,
                FrameCoordinator.facet$settleWaitOutcome(VK10.VK_ERROR_DEVICE_LOST));
        assertEquals(FrameCoordinator.facet$SettleWaitOutcome.PROCEED,
                FrameCoordinator.facet$settleWaitOutcome(VK10.VK_SUCCESS));
        assertEquals(FrameCoordinator.facet$SettleWaitOutcome.THROW,
                FrameCoordinator.facet$settleWaitOutcome(VK10.VK_ERROR_OUT_OF_DEVICE_MEMORY));
        assertEquals(NativeDrawRefusal.Outcome.STALLED_SKIP,
                NativeDrawRefusal.decide(true, true, DrawProvenance.MOD, true));
        assertEquals(NativeDrawRefusal.Outcome.EXCURSION,
                NativeDrawRefusal.decide(false, true, DrawProvenance.MOD, true));
        assertEquals(NativeDrawRefusal.Outcome.REFUSED_SKIP,
                NativeDrawRefusal.decide(false, false, DrawProvenance.VANILLA, false));
    }

}
