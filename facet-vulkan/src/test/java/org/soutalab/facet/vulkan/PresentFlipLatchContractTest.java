package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract test for the #2087 flip latch (seat analysis facet-2087seat-1219):
 * on the RTX 4080 the scene rendered vertically inverted with the wall culled
 * because the borrowed-present flip pair was read from two live reads at two
 * points of the frame - the adapter's viewport seat read its own funnel's
 * predicate at the pass bracket, the terrain frontend's front-face seat read
 * the authority coordinator's predicate at program bind - and a borrow
 * installed or released between the reads split the pair (negative-height
 * viewport without the inverted winding, so back-face culling ate the wall).
 *
 * <p>The execution half drives {@link FrameCoordinator.FlipLatch} directly:
 * the first resolver of a frame latches the live value, every later resolver
 * of the same frame receives the latched value even after the live predicate
 * flips, and a new frame id re-reads live.
 *
 * <p>The wiring half is a source-shape contract (the code's shape is the
 * contract, per the repository rule): the two seats only exist as wiring
 * inside device-bound recording paths, so no device-free call can execute
 * them; the pin is that both seats consume the one latch and neither seat
 * re-reads the live predicate for the flip.
 *
 * <p>The deferred-replay half covers the cross-frame split the latch alone
 * could not close: the worker replays a frame one behind the client, so the
 * latch's shared recording value already belongs to the next frame at replay
 * time. A {@code DeferredFramePacket} therefore carries the direction its own
 * frame head decided, the latch holds it per slot while that slot's recording
 * is open, and the worker's seats read the slot's value. The present half
 * pins both present bodies to one validity-checked borrow snapshot, so the
 * present decision and the flip decision can never disagree about a handle a
 * swapchain recreation retired.
 */
class PresentFlipLatchContractTest {

    @Test
    void firstResolveLatchesAndSameFrameReadsShareTheValue() {
        FrameCoordinator.FlipLatch latch = new FrameCoordinator.FlipLatch();
        AtomicBoolean live = new AtomicBoolean(true);
        assertTrue(latch.resolve(41L, live::get));
        // The borrow is released mid-frame (the async present worker's seat):
        // the second seat of the same frame must still see the latched value.
        live.set(false);
        assertTrue(latch.resolve(41L, live::get));
        assertEquals(41L, latch.armedFrameId());
    }

    @Test
    void unborrowedFrameStaysUnflippedEvenIfBorrowArrivesMidFrame() {
        FrameCoordinator.FlipLatch latch = new FrameCoordinator.FlipLatch();
        AtomicBoolean live = new AtomicBoolean(false);
        assertFalse(latch.resolve(7L, live::get));
        live.set(true);
        assertFalse(latch.resolve(7L, live::get));
    }

    @Test
    void newFrameReReadsLive() {
        FrameCoordinator.FlipLatch latch = new FrameCoordinator.FlipLatch();
        AtomicBoolean live = new AtomicBoolean(true);
        assertTrue(latch.resolve(1L, live::get));
        live.set(false);
        assertFalse(latch.resolve(2L, live::get));
        assertEquals(2L, latch.armedFrameId());
    }

    @Test
    void liveReadRunsOncePerFrame() {
        FrameCoordinator.FlipLatch latch = new FrameCoordinator.FlipLatch();
        AtomicInteger reads = new AtomicInteger();
        java.util.function.BooleanSupplier counting = () -> {
            reads.incrementAndGet();
            return true;
        };
        latch.resolve(9L, counting);
        latch.resolve(9L, counting);
        latch.resolve(9L, counting);
        assertEquals(1, reads.get());
        latch.resolve(10L, counting);
        assertEquals(2, reads.get());
    }

    @Test
    void latchStartsUnarmed() {
        assertEquals(Long.MIN_VALUE, new FrameCoordinator.FlipLatch().armedFrameId());
    }

    @Test
    void explicitLatchReArmsSameFrameIdAfterBorrowDecision() {
        // #2271: menu frames stay on frameId 0 across frames, and a pre-beginFrame probe
        // can arm the latch before ensureBorrowedFrameImage() runs. Explicit latch() at
        // beginFrame updates the armed value for the same frameId, while subsequent
        // resolves within that frame stay pinned to the newly latched value.
        FrameCoordinator.FlipLatch latch = new FrameCoordinator.FlipLatch();
        AtomicBoolean live = new AtomicBoolean(false);
        assertFalse(latch.resolve(0L, live::get));
        latch.latch(0L, true);
        assertTrue(latch.resolve(0L, live::get));
        latch.latch(0L, false);
        live.set(true);
        assertFalse(latch.resolve(0L, live::get));
    }

