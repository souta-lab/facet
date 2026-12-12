package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.PackExecutionPlan.BarrierSpec;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.CompositePass;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.ComputeDispatch;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.ComputePass;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.ComputeStage;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.DeferredPass;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.BeginPass;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.DepthCopyPass;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.FinalPass;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.GBufferPass;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.HandPass;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.PreparePass;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.ShadowCompositePass;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.ShadowPass;
import org.soutalab.facet.vulkan.FrameCoordinator;
import org.soutalab.facet.vulkan.GpuPassTimingReport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pack stage-timing harvest contract (S7 wave 2; the defect is
 * diagnosed in S7-WAVE1-2026-12-03 §2.3): {@code writeTimestamp} stops one
 * short of {@code MAX_STAGE_QUERIES}, so the tail of each slot's query
 * range is reset but never written, and a whole-range
 * {@code vkGetQueryPoolResults} without PARTIAL_BIT returns VK_NOT_READY
 * on that tail forever - the stage rows stayed permanently empty while
 * the wiring around them was complete. This contract pins the fixed
 * harvest shape:
 *
 * <ul>
 *   <li>the read covers only the written prefix of the slot's range (the
 *       largest recorded span end, plus one), never the whole range;</li>
 *   <li>the read carries PARTIAL_BIT (an unready prefix query cannot veto
 *       the whole harvest) and WITH_AVAILABILITY_BIT (each span reads
 *       only when both endpoint availability words are set, at the
 *       two-long stride the availability layout imposes).</li>
 * </ul>
 *
 * <p>Structural-pin justification (AGENTS.md): {@code readBackTimings},
 * {@code writeTimestamp}, and {@code reportTimings} are bound to a live
 * Vulkan device and timestamp query pool, so the harvest shape above
 * (written-prefix read, PARTIAL/availability bits and stride, endpoint
 * availability gating, shadow-window ordering and reset) can only be
 * pinned by source shape in a device-free test. The accessible
 * production seats the harvest is built from - {@code timingLabel},
 * {@code mergeStageTiming}, {@code shadowRenderedAvgUs},
 * {@code printIfDue}'s due/empty gates, and the
 * {@code timestampDeltaTicks} conversion the span loop applies - are
 * executed directly below with boundary cases.
 */
