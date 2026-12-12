package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pack window's seat census (Q-B ruling, OPUS-PACK-RUNTIME-RULING-2026-11-29,
 * acceptance B2), pinned by source reading in the house style (see
 * {@link BatchSinkPushReadWiringTest}): every write entry that can reach the frame
 * target during the world pass must consult the window, and this test is the list -
 * a seat added later without a gate fails here until it is wired and entered. The
 * seats, and their dispositions:
 *
 * <ul>
 *   <li>frame head pick - {@code FrameCoordinator.pickFrameTemplate}: always the
 *       fixed template; the pack template is promotion-only (B1).</li>
 *   <li>promotion - {@code ShaderPackRuntime.finishSeatedCapture} promotes through
 *       the seat's {@code PackFrameSink} only when the recording succeeded and
 *       {@code PackFrameExecutor.lastFrameFinalCompleted()} holds.</li>
 *   <li>Lane 2 capture (Sol ruling, SOL-LANE2WINDOWS-RULING-2026-11-29) - the HEAD
 *       ({@code ShaderPackAccess.onWorldPassBegin}) only syncs the selection, feeds
 *       the frame state and opens the capture through
 *       {@code ShaderPackRuntime.beginSeatedCapture}; the RETURN records through
 *       {@code finishSeatedCapture} and settles the capture on the outcome. The
 *       capture seats are the recorder's {@code submitGeometryBatch} head and the
 *       {@code ModelReplay} mesh entry; the flush funnels, the Lane 1 layer entry,
 *       the frame-target clear and the Lane 3 main-target draw all hold into the
 *       coordinator's ordered hold queue while a capture is open.</li>
 *   <li>window close - {@code ShaderPackAccess.onWorldPassEnd} (the mixin's
 *       renderWorld RETURN injection) and {@code ShaderPackRuntime.endNativeFrame}
 *       (every frame exit path).</li>
 *   <li>Lane 1 terrain - {@code VulkanBackendAdapter.facet$lane1DrawLayer} head.</li>
 *   <li>Lane 2 world draws - {@code Lane2ImmediateRecorder}'s two flush funnels,
 *       through {@code facet$dropPackWindowMainGroups}.</li>
 *   <li>frame-target clears - {@code GllessFrameTarget.applyGameClears} (the frame
 *       side) and {@code VulkanDirectGlSink}'s framebuffer-0 clear (Lane 3).</li>
 *   <li>Lane 3 overlays - {@code VulkanDirectGlSink.submitDraw}'s main-target branch
 *       counts and passes.</li>
 * </ul>
 *
 * Structural pin (AGENTS.md): the seat list itself is a call-site census -
 * its shape is the contract, because a seat added without a gate is exactly
 * what must fail here. The gate, hold-queue and settle behaviour those seats
 * consult is executed directly at the end of this class.
 *
 * Not frame-target seats, deliberately ungated: the pair-image clears inside
 * {@code GllessFrameTarget} (they write off-target pair images, not the frame image)
 * and the post chain ({@code VanillaPostExecutor} already refuses while a pack frame
 * is open).
 */
class PackWindowWiringCensusTest {