    @Test
    void anOpenRecordingKeepsItsDirectionWhenTheClientMovesOn() {
        // The frame worker opened a recording on a borrowed present image. The client thread is already
        // queueing the next frame: it advances the id and asks before that frame has any image.
        FrameCoordinator coordinator = new FrameCoordinator(null, null);
        openRecording(coordinator, true);
        coordinator.frameId++;
        assertTrue(coordinator.mainTargetFlipLatched(),
                "the open recording draws into the borrowed image until it closes");
        coordinator.frameBufferOpen = false;
        assertFalse(coordinator.mainTargetFlipLatched(), "with no recording open the live borrow answers");
    }

    @Test
    void queuedDrawsFollowTheImageTheirRecordingOpensWith() throws Exception {
        // Queueing asks nothing about the direction; what the client could have read here (no borrow yet)
        // must not reach the draws, which the worker records once the present image is acquired.
        FrameCoordinator coordinator = new FrameCoordinator(null, null);
        Lane2ImmediateRecorder recorder = TestInstances.allocate(Lane2ImmediateRecorder.class);
        set(recorder, "frame", coordinator);
        set(recorder, "frameTarget", TestInstances.allocate(GllessFrameTarget.class));
        assertFalse(recorder.facet$currentTargetFlipped(), "nothing is borrowed while the frame is queued");

        openRecording(coordinator, true);
        assertTrue(recorder.facet$currentTargetFlipped(), "the borrowed image is stored top row first");
        coordinator.frameBufferOpen = false;
        openRecording(coordinator, false);
        assertFalse(recorder.facet$currentTargetFlipped(), "the frame's own image is stored bottom row first");

        for (java.lang.reflect.Field field : FullFrameRenderThread.Op.class.getDeclaredFields()) {
            assertFalse(field.getName().toLowerCase(java.util.Locale.ROOT).contains("flip"),
                    "a queued op cannot know the direction of an image not acquired yet: " + field.getName());
        }
    }

    @Test
    void slotRecordingKeepsItsDirectionWhenTheClientArmsTheNextFrame() {
        // The worker opens frame N's packet recording on slot 0 with the direction frame N's
        // head decided. The client then arms frame N+1, which is not borrowed: the shared
        // recording value moves on, but slot 0's open recording must keep frame N's direction.
        FrameCoordinator.FlipLatch latch = new FrameCoordinator.FlipLatch();
        latch.latch(5L, true);
        latch.beginSlotRecording(0, true);
        latch.latch(6L, false);
        assertTrue(latch.recordingValue(0),
                "the replayed recording keeps the direction captured at its own frame head");
        assertFalse(latch.recordingValue(),
                "the shared recording value belongs to the client's current frame");
        // A slot no packet ever opened falls back to the shared value.
        assertFalse(latch.recordingValue(1));
    }

    @Test
    void packetCarriesTheDirectionResolvedAtItsFrameHead() {
        // Packet creation resolves the frame's latched value for the frame id; later latch
        // arms for other frames cannot reach into the packet.
        FrameCoordinator.FlipLatch latch = new FrameCoordinator.FlipLatch();
        latch.latch(5L, true);
        boolean captured = latch.resolve(5L, () -> {
            throw new AssertionError("an armed frame must not re-read live");
        });
        FullFrameRenderThread.DeferredFramePacket packet =
                new FullFrameRenderThread.DeferredFramePacket(5L, 0, ignored -> { }, captured);
        latch.latch(6L, false);
        assertTrue(packet.flip, "the packet keeps the direction its frame head decided");
        assertFalse(new FullFrameRenderThread.DeferredFramePacket(6L, 1, ignored -> { }).flip,
                "packets created without a captured direction default to unflipped");
    }

    @Test
    void workerReplayReadsThePacketsDirectionNotTheClientsNextFrame() throws Exception {
        // The full #2087 interleave at the coordinator seat: frame N was decided borrowed at
        // its head and its packet carries that direction onto slot 0; the client has already
        // armed frame N+1 (not borrowed) while the worker still replays frame N.
        FrameCoordinator coordinator = new FrameCoordinator(null, null);
        coordinator.frameId = 5L;
        coordinator.mainTargetFlipLatch.latch(coordinator.frameId, true);
        coordinator.mainTargetFlipLatch.beginSlotRecording(0, true);
        coordinator.frameId = 6L;
        coordinator.mainTargetFlipLatch.latch(coordinator.frameId, false);
        coordinator.frameBufferOpen = true;
        assertFalse(coordinator.mainTargetFlipLatched(),
                "a read on the client thread answers the client's open recording");
        // Staged as the render worker mid-replay (the state executeDeferredPacket leaves),
        // the same seat must answer the replayed packet's direction.
        set(coordinator.fullFrameRenderThread, "worker", Thread.currentThread());
        set(coordinator, "workerExpectedSlot", 0);
        assertTrue(coordinator.mainTargetFlipLatched(),
                "the replayed frame keeps the direction captured at its own frame head");
    }

