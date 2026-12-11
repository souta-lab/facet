package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.soutalab.facet.core.frame.CameraPose;

/**
 * q-facet-v040-0705: the opaque emission plan must stay equivalent to the
 * per-pass emit walk it replaces. The equivalence rests on four seats, and
 * each is pinned here so a later edit cannot silently drop one:
 * (1) the plans are armed at cache build time (prepareOpaquePlans is called
 * from the rebuild block) and each layer's plan is built lazily on that
 * layer's first pass against the cache (q-facet-v040-0712) - the build
 * inputs are the cache contents plus the pass pose, which the cache key
 * pins to the build-time values, so the lazy plan is the build-time plan,
 * (2) the shadow keep mask used by the plan comes from the build pose - the
 * cache key pins the pose for every emit on the cache, (3) the one
 * emit-time input outside the cache key, faceBucketCulling, is recorded
 * per layer with its plan and a mismatch falls back to the walk, and
 * (4) the watched-section census is replayed from the plan records at emit
 * time in walk order (axis commands, then the entry's general command).
 * q-facet-v040-0712 adds two more pins: (5) the plan buffers and per-entry
 * tables are capacity buffers reused across rebuilds (no shared scratch,
 * no per-rebuild copy), and (6) plan uses and flag-mismatch fallbacks are
 * counted on the FACET_TDS_COUNTS line, so a plan that never lands is
 * visible in a leg. prodwave30 (q-facet-v040-0834) changes the hand-off
 * only: the plan array itself is passed to the sink instead of being
 * copied into the shared packed buffer first - the sink's read is
 * synchronous and non-retaining, the same contract the packed buffer
 * already relies on, so the issued command stream is unchanged.
 * <p>
 * Execution half (issue #451): the shadow keep mask the plan derives from
 * the build pose, and the axis-run evaluation that mask drives, are executed
 * directly across cardinal and diagonal poses. The plan-wiring pins remain
 * structural: arming/lazy-build/fallback seats inside the draw stage are
 * device-bound code shape, documented here per AGENTS.md.
 */
class OpaqueEmissionPlanContractTest {

    private static String source() throws IOException {
        Path p = Path.of("src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainDrawStage.java");
        if (!Files.exists(p)) {
            p = Path.of("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainDrawStage.java");
        }
        return Files.readString(p);
    }

    @Test
    void plansAreArmedAtCacheBuildAndBuiltLazilyPerLayer() throws IOException {
        String s = source();
        assertTrue(s.contains("prepareOpaquePlans(translucentOnly);"),
                "cache rebuild must arm the opaque plans");
        assertTrue(s.contains("private void prepareOpaquePlans(boolean translucentOnly)"),
                "plan arming must exist");
        assertTrue(s.contains("private void buildOpaquePlanLayer(int li, CameraPose pose,"
                + " boolean shadowPass)"), "per-layer plan builder must exist");
        assertTrue(s.contains("if (!opaquePlanBuilt[layer]) {"),
                "pass must check whether its layer's plan is built");
        assertTrue(s.contains("buildOpaquePlanLayer(layer, pose, shadowPass);"),
                "pass must build its layer's plan on first use");
    }

    @Test
    void shadowKeepMaskComesFromBuildPose() throws IOException {
        String s = source();
        int build = s.indexOf("private void buildOpaquePlanLayer");
        int emit = s.indexOf("private int planEmit");
        String body = s.substring(build, emit);
        assertTrue(body.contains("ShadowCullGpuParams.faceKeepMask(pose)"),
                "plan build must derive the shadow keep mask from the build pose");
        assertTrue(body.contains("shadowPass ? shadowFaceKeepMask : cacheVisMask[i]"),
                "plan build must use the build-time vis masks");
    }

    @Test
    void faceBucketFlagMismatchFallsBackToWalk() throws IOException {
        String s = source();
        assertTrue(s.contains("if (!translucent && opaquePlanValid) {"),
                "plan use must be gated on plan validity");
        assertTrue(s.contains("useOpaquePlan = faceBucketCulling == opaquePlanFaceBucketCulling[layer];"),
                "plan use must be gated on the flag recorded with that layer's plan");
    }

    @Test
    void planBuffersAreCapacityReused() throws IOException {
        String s = source();
        assertTrue(!s.contains("opaquePlanScratch"),
                "the shared plan scratch and its per-rebuild copy must stay gone");
        int build = s.indexOf("private void buildOpaquePlanLayer");
        int emit = s.indexOf("private int planEmit");
        String body = s.substring(build, emit);
        assertTrue(body.contains("axisStart.length < emissionCount + 1"),
                "the axis-start table must be a grow-only capacity buffer");
        assertTrue(body.contains("general.length < emissionCount"),
                "the general-index table must be a grow-only capacity buffer");
        String emitBody = s.substring(emit, s.indexOf("return index + 1;", emit));
        assertTrue(emitBody.contains("opaquePlan[layer]"),
                "plan commands must be written into the layer's own capacity buffer");
    }

