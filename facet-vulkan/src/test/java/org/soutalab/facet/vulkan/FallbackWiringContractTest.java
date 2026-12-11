package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contracts for the Stage 2 fallback-counter wiring (residuals R-09): the timeline-wait and
 * ring-reservation decision points count their attempts and verdicts in {@link FallbackPaths}.
 * Both decision points live inside device-bound methods - a slot wait that blocks on a real
 * timeline semaphore, a ring reservation against a real {@code VkBuffer} - so they cannot be
 * driven on a CPU-only instance; the wiring is pinned by source contracts in the shape
 * {@code LandedFixGuardContractTest} established, and the two new standard path names are
 * pinned behaviourally through the registry itself.
 * <p>
 * Execution half: the registry semantics both wiring sites stand on are
 * driven directly below (shared handles, the verdict form, summary
 * ordering and rates, unnamed-path rejection). The source pins are the
 * structural remainder per AGENTS.md: the two decision points themselves
 * are device-bound.
 */
class FallbackWiringContractTest {

    private static final String BACKEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    // E7: the slot wait (and its fallback registration) sits on the frame seat.
    private static final String COORDINATOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java";
    private static final String FRAME_ARENA =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanFrameArena.java";

    @BeforeEach
    void clearRegistry() {
        FallbackPaths.clearForTests();
    }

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

    private static int count(String text, String needle) {
        int found = 0;
        int from = 0;
        while ((from = text.indexOf(needle, from)) >= 0) {
            found++;
            from += needle.length();
        }
        return found;
    }

    @Test
    void stage2PathNamesAreTheRegisteredStandardNames() {
        assertEquals("sync.timeline", FallbackPaths.SYNC_TIMELINE);
        assertEquals("ring.alloc", FallbackPaths.RING_ALLOC);

        FallbackPaths.Handle timeline = FallbackPaths.register(FallbackPaths.SYNC_TIMELINE);
        timeline.attempt();
        timeline.fast();
        FallbackPaths.Handle ring = FallbackPaths.register(FallbackPaths.RING_ALLOC);
        ring.attempt();
        ring.fallback();

        assertEquals(1L, timeline.attempts());
        assertEquals(1L, timeline.fastHits());
        assertEquals(0L, timeline.fallbacks());
        assertEquals(1L, ring.attempts());
        assertEquals(0L, ring.fastHits());
        assertEquals(1L, ring.fallbacks());

        String summary = FallbackPaths.summary();
        assertTrue(summary.contains("sync.timeline:attempts=1,fast=1,fallback=0,fastRate=1.000"),
                summary);
        assertTrue(summary.contains("ring.alloc:attempts=1,fast=0,fallback=1,fastRate=0.000"),
                summary);
    }


    @Test
    void registeringTheSamePathTwiceSharesOneHandle() {
        FallbackPaths.Handle first = FallbackPaths.register(FallbackPaths.SYNC_TIMELINE);
        FallbackPaths.Handle second = FallbackPaths.register(FallbackPaths.SYNC_TIMELINE);
        assertSame(first, second,
                "wiring sites each register their path without coordinating, over the same counts");
        assertEquals(FallbackPaths.SYNC_TIMELINE, first.path());
        FallbackPaths.attempt(FallbackPaths.SYNC_TIMELINE);
        FallbackPaths.fast(FallbackPaths.SYNC_TIMELINE);
        assertEquals(1L, first.attempts(), "the one-shot statics resolve the same shared handle");
        assertEquals(1L, first.fastHits());
        FallbackPaths.fallback(FallbackPaths.RING_ALLOC);
        assertEquals(1L, FallbackPaths.register(FallbackPaths.RING_ALLOC).fallbacks());
    }

    @Test
    void verdictRecordsExactlyOneSidePerAttempt() {
        FallbackPaths.Handle ring = FallbackPaths.register(FallbackPaths.RING_ALLOC);
        ring.attempt();
        ring.verdict(true);
        ring.attempt();
        ring.verdict(false);
        ring.attempt();
        ring.verdict(false);
        assertEquals(3L, ring.attempts());
        assertEquals(1L, ring.fastHits(), "verdict(true) is the fast side, as the ring sites spell it");
        assertEquals(2L, ring.fallbacks(), "verdict(false) is the fallback side");
        assertEquals(ring.attempts(), ring.fastHits() + ring.fallbacks(),
                "every attempt ends in exactly one verdict");
    }

    @Test
    void summarySortsByAttemptsAndRatesTheFastShare() {
        FallbackPaths.Handle quiet = FallbackPaths.register("test.quiet");
        FallbackPaths.Handle busy = FallbackPaths.register("test.busy");
        FallbackPaths.Handle idle = FallbackPaths.register("test.idle");
        quiet.attempt();
        quiet.fast();
        for (int i = 0; i < 4; i++) {
            busy.attempt();
        }
        busy.fast();
        busy.fallback();
        busy.fallback();
        busy.fallback();
        String summary = FallbackPaths.summary();
        assertTrue(summary.startsWith("fallbackPaths=["), summary);
        assertTrue(summary.indexOf("test.busy") < summary.indexOf("test.quiet"),
                "the busiest decision point reads first: " + summary);
        assertTrue(summary.contains("test.busy:attempts=4,fast=1,fallback=3,fastRate=0.250"),
                summary);
        assertTrue(summary.contains("test.idle:attempts=0,fast=0,fallback=0,fastRate=0.000"),
                "an unattempted path rates 0.000 rather than dividing by zero: " + summary);
        assertEquals(0L, idle.attempts());
    }