    /** What the frame head does: decide the direction from the acquired image, then open the recording. */
    private static void openRecording(FrameCoordinator coordinator, boolean borrowed) {
        coordinator.mainTargetFlipLatch.latch(coordinator.frameId, borrowed);
        coordinator.frameBufferOpen = true;
    }

    private static void set(Object owner, String name, Object value) throws Exception {
        java.lang.reflect.Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(owner, value);
    }

    private static final String ADAPTER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java";
    private static final String DYNAMIC_RENDERING =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hal/VulkanDynamicRendering.java";
    private static final String DIRECT_GL_SINK =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDirectGlSink.java";
    private static final String LANE2 =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String PACK_EXECUTOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java";
    private static final String PACK_DEPTH_SEED =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackDepthSeedSnapshot.java";
    private static final String LANE1 =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";
    private static final String COORDINATOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java";
    private static final String PRESENT_SWAPCHAIN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }

    @Test
    void coordinatorPublishesTheLatch() throws IOException {
        String coordinator = read(COORDINATOR);
        assertTrue(coordinator.contains("mainTargetBorrowedProbe = this::mainTargetBorrowed"),
                "the cached probe must be the coordinator's live borrow read");
        int latchStart = coordinator.indexOf("boolean mainTargetFlipLatched() {");
        int latchEnd = coordinator.indexOf("\n    }", latchStart);
        assertTrue(latchStart >= 0 && latchEnd > latchStart,
                "mainTargetFlipLatched must be present");
        String latch = coordinator.substring(latchStart, latchEnd);
        assertTrue(latch.contains("this.mainTargetBorrowedProbe"),
                "the latch must read the cached live predicate");
        assertTrue(latch.contains("mainTargetFlipLatch.resolve(this.frameId,"),
                "the latch must resolve against the coordinator's own frame id");
        assertTrue(latch.contains("probe != null ? probe : this::mainTargetBorrowed"),
                "the resolve call must pass the cached predicate (or its allocate-instantiated fallback)");
        assertTrue(coordinator.contains("public static boolean mainTargetFlipLatchedAny()"),
                "the far seats' latched read must exist");
    }

    @Test
    void viewportSeatsConsumeTheLatch() throws IOException {
        String adapter = read(ADAPTER);
        assertEquals(3, countOccurrences(adapter, "this.frameCoordinator.mainTargetFlipLatched()"),
                "both terrain pass brackets and the Lane 4 pre-pass must consume the latched flip");
        assertFalse(adapter.contains("facet$mainTargetPresentBorrowLive())"),
                "no adapter seat may call the live borrow read after the #2087 fix");
    }

    @Test
    void frontFaceSeatsConsumeTheLatch() throws IOException {
        String lane1 = read(LANE1);
        assertEquals(3, countOccurrences(lane1, "FrameCoordinator.mainTargetFlipLatchedAny()"),
                "both front-face seats (inline bind and worker packet build) and the Hi-Z "
                        + "sourceYFlipped seat must consume the latch");
        assertFalse(lane1.contains("FrameCoordinator.mainTargetBorrowedAny()"),
                "no Lane 1 seat may re-read the live borrow predicate after the #2087 fix");
    }

    @Test
    void hiZSourceFlipConsumesTheLatchNotTheLiveBorrow() throws IOException {
        // #2087 follow-up (facet-2087fix-1219): PR #2093 latched the viewport
        // and front-face seats, but the Hi-Z pyramid's sourceYFlipped kept
        // sampling the live borrow at pyramid-build time. The pyramid reduces
        // the depth the frame rendered under the latched flip, so a borrow
        // transition between the terrain record and the build made the next
        // frame's cull read mirrored depth - the wall-culling half of #2087
        // that survived the latch on the RTX 4080 acceptance leg. The pin is
        // source shape because the seat only exists inside a device-bound
        // recording path, like the seats above.
        String lane1 = read(LANE1);
        assertFalse(lane1.contains("hasLivePresentBorrow()"),
                "no Lane 1 seat may read the live borrow predicate for a flip decision");
        assertTrue(lane1.contains("boolean sourceYFlipped = !packSource\n"
                        + "                && FrameCoordinator.mainTargetFlipLatchedAny();"),
                "the Hi-Z sourceYFlipped seat must consume the frame's latched flip");
    }

    @Test
    void beginFrameReArmsLatchAndExposesTrackerInvalidation() throws IOException {
        String coordinator = read(COORDINATOR);
        assertTrue(coordinator.contains("this.mainTargetFlipLatch.latch(this.frameId, mainTargetBorrowed());"),
                "beginFrame must arm the flip latch right after ensureBorrowedFrameImage (#2271)");
        assertTrue(coordinator.contains("public static void invalidateViewportScissorTrackersAny()"),
                "FrameCoordinator must expose viewport/scissor tracker invalidation for the dynamic-rendering funnel");
    }

    @Test
    void dynamicRenderingFunnelRespectsSecondaryContentsFlipAndInvalidatesTrackers() throws IOException {
        // #2271: VulkanDynamicRendering.beginRendering used to emit an unconditional
        // positive-height viewport on every begin without invalidating Lane 2 / DirectGL
        // dedup trackers, causing subsequent setViewportAndScissor calls to dedup-skip
        // and leave borrowed frames drawing upside-down with inverted front-face culling.
        String dr = read(DYNAMIC_RENDERING);
        assertTrue(dr.contains("if (!secondaryContents && targets.width() > 0 && targets.height() > 0)"),
                "secondary-contents rendering instances must not emit primary-CB viewport/scissor");
        assertTrue(dr.contains("FrameCoordinator.mainTargetFlipLatchedAny()"),
                "funnel viewport must follow the frame's latched present flip when attaching the borrowed view");
        assertTrue(dr.contains("PresentFlip.flipViewportY("),
                "funnel viewport must negate height and flip Y origin on borrowed targets");
        assertTrue(dr.contains("FrameCoordinator.invalidateViewportScissorTrackersAny()"),
                "funnel begin must invalidate Lane 2 and DirectGL viewport/scissor dedup trackers");
    }

    @Test
    void directGlSinkLane2AndPackFlipSeatsConsumeTheLatch() throws IOException {
        String sink = read(DIRECT_GL_SINK);
        assertFalse(sink.contains("FrameCoordinator.mainTargetBorrowedAny()"),
                "VulkanDirectGlSink must not read live mainTargetBorrowedAny() for flip decisions (#2271)");
        assertEquals(7, countOccurrences(sink, "FrameCoordinator.mainTargetFlipLatchedAny()"),
                "all 7 DirectGL sink flip seats must consume the latched flip");

        String lane2 = read(LANE2);
        assertTrue(lane2.contains("return target != null && this.frame.mainTargetFlipLatched();"),
                "Lane2ImmediateRecorder.facet$currentTargetFlipped() must consume the latched flip (#2271)");
        assertTrue(lane2.contains("void facet$invalidateViewportScissorTrackers()"),
                "Lane2ImmediateRecorder must expose viewport/scissor tracker invalidation");

        String pack = read(PACK_EXECUTOR);
        assertFalse(pack.contains("mainTargetBorrowedAny()"),
                "PackFrameExecutor must not fall back to live mainTargetBorrowedAny() (#2271)");
        String depthSeed = read(PACK_DEPTH_SEED);
        assertFalse(depthSeed.contains("FrameCoordinator.mainTargetBorrowedAny()"),
                "PackDepthSeedSnapshot must capture the latched flip (#2271)");
        assertTrue(depthSeed.contains("FrameCoordinator.mainTargetFlipLatchedAny()"),
                "PackDepthSeedSnapshot must consume FrameCoordinator.mainTargetFlipLatchedAny()");
    }

    @Test
    void deferredLane1CoalesceGuardsAgainstSecondaryContents() throws IOException {
        String adapter = read(ADAPTER);
        assertEquals(2, countOccurrences(adapter, "if (!useTerrainWorker\n                        && FrameCoordinator.MAIN_PASS_COALESCE_ENABLED"),
                "both inline and deferred Lane 1 pass brackets must guard coalesce with !useTerrainWorker");
    }

    // The three pins below are ported from PR #2281 (facet-2271fix-1219), whose
    // per-seat granularity complements the combined pin above. #2281's Lane 2 pin
    // is not ported: it asserted the static Any form in Lane 2, while the
    // integrated tree keeps #2279's instance form (this.frame.mainTargetFlipLatched()),
    // which the combined pin above covers.

    @Test
    void sinkFlipSeatsConsumeTheLatch() throws IOException {
        // #2271 (from #2281): the DirectGL sink kept deciding every main-target
        // flip from the live borrow - the dynamic-state viewport, the
        // clear-rectangle Y conversion, the blit row-order decision and the
        // census front-face reads. Source shape is the contract here because
        // these seats only exist inside device-bound recording paths.
        String sink = read(DIRECT_GL_SINK);
        assertFalse(sink.contains("FrameCoordinator.mainTargetBorrowedAny()"),
                "no sink seat may re-read the live borrow predicate for a flip decision");
        assertEquals(7, countOccurrences(sink, "FrameCoordinator.mainTargetFlipLatchedAny()"),
                "every sink flip seat (dynamic state, census x3, clear, blit x2) must consume the latch");
    }

    @Test
    void packFlipSeatsConsumeTheLatch() throws IOException {
        // #2271 (from #2281): the pack final-pass present flip read the live
        // borrow, and the two snapshot-less fallbacks (depth seed, fullscreen
        // chain) fell back to a live read when no snapshot was seated.
        String pack = read(PACK_EXECUTOR);
        assertFalse(pack.contains("mainTargetBorrowedAny()"),
                "no pack seat may re-read the live borrow predicate for a flip decision");
        // The final pass and the saved-chain key take the direction from the frame's environment: the pack
        // worker records them after the main thread may have moved on, so the latch is not theirs to read.
        assertEquals(1, countOccurrences(pack, "mainTargetFlipLatchedAny()"),
                "only the depth-seed fallback, which runs on the main thread, may read the latch");
        assertEquals(2, countOccurrences(pack, "env.swapchainTargetsFlipped()"),
                "the final-pass flip and the saved-chain key must share the environment's direction");
    }

    @Test
    void funnelViewportFollowsTheLatchForBorrowedWindows() throws IOException {
        // #2271 (from #2281): the funnel must take the latched form for
        // borrowed windows and stay positive for owned ones (the
        // borrowed-view guard).
        String funnel = read(DYNAMIC_RENDERING);
        assertTrue(funnel.contains("FrameCoordinator.mainTargetFlipLatchedAny()"),
                "the funnel viewport must consume the frame's latched flip");
        assertTrue(funnel.contains("FrameCoordinator.facet$isBorrowedColorView("),
                "the funnel flip must be guarded to windows over the borrowed image");
    }

    @Test
    void presentBodiesDecideFromOneValidityCheckedSnapshot() throws IOException {
        // #2087 fix 2: both per-frame present bodies (the worker's deferred present and the
        // main present body) used to re-read the raw borrow field half a dozen times per
        // present. A swapchain recreation retires the handle's generation without clearing
        // the field, so the raw read could pick the direct present for a retired image while
        // the flip latch - which reads through the validity lens - answered for the composed
        // path, and the recorded candidate identity described the retired image. The pin is
        // source shape because both bodies only exist inside device-bound present paths, so
        // no device-free call can execute them: each body takes exactly one
        // liveBorrowedPresentImage() snapshot and derives image, layout, borrowed-ness and
        // the direct-vs-composed decision from it.
        String swapchain = read(PRESENT_SWAPCHAIN);
        String workerBody = bodyBetween(swapchain,
                "void facet$presentDeferredFrameOnWorker(long packetFrameId)",
                "private boolean facet$presentFrameBody()");
        String mainBody = bodyBetween(swapchain,
                "private boolean facet$presentFrameBody()",
                "private void dumpFrameIfRequested(int presented)");
        for (String body : new String[] {workerBody, mainBody}) {
            assertEquals(1, countOccurrences(body, "liveBorrowedPresentImage()"),
                    "each present body takes exactly one validity-checked borrow snapshot");
            assertFalse(body.contains("borrowedPresentImage()"),
                    "no present body may re-read the raw borrow field after the #2087 fix");
            assertTrue(body.contains("if (presentBorrow != null)"),
                    "the direct-vs-composed decision must consume the snapshot");
        }
    }

    private static String bodyBetween(String text, String startMarker, String endMarker) {
        int start = text.indexOf(startMarker);
        int end = text.indexOf(endMarker, start);
        assertTrue(start >= 0 && end > start,
                "cannot locate the method body between " + startMarker + " and " + endMarker);
        return text.substring(start, end);
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