class PackStageTimingHarvestContractTest {

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
    }

    private static String readBackTimingsBody() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        int start = executor.indexOf("private void readBackTimings");
        int end = executor.indexOf("public Map<String, Long> stageTimingsNanos");
        assertTrue(start >= 0 && end > start, "readBackTimings body located");
        return executor.substring(start, end);
    }

    @Test
    void harvestReadsOnlyTheWrittenPrefix() throws IOException {
        String body = readBackTimingsBody();
        assertFalse(body.contains("slot * MAX_STAGE_QUERIES, MAX_STAGE_QUERIES"),
                "the whole-range read returns VK_NOT_READY on the never-written tail");
        assertTrue(body.contains("queryCount"),
                "the read length is the written prefix derived from the recorded spans");
    }

    @Test
    void harvestCarriesPartialAndAvailabilityBits() throws IOException {
        String body = readBackTimingsBody();
        assertTrue(body.contains("VK_QUERY_RESULT_PARTIAL_BIT"),
                "PARTIAL_BIT keeps one unready query from vetoing the harvest");
        assertTrue(body.contains("VK_QUERY_RESULT_WITH_AVAILABILITY_BIT"),
                "availability words decide which spans may be read");
        assertTrue(body.contains("16L"),
                "the availability layout doubles the per-query stride to 16 bytes");
    }

    @Test
    void spansReadOnlyWhenBothEndpointsAreAvailable() throws IOException {
        String body = readBackTimingsBody();
        assertTrue(body.contains("results.get(start * 2 + 1)"),
                "the start endpoint's availability word gates the span");
        assertTrue(body.contains("results.get(end * 2 + 1)"),
                "the end endpoint's availability word gates the span");
    }
    @Test
    void shadowWindowJudgesTheRealSpanBeforeTheSyntheticReuseZeroIsInserted() throws IOException {
        String body = readBackTimingsBody();
        int judge = body.indexOf("sums.get(\"shadow\")");
        int insert = body.indexOf("sums.put(\"shadow\", 0L)");
        assertTrue(judge >= 0 && insert > judge,
                "the rendered/reuse split is decided from the real span before the synthetic 0 exists");
        assertTrue(body.contains("shadowWindowRenderedNanos += renderedShadow"),
                "rendered frames accumulate their real shadow span into the window");
        assertTrue(body.contains("shadowWindowRenderedCount++"),
                "rendered frames are counted in the window");
        assertTrue(body.contains("shadowWindowReuseCount++"),
                "frames without a shadow span are counted as reuse, never as rendered");
    }

    @Test
    void shadowWindowIsPrintedByTheReportAndResetOnlyAfterPrinting() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        int start = executor.indexOf("public void reportTimings");
        int end = executor.indexOf("TerrainStatisticsReport.windowDue", start);
        assertTrue(start >= 0 && end > start, "reportTimings body located");
        String body = executor.substring(start, end);
        assertTrue(body.contains("shadowWindowRenderedNanos, shadowWindowRenderedCount, shadowWindowReuseCount"),
                "reportTimings hands the window aggregate to the report");
        assertTrue(body.contains("if (printed)"),
                "the window resets only when the line actually printed");
        assertTrue(body.contains("shadowWindowReuseCount = 0L"),
                "a printed line closes the window");
    }

    @Test
    void reportReplacesTheShadowPointSampleWithTheWindowAggregate() throws IOException {
        String report = source("org/soutalab/facet/vulkan/GpuPassTimingReport.java");
        assertTrue(report.contains("shadowRenderedAvg="),
                "the rendered-frame mean is a permanent field of the FACET_PASS_GPU line");
        assertTrue(report.contains("\" shadowRendered=\""),
                "the rendered-frame count is printed");
        assertTrue(report.contains("\" shadowReuse=\""),
                "the reuse-frame count is printed separately from the rendered distribution");
        assertTrue(report.contains("entry.getKey().equals(\"shadow\")"),
                "the single-frame shadow= point sample is suppressed when the window aggregate is present");
    }

    @Test
    void shadowRenderedAvgIsTheRenderedOnlyMean() {
        assertEquals(1_500L, org.soutalab.facet.vulkan.GpuPassTimingReport.shadowRenderedAvgUs(3_000_000L, 2L));
        assertEquals(0L, org.soutalab.facet.vulkan.GpuPassTimingReport.shadowRenderedAvgUs(0L, 0L),
                "a window with no rendered frame reports 0, not a reuse-mixed mean");
    }

    @Test
    void compositeDrawAndComputeSpansContributeToTheirOwnKeysAndStageTotal() {
        CompositePass composite = new CompositePass("composite", null,
                List.of(), List.of(), BarrierSpec.NONE, List.of());
        CompositePass composite1 = new CompositePass("composite1", null,
                List.of(), List.of(), BarrierSpec.NONE, List.of());
        ComputePass compositeCompute = new ComputePass("composite1_a", null,
                List.of(), List.of(), BarrierSpec.NONE, ComputeStage.COMPOSITE,
                new ComputeDispatch.Absolute(1, 1, 1));
        ComputePass deferredCompute = new ComputePass("deferred_a", null,
                List.of(), List.of(), BarrierSpec.NONE, ComputeStage.DEFERRED,
                new ComputeDispatch.Absolute(1, 1, 1));

        DeferredPass deferred1 = new DeferredPass("deferred1", null,
                List.of(), List.of(), BarrierSpec.NONE, List.of());
        GBufferPass gbuffersOpaque = new GBufferPass("gbuffers", List.of(),
                List.of(), List.of(), BarrierSpec.NONE, false);
        GBufferPass gbuffersTranslucent = new GBufferPass("gbuffers_translucent", List.of(),
                List.of(), List.of(), BarrierSpec.NONE, true);

        Map<String, Long> sums = new LinkedHashMap<>();
        PackFrameExecutor.mergeStageTiming(sums, PackFrameExecutor.timingLabel(composite), 10L);
        PackFrameExecutor.mergeStageTiming(sums, PackFrameExecutor.timingLabel(composite1), 30L);
        PackFrameExecutor.mergeStageTiming(sums, PackFrameExecutor.timingLabel(compositeCompute), 7L);
        PackFrameExecutor.mergeStageTiming(sums, PackFrameExecutor.timingLabel(deferredCompute), 5L);
        PackFrameExecutor.mergeStageTiming(sums, PackFrameExecutor.timingLabel(deferred1), 12L);
        PackFrameExecutor.mergeStageTiming(sums, PackFrameExecutor.timingLabel(gbuffersOpaque), 20L);
        PackFrameExecutor.mergeStageTiming(sums, PackFrameExecutor.timingLabel(gbuffersTranslucent), 15L);

        assertEquals(Map.of(
                "composite", 47L,
                "composite:composite", 10L,
                "composite:composite1", 30L,
                "composite:composite1_a", 7L,
                "deferred", 17L,
                "deferred:deferred_a", 5L,
                "deferred:deferred1", 12L,
                "gbuffers", 35L,
                "gbuffers:gbuffers", 20L,
                "gbuffers:gbuffers_translucent", 15L), sums);
    }

    private static ComputePass compute(String name, ComputeStage stage) {
        return new ComputePass(name, null, List.of(), List.of(), BarrierSpec.NONE,
                stage, new ComputeDispatch.Absolute(1, 1, 1));
    }

    @Test
    void timingLabelNamesEveryComputeStage() {
        assertEquals("setup", PackFrameExecutor.timingLabel(compute("setup_a", ComputeStage.SETUP)));
        assertEquals("begin", PackFrameExecutor.timingLabel(compute("begin_a", ComputeStage.BEGIN)));
        assertEquals("shadow", PackFrameExecutor.timingLabel(compute("shadow_a", ComputeStage.SHADOW)),
                "shadow compute folds into the shadow span the window judges");
        assertEquals("prepare", PackFrameExecutor.timingLabel(compute("prepare_a", ComputeStage.PREPARE)));
        assertEquals("deferred:deferred_a",
                PackFrameExecutor.timingLabel(compute("deferred_a", ComputeStage.DEFERRED)));
        assertEquals("composite:composite_a",
                PackFrameExecutor.timingLabel(compute("composite_a", ComputeStage.COMPOSITE)));
        assertEquals("final", PackFrameExecutor.timingLabel(compute("final_a", ComputeStage.FINAL)));
    }

    @Test
    void timingLabelNamesEveryNonComputePassKind() {
        assertEquals("shadow", PackFrameExecutor.timingLabel(
                new ShadowPass("shadow", List.of(), List.of(), List.of(), BarrierSpec.NONE)));
        assertEquals("begin", PackFrameExecutor.timingLabel(
                new BeginPass("begin", null, List.of(), List.of(), BarrierSpec.NONE)));
        assertEquals("shadowcomp", PackFrameExecutor.timingLabel(
                new ShadowCompositePass("shadowcomp", null, List.of(), List.of(), BarrierSpec.NONE)));
        assertEquals("hand", PackFrameExecutor.timingLabel(
                new HandPass("hand", List.of(), List.of(), BarrierSpec.NONE)));
        assertEquals("depthcopy", PackFrameExecutor.timingLabel(
                new DepthCopyPass("depthcopy", "colortex0", "depthtex0", BarrierSpec.NONE)));
        assertEquals("deferred:prepare", PackFrameExecutor.timingLabel(
                new PreparePass("prepare", null, List.of(), List.of(), BarrierSpec.NONE)),
                "prepare draw passes file under deferred, unlike prepare compute");
        assertEquals("final", PackFrameExecutor.timingLabel(
                new FinalPass("final", null, List.of(), BarrierSpec.NONE)));
    }

    @Test
    void mergeStageTimingAccumulatesAndOnlyPrefixedLabelsFeedAParent() {
        Map<String, Long> sums = new LinkedHashMap<>();
        PackFrameExecutor.mergeStageTiming(sums, "shadow", 100L);
        PackFrameExecutor.mergeStageTiming(sums, "shadow", 50L);
        PackFrameExecutor.mergeStageTiming(sums, "composite", 7L);
        PackFrameExecutor.mergeStageTiming(sums, "composited:x", 3L);
        PackFrameExecutor.mergeStageTiming(sums, "Composite:x", 2L);
        assertEquals(Map.of("shadow", 150L, "composite", 7L, "composited:x", 3L, "Composite:x", 2L), sums,
                "plain, parent-named, near-prefix, and differently-cased labels gain no parent total");
        PackFrameExecutor.mergeStageTiming(sums, "deferred:", 0L);
        assertEquals(0L, sums.get("deferred:"));
        assertEquals(0L, sums.get("deferred"), "a zero delta still creates the parent entry");
        PackFrameExecutor.mergeStageTiming(sums, "gbuffers:gbuffers", -5L);
        assertEquals(-5L, sums.get("gbuffers:gbuffers"));
        assertEquals(-5L, sums.get("gbuffers"), "merge itself does not clamp; the harvest filters deltas");
        assertThrows(NullPointerException.class,
                () -> PackFrameExecutor.mergeStageTiming(sums, null, 1L));
        assertThrows(NullPointerException.class,
                () -> PackFrameExecutor.mergeStageTiming(null, "shadow", 1L));
    }

    @Test
    void shadowRenderedAvgTruncatesToWholeMicroseconds() {
        assertEquals(0L, GpuPassTimingReport.shadowRenderedAvgUs(999L, 1L));
        assertEquals(1L, GpuPassTimingReport.shadowRenderedAvgUs(1_999L, 1L));
        assertEquals(333L, GpuPassTimingReport.shadowRenderedAvgUs(1_000_000L, 3L));
        assertEquals(0L, GpuPassTimingReport.shadowRenderedAvgUs(0L, 5L));
        assertEquals(0L, GpuPassTimingReport.shadowRenderedAvgUs(5_000_000L, -1L),
                "a non-positive rendered count reports 0, never a negative mean");
    }

    @Test
    void printIfDueStaysSilentOffCadenceAndWithNothingToPrint() {
        Map<String, Long> pack = Map.of("shadow", 1_000L);
        assertFalse(GpuPassTimingReport.printIfDue(1L, Map.of(), pack,
                0L, 0L, 0L, 0L, 0, 0L, 0L, 0L, "", 1_000L, 1L, 0L),
                "off the 200-frame cadence nothing prints, so the window must not reset");
        assertFalse(GpuPassTimingReport.printIfDue(199L, Map.of(), pack,
                0L, 0L, 0L, 0L, 0, 0L, 0L, 0L, "", 1_000L, 1L, 0L));
        assertFalse(GpuPassTimingReport.printIfDue(200L, Map.of(), Map.of(),
                0L, 0L, 0L, 0L, 0, 0L, 0L, 0L, "", 0L, 0L, 0L),
                "a due frame with no timings prints nothing");
        assertFalse(GpuPassTimingReport.printIfDue(0L, Map.of(), Map.of(),
                0L, 0L, 0L, 0L, 0, 0L, 0L, 0L, "", 0L, 0L, 0L));
    }

    @Test
    void timestampDeltaTicksBoundsTheHarvestConversion() {
        long mask = 0xFFFFL;
        assertEquals(-1L, FrameCoordinator.timestampDeltaTicks(10L, 20L, 0L),
                "no valid bits means no usable span");
        assertEquals(0L, FrameCoordinator.timestampDeltaTicks(10L, 10L, mask));
        assertEquals(10L, FrameCoordinator.timestampDeltaTicks(10L, 20L, mask));
        assertEquals(20L, FrameCoordinator.timestampDeltaTicks(0xFFF6L, 10L, mask),
                "a wrapped counter still yields the small positive delta");
        assertEquals(0x7FFFL, FrameCoordinator.timestampDeltaTicks(0L, 0x7FFFL, mask));
        assertEquals(-1L, FrameCoordinator.timestampDeltaTicks(0L, 0x8000L, mask),
                "half the counter range is ambiguous and rejected");
        assertEquals(-1L, FrameCoordinator.timestampDeltaTicks(20L, 10L, mask),
                "an end before its start is rejected, not harvested as a huge span");
    }

    @Test
    void stageQueryCapacityLeavesTheNeverWrittenTail() {
        assertEquals(128, PackFrameExecutor.MAX_STAGE_QUERIES,
                "writeTimestamp stops one short of this capacity, which is why the harvest reads a prefix");
    }
}