    @Test
    void anUnnamedPathIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> FallbackPaths.register(null),
                "an unnamed decision point would be invisible in the summary");
        assertThrows(IllegalArgumentException.class, () -> FallbackPaths.register(""));
        assertThrows(IllegalArgumentException.class, () -> FallbackPaths.attempt(null),
                "the one-shot forms reject through the same registration");
    }

    /**
     * The slot wait is the one place the timeline can fail over to a fence wait (the only
     * {@code awaitValueResult} caller in the tree). The attempt must be counted only once the
     * method is committed to waiting - after the nothing-in-flight early return - and the
     * verdicts sit at the two confirmation exits: fast where the timeline branch confirms the
     * slot (a success reached through the bounded retries is still the timeline's), fallback
     * where control falls through to the fence wait. A timeline stall returns from inside the
     * branch, so it reaches neither verdict - the pin therefore also fixes the fallback call
     * outside (after) the timeline branch, not inside it.
     */
    @Test
    void slotWaitCountsOneAttemptAndExactlyOneVerdict() throws IOException {
        String backend = read(COORDINATOR);
        assertTrue(backend.contains("FallbackPaths.register(FallbackPaths.SYNC_TIMELINE)"),
                "the backend holds the sync.timeline handle");

        int start = backend.indexOf("boolean waitForSlot(int slot)");
        assertTrue(start >= 0, "waitForSlot is declared");
        int end = backend.length();
        for (String next : new String[] {"\n    private ", "\n    public ", "\n    protected "}) {
            int candidate = backend.indexOf(next, start + 1);
            if (candidate >= 0 && candidate < end) {
                end = candidate;
            }
        }
        String method = backend.substring(start, end);

        int earlyReturn = method.indexOf("return true;");
        int attempt = method.indexOf("TIMELINE_WAIT_PATH.attempt()");
        int await = method.indexOf("awaitValueResult(");
        int fast = method.indexOf("TIMELINE_WAIT_PATH.fast()");
        int fallback = method.indexOf("TIMELINE_WAIT_PATH.fallback()");
        assertEquals(1, count(method, "TIMELINE_WAIT_PATH.attempt()"), method);
        assertEquals(1, count(method, "TIMELINE_WAIT_PATH.fast()"), method);
        assertEquals(1, count(method, "TIMELINE_WAIT_PATH.fallback()"), method);
        assertEquals(-1, method.indexOf(".awaitValue("),
                "the boolean awaitValue form is gone; the wait reads the result code");
        assertTrue(earlyReturn >= 0 && attempt > earlyReturn,
                "the attempt is counted after the nothing-in-flight early return");
        assertTrue(attempt < await && await < fast && fast < fallback,
                "attempt, timeline wait, fast verdict and fence-wait verdict stay in that order");
    }

    /**
     * A ring region reserves its vertex and index slices lazily, one {@code alloc} per stream;
     * a {@code -1} answer is the ring's exhaustion signal and the mesh promotes to buffers it
     * owns. Both reservation sites must count an attempt and verdict the reservation on the
     * sign of the returned offset.
     */
    @Test
    void ringReservationsCountAttemptsAndVerdictsAtBothSites() throws IOException {
        String arena = read(FRAME_ARENA);
        assertTrue(arena.contains("FallbackPaths.register(FallbackPaths.RING_ALLOC)"),
                "the frame arena holds the ring.alloc handle");

        int start = arena.indexOf("class RingRegion");
        assertTrue(start >= 0, "RingRegion is declared");
        int end = arena.indexOf("private static final class Slot", start);
        assertTrue(end > start, "RingRegion ends before the arena Slot class");
        String region = arena.substring(start, end);

        assertEquals(2, count(region, "this.ring.alloc(this.ringSlot"),
                "exactly the vertex and index reservation sites allocate from the ring");
        assertEquals(2, count(region, "RING_ALLOC_PATH.attempt()"), region);
        assertEquals(2, count(region, "RING_ALLOC_PATH.verdict(offset >= 0L)"), region);

        int firstAttempt = region.indexOf("RING_ALLOC_PATH.attempt()");
        int firstAlloc = region.indexOf("this.ring.alloc(this.ringSlot");
        int firstVerdict = region.indexOf("RING_ALLOC_PATH.verdict(offset >= 0L)");
        int secondAttempt = region.indexOf("RING_ALLOC_PATH.attempt()", firstAttempt + 1);
        int secondAlloc = region.indexOf("this.ring.alloc(this.ringSlot", firstAlloc + 1);
        int secondVerdict = region.indexOf("RING_ALLOC_PATH.verdict(offset >= 0L)", firstVerdict + 1);
        assertTrue(firstAttempt < firstAlloc && firstAlloc < firstVerdict
                        && firstVerdict < secondAttempt && secondAttempt < secondAlloc
                        && secondAlloc < secondVerdict,
                "each reservation is counted as attempt, alloc, verdict in that order");
    }
}
