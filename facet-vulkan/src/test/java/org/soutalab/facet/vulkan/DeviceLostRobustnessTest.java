package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK10;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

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
 * wait's result code, and the latch's state at the draw entry - so they are pinned here as a pure function and
 * as source contracts over the two call sites.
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

    /**
     * The settle itself: the absorbed result returns false (every caller already reads false as "release
     * nothing") and the throw survives for the results the rule does not absorb, in that order.
     * <p>
     * Structural exception (docs/test-contracts.md): settleGpu issues
     * {@code vkDeviceWaitIdle} on a live device and its branch is driven by that
     * call's result, so the seat cannot be executed without a device. The rule
     * it consults is the pure function executed above.
     */
    @Test
    void theSettleConsultsTheRuleBeforeItsThrow() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java"));
        int settleStart = source.indexOf("boolean settleGpu(String reason)");
        assertTrue(settleStart >= 0, "settleGpu is declared");
        String settle = source.substring(settleStart, settleStart + 6000);
        int rule = settle.indexOf("facet$settleWaitOutcome(result)");
        int throwSite = settle.indexOf("throw new IllegalStateException(\"settleGpu(\"");
        assertTrue(rule >= 0, "settleGpu consults the settle-wait outcome rule on a failed wait");
        assertTrue(throwSite > rule, "the throw remains, after the rule, for results the rule does not absorb");
        String absorbed = settle.substring(rule, throwSite);
        assertTrue(absorbed.contains("return false"),
                "the absorbed branch returns false: the callers' fail-closed reading does the rest");
        assertTrue(absorbed.contains("noteStalled") || settle.indexOf("noteStalled") < rule,
                "the stall latch is set on the failure path, so later draws refuse instead of recording");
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
     * Execution split (docs/test-contracts.md): the no-backend case is executed by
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
}
