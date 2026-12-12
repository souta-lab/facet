package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The four frame-pacing contracts of the feature-trio ruling
 * ({@code NEON-FEATURE-TRIO-RULING-2026-11-28.md} section 4.4 item 6), for the slice that fixes
 * FP-2 and FP-3 on top of the FP-1 / FP-4 shapes S3-b landed:
 * <ol>
 *   <li><b>FIFO + activeCap</b>: while the presentation engine paces the loop (VSync on), an
 *   engaged idle cap slower than the display's refresh rate still binds - the behavioural half
 *   drives {@code facet$paceWithCap} with the cap already evaluated, because engaging the real
 *   cap needs an SDL window a CPU-only test does not have; the boundary itself is pinned on the
 *   pure {@code facet$capBindsUnderFifo}.</li>
 *   <li><b>Sliced sleep, immediate wake</b>: a wait is parked in slices of at most 16 ms and a
 *   cap-driven wait ends within one slice of its wake probe firing. The slice bound is also
 *   pinned by shape - the class's single park seat is the sliced one - because an individual
 *   park's length is not observable from outside.</li>
 *   <li><b>Minimized drain</b> (S3-b's FP-4 shape, regression): a frame whose window has no
 *   drawable size takes no borrow and no present, a 0x0 target opens no native seat, and the
 *   frame head's completed-retirement drain stays a non-blocking poll. The mechanism lives
 *   inside device-bound methods, so the shape is pinned by source, the form
 *   {@code SwapchainRebuildOrderContractTest} established.</li>
 *   <li><b>Borrow non-retention order</b> (S3-b's FP-1 shape, regression): the frame's borrow is
 *   decided at the frame head, before the recording opens - so at the pacing call, which runs
 *   after the present in the game loop, the live borrow count is 0 by construction.</li>
 * </ol>
 * The device-bound shape pins below are structural (the code shape itself is the
 * contract for those seats, per AGENTS.md); every seat that can run headless -
 * the cap boundary, the recheck cadences, the sliced park, the idle-cap status -
 * is executed directly.
 * The behavioural tests use the class's own test seam to start from a clean schedule with the
 * refresh interval pinned to the 60 Hz default; the waits they measure are tens of milliseconds
 * with bounds set well inside them.
 */
class FacetFramePacingTest {

    private static final long REFRESH_60HZ_NANOS = 1_000_000_000L / 60L;

    private static final String PACING =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java";
    private static final String FRAME_COORDINATOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java";
    private static final String PRESENT_SWAPCHAIN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java";
    private static final String MINECRAFT_MIXIN =
            "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static int count(String text, String needle) {
        int found = 0;
        int from = 0;
        while ((from = text.indexOf(needle, from)) >= 0) {
            found++;
            from += needle.length();
        }
        return found;
    }

    // Contract 1, boundary: a cap slower than the refresh rate is the one FIFO cannot deliver.

    @Test
    void fifoCapSlowerThanTheRefreshRateBinds() {
        assertTrue(FacetFramePacing.facet$capBindsUnderFifo(30, REFRESH_60HZ_NANOS),
                "a 30 fps cap on a 60 Hz display must bind under FIFO");
        assertTrue(FacetFramePacing.facet$capBindsUnderFifo(10, REFRESH_60HZ_NANOS),
                "a 10 fps cap on a 60 Hz display must bind under FIFO");
        assertTrue(FacetFramePacing.facet$capBindsUnderFifo(59, REFRESH_60HZ_NANOS),
                "a cap one step below the refresh rate still binds");
    }

    @Test
    void fifoCapAtOrAboveTheRefreshRateStandsDown() {
        assertFalse(FacetFramePacing.facet$capBindsUnderFifo(60, REFRESH_60HZ_NANOS),
                "a cap at the refresh rate is already delivered by FIFO itself");
        assertFalse(FacetFramePacing.facet$capBindsUnderFifo(120, REFRESH_60HZ_NANOS),
                "a cap above the refresh rate binds nothing under FIFO");
        assertFalse(FacetFramePacing.facet$capBindsUnderFifo(0, REFRESH_60HZ_NANOS),
                "no cap, no binding");
        assertFalse(FacetFramePacing.facet$capBindsUnderFifo(30, 1_000_000_000L / 30L),
                "a 30 fps cap on a 30 Hz display is the refresh rate itself, not below it");
    }

    // Contract 1, behaviour: under FIFO the first call anchors the schedule, the second sleeps
    // toward the engaged cap; without a binding cap both calls return at once.

    @Test
    void paceUnderFifoSleepsTowardAnEngagedCap() {
        FacetFramePacing.facet$resetForTest();
        FacetFramePacing.setFifoPacing(true);
        FacetFramePacing.facet$paceWithCap(0, 30);
        long start = System.nanoTime();
        FacetFramePacing.facet$paceWithCap(0, 30);
        long elapsed = System.nanoTime() - start;
        assertTrue(elapsed >= 25_000_000L,
                "the second FIFO call must sleep toward the 30 fps cap (33 ms interval), slept "
                        + (elapsed / 1_000_000L) + " ms");
    }

    @Test
    void paceUnderFifoStandsDownWithoutABindingCap() {
        FacetFramePacing.facet$resetForTest();
        FacetFramePacing.setFifoPacing(true);
        long start = System.nanoTime();
        FacetFramePacing.facet$paceWithCap(0, 0);
        FacetFramePacing.facet$paceWithCap(0, 0);
        FacetFramePacing.facet$paceWithCap(0, 120);
        FacetFramePacing.facet$paceWithCap(120, 0);
        long elapsed = System.nanoTime() - start;
        assertTrue(elapsed < 15_000_000L,
                "without a binding cap FIFO waits are 0 (the WSI owns the rate), took "
                        + (elapsed / 1_000_000L) + " ms");
    }

    @Test
    void paceWithoutFifoKeepsTheRefreshPacing() {
        FacetFramePacing.facet$resetForTest();
        FacetFramePacing.setFifoPacing(false);
        FacetFramePacing.facet$paceWithCap(0, 0);
        long start = System.nanoTime();
        FacetFramePacing.facet$paceWithCap(0, 0);
        long elapsed = System.nanoTime() - start;
        assertTrue(elapsed >= 10_000_000L,
                "the non-FIFO refresh pacing must still sleep (16.7 ms interval), slept "
                        + (elapsed / 1_000_000L) + " ms");
    }

    // Contract 2: the sliced park itself - wake ends the wait early, no wake sleeps it out.

    @Test
    void slicedParkWakesEarlyWhenTheProbeFires() {
        // The probe fires on the FIRST inter-slice check and the wait is
        // long, so the early exit is proven by the check count and a wide
        // time margin — not by tight wall-clock bounds. (CI run
        // 46202379683: a 3-slice/150 ms shape passed on Linux but failed
        // on macOS, where per-slice pump cost is far higher.)
        AtomicInteger checks = new AtomicInteger();
        long start = System.nanoTime();
        boolean woke = FacetFramePacing.facet$parkSliced(400_000_000L,
                () -> checks.incrementAndGet() >= 1);
        long elapsed = System.nanoTime() - start;
        assertTrue(woke, "a firing probe must end the wait early");
        assertEquals(1, checks.get(), "the probe is sampled once per slice and stops the park");
        assertTrue(elapsed < 200_000_000L,
                "the wake must land after the first slice, not at the 400 ms deadline; took "
                        + (elapsed / 1_000_000L) + " ms");
    }

    @Test
    void slicedParkSleepsTheFullWaitWithoutAWake() {
        long start = System.nanoTime();
        boolean woke = FacetFramePacing.facet$parkSliced(30_000_000L, null);
        long elapsed = System.nanoTime() - start;
        assertFalse(woke, "a null probe never wakes");
        assertTrue(elapsed >= 25_000_000L,
                "a probeless wait is slept out in full, slept " + (elapsed / 1_000_000L) + " ms");

        AtomicInteger checks = new AtomicInteger();
        start = System.nanoTime();
        woke = FacetFramePacing.facet$parkSliced(30_000_000L,
                () -> {
                    checks.incrementAndGet();
                    return false;
                });
        elapsed = System.nanoTime() - start;
        assertFalse(woke, "a probe that never fires never wakes");
        assertTrue(elapsed >= 25_000_000L,
                "a quiet probe's wait is slept out in full, slept " + (elapsed / 1_000_000L) + " ms");
        assertTrue(checks.get() >= 1, "the probe is sampled during the wait");
    }

    @Test
    void theOnlyParkInThePacingClassIsTheSlicedOne() throws IOException {
        assertTrue(FacetFramePacing.MAX_PARK_SLICE_NANOS > 0L
                        && FacetFramePacing.MAX_PARK_SLICE_NANOS <= 16_000_000L,
                "the slice bound is at most 16 ms");
        String source = read(PACING);
        assertEquals(1, count(source, "LockSupport.parkNanos("),
                "exactly one park seat exists in the pacing class: the sliced one");
        assertTrue(source.contains("parkNanos(Math.min(remaining, MAX_PARK_SLICE_NANOS))"),
                "the park is clamped to the slice bound");
        int decision = source.indexOf("static void facet$paceWithCap(int targetFps, int capFps)");
        assertTrue(decision >= 0, "the decision core is present");
        String body = source.substring(decision);
        assertTrue(body.contains("facet$capBindsUnderFifo(capFps, refreshIntervalNanos())"),
                "the FIFO gate consults the FP-2 boundary");
        assertTrue(body.contains("facet$parkSliced(wait, probe)"),
                "the decision's wait goes through the sliced park");
        assertTrue(body.contains("nextFrameNanos = 0L;"),
                "an early wake drops the schedule so the next call re-anchors");
    }

    // Contract 4 (FP-1 regression): the borrow is decided at the frame head, before the
    // recording opens; the pacing call itself sits after the present in the game loop.

    @Test
    void theBorrowIsDecidedAtTheFrameHeadBeforeTheRecordingOpens() throws IOException {
        String coordinator = read(FRAME_COORDINATOR);
        int ensure = coordinator.indexOf("facet$ensureBorrowedFrameImage();");
        int begin = coordinator.indexOf("this.commandState.begin();");
        assertTrue(ensure >= 0, "the frame head decides the borrow (FP-1)");
        assertTrue(begin > ensure,
                "the borrow decision runs before the frame's recording opens, so no borrow is"
                        + " live while the previous frame is presented or paced");
        String mixin = read(MINECRAFT_MIXIN);
        assertTrue(mixin.contains("FacetFramePacing.pace("),
                "the pacing call site is the game loop hook");
        assertTrue(mixin.contains("At.Shift.AFTER") && mixin.contains("func_175601_h"),
                "the hook runs after updateDisplay - after the present, never in front of it");
    }

    // Contract 3 (FP-4 regression): no drawable, no borrow and no present; the retirement
    // drain at the frame head is a non-blocking poll, never a queue-wide wait.

    @Test
    void minimizedFramesTakeNoBorrowNoSeatAndOnlyTheNonBlockingDrain() throws IOException {
        String swapchain = read(PRESENT_SWAPCHAIN);
        int gate = swapchain.indexOf("framebufferWidth <= 0 || framebufferHeight <= 0");
        assertTrue(gate >= 0, "the existence ensure refuses a window with no drawable size");
        int create = swapchain.indexOf("VulkanSwapchain.create(", gate);
        assertTrue(create > gate,
                "no swapchain is created for a minimized window: the gate stands before creation");
        int ensure = swapchain.indexOf("void facet$ensureBorrowedFrameImage()");
        int borrow = swapchain.indexOf("borrowNextPresentImage(", ensure);
        int ensureGate = swapchain.indexOf("if (!ensureSwapchain())", ensure);
        assertTrue(ensure >= 0 && ensureGate > ensure && borrow > ensureGate,
                "the borrow is taken only after the ensure the minimized gate lives in, so a"
                        + " minimized frame holds no borrow");
        int seat = swapchain.indexOf("facet$seatSwapchainTargets()");
        assertTrue(seat >= 0, "the native seat supply is present");
        assertTrue(swapchain.substring(seat, seat + 700).contains("width <= 0 || height <= 0"),
                "a 0x0 target opens no native seat (FP-4)");
        String coordinator = read(FRAME_COORDINATOR);
        assertTrue(coordinator.contains("facet$pollCompletedSlots()"),
                "the frame head polls completed slots - the non-blocking retirement drain");
        assertTrue(coordinator.contains("VulkanRetireQueue.flushFor"),
                "the poll's confirmed retirements are flushed at the frame head");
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

    @Test
    void fifoCapBoundaryMatchesIntervalArithmeticAcrossRates() {
        for (long refreshHz : new long[]{24, 30, 50, 60, 75, 120, 144, 240}) {
            long refreshInterval = 1_000_000_000L / refreshHz;
            for (int cap = -5; cap <= 300; cap++) {
                boolean expected = cap > 0 && 1_000_000_000L / cap > refreshInterval;
                assertEquals(expected, FacetFramePacing.facet$capBindsUnderFifo(cap, refreshInterval),
                        "cap " + cap + " on a " + refreshHz + " Hz display");
            }
        }
        // A zero-length refresh interval is delivered by any positive cap interval.
        assertTrue(FacetFramePacing.facet$capBindsUnderFifo(1000, 0L));
        assertFalse(FacetFramePacing.facet$capBindsUnderFifo(0, 0L));
        assertFalse(FacetFramePacing.facet$capBindsUnderFifo(-30, REFRESH_60HZ_NANOS),
                "a negative cap is no cap");
    }

    @Test
    void recheckCadencesAreDueFirstThenOncePerSecond() {
        long t0 = 5_000_000_000L;
        for (long[] boundary : new long[][]{
                {0L, 0L}, {999_999_999L, 0L}, {1_000_000_000L, 1L}, {2_000_000_000L, 1L}}) {
            boolean expected = boundary[1] == 1L;
            assertEquals(expected,
                    FacetFramePacing.facet$switchRecheckDue(t0, t0 + boundary[0]),
                    "switch recheck at +" + boundary[0] + " ns");
            assertEquals(expected,
                    FacetFramePacing.facet$refreshRecheckDue(t0, t0 + boundary[0]),
                    "refresh recheck at +" + boundary[0] + " ns");
        }
        assertTrue(FacetFramePacing.facet$switchRecheckDue(0L, t0),
                "the first switch resolution is always due");
        assertTrue(FacetFramePacing.facet$refreshRecheckDue(0L, t0),
                "the first refresh query is always due");
        assertEquals(1_000_000_000L, FacetFramePacing.SWITCH_RECHECK_NANOS);
        assertEquals(1_000_000_000L, FacetFramePacing.REFRESH_RECHECK_NANOS);
    }

    @Test
    void slicedParkWithNoWaitReturnsAtOnceWithoutSamplingTheProbe() {
        AtomicInteger checks = new AtomicInteger();
        for (long wait : new long[]{0L, -1L, -1_000_000_000L}) {
            long start = System.nanoTime();
            boolean woke = FacetFramePacing.facet$parkSliced(wait,
                    () -> {
                        checks.incrementAndGet();
                        return true;
                    });
            assertFalse(woke, "a non-positive wait never reports a wake");
            assertTrue(System.nanoTime() - start < 15_000_000L,
                    "a non-positive wait does not park");
        }
        assertEquals(0, checks.get(), "the probe is sampled only between slices");
    }

    // Divisor pacing (issue #1563 item 1): smallest fitting divisor, hysteresis both ways.

    @Test
    void smallestFittingDivisorBoundaries() {
        long interval240 = 1_000_000_000L / 240L;
        assertEquals(1, FacetFramePacing.facet$smallestFittingDivisor(4_000_000L, interval240));
        assertEquals(1, FacetFramePacing.facet$smallestFittingDivisor(interval240, interval240),
                "a cost exactly at the interval still fits divisor 1");
        assertEquals(2, FacetFramePacing.facet$smallestFittingDivisor(6_800_000L, interval240),
                "the measured 6.8 ms menu frame at 240 Hz fits the x2 divisor (8.33 ms)");
        assertEquals(5, FacetFramePacing.facet$smallestFittingDivisor(18_900_000L, interval240));
        assertEquals(1, FacetFramePacing.facet$smallestFittingDivisor(10_000_000L, 0L),
                "no refresh answer, no divisor");
    }

    @Test
    void divisorStepsDownOnlyAfterASustainedMissStreak() {
        FacetFramePacing.facet$resetForTest();
        long interval240 = 1_000_000_000L / 240L;
        // The 1/30 EMA warmed up from zero crosses interval x1.05 after ~31 frames of the
        // measured 6.8 ms menu cost; the 30-frame streak then has to complete on top of it.
        for (int i = 0; i < 45; i++) {
            assertEquals(1, FacetFramePacing.facet$updateDivisor(6_800_000L, interval240),
                    "frame " + i + ": EMA warm-up plus a forming streak must not move the divisor");
        }
        int engagedAt = -1;
        for (int i = 45; i < 90; i++) {
            if (FacetFramePacing.facet$updateDivisor(6_800_000L, interval240) == 2) {
                engagedAt = i;
                break;
            }
        }
        assertTrue(engagedAt >= 45 && engagedAt < 90,
                "sustained 6.8 ms frames engage divisor 2 within ~0.5 s of menu frames, at " + engagedAt);
        assertEquals(2, FacetFramePacing.currentDivisor());
        FacetFramePacing.facet$resetForTest();
    }

    @Test
    void divisorStepDownNeedsEmaAboveIntervalByFivePercent() {
        FacetFramePacing.facet$resetForTest();
        long interval240 = 1_000_000_000L / 240L;
        long justInside = interval240 * 104L / 100L;
        for (int i = 0; i < 300; i++) {
            assertEquals(1, FacetFramePacing.facet$updateDivisor(justInside, interval240),
                    "cost EMA at interval x1.04 never steps down");
        }
        long justOutside = interval240 * 106L / 100L;
        int engagedAt = -1;
        for (int i = 0; i < 200; i++) {
            if (FacetFramePacing.facet$updateDivisor(justOutside, interval240) == 2) {
                engagedAt = i;
                break;
            }
        }
        assertTrue(engagedAt >= 0, "cost EMA at interval x1.06 sustained steps down to divisor 2");
        FacetFramePacing.facet$resetForTest();
    }

    @Test
    void divisorSelectionCoversTheEmaWithFifteenPercentHeadroom() {
        FacetFramePacing.facet$resetForTest();
        long interval240 = 1_000_000_000L / 240L;
        // A sustained 9 ms cost: by the time the streak completes the EMA is ~7.4 ms, which
        // fits the x2 slot (8.33 ms) bare but not with the 15% headroom (7.4 x1.15 > 8.33),
        // so engagement selects divisor 3 directly rather than landing on a slot the p95 misses.
        int engaged = 1;
        for (int i = 0; i < 120 && engaged == 1; i++) {
            engaged = FacetFramePacing.facet$updateDivisor(9_000_000L, interval240);
        }
        assertEquals(3, engaged, "smallest divisor with divisor x interval >= EMA x1.15");
        FacetFramePacing.facet$resetForTest();
    }

    @Test
    void divisorUpStreakFramesSpanTwoSecondsAtTheDividedCadence() {
        long interval240 = 1_000_000_000L / 240L;
        assertEquals(240, FacetFramePacing.facet$divisorUpStreakFrames(2, interval240),
                "divisor 2 at 240 Hz: 240 frames x 8.33 ms = 2 s");
        assertEquals(160, FacetFramePacing.facet$divisorUpStreakFrames(3, interval240));
        assertEquals(480, FacetFramePacing.facet$divisorUpStreakFrames(1, interval240));
        assertEquals(60, FacetFramePacing.facet$divisorUpStreakFrames(2, REFRESH_60HZ_NANOS),
                "divisor 2 at 60 Hz: 60 frames x 33.3 ms = 2 s");
        assertEquals(1, FacetFramePacing.facet$divisorUpStreakFrames(2, 0L),
                "no refresh answer, no streak");
    }

    @Test
    void deadlineAdvancesByExactlyOneDivisorInterval() {
        long interval = 8_333_333L;
        long next = 1_000_000_000L;
        assertEquals(next + interval,
                FacetFramePacing.facet$advanceDeadline(next, next - 2_000_000L, interval),
                "slept to the deadline: advance exactly one interval");
        assertEquals(next + interval,
                FacetFramePacing.facet$advanceDeadline(next, next + 700_000L, interval),
                "0.7 ms park overshoot keeps the phase instead of re-anchoring (the #1563 cost)");
        assertEquals(next + interval,
                FacetFramePacing.facet$advanceDeadline(next, next + interval, interval),
                "behind by exactly one interval still phase-locks");
        long stalled = next + interval + 1L;
        assertEquals(stalled + interval,
                FacetFramePacing.facet$advanceDeadline(next, stalled, interval),
                "behind by more than one interval re-anchors");
        long longStall = next + 10L * interval;
        assertEquals(longStall + interval,
                FacetFramePacing.facet$advanceDeadline(next, longStall, interval),
                "a long stall re-anchors instead of bursting to recover the phase");
    }

    @Test
    void singleSlowFrameNeverMovesTheDivisor() {
        FacetFramePacing.facet$resetForTest();
        long interval240 = 1_000_000_000L / 240L;
        assertEquals(1, FacetFramePacing.facet$updateDivisor(50_000_000L, interval240));
        for (int i = 0; i < 120; i++) {
            assertEquals(1, FacetFramePacing.facet$updateDivisor(3_000_000L, interval240),
                    "one spike contributes 1/30 of its cost to the EMA and never engages");
        }
        FacetFramePacing.facet$resetForTest();
    }

    @Test
    void divisorStepsBackUpOnlyAfterLongHeadroom() {
        FacetFramePacing.facet$resetForTest();
        long interval240 = 1_000_000_000L / 240L;
        for (int i = 0; i < 90; i++) {
            FacetFramePacing.facet$updateDivisor(6_800_000L, interval240);
        }
        assertEquals(2, FacetFramePacing.currentDivisor());
        // 3.4 ms fits the refresh interval bare but not the 75% headroom line (3.125 ms):
        // the EMA settles above the line, so no step up however long it runs.
        for (int i = 0; i < 600; i++) {
            assertEquals(2, FacetFramePacing.facet$updateDivisor(3_400_000L, interval240),
                    "EMA above interval x0.75 never steps back up");
        }
        // 2 ms is under the line: the EMA crosses it, then ~2 s of divided-cadence frames
        // (240 at divisor 2 / 240 Hz) must sustain before the step up.
        for (int i = 0; i < 200; i++) {
            assertEquals(2, FacetFramePacing.facet$updateDivisor(2_000_000L, interval240),
                    "headroom frame " + i + ": recovery is slower than the step down");
        }
        int recoveredAt = -1;
        for (int i = 200; i < 400; i++) {
            if (FacetFramePacing.facet$updateDivisor(2_000_000L, interval240) == 1) {
                recoveredAt = i;
                break;
            }
        }
        assertTrue(recoveredAt >= 200, "sustained headroom under interval x0.75 steps back up");
        FacetFramePacing.facet$resetForTest();
    }

    @Test
    void divisorStatusNamesTheEngagement() {
        FacetFramePacing.facet$resetForTest();
        assertTrue(FacetFramePacing.divisorPacingEnabled(),
                "divisor pacing rides paceToRefresh and is on unless -Dfacet.vulkan.paceDivisor=false");
        assertTrue(FacetFramePacing.paceDivisorStatus().contains("divisor=1"),
                "the validation-facing status names the engaged divisor");
        FacetFramePacing.facet$resetForTest();
    }

    // FIFO divisor sleep (issue #1563 item 2): behind -Dfacet.vulkan.paceDivisorFifo=true,
    // default OFF; under FIFO the refresh seat sleeps toward the divisor interval only once
    // sustained misses have engaged a divisor above 1.

    @Test
    void fifoDivisorSleepEngagesOnlyWhenArmedAndDivisorAboveOne() {
        assertFalse(FacetFramePacing.facet$fifoDivisorSleepEngaged(false, 2),
                "seat off: FIFO stands down whatever the divisor");
        assertFalse(FacetFramePacing.facet$fifoDivisorSleepEngaged(false, 1));
        assertFalse(FacetFramePacing.facet$fifoDivisorSleepEngaged(true, 1),
                "divisor 1 is the plain FIFO stand-down: the frame fits the refresh interval");
        assertFalse(FacetFramePacing.facet$fifoDivisorSleepEngaged(true, 0));
        assertTrue(FacetFramePacing.facet$fifoDivisorSleepEngaged(true, 2));
        assertTrue(FacetFramePacing.facet$fifoDivisorSleepEngaged(true, 5));
    }

    @Test
    void fifoDivisorSeatDefaultsOff() {
        FacetFramePacing.facet$resetForTest();
        assertFalse(FacetFramePacing.divisorFifoEnabled(),
                "the FIFO divisor seat is a debug property, off unless =true is passed");
        assertTrue(FacetFramePacing.paceDivisorStatus().contains("fifoDivisor=off"),
                "the validation-facing status names the seat's state");
        FacetFramePacing.facet$resetForTest();
    }

    /** Drives the shared divisor tracker to divisor 2 with sustained 20 ms frames at 60 Hz. */
    private static void engageDivisorTwo() {
        for (int i = 0; i < 140; i++) {
            FacetFramePacing.facet$updateDivisor(20_000_000L, REFRESH_60HZ_NANOS);
        }
        assertEquals(2, FacetFramePacing.currentDivisor());
    }

    @Test
    void paceUnderFifoStandsDownWithDivisorEngagedWhileSeatIsOff() {
        FacetFramePacing.facet$resetForTest();
        engageDivisorTwo();
        FacetFramePacing.setFifoPacing(true);
        long start = System.nanoTime();
        FacetFramePacing.facet$paceWithCap(0, 0);
        FacetFramePacing.facet$paceWithCap(0, 0);
        long elapsed = System.nanoTime() - start;
        assertTrue(elapsed < 15_000_000L,
                "default OFF: FIFO stands down even with a divisor engaged, took "
                        + (elapsed / 1_000_000L) + " ms");
        FacetFramePacing.facet$resetForTest();
    }

    @Test
    void paceUnderFifoArmedSeatStandsDownWhileDivisorIsOne() {
        FacetFramePacing.facet$resetForTest();
        FacetFramePacing.facet$setDivisorFifoEnabledForTest(true);
        FacetFramePacing.setFifoPacing(true);
        long start = System.nanoTime();
        for (int i = 0; i < 50; i++) {
            FacetFramePacing.facet$paceWithCap(0, 0);
        }
        long elapsed = System.nanoTime() - start;
        assertEquals(1, FacetFramePacing.currentDivisor(),
                "fast frames never engage a divisor");
        assertTrue(elapsed < 15_000_000L,
                "armed but divisor 1: no sleep is added under FIFO, took "
                        + (elapsed / 1_000_000L) + " ms");
        FacetFramePacing.facet$resetForTest();
    }

    @Test
    void paceUnderFifoArmedSeatSleepsTowardTheDivisorInterval() {
        FacetFramePacing.facet$resetForTest();
        engageDivisorTwo();
        FacetFramePacing.facet$setDivisorFifoEnabledForTest(true);
        FacetFramePacing.setFifoPacing(true);
        FacetFramePacing.facet$paceWithCap(0, 0);
        long start = System.nanoTime();
        FacetFramePacing.facet$paceWithCap(0, 0);
        long elapsed = System.nanoTime() - start;
        assertTrue(elapsed >= 25_000_000L,
                "armed with divisor 2 engaged, the FIFO seat sleeps toward the 33 ms divisor "
                        + "interval, slept " + (elapsed / 1_000_000L) + " ms");
        FacetFramePacing.facet$resetForTest();
    }

    @Test
    void disabledIdleCapReportsDisabledRegardlessOfPushedValues() {
        FacetFramePacing.facet$resetForTest();
        assertEquals("disabled", FacetFramePacing.idleCapStatus());
        FacetFramePacing.setIdleCapConfig(false, 10, 5, 30);
        assertEquals("disabled", FacetFramePacing.idleCapStatus(),
                "pushed values do not engage a disabled cap");
        FacetFramePacing.facet$resetForTest();
    }

    @Test
    void ownWaitDoesNotPreventDivisorRecovery() {
        FacetFramePacing.facet$resetForTest();
        try {
            engageDivisorTwo();
            long now = 1L;
            FacetFramePacing.sampleWork(now, REFRESH_60HZ_NANOS, true);
            for (int i = 0; i < 300; i++) {
                now += 28_000_000L;
                FacetFramePacing.finishRefreshWait(now);
                now += 5_000_000L;
                FacetFramePacing.sampleWork(now, REFRESH_60HZ_NANOS, true);
            }
            assertEquals(1, FacetFramePacing.currentDivisor());
            assertTrue(FacetFramePacing.paceDivisorStatus().contains("peakDivisor=2"));
        } finally {
            FacetFramePacing.facet$resetForTest();
        }
    }

    @Test
    void fallbackRefreshNeverEnablesDivisorSleep() {
        FacetFramePacing.facet$resetForTest();
        for (int i = 1; i <= 90; i++) {
            assertEquals(1, FacetFramePacing.sampleWork(i * 40_000_000L, REFRESH_60HZ_NANOS, false));
        }
        assertTrue(FacetFramePacing.paceDivisorStatus().contains("dividedFrames=0"));
    }
}