    @Test
    void planUseAndFallbackAreCounted() throws IOException {
        String s = source();
        assertTrue(s.contains("tdsPlanUses++;"), "plan uses must be counted");
        assertTrue(s.contains("tdsPlanFallbacks++;"),
                "flag-mismatch fallbacks must be counted");
        assertTrue(s.contains("\" planUses=\" + tdsPlanUses")
                        && s.contains("\" planFallbacks=\" + tdsPlanFallbacks"),
                "the FACET_TDS_COUNTS line must print both counters");
    }

    @Test
    void censusIsReplayedFromPlanInWalkOrder() throws IOException {
        String s = source();
        int use = s.indexOf("int planCommands = opaquePlanCommands[layer];");
        int walk = s.indexOf("} else {", use);
        String body = s.substring(use, walk);
        assertTrue(body.contains("drawPacked = opaquePlan[layer];"),
                "plan path must hand the plan array straight to the sink");
        assertTrue(!body.contains("System.arraycopy(opaquePlan[layer]"),
                "plan path must not copy the plan into the packed stream");
        assertTrue(body.contains("opaquePlanEntryAxisStart[layer]"),
                "census replay must walk the per-entry axis ranges");
        assertTrue(body.contains("opaquePlanEntryGeneral[layer]"),
                "census replay must include each entry's general command");
        assertTrue(body.indexOf("noteIssuedCommand") >= 0
                        && body.indexOf("noteIssuedCommand") < body.indexOf("int g = generalIdx[e];"),
                "axis census notes must precede the general note, as in the walk");
    }

    @Test
    void shadowKeepMaskExecutesAcrossPoses() {
        // Yaw 0: dirZ > 0, so only bit 5 is kept.
        assertEquals(32, ShadowCullGpuParams.faceKeepMask(new CameraPose(0, 0, 0, 0.0f, 0.0f)));
        // Yaw 180: dirZ < 0, so only bit 4 is kept.
        assertEquals(16, ShadowCullGpuParams.faceKeepMask(new CameraPose(0, 0, 0, 180.0f, 0.0f)));
        // Yaw 90: dirX = -sin(90) < 0 keeps +X-opposing bit 0; dirZ is exactly zero at the cardinal.
        assertEquals(1, ShadowCullGpuParams.faceKeepMask(new CameraPose(0, 0, 0, 90.0f, 0.0f)));
        // Yaw -90 keeps bit 1 only.
        assertEquals(2, ShadowCullGpuParams.faceKeepMask(new CameraPose(0, 0, 0, -90.0f, 0.0f)));
        // Pitch 90 looks straight down (dirY < 0, bit 2); horizontal components vanish.
        assertEquals(4, ShadowCullGpuParams.faceKeepMask(new CameraPose(0, 0, 0, 0.0f, 90.0f)));
        // Pitch -90 looks straight up (bit 3).
        assertEquals(8, ShadowCullGpuParams.faceKeepMask(new CameraPose(0, 0, 0, 0.0f, -90.0f)));
        // A diagonal pose keeps exactly one face per axis.
        int diagonal = ShadowCullGpuParams.faceKeepMask(new CameraPose(0, 0, 0, 45.0f, 30.0f));
        assertEquals(3, Integer.bitCount(diagonal));
        // Wrap-around poses agree with their canonical equivalents.
        assertEquals(ShadowCullGpuParams.faceKeepMask(new CameraPose(0, 0, 0, 45.0f, 30.0f)),
                ShadowCullGpuParams.faceKeepMask(new CameraPose(0, 0, 0, 405.0f, 390.0f)));
    }

    @Test
    void axisRunsFollowTheKeepMaskInSlabOrder() {
        int[] counts = {2, 3, 0, 4, 5, 6};
        // Keep faces 0,1 and 4: two runs, cursor advancing past dropped faces.
        var runs = ShadowCullGpuParams.evaluateFaceRuns(0b010011, counts, 100);
        assertEquals(2, runs.size());
        assertEquals(100, runs.get(0).firstQuad());
        assertEquals(5, runs.get(0).quadCount());
        assertEquals(109, runs.get(1).firstQuad());
        assertEquals(5, runs.get(1).quadCount());
        // Keep nothing: no runs. Keep everything: one merged run over all quads.
        assertTrue(ShadowCullGpuParams.evaluateFaceRuns(0, counts, 0).isEmpty());
        var all = ShadowCullGpuParams.evaluateFaceRuns(0b111111, counts, 7);
        assertEquals(1, all.size());
        assertEquals(7, all.get(0).firstQuad());
        assertEquals(20, all.get(0).quadCount());
    }
}