    private static final String VULKAN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String FORGE =
            "forge122/src/main/java/org/soutalab/facet/forge/";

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
        return direct;
    }

    private static int occurrences(String source, String needle) {
        int count = 0;
        for (int at = source.indexOf(needle); at >= 0; at = source.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    @Test
    void headPickHasNoPackInput() throws IOException {
        String frame = read(VULKAN + "FrameCoordinator.java");
        assertFalse(frame.contains("beginFrame(boolean packActive"),
                "the frame head must not take a pack-active input (Q-B: promotion only)");
        assertFalse(frame.contains("selectTemplate(boolean packActive"),
                "the template pick must not take a pack-active input (Q-B: promotion only)");
        assertTrue(frame.contains("promoteToPackTemplate"),
                "the coordinator carries the promotion seat");
        assertTrue(frame.contains("public boolean packWindowOpen()"),
                "the coordinator carries the window read");
    }

    @Test
    void promotionIsWiredToTheRecordingOutcome() throws IOException {
        String runtime = read(VULKAN + "pack/ShaderPackRuntime.java");
        assertTrue(runtime.contains("PackFrameSink"),
                "the native seat holds the frame owner's promotion sink");
        assertTrue(runtime.contains("lastFrameFinalCompleted()"),
                "promotion is conditioned on the final stage completing");
        assertTrue(runtime.contains("sink.promote(frameId)"),
                "a successful seated recording promotes its frame");
        assertTrue(runtime.contains("endPackWindow()"),
                "the runtime carries the world-pass-return window close");
        String executor = read(VULKAN + "pack/PackFrameExecutor.java");
        assertTrue(executor.contains("lastFrameFinalCompleted"),
                "the executor reports whether its final stage completed");
    }

    @Test
    void windowCloseIsWiredToTheWorldPassReturn() throws IOException {
        String access = read(FORGE + "ui/ShaderPackAccess.java");
        assertTrue(access.contains("onWorldPassEnd()"),
                "the forge access carries the world-pass-end entry");
        assertTrue(access.contains("ShaderPackRuntime.endPackWindow()"),
                "the world-pass end closes the window through the runtime seat");
        String mixin = read(FORGE + "mixin/core/EntityRendererMixin.java");
        assertTrue(mixin.contains("onWorldPassEnd()"),
                "the renderWorld RETURN injection calls the world-pass end");
    }

    @Test
    void lane1TerrainConsultsTheWindow() throws IOException {
        String adapter = read(VULKAN + "VulkanBackendAdapter.java");
        assertTrue(adapter.contains("frameCoordinator.packWindowOpen()"),
                "the Lane 1 layer entry consults the window");
        assertTrue(adapter.contains("notePackSuppressedTerrain()"),
                "a suppressed Lane 1 layer is counted");
    }

    @Test
    void lane2FlushFunnelsConsultTheWindow() throws IOException {
        String recorder = read(VULKAN + "Lane2ImmediateRecorder.java");
        assertTrue(occurrences(recorder, "facet$dropPackWindowMainGroups()") >= 3,
                "the drop helper is defined and called from both flush funnels");
        assertTrue(recorder.contains("notePackSuppressedLane2"),
                "suppressed Lane 2 batches are counted on the frame");
    }

    @Test
    void frameTargetClearsConsultTheGate() throws IOException {
        String frameTarget = read(VULKAN + "GllessFrameTarget.java");
        assertTrue(frameTarget.contains("FrameCoordinator.packClearGateAny(color)"),
                "the frame side's clear application consults the gate");
        String sink = read(VULKAN + "VulkanDirectGlSink.java");
        assertTrue(sink.contains("FrameCoordinator.packClearGateAny("),
                "the Lane 3 framebuffer-0 clear consults the gate");
    }

    @Test
    void lane3OverlaysAreCounted() throws IOException {
        String sink = read(VULKAN + "VulkanDirectGlSink.java");
        assertTrue(sink.contains("FrameCoordinator.packWindowOpenAny()"),
                "the Lane 3 main-target draw reads the window");
        assertTrue(sink.contains("FrameCoordinator.notePackLane3OverlayAny()"),
                "a Lane 3 overlay draw during the window is counted");
    }

    @Test
    void packWorldHeadSuppliesTheSeatBeforeOpeningCapture() throws IOException {
        String access = read(FORGE + "ui/ShaderPackAccess.java");
        assertTrue(access.indexOf("backend.facet$beginPackFrame();")
                < access.indexOf("rt.beginSeatedCapture();"));
        String coordinator = read(VULKAN + "FrameCoordinator.java");
        int start = coordinator.indexOf("void beginPackFrame()");
        int end = coordinator.indexOf("public boolean beginPackRecording", start);
        String bootstrap = coordinator.substring(start, end);
        assertTrue(bootstrap.contains("this.frameBufferOpen"));
        assertTrue(bootstrap.contains("this.owner.ensureFrameTarget()"));
        assertTrue(bootstrap.contains("beginFrame(false)"));
        assertFalse(bootstrap.contains(".beginFrame("),
                "the early command-buffer seat must leave target bookkeeping to the draw windows");
    }

    @Test
    void seatedReturnUsesTheHeadDecisionAndBracketsTheFrameImage() throws IOException {
        String runtime = read(VULKAN + "pack/ShaderPackRuntime.java");
        assertTrue(runtime.contains("seatState.seatAttemptDue = attemptDue;"));
        assertTrue(runtime.contains("attemptDue = seatState.seatAttemptDue;"));
        int acquire = runtime.indexOf("sink.beginPackRecording(frameId)");
        int record = runtime.indexOf("recordFrame(context, cmd, ctx, env, factory, frameId, frameSlot)");
        int release = runtime.indexOf("sink.endPackRecording()");
        assertTrue(acquire >= 0 && acquire < record && record < release);
        assertTrue(runtime.contains("attemptDue != null ? attemptDue : machine.frameAttemptDue(frameId)"));
    }

    @Test
    void headOpensTheCaptureAndTheReturnSettlesIt() throws IOException {
        String access = read(FORGE + "ui/ShaderPackAccess.java");
        assertTrue(access.contains("beginSeatedCapture()"),
                "the world-pass head opens the Lane 2 capture");
        assertTrue(access.contains("finishSeatedCapture("),
                "the world-pass return records and settles through the runtime");
        String head = access.substring(0, access.indexOf("onWorldPassEnd"));
        assertFalse(head.contains("buildEnvironment"),
                "the head builds no environment: recording moved to the return");
        assertFalse(head.contains("finishSeatedCapture"),
                "the head records nothing (Sol ruling: HEAD is capture start only)");
        String runtime = read(VULKAN + "pack/ShaderPackRuntime.java");
        assertTrue(runtime.contains("sink.beginCapture(frameId)"),
                "the HEAD opens the capture on the sink after the due check");
        assertTrue(runtime.contains("machine.frameAttemptDue(frameId)"),
                "the HEAD checks executability before opening a capture");
        assertTrue(runtime.contains("sink.settleCapture(frameId, success)"),
                "the RETURN settles the capture on the recording's outcome");
        assertTrue(runtime.contains("seatCaptureSession()"),
                "the capture is published for the return's environment build");
    }

    @Test
    void captureSeatsAreWired() throws IOException {
        String recorder = read(VULKAN + "Lane2ImmediateRecorder.java");
        assertTrue(recorder.contains("facet$captureLane2Input(formatId, vertexAddress, vertexCount, drawMode)"),
                "the submit head registers offered batches into the capture");
        assertTrue(recorder.contains("FramePassTimings.skySectionActive()"),
                "the capture classification reads the world-section brackets");
        assertTrue(recorder.contains("FramePassTimings.skySubStage()"),
                "the capture classification reads the sky sub-stage beside the kind"
                        + " (render-stage subdivision, EXE-08)");
        assertTrue(occurrences(recorder, "facet$holdForCapture()") >= 3,
                "the hold helper is defined and called from both flush funnels");
        assertTrue(recorder.contains("facet$dropCapturedMainGroups()"),
                "the settle-success drop of the captured groups exists");
        assertTrue(recorder.contains("facet$flushCapturedUpTo(mark)"),
                "the failure replay flushes up to the marker's watermark");
        String model = read(VULKAN + "ModelReplay.java");
        assertTrue(model.contains("facet$captureModelInput(mesh, texture, rawProjection, modelView, combineColor, lightCoord)"),
                "the model mesh entry registers into the capture with raw OpenGL projection (R-358)");
        assertTrue(model.contains("lane2ModelDrawRefusals"),
                "native model-list draws refused during a capture are counted");
    }

    @Test
    void holdSeatsAreWired() throws IOException {
        String adapter = read(VULKAN + "VulkanBackendAdapter.java");
        assertTrue(adapter.contains("frameCoordinator.captureActive()"),
                "the Lane 1 layer entry consults the capture");
        assertTrue(adapter.contains("FrameCoordinator.HeldKind.LANE1"),
                "a held Lane 1 layer enters the hold queue as LANE1");
        String frameTarget = read(VULKAN + "GllessFrameTarget.java");
        assertTrue(frameTarget.contains("FrameCoordinator.captureActiveAny()"),
                "the frame side's clear application consults the capture");
        assertTrue(frameTarget.contains("replayHeldClear("),
                "a held clear replays with its resolved values on failure");
        String sink = read(VULKAN + "VulkanDirectGlSink.java");
        assertTrue(sink.contains("FrameCoordinator.captureActiveAny()"),
                "the Lane 3 draw consults the capture");
        assertTrue(sink.contains("emitHeldMainDraw("),
                "a held Lane 3 main-target draw emits at the settle");
        assertTrue(sink.contains("noteLane3SideFboDuringCaptureAny()"),
                "Lane 3 side-FBO draws during a capture are censused");
        String frame = read(VULKAN + "FrameCoordinator.java");
        assertTrue(frame.contains("settleCapture(long settleFrameId, boolean packSucceeded)"),
                "the coordinator settles captures");
        assertTrue(frame.contains("lane2CapturesSettledByBackstop"),
                "the window close backstops an unsettled capture");
    }

    @Test
    void windowsConsumeTheCapture() throws IOException {
        String windows = read(VULKAN + "pack/PackLane2Windows.java");
        assertTrue(windows.contains("drawMainSky"),
                "the sky window draws the captured sky inputs");
        assertTrue(windows.contains("drawShadow"),
                "the shadow window consumes the captured casters");
        assertTrue(windows.contains("consumeDrawnMain") && windows.contains("consumeDrawnShadow"),
                "window draws are consumed against their input ids");
        assertTrue(windows.contains("stageWindowVertices") && windows.contains("bindWindowDrawSets"),
                "window draws are per draw: staged vertices and their own draw record");
        String executor = read(VULKAN + "pack/PackFrameExecutor.java");
        assertTrue(executor.contains("env.lane2().drawMainSky(cmd, stageTarget(\"gbuffers\", clear, slot))"),
                "the executor seats the sky window on the gbuffers opaque side "
                        + "(a direct draw inside the half's single scope since P0-3)");
        assertTrue(executor.contains("beginWindowFrame(slot, windowDrawDemand)"),
                "the executor resets the per-slot window rings per frame, sized to the frame's demand");
    }

    @Test
    void verifyLineCarriesTheCaptureCensus() throws IOException {
        String diagnostics = read(VULKAN + "BackendDiagnostics.java");
        assertTrue(diagnostics.contains("lane2Captures=[opened="),
                "the verification line carries the capture settle census");
        assertTrue(diagnostics.contains("lane2Held=[clearDropped="),
                "the verification line carries the hold census");
        assertTrue(diagnostics.contains("lane2LastCapture="),
                "the verification line carries the last capture's ledger counters");
        assertTrue(diagnostics.contains("lane2ReplayMisses="),
                "the verification line carries the bounded-replay miss count");
    }

    @Test
    void verifyLineCarriesTheWindowCensus() throws IOException {
        String diagnostics = read(VULKAN + "BackendDiagnostics.java");
        assertTrue(diagnostics.contains("packTemplateFrames="),
                "the verification line carries the promotion count");
        assertTrue(diagnostics.contains("packWindowSuppressed=[clear="),
                "the verification line carries the suppression census");
        assertTrue(diagnostics.contains("packWindowLane3Overlays="),
                "the verification line carries the overlay count");
        assertTrue(diagnostics.contains("packPostFinalClears="),
                "the verification line carries the post-final clear count");
        assertTrue(diagnostics.contains("packPromotionMismatch="),
                "the verification line carries the promotion mismatch count");
    }

    // ------------------------------------------------------------------
    // Execution: the capture hold queue and settle the census seats feed.

    private static FrameCoordinator.HeldEntry held(FrameCoordinator.HeldKind kind,
                                                   java.util.List<String> log) {
        return new FrameCoordinator.HeldEntry() {
            @Override
            public FrameCoordinator.HeldKind kind() {
                return kind;
            }

            @Override
            public void onPackSuccess() {
                log.add(kind + ":success");
            }

            @Override
            public void onPackFailure() {
                log.add(kind + ":failure");
            }
        };
    }

    private static FrameCoordinator coordinatorAtFrame(long frameId) {
        FrameCoordinator coordinator = new FrameCoordinator(null, null);
        coordinator.frameId = frameId;
        return coordinator;
    }

    @Test
    void successfulSettleDropsHeldWorkInOrderAndLane3Emits() {
        FrameCoordinator coordinator = coordinatorAtFrame(5L);
        assertFalse(FrameCoordinator.captureActiveAny());
        assertFalse(FrameCoordinator.holdEntryAny(
                        held(FrameCoordinator.HeldKind.CLEAR, new java.util.ArrayList<>())),
                "no capture open: the far hold seat refuses");
        coordinator.beginCapture(5L);
        assertTrue(FrameCoordinator.captureActiveAny());
        java.util.List<String> log = new java.util.ArrayList<>();
        for (FrameCoordinator.HeldKind kind : FrameCoordinator.HeldKind.values()) {
            assertTrue(FrameCoordinator.holdEntryAny(held(kind, log)));
        }
        coordinator.settleCapture(5L, true);
        assertEquals(java.util.List.of("CLEAR:success", "LANE1:success",
                "LANE2:success", "LANE3:success"), log);
        assertEquals(1L, coordinator.heldClearsDropped());
        assertEquals(1L, coordinator.heldLane1Dropped());
        assertEquals(1L, coordinator.heldLane2Dropped());
        assertEquals(1L, coordinator.lane3HeldDraws(),
                "the Lane 3 entry emitted as an overlay, counted as held not dropped");
        assertEquals(0L, coordinator.heldEntriesReplayed());
        assertEquals(1L, coordinator.lane2CapturesSettledSuccess());
        assertFalse(FrameCoordinator.captureActiveAny());
    }

    @Test
    void failedSettleReplaysEveryHeldEntryOnceInOrder() {
        FrameCoordinator coordinator = coordinatorAtFrame(6L);
        coordinator.beginCapture(6L);
        java.util.List<String> log = new java.util.ArrayList<>();
        for (FrameCoordinator.HeldKind kind : FrameCoordinator.HeldKind.values()) {
            assertTrue(FrameCoordinator.holdEntryAny(held(kind, log)));
        }
        coordinator.settleCapture(6L, false);
        assertEquals(java.util.List.of("CLEAR:failure", "LANE1:failure",
                "LANE2:failure", "LANE3:failure"), log);
        assertEquals(4L, coordinator.heldEntriesReplayed());
        assertEquals(0L, coordinator.heldClearsDropped());
        assertEquals(1L, coordinator.lane2CapturesSettledFailure());
        assertFalse(FrameCoordinator.captureActiveAny());
    }

    @Test
    void mismatchedBeginAndSettleAreRefusedAndCounted() {
        FrameCoordinator coordinator = coordinatorAtFrame(7L);
        assertNull(coordinator.beginCapture(8L),
                "a capture for another frame never opens");
        assertFalse(FrameCoordinator.captureActiveAny());
        coordinator.beginCapture(7L);
        coordinator.settleCapture(8L, true);
        assertTrue(FrameCoordinator.captureActiveAny(),
                "a mismatched settle leaves the open capture untouched");
        assertEquals(2L, coordinator.lane2CaptureSettleMismatch());
        coordinator.settleCapture(7L, true);
        assertFalse(FrameCoordinator.captureActiveAny());
    }

    @Test
    void unsettledCaptureIsSettledFailedBeforeTheNextOpens() {
        FrameCoordinator coordinator = coordinatorAtFrame(1L);
        coordinator.beginCapture(1L);
        java.util.List<String> log = new java.util.ArrayList<>();
        assertTrue(FrameCoordinator.holdEntryAny(
                held(FrameCoordinator.HeldKind.LANE1, log)));
        coordinator.frameId = 2L;
        coordinator.beginCapture(2L);
        assertEquals(java.util.List.of("LANE1:failure"), log,
                "the carried-over capture replays through the fixed path");
        assertEquals(1L, coordinator.lane2CaptureCarriedOver());
        assertEquals(1L, coordinator.lane2CapturesSettledFailure());
        assertTrue(FrameCoordinator.captureActiveAny());
        coordinator.settleCapture(2L, true);
    }

    @Test
    void lane3SideFboCensusCountsOnlyDuringACapture() {
        FrameCoordinator coordinator = coordinatorAtFrame(9L);
        FrameCoordinator.noteLane3SideFboDuringCaptureAny();
        assertEquals(0L, coordinator.lane3SideFboDuringCapture());
        coordinator.beginCapture(9L);
        FrameCoordinator.noteLane3SideFboDuringCaptureAny();
        FrameCoordinator.noteLane3SideFboDuringCaptureAny();
        assertEquals(2L, coordinator.lane3SideFboDuringCapture());
        coordinator.settleCapture(9L, true);
        FrameCoordinator.noteLane3SideFboDuringCaptureAny();
        assertEquals(2L, coordinator.lane3SideFboDuringCapture());
    }
}
