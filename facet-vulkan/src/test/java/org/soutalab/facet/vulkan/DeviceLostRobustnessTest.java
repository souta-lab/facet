package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK10;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The two robustness rules of item 416 (issue #425): a device loss must degrade the renderer, not crash it.
 * <p>
 * The reporter's session produced two crash reports from one device loss. The first was the reload teardown:
 * {@code settleGpu}'s {@code vkDeviceWaitIdle} returned {@code VK_ERROR_DEVICE_LOST} and the wait threw, so a
 * scheduled task that only <em>detected</em> the loss died reporting it. The second, three seconds later, was
 * the stall guard: the latch was up, a sky draw was refused, and {@code FacetNativeDraw} threw the refusal
 * into {@code RenderGlobal.renderSky}. Both fixes are decisions over values that exist without a device - the
 * wait's result code, and the latch's state at the draw entry.
 * <p>
 * Issue #451 migration: these decisions used to be pinned partly by executing the pure rule and partly by
 * source-order grep over the two call sites. Both call sites now route through pure decision functions -
 * {@link FrameCoordinator#facet$settleWaitOutcome(int)} for the settle and
 * {@link NativeDrawRefusal#decide(boolean, boolean, DrawProvenance, boolean)} for the draw entry - and this
 * test executes those functions over their full input spaces. The draw entry's no-backend branch is executed
 * directly by {@code FacetNativeDrawNoBackendTest} in the forge122 module (the entry lives there; this
 * module cannot depend on it). What these tests prove and what they do not: they prove which results
 * settleGpu absorbs and which keep its throw, and which fate each refusal shape takes at the draw entry.
 * They prove nothing about a lost device itself - that the reload now completes and the session degrades
 * is the reporting user's NVIDIA session, which is not runnable here.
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
}
