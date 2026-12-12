package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.DisplayName;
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
 * The pack seat instruments of the abort diagnosis
 * (PACK-ON-ABORT-DIAGNOSIS-2026-11-29 sections 5 and 7.3), in the source-pin form
 * of {@code ClosedBufferRecordAttemptInstrumentTest}: the seats are device-bound
 * statics, so the shapes are pinned here and the counts are read on the
 * confirmation legs. Three instruments: R-111's fifth seat (the pack seat's own
 * closed-attempt census, fed by the sink's canonical tracker read), the seat
 * lifetime census (every close classified by reason, counted only over a seat
 * that was actually open), and the executor's started counter (whose completed
 * half is the long-standing {@code packFrames}). All three are observation only:
 * nothing in these pins may acquire a guard, a skip or an early return - the
 * consumption the census reads still hands the buffer to the executor exactly
 * as it did before the census existed.
 * <p>
 * Issue #451 conversion: the device-free seats (the sink's default read, the
 * executor started counter and its summary, the VERIFY fragment, and the
 * close-reason classification over no open seat) are executed below; the
 * remaining pins are structural - the census seats sit inside device-bound
 * recording methods, so their placement shape is the contract, per AGENTS.md.
 */
class PackSeatInstrumentContractTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String RUNTIME = ROOT + "pack/ShaderPackRuntime.java";
    private static final String SINK = ROOT + "pack/PackFrameSink.java";
    private static final String EXECUTOR = ROOT + "pack/PackFrameExecutor.java";
    private static final String CORRESPONDENCE = ROOT + "pack/PackFrameCorrespondence.java";
    private static final String COORDINATOR = ROOT + "FrameCoordinator.java";
    private static final String RECORDER = ROOT + "Lane2ImmediateRecorder.java";
    private static final String ADAPTER = ROOT + "VulkanBackendAdapter.java";
    private static final String DIAGNOSTICS = ROOT + "BackendDiagnostics.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    /** The body of one method: from its signature to the method-closing brace line after it. */
    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "the method exists: " + signature);
        int end = source.indexOf("\n    }\n", start);
        assertTrue(end > start, "the method body closes: " + signature);
        return source.substring(start, end);
    }

    private static int occurrences(String source, String needle) {
        int count = 0;
        for (int at = source.indexOf(needle); at >= 0; at = source.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    @Test
    @DisplayName("pack seat census: the consumption is counted and read immediately before the executor hand-off")
    void consumptionPointReadsAndCounts() throws IOException {
        String finish = methodBody(read(RUNTIME),
                "public boolean finishSeatedCapture(FrameContext ctx, PackFrameEnvironment env)");
        int census = finish.indexOf("noteSeatConsumption(seatState, sink, frameId, frameSlot);");
        int handoff = finish.indexOf("recordFrame(context, cmd, ctx, env, factory, frameId, frameSlot)");
        assertTrue(census >= 0, "the seated return counts its consumption");
        assertTrue(handoff > census, "the census reads before the executor is handed the buffer");

        String note = methodBody(read(RUNTIME),
                "private static void noteSeatConsumption(PackSeatState s, PackFrameSink sink,");
        int consumed = note.indexOf("s.seatsConsumed.incrementAndGet();");
        int readAt = note.indexOf("sink.seatBufferState(frameId, frameSlot)");
        int stale = note.indexOf("s.seatsConsumedStale.incrementAndGet();");
        int closed = note.indexOf("s.packClosedAttempts.incrementAndGet();");
        assertTrue(consumed >= 0 && readAt > consumed,
                "the consumption counts first, then the sink's tracker read is taken");
        assertTrue(note.contains("read.currentFrameId() != frameId") && stale > readAt,
                "a seat frame the sink has moved past counts as a stale consumption");
        assertTrue(note.contains("if (!read.recording())") && closed > readAt,
                "a non-recording buffer at the consumption counts as a closed attempt");
        assertTrue(note.contains("s.packClosedLastSite = \"pack-seat\";")
                        && note.contains("s.packClosedLastEpoch = s.seatEpoch.get();")
                        && note.contains("s.packClosedLastCmdRecording = read.recording();"),
                "the closed attempt files its tuple (frame:slot:pack-seat:epoch) and the read's raw truth");
    }

    @Test
    void packDescriptorReuseFollowsTheNativeCommandBufferSlot() throws IOException {
        String runtime = read(RUNTIME);
        assertTrue(runtime.contains("FRAMES_IN_FLIGHT = org.soutalab.facet.vulkan.FrameSubmissionScheduler.FRAME_SLOTS"));
        String executor = methodBody(read(EXECUTOR), "public boolean executeFrame(");
        int slot = executor.indexOf("checkIndex(seatFrameSlot, framesInFlight)");
        assertTrue(slot >= 0 && slot < executor.indexOf("beginWindowFrame(slot, windowDrawDemand)"));
        assertTrue(executor.contains("uniforms.stageSegment(slot, slice)"));
    }

    @Test
    @DisplayName("pack seat census: the sink's read port is a defaulted observation and the coordinator reads its slot tracker")
    void sinkReadPortForm() throws IOException {
        String sink = read(SINK);
        assertTrue(sink.contains("default SeatBufferRead seatBufferState(long frameId, int frameSlot)"),
                "the read port is a default method on the sink, so a sink that cannot read opts out");
        assertTrue(sink.contains("record SeatBufferRead(boolean recording, long currentFrameId)"),
                "the reading carries the raw recording truth and the reader's current frame id");

        String body = methodBody(read(COORDINATOR),
                "public org.soutalab.facet.vulkan.pack.PackFrameSink.SeatBufferRead seatBufferState(");
        assertTrue(body.contains("this.slotCommandStates[frameSlot]"),
                "the coordinator reads the seat slot's canonical tracker entry");
        assertTrue(body.contains("state != null && state.recording()"),
                "the read is the tracker's recording truth, the promotion acceptance's own state");
        assertTrue(body.contains("this.frameId"),
                "the read reports the coordinator's current frame id for the staleness comparison");
    }

    @Test
    @DisplayName("seat lifetime: opens, overwrites and reason-classified closes count only over a seat that was open")
    void seatLifetimeCountingForm() throws IOException {
        String runtime = read(RUNTIME);
        String begin = methodBody(runtime, "void beginNativeFrame(VulkanContext context, VkCommandBuffer cmd,");
        int openCheck = begin.indexOf("if (s.nativeFrameOpen())");
        int overwrite = begin.indexOf("s.seatsOverwritten.incrementAndGet();");
        int opened = begin.indexOf("s.seatsOpened.incrementAndGet();");
        int epoch = begin.indexOf("s.seatEpoch.incrementAndGet();");
        int assign = begin.indexOf("s.seatContext = context;");
        assertTrue(openCheck >= 0 && overwrite > openCheck && opened > openCheck,
                "a begin over a live seat is an overwrite; over no seat it is an opening");
        assertTrue(epoch > openCheck && assign > epoch,
                "the seat generation advances with the opening, before the seat fields move");

        String end = methodBody(runtime, "void endNativeFrame(SeatCloseReason reason)");
        int guard = end.indexOf("if (s.nativeFrameOpen())");
        assertTrue(guard >= 0, "closes count only when a seat was actually open");
        for (String counter : new String[]{"s.seatsClosedByBoundary", "s.seatsClosedByStall",
                "s.seatsClosedByAbandon", "s.seatsClosedByNextBeginGuard"}) {
            int at = end.indexOf(counter + ".incrementAndGet();");
            assertTrue(at > guard, "the close files under its reason inside the open guard: " + counter);
        }

        assertTrue(read(ADAPTER).contains("SeatCloseReason.BOUNDARY"),
                "the adapter's finish finally closes as BOUNDARY");
        String coordinator = read(COORDINATOR);
        assertEquals(1, occurrences(coordinator, "SeatCloseReason.NEXT_BEGIN_GUARD"),
                "the beginFrame leak guard is the one NEXT_BEGIN_GUARD close");
        assertEquals(4, occurrences(coordinator, "SeatCloseReason.STALL"),
                "the coordinator's four stall abandons close as STALL (both wait timeouts and both"
                        + " unexpected wait results, BH1-3)");
        assertEquals(2, occurrences(read(RECORDER), "SeatCloseReason.ABANDON"),
                "the recorder's two abandon paths close as ABANDON");
        for (String file : new String[]{RUNTIME, COORDINATOR, RECORDER, ADAPTER, SINK}) {
            assertTrue(!read(file).contains("endNativeFrame();"),
                    "no unclassified no-reason close remains: " + file);
        }
    }

    @Test
    @DisplayName("executor census: started counts past the extent gate at the recording's head, ahead of the query reset")
    void executorStartedForm() throws IOException {
        String body = methodBody(read(EXECUTOR),
                "public boolean executeFrame(VkCommandBuffer cmd, FrameContext ctx, PackFrameEnvironment env,");
        int gate = body.indexOf("return false; // no extent known yet");
        int started = body.indexOf("PackFrameCorrespondence.noteExecStarted();");
        int reset = body.indexOf("vkCmdResetQueryPool");
        assertTrue(gate >= 0 && started > gate,
                "an entry that never knew an extent is not a started execution");
        assertTrue(reset > started,
                "the start counts at the head of the recording, before its first command");

        String correspondence = read(CORRESPONDENCE);
        assertTrue(correspondence.contains("private static final AtomicLong EXEC_STARTED"),
                "the started counter is an atomic beside packFrames");
        assertTrue(correspondence.contains("public static void noteExecStarted()")
                        && correspondence.contains("public static long execStarted()"),
                "the started counter has its note and read seats");
        assertTrue(correspondence.contains("\"packExecStarted=\""),
                "the correspondence summary carries the started count beside packFrames");
    }

    @Test
    @DisplayName("VERIFY: the seat readings and the closed-attempt keys print on the summary lines")
    void verifyKeysPrinted() throws IOException {
        String summary = methodBody(read(RUNTIME), "public static String verifySummary()");
        int started = summary.indexOf("\" packExecStarted=\"");
        int frames = summary.indexOf("\" packFrames=\"");
        assertTrue(started >= 0 && frames > started,
                "packExecStarted prints immediately before packFrames, its completed half");
        for (String key : new String[]{" seatsOpened=", " seatsClosed=[boundary=", " stall=",
                " abandon=", " nextBeginGuard=", " overwritten=", " seatsConsumed=",
                " seatsConsumedStale="}) {
            assertTrue(summary.contains("\"" + key + "\"") || summary.contains(key),
                    "the pack verify fragment prints the seat reading: " + key);
        }

        String diagnostics = read(DIAGNOSTICS);
        int r111 = diagnostics.indexOf("\" tsClosedLastCmdRecording=\"");
        int attempts = diagnostics.indexOf("\" packClosedAttempts=\"");
        int last = diagnostics.indexOf("\" packClosedLast=\"");
        int raw = diagnostics.indexOf("\" packClosedLastCmdRecording=\"");
        assertTrue(attempts > r111 && last > attempts && raw > last,
                "the pack seat's closed-attempt keys file immediately after R-111's own tuple keys");
        String runtime = read(RUNTIME);
        assertTrue(runtime.contains("public static long packClosedAttempts()")
                        && runtime.contains("public static String packClosedLast()")
                        && runtime.contains("public static boolean packClosedLastCmdRecording()"),
                "the runtime exposes the closed-attempt readings the VERIFY line prints");
        String lastBody = methodBody(runtime, "public static String packClosedLast()");
        assertTrue(lastBody.contains("\"none\""),
                "an unfired census reads none, never a zero tuple a reader could mistake for frame 0");
    }


    // ------------------------------------------------------------ execution

    @Test
    void defaultSinkReadOptsOutAndTheReadingCarriesItsTruth() {
        PackFrameSink sink = new PackFrameSink() {
            @Override
            public boolean promote(long frameId) {
                return false;
            }

            @Override
            public void closePackWindow() {
            }
        };
        assertNull(sink.seatBufferState(7L, 0), "a sink that cannot read opts out with null");
        assertNull(sink.seatBufferState(-1L, 3), "the opt-out holds for any seat identity");
        PackFrameSink.SeatBufferRead read = new PackFrameSink.SeatBufferRead(false, 42L);
        assertFalse(read.recording(), "the reading carries the raw recording truth");
        assertEquals(42L, read.currentFrameId(), "and the reader's current frame id");
        assertEquals(read, new PackFrameSink.SeatBufferRead(false, 42L),
                "readings with the same truth are equal");
    }

    @Test
    void execStartedCountsAndPrintsBesidePackFrames() {
        long before = PackFrameCorrespondence.execStarted();
        PackFrameCorrespondence.noteExecStarted();
        PackFrameCorrespondence.noteExecStarted();
        assertEquals(before + 2, PackFrameCorrespondence.execStarted(),
                "each note counts exactly one started execution");
        String summary = PackFrameCorrespondence.summary();
        int started = summary.indexOf("packExecStarted=" + (before + 2));
        int frames = summary.indexOf(" packFrames=");
        assertTrue(started >= 0, "the summary carries the live started count: " + summary);
        assertTrue(frames > started, "packFrames prints after its started half");
    }

    @Test
    void verifySummaryPrintsTheSeatReadingsInOrder() {
        String summary = ShaderPackRuntime.verifySummary();
        String[] keys = {"packExecStarted=", " packFrames=", " seatsOpened=",
                " seatsClosed=[boundary=", " stall=", " abandon=", " nextBeginGuard=",
                " overwritten=", " seatsConsumed=", " seatsConsumedStale="};
        int at = -1;
        for (String key : keys) {
            int next = summary.indexOf(key, at + 1);
            assertTrue(next > at, "the VERIFY fragment prints " + key + " in order: " + summary);
            at = next;
        }
        assertTrue(summary.contains("packExecStarted=" + PackFrameCorrespondence.execStarted()),
                "the fragment reads the live started counter");
        assertTrue(ShaderPackRuntime.packClosedAttempts() >= 0,
                "the closed-attempt reading is a count, never negative");
        assertTrue(ShaderPackRuntime.packClosedLast() != null
                        && !ShaderPackRuntime.packClosedLast().isEmpty(),
                "the last closed attempt always names itself or reads none");
    }

    @Test
    void closingWithNoOpenSeatCountsNothingForAnyReason() {
        assertEquals(4, ShaderPackRuntime.SeatCloseReason.values().length,
                "exactly four classified close reasons");
        String before = ShaderPackRuntime.verifySummary();
        for (ShaderPackRuntime.SeatCloseReason reason : ShaderPackRuntime.SeatCloseReason.values()) {
            ShaderPackRuntime.endNativeFrame(reason);
        }
        String after = ShaderPackRuntime.verifySummary();
        assertEquals(seatFragment(before), seatFragment(after),
                "closes over no open seat move no lifetime counter");
    }

    private static String seatFragment(String summary) {
        int start = summary.indexOf(" seatsOpened=");
        int end = summary.indexOf(" oneShotWaitTimeouts=");
        assertTrue(start >= 0 && end > start, "the seat fragment exists: " + summary);
        return summary.substring(start, end);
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
}
