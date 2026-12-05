package org.soutalab.facet.core.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.PackExecutionPlan.BarrierSpec;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass;
import org.soutalab.facet.core.shader.PackExecutionPlan.RenderTargetSpec;

/**
 * The load-time RenderGraph optimizer (q-facet-v040-0195, stage 1): lifetime
 * derivation, dead-target pruning restricted to names outside the executor's fixed
 * vocabulary, and barrier elimination only where no declared target hazard crosses
 * the edge.
 */
class PackPlanOptimizerTest {

    private static final BarrierSpec BARRIER = new BarrierSpec(1L, 2L, 4L, 8L);

    private static RenderTargetSpec target(String name) {
        return new RenderTargetSpec(name, RenderTargetSpec.Kind.COLOR_TEXTURE, 0, 1.0f,
                false, new float[4]);
    }

    private static OrderedPass deferred(String name, List<String> inputs, List<String> outputs,
            BarrierSpec barrier) {
        return new OrderedPass.DeferredPass(name, null, inputs, outputs, barrier);
    }

    private static OrderedPass composite(String name, List<String> inputs, List<String> outputs,
            BarrierSpec barrier) {
        return new OrderedPass.CompositePass(name, null, inputs, outputs, barrier, false);
    }

    private static OrderedPass compute(String name, List<String> inputs, List<String> outputs) {
        return new OrderedPass.ComputePass(name, null, inputs, outputs, BARRIER,
                OrderedPass.ComputeStage.DEFERRED, new OrderedPass.ComputeDispatch.Absolute(1, 1, 1));
    }

    @Test
    void lifetimesTrackFirstAndLastReadAndWrite() {
        List<OrderedPass> passes = List.of(
                deferred("deferred", List.of("colortex0"), List.of("colortex1"), BARRIER),
                composite("composite", List.of("colortex1"), List.of("colortex0"), BARRIER),
                composite("composite2", List.of("colortex1"), List.of("colortex0"), BARRIER));

        PackPlanOptimizer.Result result = PackPlanOptimizer.optimize(
                List.of(target("colortex0"), target("colortex1")), passes);

        PackPlanOptimizer.TargetLifetime color1 = result.lifetimes().get("colortex1");
        assertEquals(0, color1.firstWrite());
        assertEquals(0, color1.lastWrite());
        assertEquals(1, color1.firstRead());
        assertEquals(2, color1.lastRead());
        PackPlanOptimizer.TargetLifetime color0 = result.lifetimes().get("colortex0");
        assertEquals(1, color0.firstWrite());
        assertEquals(2, color0.lastWrite());
        assertEquals(0, color0.firstRead());
        assertEquals(0, color0.lastRead());
        assertTrue(result.prunedTargetNames().isEmpty());
    }

    @Test
    void deadCustomTargetIsPrunedButExecutorVocabularyIsKept() {
        List<OrderedPass> passes = List.of(
                deferred("deferred", List.of("colortex0"), List.of("colortex0"), BARRIER));

        PackPlanOptimizer.Result result = PackPlanOptimizer.optimize(List.of(
                target("colortex0"),
                target("colortex7"),
                target("myUnusedBuffer")), passes);

        assertEquals(List.of("myUnusedBuffer"), result.prunedTargetNames());
        assertEquals(List.of("colortex0", "colortex7"),
                result.renderTargets().stream().map(RenderTargetSpec::name).toList());
    }

    @Test
    void barrierFallsWhenNoHazardCrossesTheEdge() {
        List<OrderedPass> passes = List.of(
                deferred("deferred", List.of("colortex0"), List.of("colortex1"), BARRIER),
                // Reads and writes only targets no earlier pass touched.
                composite("independent", List.of("colortex5"), List.of("colortex6"), BARRIER));

        PackPlanOptimizer.Result result = PackPlanOptimizer.optimize(
                List.of(target("colortex0"), target("colortex1"), target("colortex5"),
                        target("colortex6")),
                passes);

        assertEquals(List.of("independent"), result.eliminatedBarrierPassNames());
        assertEquals(BARRIER, result.passes().get(0).barrier());
        assertEquals(BarrierSpec.NONE, result.passes().get(1).barrier());
    }

    @Test
    void barrierStaysForReadAfterWriteHazard() {
        List<OrderedPass> passes = List.of(
                deferred("deferred", List.of("colortex0"), List.of("colortex1"), BARRIER),
                composite("reader", List.of("colortex1"), List.of("colortex2"), BARRIER));

        PackPlanOptimizer.Result result = PackPlanOptimizer.optimize(
                List.of(target("colortex0"), target("colortex1"), target("colortex2")), passes);

        assertTrue(result.eliminatedBarrierPassNames().isEmpty());
        assertEquals(BARRIER, result.passes().get(1).barrier());
    }

    @Test
    void barrierStaysForWriteAfterReadHazard() {
        List<OrderedPass> passes = List.of(
                deferred("reader", List.of("colortex3"), List.of("colortex1"), BARRIER),
                composite("writer", List.of("colortex0"), List.of("colortex3"), BARRIER));

        PackPlanOptimizer.Result result = PackPlanOptimizer.optimize(
                List.of(target("colortex0"), target("colortex1"), target("colortex3")), passes);

        assertTrue(result.eliminatedBarrierPassNames().isEmpty());
        assertEquals(BARRIER, result.passes().get(1).barrier());
    }

    @Test
    void barrierStaysWhileAComputeEdgeIsPending() {
        List<OrderedPass> passes = List.of(
                compute("setupish", List.of(), List.of("colortex4")),
                // No target hazard of its own, but the compute pass ahead of it may
                // have written SSBO state this pass samples: its barrier is the edge
                // that orders the compute work, so it is kept.
                deferred("afterCompute", List.of("colortex5"), List.of("colortex6"), BARRIER),
                // The kept barrier above consumed the compute edge, so elimination
                // resumes for a later hazard-free pass.
                composite("independent", List.of("colortex7"), List.of("colortex8"), BARRIER));

        PackPlanOptimizer.Result result = PackPlanOptimizer.optimize(
                List.of(target("colortex4"), target("colortex5"), target("colortex6"),
                        target("colortex7"), target("colortex8")),
                passes);

        assertEquals(List.of("independent"), result.eliminatedBarrierPassNames());
        assertEquals(BARRIER, result.passes().get(1).barrier());
        assertEquals(BarrierSpec.NONE, result.passes().get(2).barrier());
    }

    @Test
    void terrainPassesAreNeverBarrierEliminated() {
        OrderedPass gbuffer = new OrderedPass.GBufferPass("gbuffers", List.of(),
                List.of("colortex5"), List.of("colortex6"), BARRIER, false);
        List<OrderedPass> passes = List.of(
                deferred("deferred", List.of("colortex0"), List.of("colortex1"), BARRIER),
                gbuffer);

        PackPlanOptimizer.Result result = PackPlanOptimizer.optimize(
                List.of(target("colortex0"), target("colortex1"), target("colortex5"),
                        target("colortex6")),
                passes);

        assertTrue(result.eliminatedBarrierPassNames().isEmpty());
        assertEquals(BARRIER, result.passes().get(1).barrier());
        assertTrue(result.lifetimes().get("colortex6").referenced());
    }
}
