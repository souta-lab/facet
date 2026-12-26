package org.soutalab.facet.vulkan.terrain.lane1;

import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.BlockEntitySink;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.frame.VulkanCommandStream;
import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.core.geometry.SectionDesc;
import org.soutalab.facet.core.shader.PackTerrainDriver;
import org.soutalab.facet.core.shader.TerrainPassKind;
import org.soutalab.facet.core.shader.TerrainStageProgram;

import java.util.Arrays;

/**
 * The Lane 1 draw stage: facet's {@link PackTerrainDriver} (design V040-FINAL-PLAN section 2.3,
 * interface 1). The two {@code prepare*} calls install the frame's views in the {@link
 * TerrainWorld}; {@link #recordTerrainPass} brackets the pass in dynamic rendering, binds the
 * program, and emits the pass's draws - one indirect draw per (visible section, layer) run, six
 * vertices per quad, vertex-pulled from the shared resident slab (the main and shadow stages read
 * the same geometry; falsification condition K1's vertex-pulling MDI shape).
 * <p>
 * The CPU path emits packed commands through {@link DrawSink}. The main-view GPU path
 * delegates the prebuilt command regions to {@link IndirectDrawSink}.
 */
public final class TerrainDrawStage implements PackTerrainDriver {

    /**
     * Receives commandCount records starting at record {@code offset} of the packed
     * array, each record containing indexCount, firstQuad, slot and stream.
     */
    @FunctionalInterface
    public interface DrawSink {
        void draw(VulkanCommandStream stream, TerrainPassKind kind, int[] packed,
                  int offset, int commandCount);
    }

    @FunctionalInterface
    public interface IndirectDrawSink {
        /**
         * Single source of truth for whether this sink can execute indirect draws (R-242 / DS PATHS 15).
         * When {@code false}, {@link TerrainDrawStage} falls back to CPU emission instead of invoking
         * an indirect sink that would early-return and drop terrain silently.
         */
        default boolean canDrawIndirect() {
            return true;
        }

        void drawPass(VulkanCommandStream stream, TerrainPassKind kind, int layer);

        /**
         * P1-1: per-stream (axis + general) indirect draw dispatch carrying the
         * caller's pack program pair so pack ON terrain uses GPU culling and
         * {@code vkCmdDrawIndexedIndirectCount} instead of falling back to CPU loops.
         */
        default void drawPass(VulkanCommandStream stream, TerrainPassKind kind, int layer,
                              TerrainStageProgram program) {
            if (program != null) {
                stream.bindTerrainProgram(program);
            }
            drawPass(stream, kind, layer);
        }
    }

    private final TerrainWorld world;
    private final DrawSink drawSink;
    private final SectionVisibilityGraph visibilityGraph = new SectionVisibilityGraph();
    private long lastDrawnQuads;
    private int lastVisibleSections;

    // q-facet-v040-0571 discriminator: LEG560 showed terrainRecord P50 climbing
    // 1.4 -> 2.9 ms across the steady windows, fully accounted for by the
    // tdsCacheBuild / tdsEmit / tdsSinkDraw trio, but the PASS_SPLIT line carries
    // no per-window counts, so a growing resident/visible set (accumulation)
    // could not be separated from a denser scene along the flight path. These
    // accumulators sample the three set sizes every recordTerrainDrawsInScope
    // call and print their window means/maxima beside the split, gated on the
    // same passSplit switch, so the next leg can read the trend directly.
    private long tdsCountCalls;
    private long tdsCandidateSum;
    private int tdsCandidateMax;
    private long tdsVisibleSum;
    private long tdsCommandSum;
    private long tdsQuadSum;
    private long tdsRebuilds;
    private long tdsHysteresisHits;
    private long tdsHysteresisMisses;
    // prodscan11 #10 (q-facet-v040-0712): opaque passes that copied a plan
    // vs opaque passes that fell back to the walk on a faceBucketCulling
    // mismatch, windowed with the other tds counters. Without these a plan
    // invalidated by the flag every frame is pure dead weight and no leg
    // can see it.
    private long tdsPlanUses;
    private long tdsPlanFallbacks;
    private static final int TDS_COUNT_WINDOW_CALLS = 600;

    // The visible set and its layer ranges, computed once per (view, store generation):
    // the three main-layer passes of a frame share one frustum and one residency, and the
    // first version of this stage re-ran the full cull + a cloning range lookup for every
    // section on every layer (2,902 sections x 3 layers per frame at Gate G1).
    private FrustumPlanes cachedFrustum;
    private CameraPose cachedPose;
    private boolean cachedShadow;
    private boolean cachedTranslucentOnly;
    private long cachedGeneration = -1L;
    private float cachedShadowDistance;
    private float cachedShadowGate = -1.0f;

    // The shadow distance gate (issue #442): the pack's shadowDistanceRenderMul
    // resolved against the frame's base shadow distance, installed by the pack
    // executor after each prepareShadowView. Negative = off (the undeclared
    // state: no distance culling at all). prepareShadowView resets it, so a
    // frame that prepares a shadow view without the executor's install - the
    // built-in path - never inherits a stale gate.
    private float shadowGateDistance = -1.0f;
    // The unified shadow culling reads more than the shadow view: the culling
    // parameter itself, and (for the safe-zone radius and the view sweep) the
    // main view. All three join the cache key for shadow passes.
    private org.soutalab.facet.core.shader.ShadowCulling cachedCulling;
    private FrustumPlanes cachedMainFrustum;
    private CameraPose cachedMainPose;

    private SectionDesc[] cacheDescs = new SectionDesc[0];
    private TerrainSectionStore.LayerRange[][] cacheRanges = new TerrainSectionStore.LayerRange[0][];
    private int[][] cacheFaceCounts = new int[0][];
    private float[][] cacheCentroids = new float[0][];
    private boolean[] cacheCoplanar = new boolean[0];
    private int[] cacheSlots = new int[0];
    private int cacheCount;
    // Step 6 two-tier cull memo (H4): one build's region verdicts, kept in a
    // stage-owned primitive table instead of a per-build boxed map - keys in encounter
    // order, one verdict bit per entry, and a per-entry epoch stamped with the build
    // generation so a new build invalidates the table with no clearing pass. The head
    // cache holds the most recent (key, verdict): under LOGICAL_REGIONS a region's
    // sections are consecutive in the candidate order, so most lookups end at the
    // head comparison. The arrays grow geometrically and are reused across builds -
    // the steady state allocates nothing.
    private long[] regionVerdictKeys = new long[0];
    private long[] regionVerdictBits = new long[0];
    private int[] regionVerdictEpoch = new int[0];
    private int regionVerdictCount;
    private int regionBuildEpoch;
    private long regionHeadKey;
    private byte regionHeadVerdict;
    private boolean regionHeadValid;
    // Per-layer emission lists (prodscan6, q-facet-v040-0694 candidates 2+3): for the
    // SOLID and CUTOUT layers, the cache indices - in emission visit order (the opaque
    // front-to-back order when valid, cache order otherwise) - of the sections whose
    // range for that layer carries at least one quad. An opaque pass walks only its
    // layer's list instead of the whole cache: a section with an empty range for the
    // layer emitted nothing and advanced neither command cursor, so the packed
    // command stream is byte-identical. Indexed by layer (SOLID/CUTOUT only); the
    // translucent pass keeps its own sort order and never reads these.
    private int[][] cacheLayerEmission = new int[2][];
    private int[] cacheLayerEmissionCount = new int[2];
    // Per-section face-culling visibility mask, computed once at cache build time
    // (prodscan6): the mask is a pure function of (pose, section coords) and the pose
    // is part of the cache key, so the build-time value equals the per-pass
    // recomputation it replaces, bit for bit.
    private byte[] cacheVisMask = new byte[0];
    // Opaque emission plans (q-facet-v040-0705): the opaque version of the
    // translucent in-section plans. Each layer's opaque emit walk is run once
    // into packed-command form (four ints per command, the layout emit()
    // writes), already in final stream order - axis commands in emission
    // order first, then the general commands in emission order, exactly the
    // stream the old walk plus its compaction produced. An opaque pass then
    // hands its layer's plan array straight to the sink instead of walking
    // (the sink's synchronous, non-retaining read is the same contract the
    // shared packed buffer already relies on). The
    // walk itself is lazy per layer (q-facet-v040-0712): a cache build only
    // arms the plans, and a layer's walk runs on the first opaque pass that
    // emits that layer against the cache, so a frame that draws one layer
    // never pays the other layer's walk. Equivalence rests on the cache key:
    // pose, shadow-ness, generation, gate, culling and shadow distance are
    // all keyed, so any emit on this cache sees the build-time pose (the
    // per-section masks and the shadow keep mask are pure functions of it),
    // the build-time ranges and face counts (generation-keyed), and the
    // build-time emission order - the lazily built plan is therefore the
    // build-time plan, word for word. The one emit-time input outside the
    // key, the faceBucketCulling flag, is recorded per layer with its plan
    // (the value in force when that layer was built); a mismatch at emit
    // time falls back to the walk. The FACET_TDS_COUNTS line counts plan
    // uses and fallbacks (q-facet-v040-0712, prodscan11 #10), so a plan that
    // never lands is visible in a leg instead of being silent dead weight.
    // Per layer: plan commands, their quad total, and per emission entry the
    // axis command range (sentinel-terminated starts) plus the plan index of
    // the entry's general command (-1 for none), so the watched-section
    // census can be replayed at emit time in the walk's exact order. The
    // plan arrays and the per-entry tables are capacity buffers, kept per
    // layer (and per cache slot) and only ever grown, so a rebuild writes
    // into the existing arrays and allocates nothing in the steady state.
    private int[][] opaquePlan = new int[2][];
    private int[] opaquePlanCommands = new int[2];
    private long[] opaquePlanQuads = new long[2];
    private int[][] opaquePlanEntryAxisStart = new int[2][];
    private int[][] opaquePlanEntryGeneral = new int[2][];
    private boolean opaquePlanValid;
    private boolean[] opaquePlanBuilt = new boolean[2];
    private boolean[] opaquePlanFaceBucketCulling = new boolean[2];
    // comp-tds: set by a cache rebuild whose derived structures (masks,
    // emission lists, plans) were proven identical to the previous build's
    // (see the reuseDerived seat in the rebuild block); consumed by
    // prepareOpaquePlans in the same rebuild, then cleared. Transient - it
    // describes one build, not a cache, so it is not part of the slot state.
    private boolean opaquePlanReuseOk;
    private int[] packed = new int[0];
    // Front-to-back emission order for main opaque passes (MAIN_SOLID / MAIN_CUTOUT) on
    // the CPU visible-set path (default on integrated GPUs where GPU cull/Hi-Z is off):
    // sorting visible sections by ascending squared distance from the camera maximizes
    // Early-Z rejection for heavy shader-pack gbuffer fragment shaders.
    private int[] opaqueOrder = new int[0];
    private int[] opaqueOrderScratch = new int[0];
    private double[] opaqueDistances = new double[0];
    private double[] opaqueDistanceScratch = new double[0];
    private boolean opaqueOrderValid;
    private double opaqueSortOriginX;
    private double opaqueSortOriginY;
    private double opaqueSortOriginZ;
    /** Reusable scratch for {@link TerrainCullStage#shadowPlaneSweep} (prodscan18, zero per-build alloc). */
    private final double[] shadowPlaneSweepScratch =
            new double[TerrainCullStage.SHADOW_SWEEP_TABLE_LENGTH];

    // Translucent emission order (issue #429 section 3, BH-02): the cache indices of the
    // visible sections that carry translucent quads, sorted back-to-front - descending
    // squared distance from the sort origin to the section centre. The lineage mechanism
    // (the retired common/ TranslucentSorter) sorted quads within one section into a
    // rewritten index buffer; this lane has no index buffer (vertex pulling), so the
    // order lives in the CPU emission itself, which is this architecture's order-bearing
    // surface: the sink stages the packed commands into the frame's indirect buffer, so
    // a split command costs a buffer entry, not an extra draw call. Within a section,
    // a section carrying two or more translucent quads gets an emission plan (below):
    // its quads - axis and general in one sequence - sorted back-to-front by the squared
    // distance from the same sort origin to each quad's centroid (retained by the store
    // at upload), then merged into runs of slab-consecutive quads, one packed command
    // per run. A section with a single translucent quad, or without retained centroids,
    // keeps the two range commands it has always emitted. A section whose translucent
    // quads all lie on one plane (the store's coplanar flag - a flat water surface is
    // the common case) also keeps its range commands: within one plane the draw order
    // cannot change the blended result, so the plan would only split commands.
    // The plans are rebuilt exactly when the section order is, never per frame. The
    // order itself is rebuilt only when (a) the camera has moved at least one block
    // from the sort origin, (b) the store's translucent generation moved (an upload or
    // removal touched a section carrying translucent quads), or (c) the visible
    // cache's translucent fingerprint changed. W2 decoupled the re-sort from the
    // visible-cache stamp: under flight the pose changes every frame, the cache
    // rebuilds with it, and the old stamp coupling forced a full re-sort plus plan
    // rebuild on every one of those frames. The sort origin only advances once the
    // camera has moved at least one block from it (the lineage hysteresis): a rebuild
    // re-measures against the SAME origin, so near-tie sections cannot swap order
    // frame to frame while the camera drifts sub-block.
    //
    // The order, its plans and its sort origin are held PER PASS - one state for the main
    // camera, one for the shadow camera ({@link TranslucentOrder}). A pack that declares
    // shadow water draws MAIN_TRANSLUCENT and SHADOW_TRANSLUCENT in the same frame, and the
    // two sort from cameras that are blocks apart: one shared origin would make every pass
    // look 'moved' to the other, so the hysteresis would never engage (both passes would
    // rebuild their order and every in-section plan on every frame) and a main-pass section
    // could be re-ordered on a sub-block drift. The visible cache stays single (one pass's
    // set at a time, keyed on the pass), so the per-pass state carries its own copy of the
    // cache fingerprint it was built against.
    private static final class TranslucentOrder {
        // The cache indices of the visible sections that carry translucent quads, sorted
        // back-to-front, and the squared distances they were sorted by.
        int[] order = new int[0];
        int[] orderScratch = new int[0];
        double[] distances = new double[0];
        double[] distanceScratch = new double[0];
        int count;
        // The in-section emission plans, in packed-command form (four ints per command, the
        // same layout emit() writes), indexed per translucent entry: entry e's plan occupies
        // plan[planStart[e] * 4, +planCount[e] * 4) and covers planQuads[e] quads. An entry
        // with plan count 0 has no plan and emits its layer ranges directly. Plan commands
        // already carry the section's slot: slots are a property of the visible cache the
        // plans were built against, and the plans die with that cache.
        int[] plan = new int[0];
        int planCommandTotal;
        int[] planStart = new int[0];
        int[] planCount = new int[0];
        long[] planQuads = new long[0];
        // Scratch for the in-section (per-quad) sort, grown to the largest section seen.
        int[] quadOrder = new int[0];
        int[] quadOrderScratch = new int[0];
        double[] quadDistances = new double[0];
        double[] quadDistanceScratch = new double[0];
        // The fingerprint and store generation this pass's order was built against.
        int sortedVisibleCount = -1;
        long sortedVisibleHash;
        long sortedTranslucentGeneration = -1L;
        double originX;
        double originY;
        double originZ;
        boolean originSet;
        // Cached emitted packed command array for this translucent order (Wave 4A/4B).
        int[] cachedPacked = new int[0];
        int cachedCommandCount;
        long cachedQuads;
        boolean cachedPackedValid;
        long cachedPackedEpoch;
        // Meshelium TranslucentPrefix content-equality dedupe: snapshot of the previous
        // section order and packed in-section plan runs so a movement-triggered re-sort that
        // yields the exact same draw permutation keeps cachedPackedValid & cachedPackedEpoch.
        int[] prevOrder = new int[0];
        int[] prevPlan = new int[0];
        long packedReuseOnEqualOrder;
        // Per-section translucent quad-sort plan cache (flat slot-indexed array, zero boxing).
        // Each entry carries its own translucentGeneration stamp for O(1) invalidation and
        // reuses the exact packed runs while the camera stays within the exact safe radius.
        CachedSectionPlan[] sectionPlanCache = new CachedSectionPlan[0];
        long sectionPlanCacheHits;
        // Instrument: how many times this pass rebuilt its order (one re-sort plus one plan
        // rebuild), read by the contract tests and useful in a leg's census.
        long rebuilds;
    }

    private static final class CachedSectionPlan {
        long generation = -1L;
        double originX;
        double originY;
        double originZ;
        double safeRadiusSq;
        int quadCount;
        int axisBase;
        int generalBase;
        int[] packedRuns;
        /** Valid words in {@link #packedRuns}; the array itself is high-water grown. */
        int packedRunWords;
    }

    private final TranslucentOrder mainTranslucent = new TranslucentOrder();
    private final TranslucentOrder shadowTranslucent = new TranslucentOrder();

    long mainTranslucentPackedEpoch() {
        return mainTranslucent.cachedPackedValid ? mainTranslucent.cachedPackedEpoch : 0L;
    }

    /**
     * The epoch of {@code packed} when it is this stage's cached main translucent array, or 0.
     * The sink reuses staged commands by epoch, and the shader-pack path hands the same sink
     * its own arrays, whose content this stage's epoch says nothing about: with a pack active
     * the epoch stands still while those commands change every frame.
     */
    long mainTranslucentPackedEpoch(int[] packed) {
        return packed == mainTranslucent.cachedPacked ? mainTranslucentPackedEpoch() : 0L;
    }
    // The translucent fingerprint of the current visible cache: how many visible
    // sections carry translucent quads, and a hash of their (cache index, descriptor
    // slot) sequence in cache order. The order array indexes the cache, so skipping a
    // re-sort is sound exactly while this fingerprint stands: any change to a
    // translucent section's cache position or identity changes it, while churn among
    // opaque sections after the last translucent one leaves it untouched. This is the
    // cache's value for the pass that last rebuilt it; each pass's state keeps the copy
    // it was built against.
    private int translucentVisibleCount;
    private long translucentVisibleHash;

    // D-2 (q-facet-v040-0529): the visible cache above is ONE slot, but a frame
    // alternates between at least two full keys - the main view's set and the
    // shadow view's set (different frustum/pose/gate/culling), plus the
    // translucent-only variant of each when GPU indirect handles the opaque
    // passes. With one slot, the first pass of each view rebuilt the whole set
    // (full store scan + opaque front-to-back order) every frame even with a
    // static camera. The cache state now lives in four slots keyed by
    // (shadow, translucentOnly); selecting a slot swaps the field set above
    // (array references only, no copying), and each slot keeps the full key
    // validation it had as the single slot, so a slot hit is exactly the old
    // single-slot hit for that key and a stale slot rebuilds exactly as
    // before. The translucent order states stay per pass (main/shadow): they
    // key on the translucent fingerprint (count + hash over cache indices and
    // slots), and a restored slot reproduces the identical cache contents the
    // fingerprint was built against, so a fingerprint match still proves the
    // order and its plans index the restored cache correctly.
    private static final class VisibleCacheSlot {
        FrustumPlanes cachedFrustum;
        CameraPose cachedPose;
        boolean cachedShadow;
        boolean cachedTranslucentOnly;
        long cachedGeneration = -1L;
        float cachedShadowDistance;
        float cachedShadowGate = -1.0f;
        org.soutalab.facet.core.shader.ShadowCulling cachedCulling;
        FrustumPlanes cachedMainFrustum;
        CameraPose cachedMainPose;
        SectionDesc[] cacheDescs = new SectionDesc[0];
        TerrainSectionStore.LayerRange[][] cacheRanges = new TerrainSectionStore.LayerRange[0][];
        int[][] cacheFaceCounts = new int[0][];
        float[][] cacheCentroids = new float[0][];
        boolean[] cacheCoplanar = new boolean[0];
        int[] cacheSlots = new int[0];
        int cacheCount;
        int[][] cacheLayerEmission = new int[2][];
        int[] cacheLayerEmissionCount = new int[2];
        byte[] cacheVisMask = new byte[0];
        int[][] opaquePlan = new int[2][];
        int[] opaquePlanCommands = new int[2];
        long[] opaquePlanQuads = new long[2];
        int[][] opaquePlanEntryAxisStart = new int[2][];
        int[][] opaquePlanEntryGeneral = new int[2][];
        boolean opaquePlanValid;
        boolean[] opaquePlanBuilt = new boolean[2];
        boolean[] opaquePlanFaceBucketCulling = new boolean[2];
        int[] opaqueOrder = new int[0];
        int[] opaqueOrderScratch = new int[0];
        double[] opaqueDistances = new double[0];
        double[] opaqueDistanceScratch = new double[0];
        boolean opaqueOrderValid;
        double opaqueSortOriginX;
        double opaqueSortOriginY;
        double opaqueSortOriginZ;
        int translucentVisibleCount;
        long translucentVisibleHash;
    }

    private final VisibleCacheSlot[] visibleCacheSlots = {
            new VisibleCacheSlot(), new VisibleCacheSlot(),
            new VisibleCacheSlot(), new VisibleCacheSlot()};
    private int activeVisibleCacheSlot = -1;

    private void storeVisibleCache(VisibleCacheSlot s) {
        s.cachedFrustum = cachedFrustum;
        s.cachedPose = cachedPose;
        s.cachedShadow = cachedShadow;
        s.cachedTranslucentOnly = cachedTranslucentOnly;
        s.cachedGeneration = cachedGeneration;
        s.cachedShadowDistance = cachedShadowDistance;
        s.cachedShadowGate = cachedShadowGate;
        s.cachedCulling = cachedCulling;
        s.cachedMainFrustum = cachedMainFrustum;
        s.cachedMainPose = cachedMainPose;
        s.cacheDescs = cacheDescs;
        s.cacheRanges = cacheRanges;
        s.cacheFaceCounts = cacheFaceCounts;
        s.cacheCentroids = cacheCentroids;
        s.cacheCoplanar = cacheCoplanar;
        s.cacheSlots = cacheSlots;
        s.cacheCount = cacheCount;
        s.cacheLayerEmission = cacheLayerEmission;
        s.cacheLayerEmissionCount = cacheLayerEmissionCount;
        s.cacheVisMask = cacheVisMask;
        s.opaquePlan = opaquePlan;
        s.opaquePlanCommands = opaquePlanCommands;
        s.opaquePlanQuads = opaquePlanQuads;
        s.opaquePlanEntryAxisStart = opaquePlanEntryAxisStart;
        s.opaquePlanEntryGeneral = opaquePlanEntryGeneral;
        s.opaquePlanValid = opaquePlanValid;
        s.opaquePlanBuilt = opaquePlanBuilt;
        s.opaquePlanFaceBucketCulling = opaquePlanFaceBucketCulling;
        s.opaqueOrder = opaqueOrder;
        s.opaqueOrderScratch = opaqueOrderScratch;
        s.opaqueDistances = opaqueDistances;
        s.opaqueDistanceScratch = opaqueDistanceScratch;
        s.opaqueOrderValid = opaqueOrderValid;
        s.opaqueSortOriginX = opaqueSortOriginX;
        s.opaqueSortOriginY = opaqueSortOriginY;
        s.opaqueSortOriginZ = opaqueSortOriginZ;
        s.translucentVisibleCount = translucentVisibleCount;
        s.translucentVisibleHash = translucentVisibleHash;
    }

    private void loadVisibleCache(VisibleCacheSlot s) {
        cachedFrustum = s.cachedFrustum;
        cachedPose = s.cachedPose;
        cachedShadow = s.cachedShadow;
        cachedTranslucentOnly = s.cachedTranslucentOnly;
        cachedGeneration = s.cachedGeneration;
        cachedShadowDistance = s.cachedShadowDistance;
        cachedShadowGate = s.cachedShadowGate;
        cachedCulling = s.cachedCulling;
        cachedMainFrustum = s.cachedMainFrustum;
        cachedMainPose = s.cachedMainPose;
        cacheDescs = s.cacheDescs;
        cacheRanges = s.cacheRanges;
        cacheFaceCounts = s.cacheFaceCounts;
        cacheCentroids = s.cacheCentroids;
        cacheCoplanar = s.cacheCoplanar;
        cacheSlots = s.cacheSlots;
        cacheCount = s.cacheCount;
        cacheLayerEmission = s.cacheLayerEmission;
        cacheLayerEmissionCount = s.cacheLayerEmissionCount;
        cacheVisMask = s.cacheVisMask;
        opaquePlan = s.opaquePlan;
        opaquePlanCommands = s.opaquePlanCommands;
        opaquePlanQuads = s.opaquePlanQuads;
        opaquePlanEntryAxisStart = s.opaquePlanEntryAxisStart;
        opaquePlanEntryGeneral = s.opaquePlanEntryGeneral;
        opaquePlanValid = s.opaquePlanValid;
        opaquePlanBuilt = s.opaquePlanBuilt;
        opaquePlanFaceBucketCulling = s.opaquePlanFaceBucketCulling;
        opaqueOrder = s.opaqueOrder;
        opaqueOrderScratch = s.opaqueOrderScratch;
        opaqueDistances = s.opaqueDistances;
        opaqueDistanceScratch = s.opaqueDistanceScratch;
        opaqueOrderValid = s.opaqueOrderValid;
        opaqueSortOriginX = s.opaqueSortOriginX;
        opaqueSortOriginY = s.opaqueSortOriginY;
        opaqueSortOriginZ = s.opaqueSortOriginZ;
        translucentVisibleCount = s.translucentVisibleCount;
        translucentVisibleHash = s.translucentVisibleHash;
    }

    /** Parks the live cache fields in their slot and makes the (shadow, translucentOnly) slot live. */
    private void selectVisibleCacheSlot(boolean shadow, boolean translucentOnly) {
        int idx = (shadow ? 2 : 0) | (translucentOnly ? 1 : 0);
        if (idx == activeVisibleCacheSlot) {
            return;
        }
        if (activeVisibleCacheSlot >= 0) {
            storeVisibleCache(visibleCacheSlots[activeVisibleCacheSlot]);
        }
        loadVisibleCache(visibleCacheSlots[idx]);
        activeVisibleCacheSlot = idx;
    }

    private IndirectDrawSink indirectSink;
    private long indirectFrame;
    private boolean armed;

    /** The draw sink this stage was built with (worker backend wiring, Stage 1). */
    public DrawSink drawSink() {
        return drawSink;
    }

    /** The GPU-indirect draw sink installed on this stage, or null when unavailable. */
    public IndirectDrawSink indirectDrawSink() {
        return indirectSink;
    }

    /**
     * Captures the immutable pack terrain snapshot for a worker packet on the main thread
     * (Stage 1 pipelining, P-3): slot table, both views and fetch buffers frozen together.
     */
    public PackTerrainSnapshot capturePackSnapshot(long frameId, int frameSlot,
                                                   boolean gatherShadowBlockEntities) {
        return capturePackSnapshot(frameId, frameSlot, gatherShadowBlockEntities, false, false);
    }

    public PackTerrainSnapshot capturePackSnapshot(long frameId, int frameSlot,
                                                   boolean gatherShadowBlockEntities,
                                                   boolean mainGpuIndirectArmed,
                                                   boolean shadowGpuIndirectArmed) {
        return PackTerrainSnapshot.captureFrom(world, frameId, frameSlot,
                (float) world.shadowDistance(), terrainFetchBuffers(frameSlot),
                gatherShadowBlockEntities, mainGpuIndirectArmed, shadowGpuIndirectArmed);
    }

    public TerrainDrawStage(TerrainWorld world, TerrainCullStage cullStage, DrawSink drawSink) {
        this.world = world;
        this.drawSink = drawSink;
    }

    public SectionVisibilityGraph visibilityGraph() {
        return visibilityGraph;
    }

    private java.util.function.IntFunction<org.soutalab.facet.core.shader.TerrainFetchBuffers>
            fetchBuffersProvider;

    /**
     * Installs the source of the lane's per-slot fetch buffers (the frontend owns the
     * buffers; the stage only forwards the query the pack executor makes through
     * {@link PackTerrainDriver#terrainFetchBuffers(int)}).
     */
    public void setFetchBuffersProvider(
            java.util.function.IntFunction<org.soutalab.facet.core.shader.TerrainFetchBuffers> provider) {
        this.fetchBuffersProvider = provider;
    }

    @Override
    public org.soutalab.facet.core.shader.TerrainFetchBuffers terrainFetchBuffers(int frameSlot) {
        return fetchBuffersProvider == null ? null : fetchBuffersProvider.apply(frameSlot);
    }

    private java.util.function.IntConsumer descriptorSupply;

    /**
     * Installs the lane's descriptor-snapshot supply (the frontend owns the snapshots;
     * the stage only forwards the call the pack executor makes through
     * {@link PackTerrainDriver#supplyFrameDescriptors(int)}).
     */
    @FunctionalInterface
    public interface PackHiZBuilder {
        boolean record(long cmdHandle, long depthImage, int width, int height,
                       int depthFormat, int depthLayout, int frameSlot);
    }

    private java.util.function.BiConsumer<Long, Integer> mainCullDispatcher;
    private java.util.function.BiConsumer<Long, Integer> shadowCullDispatcher;
    private java.util.function.BiConsumer<Long, Integer> dualCullDispatcher;
    private java.util.function.Consumer<float[]> mainViewProjConsumer;
    private PackHiZBuilder packHiZBuilder;
    private boolean faceBucketCulling;
    private long shadowIndirectFrame = -1L;
    private boolean shadowArmed;

    public void setDescriptorSupply(java.util.function.IntConsumer supply) {
        this.descriptorSupply = supply;
    }

    public void setMainCullDispatcher(java.util.function.BiConsumer<Long, Integer> dispatcher) {
        this.mainCullDispatcher = dispatcher;
    }

    public void setShadowCullDispatcher(java.util.function.BiConsumer<Long, Integer> dispatcher) {
        this.shadowCullDispatcher = dispatcher;
    }

    public void setDualCullDispatcher(java.util.function.BiConsumer<Long, Integer> dispatcher) {
        this.dualCullDispatcher = dispatcher;
    }

    public void setMainViewProjConsumer(java.util.function.Consumer<float[]> consumer) {
        this.mainViewProjConsumer = consumer;
    }

    public void setPackHiZBuilder(PackHiZBuilder builder) {
        this.packHiZBuilder = builder;
    }

    /** Enables 6-direction coarse backface culling for SOLID axis quads on the CPU visible-set path. */
    public void setFaceBucketCulling(boolean enabled) {
        this.faceBucketCulling = enabled;
    }

    @Override
    public void prepareMainViewProj(float[] viewProj16) {
        if (mainViewProjConsumer != null && viewProj16 != null) {
            mainViewProjConsumer.accept(viewProj16);
        }
    }

    @Override
    public boolean recordPackHiZBuild(long commandBufferHandle, long depthImage,
                                      int width, int height, int depthFormat,
                                      int depthLayout, int frameSlot) {
        return packHiZBuilder != null
                && packHiZBuilder.record(commandBufferHandle, depthImage, width, height,
                        depthFormat, depthLayout, frameSlot);
    }

    @Override
    public void supplyFrameDescriptors(int frameSlot) {
        if (descriptorSupply != null) {
            descriptorSupply.accept(frameSlot);
        }
    }

    @Override
    public void recordMainCullDispatch(long nativeCommandBuffer, int frameSlot) {
        if (mainCullDispatcher != null) {
            mainCullDispatcher.accept(nativeCommandBuffer, frameSlot);
        }
    }

    @Override
    public void recordShadowCullDispatch(long nativeCommandBuffer, int frameSlot) {
        if (shadowCullDispatcher != null) {
            shadowCullDispatcher.accept(nativeCommandBuffer, frameSlot);
        } else {
            disarmShadowIndirect();
        }
    }

    @Override
    public void recordDualCullDispatch(long nativeCommandBuffer, int frameSlot) {
        if (dualCullDispatcher != null) {
            dualCullDispatcher.accept(nativeCommandBuffer, frameSlot);
        } else {
            recordMainCullDispatch(nativeCommandBuffer, frameSlot);
            recordShadowCullDispatch(nativeCommandBuffer, frameSlot);
        }
    }

    @Override
    public long terrainResidencyGeneration() {
        return world.store().generation();
    }

    @Override
    public boolean hasTerrainChangeWithin(long sinceGeneration,
                                          double camX, double camY, double camZ,
                                          double radiusBlocks) {
        return world.store().hasChangeWithin(sinceGeneration, camX, camY, camZ, radiusBlocks);
    }

    float shadowGateDistance() {
        return shadowGateDistance;
    }

    public void setIndirectDrawSink(IndirectDrawSink sink) {
        indirectSink = sink;
    }

    public void armIndirect(long frameId) {
        indirectFrame = frameId;
        armed = true;
    }

    void disarmIndirect() {
        armed = false;
    }

    public boolean indirectArmed(long frameId) {
        return armed && indirectFrame == frameId;
    }

    public void armShadowIndirect(long frameId) {
        shadowIndirectFrame = frameId;
        shadowArmed = true;
    }

    void disarmShadowIndirect() {
        shadowArmed = false;
    }

    public boolean shadowIndirectArmed(long frameId) {
        return shadowArmed && shadowIndirectFrame == frameId;
    }

    public void recordTerrainPassIndirect(VulkanCommandStream stream, TerrainPassKind kind,
                                          TerrainStageProgram program, ActiveRenderTargets targets) {
        if (indirectSink == null || !indirectSink.canDrawIndirect() || isTranslucent(kind)) {
            // Translucent kinds stay on the CPU path: the cull compute appends
            // commands in atomic order, which carries no back-to-front meaning, and the
            // CPU emission is the only seat that sorts (issue #429 section 3).
            recordTerrainPass(stream, kind, program, targets);
            return;
        }
        stream.beginRendering(targets);
        try {
            indirectSink.drawPass(stream, kind, layerOf(kind), program);
            Lane1SinkTrace.noteIndirectPass(
                    kind.isShadow() ? world.shadowFrameId() : world.mainFrameId(), layerOf(kind));
        } finally {
            stream.endRendering();
        }
    }

    @Override
    public void prepareMainView(CameraPose cam, FrustumPlanes frustum, long frameId) {
        world.setMainView(cam, frustum, frameId);
    }

    @Override
    public void prepareShadowView(CameraPose shadowCam, FrustumPlanes shadowFrustum,
                                  float shadowDistance, long frameId) {
        world.setShadowView(shadowCam, shadowFrustum, shadowDistance, frameId);
        shadowGateDistance = -1.0f;
    }

    @Override
    public void prepareShadowDistanceGate(float maxDistance) {
        shadowGateDistance = maxDistance;
    }

    @Override
    public void prepareShadowCulling(org.soutalab.facet.core.shader.ShadowCulling culling) {
        world.setShadowCulling(culling);
    }

    @Override
    public void recordTerrainPass(VulkanCommandStream cmd, TerrainPassKind kind,
                                  TerrainStageProgram program, ActiveRenderTargets targets) {
        cmd.beginRendering(targets);
        try {
            recordTerrainDrawsInScope(cmd, kind, program);
        } finally {
            cmd.endRendering();
        }
    }

    /**
     * The pass emission itself, scope-free (P0-3): {@link #recordTerrainPass}
     * brackets it in its own rendering scope; the pack executor's stage
     * scopes call this entry directly so a whole stage segment draws inside
     * one bracket.
     */
    @Override
    public boolean hasShadowTranslucentSections() {
        TerrainSectionStore store = world.store();
        TerrainSectionStore.SlotView view = store.slotView();
        if (view.translucentCount == 0) {
            return false;
        }
        FrustumPlanes frustum = world.shadowFrustum();
        CameraPose pose = world.shadowPose();
        if (frustum == null || pose == null) {
            return true;
        }
        float gate = shadowGateDistance;
        org.soutalab.facet.core.shader.ShadowCulling culling = world.shadowCulling();
        FrustumPlanes mainFrustum = world.mainFrustum();
        CameraPose mainPose = world.mainPose();
        float shadowDistance = world.shadowDistance();
        long generation = cachedTranslucentOnly ? store.translucentGeneration() : store.generation();
        if (cachedShadow
                && java.util.Objects.equals(cachedFrustum, frustum)
                && java.util.Objects.equals(cachedPose, pose)
                && cachedGeneration == generation
                && cachedShadowGate == gate
                && cachedShadowDistance == shadowDistance
                && java.util.Objects.equals(cachedCulling, culling)
                && java.util.Objects.equals(cachedMainFrustum, mainFrustum)
                && java.util.Objects.equals(cachedMainPose, mainPose)) {
            return translucentVisibleCount > 0;
        }
        // D-2: the shadow set may be parked in its slot while another view's
        // slot is live; a parked slot whose full key still matches answers
        // exactly as the live cache would have (its translucent fingerprint
        // was counted by the same visibility walk the scan below repeats).
        for (int sIdx = 2; sIdx < 4; sIdx++) {
            if (sIdx == activeVisibleCacheSlot) {
                continue;
            }
            VisibleCacheSlot s = visibleCacheSlots[sIdx];
            long slotGeneration = s.cachedTranslucentOnly
                    ? store.translucentGeneration() : store.generation();
            if (s.cachedShadow
                    && java.util.Objects.equals(s.cachedFrustum, frustum)
                    && java.util.Objects.equals(s.cachedPose, pose)
                    && s.cachedGeneration == slotGeneration
                    && s.cachedShadowGate == gate
                    && s.cachedShadowDistance == shadowDistance
                    && java.util.Objects.equals(s.cachedCulling, culling)
                    && java.util.Objects.equals(s.cachedMainFrustum, mainFrustum)
                    && java.util.Objects.equals(s.cachedMainPose, mainPose)) {
                return s.translucentVisibleCount > 0;
            }
        }
        double yaw = Math.toRadians(pose.yawDegrees());
        double pitch = Math.toRadians(pose.pitchDegrees());
        double cosPitch = Math.cos(pitch);
        double shadowLightDirX = -Math.sin(yaw) * cosPitch;
        double shadowLightDirY = -Math.sin(pitch);
        double shadowLightDirZ = Math.cos(yaw) * cosPitch;
        double[] mainPlaneSweep = TerrainCullStage.shadowPlaneSweep(mainFrustum,
                shadowLightDirX, shadowLightDirY, shadowLightDirZ, shadowDistance,
                shadowPlaneSweepScratch);
        int[] visBits = visibilityGraph.computeShadowVisibility(view, mainPose, mainFrustum, pose);
        int[] candidateSlots = view.translucentSlots;
        int candidateCount = view.translucentCount;
        SectionDesc[] descriptors = view.descs;
        TerrainSectionStore.LayerRange[][] snapLayers = view.layers;
        for (int idx = 0; idx < candidateCount; idx++) {
            int slot = candidateSlots[idx];
            if ((visBits[slot >>> 5] & (1 << (slot & 31))) == 0) {
                continue;
            }
            TerrainSectionStore.LayerRange translucentRange =
                    snapLayers[slot][TerrainSectionStore.LAYER_TRANSLUCENT];
            if (translucentRange.axisQuadCount() + translucentRange.generalQuadCount() <= 0) {
                continue;
            }
            SectionDesc desc = descriptors[slot];
            if (gate >= 0.0f && !TerrainCullStage.sectionWithinDistance(mainPose != null ? mainPose : pose, desc, gate)) {
                continue;
            }
            if (TerrainCullStage.shadowSectionVisible(culling, frustum, pose,
                    mainPlaneSweep, mainPose, desc)) {
                return true;
            }
        }
        return false;
    }

    /** Opens a new build's region verdict table: O(1), no clearing pass over the arrays. */
    private void beginRegionVerdictBuild() {
        if (regionBuildEpoch == Integer.MAX_VALUE) {
            Arrays.fill(regionVerdictEpoch, 0);
            regionBuildEpoch = 0;
        }
        regionBuildEpoch++;
        regionVerdictCount = 0;
        regionHeadValid = false;
    }

    private void growRegionVerdictTable() {
        int newCap = Math.max(64, regionVerdictKeys.length * 2);
        long[] newKeys = new long[newCap];
        int[] newEpoch = new int[newCap];
        long[] newBits = new long[(newCap + 31) >>> 5];
        int mask = newCap - 1;
        int epoch = regionBuildEpoch;
        for (int i = 0; i < regionVerdictKeys.length; i++) {
            if (regionVerdictEpoch[i] != epoch) {
                continue;
            }
            long key = regionVerdictKeys[i];
            long verdict = (regionVerdictBits[i >>> 5] >>> ((i & 31) << 1)) & 3L;
            long h = key * 0x9E3779B97F4A7C15L;
            int slot = (int) (h ^ (h >>> 32)) & mask;
            while (newEpoch[slot] == epoch) {
                slot = (slot + 1) & mask;
            }
            newKeys[slot] = key;
            newEpoch[slot] = epoch;
            int word = slot >>> 5;
            int shift = (slot & 31) << 1;
            newBits[word] = (newBits[word] & ~(3L << shift)) | (verdict << shift);
        }
        regionVerdictKeys = newKeys;
        regionVerdictEpoch = newEpoch;
        regionVerdictBits = newBits;
    }

    /**
     * This build's 3-state verdict for one region, memoized in the stage's primitive
     * open-addressed hash table: the head cache answers the consecutive case with one long
     * comparison, O(1) open-addressed probing answers repeats, and a miss computes the
     * verdict once through {@link TerrainCullStage#classifyRegion} and records it
     * (key, epoch stamp, 2-bit verdict) for the rest of the build.
     */
    private byte regionVerdict(long regionKey, FrustumPlanes frustum, CameraPose pose,
                               int sectionX, int sectionY, int sectionZ) {
        if (regionHeadValid && regionHeadKey == regionKey) {
            return regionHeadVerdict;
        }
        int cap = regionVerdictKeys.length;
        int epoch = regionBuildEpoch;
        if (cap > 0) {
            int mask = cap - 1;
            long h = regionKey * 0x9E3779B97F4A7C15L;
            int slot = (int) (h ^ (h >>> 32)) & mask;
            while (regionVerdictEpoch[slot] == epoch) {
                if (regionVerdictKeys[slot] == regionKey) {
                    byte verdict = (byte) ((regionVerdictBits[slot >>> 5] >>> ((slot & 31) << 1)) & 3L);
                    regionHeadKey = regionKey;
                    regionHeadVerdict = verdict;
                    regionHeadValid = true;
                    return verdict;
                }
                slot = (slot + 1) & mask;
            }
        }
        byte verdict = (byte) TerrainCullStage.classifyRegion(frustum, pose,
                RegionSlotAllocator.regionOriginX(sectionX),
                RegionSlotAllocator.regionOriginY(sectionY),
                RegionSlotAllocator.regionOriginZ(sectionZ));
        if ((regionVerdictCount + 1) * 2 > regionVerdictKeys.length) {
            growRegionVerdictTable();
        }
        int mask = regionVerdictKeys.length - 1;
        long h = regionKey * 0x9E3779B97F4A7C15L;
        int slot = (int) (h ^ (h >>> 32)) & mask;
        while (regionVerdictEpoch[slot] == epoch) {
            slot = (slot + 1) & mask;
        }
        regionVerdictKeys[slot] = regionKey;
        regionVerdictEpoch[slot] = epoch;
        int word = slot >>> 5;
        int shift = (slot & 31) << 1;
        regionVerdictBits[word] = (regionVerdictBits[word] & ~(3L << shift)) | ((verdict & 3L) << shift);
        regionVerdictCount++;
        regionHeadKey = regionKey;
        regionHeadVerdict = verdict;
        regionHeadValid = true;
        return verdict;
    }

    @Override
    public void recordTerrainDrawsInScope(VulkanCommandStream cmd, TerrainPassKind kind,
                                          TerrainStageProgram program) {
        long activeFrameId = kind.isShadow() ? world.shadowFrameId() : world.mainFrameId();
        // P1-1 / R-369 (§1 S5-A): dispatch GPU dual-cull indirect draw commands for BOTH
        // main non-translucent passes AND shadow passes when their respective GPU compute
        // culls are armed for this frame. Translucent stays on CPU back-to-front sort.
        boolean gpuIndirectActive = indirectSink != null
                && indirectSink.canDrawIndirect()
                && (kind.isShadow()
                        ? shadowIndirectArmed(activeFrameId)
                        : indirectArmed(activeFrameId));
        if (gpuIndirectActive && !isTranslucent(kind)) {
            indirectSink.drawPass(cmd, kind, layerOf(kind), program);
            Lane1SinkTrace.noteIndirectPass(activeFrameId, layerOf(kind));
            return;
        }
        boolean cacheRebuilt = false;
        boolean translucent = isTranslucent(kind);
        // When opaque passes run via GPU indirect, only translucent falls back to the CPU
        // visible cache: scan only translucent-bearing sections instead of the whole store.
        boolean translucentOnly = translucent && gpuIndirectActive;
        // D-2: work on this key's own cache slot from here on; the full key
        // validation below runs against the slot's stored key unchanged.
        selectVisibleCacheSlot(kind.isShadow(), translucentOnly);
        FrustumPlanes frustum = kind.isShadow() ? world.shadowFrustum() : world.mainFrustum();
        if (frustum == null) {
            throw new IllegalStateException("terrain pass " + kind + " recorded before its view "
                    + "was prepared");
        }
        int layer = layerOf(kind);
        TerrainSectionStore store = world.store();
        TerrainSectionStore.SlotView frameView = kind.isShadow() ? null : world.frameView();
        long translucentGeneration = frameView != null
                ? frameView.translucentGeneration : store.translucentGeneration();
        long generation = translucentOnly ? translucentGeneration
                : frameView != null ? frameView.generation : store.generation();
        // The published frustum planes are camera-relative, so the cull test needs the view's
        // pose to shift section AABBs by the camera origin (NEON-G1-DEPTH-RULING defect #1).
        // The pose is part of the cache key: a reused FrustumPlanes instance must not pin a
        // stale visible set after the camera moves.
        CameraPose pose = kind.isShadow() ? world.shadowPose() : world.mainPose();
        float gate = kind.isShadow() ? shadowGateDistance : -1.0f;
        org.soutalab.facet.core.shader.ShadowCulling culling =
                kind.isShadow() ? world.shadowCulling() : null;
        FrustumPlanes mainFrustum = kind.isShadow() ? world.mainFrustum() : null;
        CameraPose mainPose = kind.isShadow() ? world.mainPose() : null;
        float shadowDistance = kind.isShadow() ? world.shadowDistance() : 0.0f;
        boolean mainPoseHysteresisHit = !kind.isShadow()
                && cachedTranslucentOnly == translucentOnly && !cachedShadow
                && cachedGeneration == generation
                && cachedShadowGate == gate
                && cachedPose != null && pose != null
                && cachedFrustum != null && frustum != null
                && (pose.x() - cachedPose.x()) * (pose.x() - cachedPose.x())
                    + (pose.y() - cachedPose.y()) * (pose.y() - cachedPose.y())
                    + (pose.z() - cachedPose.z()) * (pose.z() - cachedPose.z()) < 0.5625
                && (translucentOnly
                    || (Math.floorDiv((int) Math.floor(pose.x()), 16) == Math.floorDiv((int) Math.floor(cachedPose.x()), 16)
                        && Math.floorDiv((int) Math.floor(pose.y()), 16) == Math.floorDiv((int) Math.floor(cachedPose.y()), 16)
                        && Math.floorDiv((int) Math.floor(pose.z()), 16) == Math.floorDiv((int) Math.floor(cachedPose.z()), 16)))
                && frustum.planesWithinTolerance(cachedFrustum, 0.00025f, 0.10f);
        if (!mainPoseHysteresisHit
                && (!java.util.Objects.equals(cachedFrustum, frustum) || cachedShadow != kind.isShadow()
                || (cachedTranslucentOnly && !translucentOnly)
                || cachedGeneration != generation || cachedShadowGate != gate
                || !java.util.Objects.equals(pose, cachedPose)
                || !java.util.Objects.equals(culling, cachedCulling)
                || cachedShadowDistance != shadowDistance
                || !java.util.Objects.equals(cachedMainFrustum, mainFrustum)
                || !java.util.Objects.equals(mainPose, cachedMainPose))) {
            cacheRebuilt = true;
            org.soutalab.facet.vulkan.FramePassTimings.begin("tdsCacheBuild");
            // Read directly from the store's persistent stable slot table (zero array allocation).
            // When GPU indirect handled opaque passes, a translucent-only pass iterates ONLY the
            // compact translucentSlots list (~50-150 entries vs ~2,500) and skips opaque sorting.
            TerrainSectionStore.SlotView view = frameView != null ? frameView : store.snapshotSlotView();
            int[] candidateSlots = translucentOnly ? view.translucentSlots : view.activeSlots;
            int candidateCount = translucentOnly ? view.translucentCount : view.activeCount;
            SectionDesc[] descriptors = view.descs;
            if (candidateCount > cacheSlots.length) {
                int capacity = Math.max(candidateCount, Math.max(16, cacheSlots.length * 2));
                cacheSlots = Arrays.copyOf(cacheSlots, capacity);
                cacheDescs = Arrays.copyOf(cacheDescs, capacity);
                cacheRanges = Arrays.copyOf(cacheRanges, capacity);
                cacheFaceCounts = Arrays.copyOf(cacheFaceCounts, capacity);
                cacheCentroids = Arrays.copyOf(cacheCentroids, capacity);
                cacheCoplanar = Arrays.copyOf(cacheCoplanar, capacity);
                cacheVisMask = Arrays.copyOf(cacheVisMask, capacity);
                packed = new int[capacity * 16];
            }
            int count = 0;
            translucentVisibleCount = 0;
            translucentVisibleHash = 0L;
            boolean shadowPass = kind.isShadow();
            double shadowLightDirX = 0.0;
            double shadowLightDirY = 0.0;
            double shadowLightDirZ = 0.0;
            if (shadowPass) {
                double yaw = Math.toRadians(pose.yawDegrees());
                double pitch = Math.toRadians(pose.pitchDegrees());
                double cosPitch = Math.cos(pitch);
                shadowLightDirX = -Math.sin(yaw) * cosPitch;
                shadowLightDirY = -Math.sin(pitch);
                shadowLightDirZ = Math.cos(yaw) * cosPitch;
            }
            double[] mainPlaneSweep = shadowPass
                    ? TerrainCullStage.shadowPlaneSweep(mainFrustum,
                            shadowLightDirX, shadowLightDirY, shadowLightDirZ, shadowDistance,
                            shadowPlaneSweepScratch)
                    : null;
            double poseX = pose.x();
            double poseY = pose.y();
            double poseZ = pose.z();
            int prevCacheCount = cacheCount;
            boolean slotsUnchanged = opaqueOrderValid && !translucentOnly && pose != null
                    && prevCacheCount > 1 && cachedGeneration == generation
                    && cachedShadow == shadowPass;
            if (slotsUnchanged) {
                double dx = poseX - opaqueSortOriginX;
                double dy = poseY - opaqueSortOriginY;
                double dz = poseZ - opaqueSortOriginZ;
                if (dx * dx + dy * dy + dz * dz >= 1.0) {
                    slotsUnchanged = false;
                }
            }
            int[] coords = view.sectionCoords;
            TerrainSectionStore.LayerRange[][] snapLayers = view.layers;
            int[][] snapFaceCounts = view.axisFaceCounts;
            float[][] snapCentroids = view.translucentCentroids;
            boolean[] snapCoplanar = view.translucentCoplanar;
            org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsCacheVisGraph");
            int[] visBits = shadowPass
                    ? visibilityGraph.computeShadowVisibility(view)
                    : visibilityGraph.computeMainVisibility(view, pose, frustum);
            org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsCacheVisGraph");
            // Step 6 two-tier CPU cull (region hierarchy probe): the general walk below
            // consults one verdict per 8x4x8 region before the per-section test, memoized
            // for this build. This is the Gen9.5 primary path (PC-5: no compute cull is
            // involved); the verdict is conservative by TerrainCullStage.regionVisible's
            // construction (TP-3), and the per-section test still runs for every section
            // of a surviving region, so the visible set is the flat walk's set. While
            // the probe is off the verdict table stays untouched - the walk is then
            // the flat per-section test, unchanged.
            boolean regionMemoActive = TerrainSectionStore.REGION_HIERARCHY;
            if (regionMemoActive) {
                beginRegionVerdictBuild();
            }
            org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsCacheCandScan");
            if (!shadowPass && !translucentOnly && gate < 0.0f && visibilityGraph.hasMainVisibleSlots()) {
                // Fast path: SectionVisibilityGraph.runMainBfs already produced the dense list
                // of visible slots and frustum-culled every section outside the 3x3x3 camera
                // neighbourhood. Walk only those slots and test frustum only for the <=27
                // near-camera sections.
                int[] visSlots = visibilityGraph.mainVisibleSlots();
                int visCount = visibilityGraph.lastMainVisibleCount();
                int camSX = Math.floorDiv((int) Math.floor(poseX), 16);
                int camSY = Math.floorDiv((int) Math.floor(poseY), 16);
                int camSZ = Math.floorDiv((int) Math.floor(poseZ), 16);
                for (int idx = 0; idx < visCount; idx++) {
                    int slot = visSlots[idx];
                    int cBase = slot * 3;
                    int sx = coords[cBase];
                    int sy = coords[cBase + 1];
                    int sz = coords[cBase + 2];
                    if (Math.abs(sx - camSX) <= 1 && Math.abs(sy - camSY) <= 1 && Math.abs(sz - camSZ) <= 1) {
                        if (!frustum.intersectsSectionAabbPadded(
                                sx * 16.0 - poseX,
                                sy * 16.0 - poseY,
                                sz * 16.0 - poseZ, 1.0)) {
                            continue;
                        }
                    }
                    SectionDesc desc = descriptors[slot];
                    cacheDescs[count] = desc;
                    cacheRanges[count] = snapLayers[slot];
                    cacheFaceCounts[count] = snapFaceCounts[slot];
                    cacheCentroids[count] = snapCentroids[slot];
                    cacheCoplanar[count] = snapCoplanar[slot];
                    if (slotsUnchanged && (count >= prevCacheCount || cacheSlots[count] != slot)) {
                        slotsUnchanged = false;
                    }
                    cacheSlots[count] = slot;
                    TerrainSectionStore.LayerRange translucentRange =
                            cacheRanges[count][TerrainSectionStore.LAYER_TRANSLUCENT];
                    if (translucentRange.axisQuadCount() + translucentRange.generalQuadCount() > 0) {
                        translucentVisibleCount++;
                        translucentVisibleHash = translucentVisibleHash * 31L + count;
                        translucentVisibleHash = translucentVisibleHash * 31L + slot;
                    }
                    count++;
                }
            } else for (int idx = 0; idx < candidateCount; idx++) {
                int slot = candidateSlots[idx];
                if ((visBits[slot >>> 5] & (1 << (slot & 31))) == 0) {
                    continue;
                }
                int cBase = slot * 3;
                if (!shadowPass && gate < 0.0f) {
                    boolean regionInside = false;
                    if (regionMemoActive) {
                        long regionKey = RegionSlotAllocator.regionKey(
                                coords[cBase], coords[cBase + 1], coords[cBase + 2]);
                        byte verdict = regionVerdict(regionKey, frustum, pose,
                                coords[cBase], coords[cBase + 1], coords[cBase + 2]);
                        if (verdict == FrustumPlanes.OUTSIDE) {
                            continue;
                        }
                        regionInside = verdict == FrustumPlanes.INSIDE;
                    }
                    SectionDesc desc = descriptors[slot];
                    if (!regionInside) {
                        double ox = coords[cBase] * 16.0 - poseX;
                        double oy = coords[cBase + 1] * 16.0 - poseY;
                        double oz = coords[cBase + 2] * 16.0 - poseZ;
                        int dFlags = desc.flags();
                        double tyMin = SectionDesc.tightMinY(dFlags);
                        double tyMax = SectionDesc.tightMaxY(dFlags);
                        // Padded by 1.0 on every side for both cache kinds: the main-pose
                        // hysteresis above reuses this build while the camera stays within
                        // 0.75 blocks, so the cull needs the same margin the visibility-graph
                        // BFS and the region tier already carry, or a section that enters
                        // the frustum inside that radius stays culled until a rebuild.
                        boolean inFrustum = frustum.intersectsAabb(
                                ox - 1.0, oy + tyMin - 1.0, oz - 1.0,
                                ox + 17.0, oy + tyMax + 1.0, oz + 17.0);
                        if (!inFrustum) {
                            continue;
                        }
                    }
                    cacheDescs[count] = desc;
                    cacheRanges[count] = snapLayers[slot];
                    cacheFaceCounts[count] = snapFaceCounts[slot];
                    cacheCentroids[count] = snapCentroids[slot];
                    cacheCoplanar[count] = snapCoplanar[slot];
                    if (slotsUnchanged && (count >= prevCacheCount || cacheSlots[count] != slot)) {
                        slotsUnchanged = false;
                    }
                    cacheSlots[count] = slot;
                    TerrainSectionStore.LayerRange translucentRange =
                            cacheRanges[count][TerrainSectionStore.LAYER_TRANSLUCENT];
                    if (translucentRange.axisQuadCount() + translucentRange.generalQuadCount() > 0) {
                        translucentVisibleCount++;
                        translucentVisibleHash = translucentVisibleHash * 31L + count;
                        translucentVisibleHash = translucentVisibleHash * 31L + slot;
                    }
                    count++;
                    continue;
                }
                SectionDesc desc = descriptors[slot];
                if (gate >= 0.0f && !TerrainCullStage.sectionWithinDistance(mainPose != null ? mainPose : pose, desc, gate)) {
                    continue;
                }
                boolean visible = shadowPass
                        ? TerrainCullStage.shadowSectionVisible(culling, frustum, pose,
                                mainPlaneSweep, mainPose, desc)
                        : TerrainCullStage.sectionVisible(frustum, pose, desc);
                if (!visible) {
                    continue;
                }
                cacheDescs[count] = desc;
                cacheRanges[count] = snapLayers[slot];
                cacheFaceCounts[count] = snapFaceCounts[slot];
                cacheCentroids[count] = snapCentroids[slot];
                cacheCoplanar[count] = snapCoplanar[slot];
                if (slotsUnchanged && (count >= prevCacheCount || cacheSlots[count] != slot)) {
                    slotsUnchanged = false;
                }
                cacheSlots[count] = slot;
                TerrainSectionStore.LayerRange translucentRange =
                        cacheRanges[count][TerrainSectionStore.LAYER_TRANSLUCENT];
                if (translucentRange.axisQuadCount() + translucentRange.generalQuadCount() > 0) {
                    translucentVisibleCount++;
                    translucentVisibleHash = translucentVisibleHash * 31L + count;
                    translucentVisibleHash = translucentVisibleHash * 31L + slot;
                }
                count++;
            }
            org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsCacheCandScan");
            if (count < cacheCount) {
                Arrays.fill(cacheDescs, count, cacheCount, null);
                Arrays.fill(cacheRanges, count, cacheCount, null);
                Arrays.fill(cacheCentroids, count, cacheCount, null);
            }
            cacheCount = count;
            if (!translucentOnly && pose != null && count > 1) {
                // Shadow scopes rebuild with the shadow camera's pose too (PR #571
                // seat 3, shadow side): SHADOW_SOLID / SHADOW_CUTOUT are depth-only,
                // so the gain is Early-Z depth-write/bandwidth rejection only, but
                // the order is keyed to this scope's own pose like the main side.
                // prodscan18: when the visible slot sequence and store generation are
                // unchanged and the camera moved <1 block from the last sort origin,
                // reuse the existing front-to-back permutation (matching translucent
                // sort hysteresis) instead of re-bucketing every section.
                if (!(slotsUnchanged && count == prevCacheCount)) {
                    org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsCacheOrder");
                    buildOpaqueFrontToBackOrder(pose, count);
                    opaqueSortOriginX = poseX;
                    opaqueSortOriginY = poseY;
                    opaqueSortOriginZ = poseZ;
                    org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsCacheOrder");
                }
                opaqueOrderValid = true;
            } else {
                opaqueOrderValid = false;
            }
            // prodscan6: precompute the per-section face-culling mask and the
            // per-layer emission lists while the build is already walking every
            // entry. The mask depends only on (pose, section coords) - both fixed
            // for this cache - so the emit walk reads it instead of recomputing it
            // in both opaque passes. The lists are built in the emit walk's visit
            // order (opaqueOrder when valid, cache order otherwise); an opaque
            // pass on a cache built translucent-only never happens (the key check
            // above rebuilds), so leaving the lists empty for such a build is safe.
            // prodscan18: a shadow build never reads the mask - both emit consumers
            // substitute the pose-wide shadowFaceKeepMask for shadow passes, and a
            // shadow-built cache is only reused by shadow passes (cachedShadow is
            // part of the key) - so the per-section dot products are skipped there.
            // comp-tds: the derived structures of a non-shadow, full build - the
            // per-section masks, the per-layer emission lists and the opaque plans
            // built from them - are pure functions of (store generation, visible
            // slot sequence, opaque order, camera section cell). The mask bits are
            // comparisons of the pose against section planes at multiples of 16,
            // so a pose that stayed inside the same section cell on every axis
            // flips none of them; the lists and plans read only generation-keyed
            // ranges in the (reused) opaque order. When this build reproduced the
            // previous build's slot sequence exactly (slotsUnchanged, which also
            // pins the generation, the shadow-ness and the reused order) inside
            // the same cell, the previous derivatives are therefore still exact,
            // word for word, and rebuilding them is repeated work: skip the mask
            // pass and the list rebuild here, and let prepareOpaquePlans keep the
            // previous plans armed instead of re-arming them for a rebuild walk.
            org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsCacheMaskEmission");
            boolean reuseDerived = !shadowPass && !translucentOnly && !cachedTranslucentOnly
                    && slotsUnchanged && count == prevCacheCount && opaquePlanValid
                    && cachedPose != null
                    && Math.floorDiv((int) Math.floor(poseX), 16)
                            == Math.floorDiv((int) Math.floor(cachedPose.x()), 16)
                    && Math.floorDiv((int) Math.floor(poseY), 16)
                            == Math.floorDiv((int) Math.floor(cachedPose.y()), 16)
                    && Math.floorDiv((int) Math.floor(poseZ), 16)
                            == Math.floorDiv((int) Math.floor(cachedPose.z()), 16);
            if (!shadowPass && !reuseDerived) {
                for (int vi = 0; vi < count; vi++) {
                    cacheVisMask[vi] = (byte) faceVisMask(poseX, poseY, poseZ, cacheDescs[vi]);
                }
            }
            if (!reuseDerived) {
                cacheLayerEmissionCount[TerrainSectionStore.LAYER_SOLID] = 0;
                cacheLayerEmissionCount[TerrainSectionStore.LAYER_CUTOUT] = 0;
                if (!translucentOnly && count > 0) {
                    if (cacheLayerEmission[0] == null || cacheLayerEmission[0].length < count) {
                        int capacity = Math.max(count, 16);
                        cacheLayerEmission[0] = new int[capacity];
                        cacheLayerEmission[1] = new int[capacity];
                    }
                    for (int v = 0; v < count; v++) {
                        int ci = opaqueOrderValid ? opaqueOrder[v] : v;
                        TerrainSectionStore.LayerRange[] ranges = cacheRanges[ci];
                        for (int li = 0; li < 2; li++) {
                            TerrainSectionStore.LayerRange r = ranges[li];
                            if (r.axisQuadCount() + r.generalQuadCount() > 0) {
                                cacheLayerEmission[li][cacheLayerEmissionCount[li]++] = ci;
                            }
                        }
                    }
                }
            }
            org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsCacheMaskEmission");
            opaquePlanReuseOk = reuseDerived;
            prepareOpaquePlans(translucentOnly);
            cachedFrustum = frustum;
            cachedPose = pose;
            cachedShadow = kind.isShadow();
            cachedTranslucentOnly = translucentOnly;
            cachedGeneration = generation;
            cachedShadowGate = gate;
            cachedShadowDistance = shadowDistance;
            cachedCulling = culling;
            cachedMainFrustum = mainFrustum;
            cachedMainPose = mainPose;
            org.soutalab.facet.vulkan.FramePassTimings.end("tdsCacheBuild");
        }
        org.soutalab.facet.vulkan.FramePassTimings.begin("tdsEmit");
        // Opaque passes group streams to limit pipeline switches. Translucent passes emit
        // their sections back-to-front (see ensureTranslucentOrder); within a section the
        // emission plan orders the quads back-to-front where one was built, and sections
        // without a plan emit their two layer ranges as they always have.
        boolean groupStreams = !translucent;
        // Each pass sorts from its own camera, so each keeps its own order, plans and sort
        // origin (the main and shadow passes of one pack frame are blocks apart).
        TranslucentOrder sort = translucent
                ? (kind.isShadow() ? shadowTranslucent : mainTranslucent)
                : null;
        // The per-section Unclassified brackets below still pay the gui/screen identity
        // checks and an enabled() re-read (five volatile fields) on every open and close
        // even after #769 removed their classification switch. Both switches that can
        // make a bracket do anything - the timings themselves and the opt-in call
        // counts - are latched harness flags, constant for the whole run, so reading
        // them once per pass and skipping the calls entirely when both are off is
        // behaviour-identical: with either on, every bracket runs exactly as before.
        boolean tdsBrackets = org.soutalab.facet.vulkan.FramePassTimings.enabled()
                || org.soutalab.facet.vulkan.FramePassTimings.countsCallsEnabled();
        if (translucent) {
            ensureTranslucentOrder(sort, pose, translucentGeneration);
            if (tdsBrackets) org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsEmitPlanCopy");
            // The packed array is sized for two commands per cached section; plans split
            // a section's ranges into runs, so grow it to this pass's exact command total
            // (plan commands plus at most two range commands per unplanned entry). The
            // exact total costs a walk over every entry, so it only runs when the cheap
            // upper bound (plan commands plus two per entry) does not already fit: when
            // the bound fits, the exact total fits too and the walk cannot grow anything.
            int upperBound = sort.planCommandTotal + 2 * sort.count;
            if (packed.length < upperBound * 4) {
                int needed = sort.planCommandTotal;
                for (int e = 0; e < sort.count; e++) {
                    if (sort.planCount[e] == 0) {
                        TerrainSectionStore.LayerRange range =
                                cacheRanges[sort.order[e]][layer];
                        needed += (range.axisQuadCount() > 0 ? 1 : 0)
                                + (range.generalQuadCount() > 0 ? 1 : 0);
                    }
                }
                if (packed.length < needed * 4) {
                    packed = Arrays.copyOf(packed, needed * 4);
                }
            }
            if (tdsBrackets) org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsEmitPlanCopy");
        }
        int generalBase = cacheCount * 3;
        if (groupStreams && packed.length < (generalBase + cacheCount) * 4) {
            packed = Arrays.copyOf(packed, (generalBase + cacheCount) * 4);
        }
        int count = 0;
        int generalCount = 0;
        long quads = 0L;
        // prodscan6: opaque passes walk only their layer's precomputed emission
        // list (sections whose range for the layer is empty emitted nothing, so
        // skipping them leaves the packed stream and both command cursors
        // unchanged). The translucent pass keeps its sort order.
        int[] layerEmission = translucent ? null : cacheLayerEmission[layer];
        int emissionCount = translucent ? sort.count : cacheLayerEmissionCount[layer];
        // The axis streams of SOLID and CUTOUT render with back-face culling in
        // every program that draws them (the built-in axis records declare it for
        // all kinds, and the pack compiler applies the same terrain rule), so the
        // per-section face buckets facing away from the view can be dropped at
        // emission: the rasterizer would discard those triangles anyway. The
        // general stream is never bucketed - its quads carry no face direction.
        boolean faceCullActive = (layer == TerrainSectionStore.LAYER_SOLID
                || layer == TerrainSectionStore.LAYER_CUTOUT)
                && pose != null && (kind.isShadow() || faceBucketCulling);
        int shadowFaceKeepMask = kind.isShadow() && pose != null
                ? ShadowCullGpuParams.faceKeepMask(pose) : 0;
        // The per-section brackets inside this walk (tdsWalk*, tdsEmitPlanCopy) use the
        // Unclassified variants: those names never classify as a world section, so the
        // classification switch in begin/end would be pure per-section overhead.
        org.soutalab.facet.vulkan.FramePassTimings.begin("tdsEmitWalk");
        boolean anyWatched = org.soutalab.facet.vulkan.SectionQuadCensus.hasWatchedSections();
        // q-facet-v040-0705: an opaque pass with a valid plan copies it
        // instead of walking. The plan already sits in final stream order, so
        // the compaction below has nothing to move (generalCount stays 0).
        // The watched census is replayed per entry - axis commands then the
        // general command, the walk's order - from the plan records, which
        // carry every field the census reads. q-facet-v040-0712: the layer's
        // plan is built here, on this layer's first pass against the cache,
        // not at cache build time; a flag mismatch against the value the
        // plan was built with falls back to the walk, and both outcomes are
        // counted for the FACET_TDS_COUNTS line.
        boolean useOpaquePlan = false;
        boolean shadowPass = kind.isShadow();
        if (!translucent && opaquePlanValid) {
            if (!opaquePlanBuilt[layer]) {
                org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsCachePlanBuild");
                buildOpaquePlanLayer(layer, pose, shadowPass);
                org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsCachePlanBuild");
            }
            useOpaquePlan = faceBucketCulling == opaquePlanFaceBucketCulling[layer];
            if (useOpaquePlan) {
                tdsPlanUses++;
            } else {
                tdsPlanFallbacks++;
            }
        }
        // The array the sink reads this pass: the shared packed buffer on the
        // walk paths, the layer's plan array itself on the plan path. The plan
        // already sits in final stream order (the header comment on the plan
        // fields), the compaction below has nothing to move on that path
        // (generalCount stays 0), and the sink consumes its range
        // synchronously without retaining or mutating it - the same contract
        // the walk path's packed buffer already relies on, since the next
        // pass overwrites it. Handing the plan over directly drops the
        // per-pass whole-plan copy into packed (NEON-VANILLA-SEAT regression
        // 1, second half).
        int[] drawPacked = packed;
        boolean useTranslucentCache = translucent && !anyWatched && sort.cachedPackedValid;
        if (useTranslucentCache) {
            drawPacked = sort.cachedPacked;
            count = sort.cachedCommandCount;
            quads = sort.cachedQuads;
        } else if (useOpaquePlan) {
            int planCommands = opaquePlanCommands[layer];
            drawPacked = opaquePlan[layer];
            count = planCommands;
            quads = opaquePlanQuads[layer];
            if (anyWatched) {
                int[] plan = opaquePlan[layer];
                int[] axisStart = opaquePlanEntryAxisStart[layer];
                int[] generalIdx = opaquePlanEntryGeneral[layer];
                for (int e = 0; e < emissionCount; e++) {
                    int i = layerEmission[e];
                    SectionDesc desc = cacheDescs[i];
                    if (!org.soutalab.facet.vulkan.SectionQuadCensus.isWatched(
                            desc.sectionX(), desc.sectionY(), desc.sectionZ())) {
                        continue;
                    }
                    int slot = cacheSlots[i];
                    for (int c = axisStart[e]; c < axisStart[e + 1]; c++) {
                        int base = c * 4;
                        org.soutalab.facet.vulkan.SectionQuadCensus.noteIssuedCommand(
                                desc.sectionX(), desc.sectionY(), desc.sectionZ(), layer,
                                plan[base + 3], plan[base + 1], plan[base] / 6, slot, false);
                    }
                    int g = generalIdx[e];
                    if (g >= 0) {
                        int base = g * 4;
                        org.soutalab.facet.vulkan.SectionQuadCensus.noteIssuedCommand(
                                desc.sectionX(), desc.sectionY(), desc.sectionZ(), layer,
                                plan[base + 3], plan[base + 1], plan[base] / 6, slot, false);
                    }
                }
            }
        } else {
        for (int e = 0; e < emissionCount; e++) {
            if (tdsBrackets) org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsWalkFetch");
            int i = translucent ? sort.order[e] : layerEmission[e];
            SectionDesc desc = cacheDescs[i];
            int slot = cacheSlots[i];
            TerrainSectionStore.LayerRange range = cacheRanges[i][layer];
            // R-125 discriminator instrument 2 (CPU path): the commands actually issued
            // for a watched section's slot, captured where they are emitted - the packed
            // array the sink consumes is exactly this (firstQuad, count, slot, stream).
            boolean watched = anyWatched && org.soutalab.facet.vulkan.SectionQuadCensus.isWatched(
                    desc.sectionX(), desc.sectionY(), desc.sectionZ());
            if (tdsBrackets) org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsWalkFetch");
            if (translucent && sort.planCount[e] > 0) {
                // The section's in-section plan: copy its prebuilt runs into the packed
                // stream. The census notes the runs actually issued, as it does below.
                int planStart = sort.planStart[e] * 4;
                int planCommands = sort.planCount[e];
                if (tdsBrackets) org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsEmitPlanCopy");
                System.arraycopy(sort.plan, planStart, packed, count * 4,
                        planCommands * 4);
                if (tdsBrackets) org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsEmitPlanCopy");
                if (watched) {
                    for (int c = 0; c < planCommands; c++) {
                        int base = planStart + c * 4;
                        org.soutalab.facet.vulkan.SectionQuadCensus.noteIssuedCommand(
                                desc.sectionX(), desc.sectionY(), desc.sectionZ(), layer,
                                sort.plan[base + 3], sort.plan[base + 1],
                                sort.plan[base] / 6, slot, false);
                    }
                }
                count += planCommands;
                quads += sort.planQuads[e];
                continue;
            }
            if (range.axisQuadCount() > 0) {
                if (tdsBrackets) org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsWalkAxis");
                int baseQuad = (int) (desc.axisSlabOffset() / 16L) + range.axisQuadOffset();
                int[] fc = faceCullActive ? cacheFaceCounts[i] : null;
                if (fc != null) {
                    if (tdsBrackets) org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsWalkAxisCull");
                    int fcBase = layer * 6;
                    // prodscan6: the non-shadow mask was precomputed at cache
                    // build time from this same pose and section (see faceVisMask);
                    // the shadow pass keeps its light-side keep mask.
                    int visMask = kind.isShadow() ? shadowFaceKeepMask : cacheVisMask[i];
                    int runStart = -1;
                    int runQuads = 0;
                    int cursor = baseQuad;
                    for (int f = 0; f < 6; f++) {
                        int n = fc[fcBase + f];
                        if (n > 0) {
                            if ((visMask & (1 << f)) != 0) {
                                if (runStart < 0) {
                                    runStart = cursor;
                                }
                                runQuads += n;
                            } else if (runQuads > 0) {
                                emit(count++, runQuads, runStart, slot, 0);
                                if (watched) {
                                    org.soutalab.facet.vulkan.SectionQuadCensus.noteIssuedCommand(
                                            desc.sectionX(), desc.sectionY(), desc.sectionZ(), layer, 0,
                                            runStart, runQuads, slot, false);
                                }
                                quads += runQuads;
                                runStart = -1;
                                runQuads = 0;
                            }
                            cursor += n;
                        }
                    }
                    if (runQuads > 0) {
                        emit(count++, runQuads, runStart, slot, 0);
                        if (watched) {
                            org.soutalab.facet.vulkan.SectionQuadCensus.noteIssuedCommand(
                                    desc.sectionX(), desc.sectionY(), desc.sectionZ(), layer, 0,
                                    runStart, runQuads, slot, false);
                        }
                        quads += runQuads;
                    }
                    if (tdsBrackets) org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsWalkAxisCull");
                } else {
                    emit(count++, range.axisQuadCount(), baseQuad, slot, 0);
                    if (watched) {
                        org.soutalab.facet.vulkan.SectionQuadCensus.noteIssuedCommand(
                                desc.sectionX(), desc.sectionY(), desc.sectionZ(), layer, 0,
                                baseQuad, range.axisQuadCount(), slot, false);
                    }
                    quads += range.axisQuadCount();
                }
                if (tdsBrackets) org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsWalkAxis");
            }
            if (range.generalQuadCount() > 0) {
                if (tdsBrackets) org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsWalkGeneral");
                int index = groupStreams ? generalBase + generalCount++ : count++;
                int firstQuad = (int) (desc.generalSlabOffset() / GeneralQuad.BYTE_SIZE)
                        + range.generalQuadOffset();
                emit(index, range.generalQuadCount(), firstQuad, slot, 1);
                if (watched) {
                    org.soutalab.facet.vulkan.SectionQuadCensus.noteIssuedCommand(
                            desc.sectionX(), desc.sectionY(), desc.sectionZ(), layer, 1,
                            firstQuad, range.generalQuadCount(), slot, false);
                }
                quads += range.generalQuadCount();
                if (tdsBrackets) org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsWalkGeneral");
            }
        }
        }
        if (translucent && !anyWatched && !useTranslucentCache) {
            int wordsNeeded = count * 4;
            if (sort.cachedPacked.length < wordsNeeded) {
                sort.cachedPacked = new int[Math.max(wordsNeeded, 16)];
            }
            if (wordsNeeded > 0) {
                System.arraycopy(packed, 0, sort.cachedPacked, 0, wordsNeeded);
            }
            sort.cachedCommandCount = count;
            sort.cachedQuads = quads;
            sort.cachedPackedValid = true;
            sort.cachedPackedEpoch++;
        }
        org.soutalab.facet.vulkan.FramePassTimings.end("tdsEmitWalk");
        if (generalCount > 0) {
            org.soutalab.facet.vulkan.FramePassTimings.begin("tdsEmitCompact");
            System.arraycopy(drawPacked, generalBase * 4, drawPacked, count * 4, generalCount * 4);
            org.soutalab.facet.vulkan.FramePassTimings.end("tdsEmitCompact");
            count += generalCount;
        }
        org.soutalab.facet.vulkan.FramePassTimings.end("tdsEmit");
        org.soutalab.facet.vulkan.FramePassTimings.begin("tdsSinkDraw");
        TerrainStageProgram generalVariant = program.generalStreamVariant();
        if (generalVariant == null) {
            // A zero-command pass binds and submits nothing: every draw seat binds
            // its own program before drawing, so no later seat can observe the
            // skipped bind, and the sink's per-frame indirect cursor reset is keyed
            // on the frame id, so it still runs ahead of this frame's first
            // non-empty draw.
            if (count > 0) {
                cmd.bindTerrainProgram(program);
                drawSink.draw(cmd, kind, drawPacked, 0, count);
                if (kind == TerrainPassKind.MAIN_CUTOUT) {
                    // Single-program shape: the streams share one program, so the
                    // census can only file the emitted split (no suppression seat
                    // exists here - the group dispatch below is the split seat).
                    long axisQ = 0L;
                    long generalQ = 0L;
                    for (int i = 0; i < count; i++) {
                        if (drawPacked[i * 4 + 3] != 0) {
                            generalQ += drawPacked[i * 4] / 6;
                        } else {
                            axisQ += drawPacked[i * 4] / 6;
                        }
                    }
                    org.soutalab.facet.vulkan.CutoutStreamCensus.noteCpuEmitted(
                            axisQ, generalQ, 0L, 0L);
                }
            }
        } else {
            // Method A (diagnosis T0-2): the axis and general streams unpack
            // through different fetch programs, so the variant is bound per
            // maximal same-stream run group and the sink draws each group under
            // its own binding. Grouped kinds cost at most two binds; translucent
            // kinds keep their back-to-front section order, one bind per run group.
            org.soutalab.facet.vulkan.FramePassTimings.begin("tdsSinkGroupDispatch");
            int start = 0;
            while (start < count) {
                boolean general = drawPacked[start * 4 + 3] != 0;
                int end = start + 1;
                while (end < count && (drawPacked[end * 4 + 3] != 0) == general) {
                    end++;
                }
                cmd.bindTerrainProgram(general ? generalVariant : program);
                // q-facet-v040-2460 census: the suppression arm drops this stream
                // group's MAIN_CUTOUT draws; the group quad totals are filed as
                // emitted or suppressed so the leg can prove the seat fired.
                boolean cutoutSuppressed = kind == TerrainPassKind.MAIN_CUTOUT
                        && org.soutalab.facet.vulkan.CutoutStreamCensus.suppresses(
                                general ? org.soutalab.facet.vulkan.CutoutStreamCensus.STREAM_GENERAL
                                        : org.soutalab.facet.vulkan.CutoutStreamCensus.STREAM_AXIS);
                if (kind == TerrainPassKind.MAIN_CUTOUT) {
                    long groupQuads = 0L;
                    for (int i = start; i < end; i++) {
                        groupQuads += drawPacked[i * 4] / 6;
                    }
                    org.soutalab.facet.vulkan.CutoutStreamCensus.noteCpuEmitted(
                            !general && !cutoutSuppressed ? groupQuads : 0L,
                            general && !cutoutSuppressed ? groupQuads : 0L,
                            !general && cutoutSuppressed ? groupQuads : 0L,
                            general && cutoutSuppressed ? groupQuads : 0L);
                }
                if (!cutoutSuppressed) {
                    drawSink.draw(cmd, kind, drawPacked, start, end - start);
                }
                start = end;
            }
            org.soutalab.facet.vulkan.FramePassTimings.end("tdsSinkGroupDispatch");
        }
        lastVisibleSections = cacheCount;
        lastDrawnQuads = quads;
        noteTdsCounts(translucentOnly, cacheRebuilt, mainPoseHysteresisHit, !kind.isShadow(), count, quads);
        Lane1SinkTrace.noteCpuPass(kind.isShadow() ? world.shadowFrameId() : world.mainFrameId(),
                layer, count, quads);
        ShadowVertexCensus.noteStagePass(kind.isShadow(), count, quads);
        if (kind.isShadow() && !translucent) {
            ShadowVertexCensus.noteCpuShadowCullSample(
                    activeFrameId, store.slotView().activeCount, cacheCount, count, quads);
        }
        org.soutalab.facet.vulkan.FramePassTimings.end("tdsSinkDraw");
    }

    /**
     * q-facet-v040-0571: samples the set sizes the tds trio's cost is a function
     * of (candidate slots scanned by the cache build, visible sections walked
     * by the emit, commands/quads handed to the sink) and, every
     * {@link #TDS_COUNT_WINDOW_CALLS} calls, prints one FACET_TDS_COUNTS line
     * with the window means and the candidate maximum. A rising candidate mean
     * or maximum across windows is resident-set accumulation; a flat candidate
     * mean with rising visible/commands is scene density along the path.
     * Gated on the passSplit switch so paired-KPI runs without the split pay
     * only three field adds per call.
     */
    private void noteTdsCounts(boolean translucentOnly, boolean cacheRebuilt,
                               boolean hysteresisHit, boolean hysteresisEligible,
                               int commands, long quads) {
        if (!org.soutalab.facet.vulkan.FramePassTimings.passSplitEnabled()) {
            return;
        }
        TerrainSectionStore.SlotView view = world.store().slotView();
        int candidate = translucentOnly ? view.translucentCount : view.activeCount;
        tdsCountCalls++;
        tdsCandidateSum += candidate;
        if (candidate > tdsCandidateMax) {
            tdsCandidateMax = candidate;
        }
        tdsVisibleSum += cacheCount;
        tdsCommandSum += commands;
        tdsQuadSum += quads;
        if (cacheRebuilt) {
            tdsRebuilds++;
        }
        // q-facet-v040-1701: the hysteresis outcome of this call. Eligible
        // calls are the non-shadow ones (the main-pose hysteresis only exists
        // there): a hit is an eligible call it served without a rebuild, a
        // miss is an eligible call that still rebuilt.
        if (hysteresisEligible) {
            if (hysteresisHit) {
                tdsHysteresisHits++;
            } else if (cacheRebuilt) {
                tdsHysteresisMisses++;
            }
        }
        if (tdsCountCalls >= TDS_COUNT_WINDOW_CALLS) {
            // Periodic telemetry is opt-in (PeriodicLog, default off); the window resets either way.
            if (org.soutalab.facet.vulkan.PeriodicLog.enabled()) {
                System.out.println("[Facet] FACET_TDS_COUNTS calls=" + tdsCountCalls
                        + " candidateMean=" + (tdsCandidateSum / tdsCountCalls)
                        + " candidateMax=" + tdsCandidateMax
                        + " slotHighWater=" + view.slotHighWater
                        + " visibleMean=" + (tdsVisibleSum / tdsCountCalls)
                        + " commandsMean=" + (tdsCommandSum / tdsCountCalls)
                        + " quadsMean=" + (tdsQuadSum / tdsCountCalls)
                        + " rebuilds=" + tdsRebuilds
                        + " rebuildRatePermille=" + (tdsRebuilds * 1000L / tdsCountCalls)
                        + " hysteresisHits=" + tdsHysteresisHits
                        + " hysteresisMisses=" + tdsHysteresisMisses
                        + " hysteresisMissRatePermille="
                        + ((tdsHysteresisHits + tdsHysteresisMisses) == 0L ? 0L
                            : tdsHysteresisMisses * 1000L / (tdsHysteresisHits + tdsHysteresisMisses))
                        + " planUses=" + tdsPlanUses
                        + " planFallbacks=" + tdsPlanFallbacks);
            }
            tdsCountCalls = 0L;
            tdsCandidateSum = 0L;
            tdsCandidateMax = 0;
            tdsVisibleSum = 0L;
            tdsCommandSum = 0L;
            tdsQuadSum = 0L;
            tdsRebuilds = 0L;
            tdsHysteresisHits = 0L;
            tdsHysteresisMisses = 0L;
            tdsPlanUses = 0L;
            tdsPlanFallbacks = 0L;
        }
    }

    private void emit(int index, int quadCount, int firstQuad, int slot, int stream) {
        int base = index * 4;
        packed[base] = quadCount * 6;
        packed[base + 1] = firstQuad;
        packed[base + 2] = slot;
        packed[base + 3] = stream;
    }

    /**
     * Arms the opaque plans for a fresh cache (q-facet-v040-0712): the
     * per-layer walks are NOT run here. A layer's plan is built by
     * {@link #buildOpaquePlanLayer} on the first opaque pass that emits that
     * layer against this cache, so a cache whose frames only ever draw one
     * layer never pays the other layer's walk. The build inputs are the
     * cache contents plus the pass's pose and shadow-ness, which the cache
     * key pins to the build-time values for every emit on this cache, so the
     * lazily built plan is the build-time plan, word for word.
     */
    private void prepareOpaquePlans(boolean translucentOnly) {
        opaquePlanValid = !translucentOnly;
        // comp-tds: when the rebuild proved its derived structures identical
        // to the previous build's (opaquePlanReuseOk), the previous plans are
        // still the exact plans this cache would build, so their built flags
        // stand and no layer pays a rebuild walk on its first pass.
        if (!opaquePlanReuseOk) {
            opaquePlanBuilt[0] = false;
            opaquePlanBuilt[1] = false;
        }
        opaquePlanReuseOk = false;
    }

    /**
     * Runs the opaque emit walk once for one layer and stores the result as
     * that layer's emission plan (see the opaquePlan field comment for the
     * equivalence argument). Mirrors the walk in the pass method statement
     * for statement: same visit order (the layer emission list), same
     * face-run merging under the same masks (the shadow keep mask is a pure
     * function of the pose, which the cache key pins for every emit on this
     * cache), and the general commands placed after all axis commands, which
     * is where the walk's compaction moved them. The plan buffer and the
     * per-entry tables are the layer's capacity buffers: the build writes
     * into the existing arrays and only grows them, so a rebuild allocates
     * nothing once the buffers have reached the working size.
     */
    private final int[] ftbBucketCounts = new int[32];
    private int[] ftbScratchEntries = new int[0];
    private byte[] ftbScratchBuckets = new byte[0];

    private void buildOpaquePlanLayer(int li, CameraPose pose, boolean shadowPass) {
        opaquePlanFaceBucketCulling[li] = faceBucketCulling;
        boolean faceCullActive = pose != null && (shadowPass || faceBucketCulling);
        int shadowFaceKeepMask = shadowPass && pose != null
                ? ShadowCullGpuParams.faceKeepMask(pose) : 0;
        int emissionCount = cacheLayerEmissionCount[li];
        int[] entries = cacheLayerEmission[li];
        // Wave 3J: O(N) 32-bucket front-to-back sort for main opaque layers (Early-Z on CPU-emitted GPUs).
        if (!shadowPass && pose != null && emissionCount > 1) {
            if (ftbScratchEntries.length < emissionCount) {
                ftbScratchEntries = new int[Math.max(emissionCount, ftbScratchEntries.length * 2)];
                ftbScratchBuckets = new byte[ftbScratchEntries.length];
            }
            java.util.Arrays.fill(ftbBucketCounts, 0);
            int camXi = (int) Math.floor(pose.x());
            int camYi = (int) Math.floor(pose.y());
            int camZi = (int) Math.floor(pose.z());
            for (int e = 0; e < emissionCount; e++) {
                SectionDesc d = cacheDescs[entries[e]];
                int dx = (d.sectionX() << 4) + 8 - camXi;
                int dy = (d.sectionY() << 4) + 8 - camYi;
                int dz = (d.sectionZ() << 4) + 8 - camZi;
                int b = (dx * dx + dy * dy + dz * dz) >>> 11;
                if (b > 31) b = 31;
                ftbScratchBuckets[e] = (byte) b;
                ftbBucketCounts[b]++;
            }
            int acc = 0;
            for (int b = 0; b < 32; b++) {
                int c = ftbBucketCounts[b];
                ftbBucketCounts[b] = acc;
                acc += c;
            }
            for (int e = 0; e < emissionCount; e++) {
                int b = ftbScratchBuckets[e];
                ftbScratchEntries[ftbBucketCounts[b]++] = entries[e];
            }
            System.arraycopy(ftbScratchEntries, 0, entries, 0, emissionCount);
        }
        int[] axisStart = opaquePlanEntryAxisStart[li];
        if (axisStart == null || axisStart.length < emissionCount + 1) {
            axisStart = new int[Math.max(emissionCount + 1,
                    Math.max(16, axisStart == null ? 0 : axisStart.length * 2))];
            opaquePlanEntryAxisStart[li] = axisStart;
        }
        int[] general = opaquePlanEntryGeneral[li];
        if (general == null || general.length < emissionCount) {
            general = new int[Math.max(emissionCount,
                    Math.max(16, general == null ? 0 : general.length * 2))];
            opaquePlanEntryGeneral[li] = general;
        }
        int cmds = 0;
        long quads = 0L;
        for (int e = 0; e < emissionCount; e++) {
            axisStart[e] = cmds;
            int i = entries[e];
            SectionDesc desc = cacheDescs[i];
            int slot = cacheSlots[i];
            TerrainSectionStore.LayerRange range = cacheRanges[i][li];
            if (range.axisQuadCount() > 0) {
                int baseQuad = (int) (desc.axisSlabOffset() / 16L) + range.axisQuadOffset();
                int[] fc = faceCullActive ? cacheFaceCounts[i] : null;
                if (fc != null) {
                    int fcBase = li * 6;
                    int visMask = shadowPass ? shadowFaceKeepMask : cacheVisMask[i];
                    int runStart = -1;
                    int runQuads = 0;
                    int cursor = baseQuad;
                    for (int f = 0; f < 6; f++) {
                        int n = fc[fcBase + f];
                        if (n > 0) {
                            if ((visMask & (1 << f)) != 0) {
                                if (runStart < 0) {
                                    runStart = cursor;
                                }
                                runQuads += n;
                            } else if (runQuads > 0) {
                                cmds = planEmit(li, cmds, runQuads, runStart, slot, 0);
                                quads += runQuads;
                                runStart = -1;
                                runQuads = 0;
                            }
                            cursor += n;
                        }
                    }
                    if (runQuads > 0) {
                        cmds = planEmit(li, cmds, runQuads, runStart, slot, 0);
                        quads += runQuads;
                    }
                } else {
                    cmds = planEmit(li, cmds, range.axisQuadCount(), baseQuad, slot, 0);
                    quads += range.axisQuadCount();
                }
            }
        }
        axisStart[emissionCount] = cmds;
        for (int e = 0; e < emissionCount; e++) {
            int i = entries[e];
            TerrainSectionStore.LayerRange range = cacheRanges[i][li];
            if (range.generalQuadCount() > 0) {
                SectionDesc desc = cacheDescs[i];
                int firstQuad = (int) (desc.generalSlabOffset() / GeneralQuad.BYTE_SIZE)
                        + range.generalQuadOffset();
                general[e] = cmds;
                cmds = planEmit(li, cmds, range.generalQuadCount(), firstQuad, cacheSlots[i], 1);
                quads += range.generalQuadCount();
            } else {
                general[e] = -1;
            }
        }
        opaquePlanCommands[li] = cmds;
        opaquePlanQuads[li] = quads;
        if (opaquePlan[li] == null) {
            // q-facet-v040-0741: a layer whose emission produced no commands
            // at all (every entry's axis faces culled by the vis/keep mask
            // and no general quads) never reaches planEmit, so its buffer was
            // never allocated. The use site copies opaquePlan[layer]
            // unconditionally and System.arraycopy throws NPE on a null
            // source even at length 0, so guarantee the invariant here:
            // built implies non-null. planEmit grows the empty buffer on
            // demand, so the capacity-reuse shape is unchanged.
            opaquePlan[li] = new int[0];
        }
        opaquePlanBuilt[li] = true;
    }

    private int planEmit(int layer, int index, int quadCount, int firstQuad, int slot, int stream) {
        int[] buf = opaquePlan[layer];
        if (buf == null || buf.length < (index + 1) * 4) {
            buf = Arrays.copyOf(buf == null ? new int[0] : buf,
                    Math.max((index + 1) * 4,
                            Math.max(16, (buf == null ? 0 : buf.length) * 2)));
            opaquePlan[layer] = buf;
        }
        int base = index * 4;
        buf[base] = quadCount * 6;
        buf[base + 1] = firstQuad;
        buf[base + 2] = slot;
        buf[base + 3] = stream;
        return index + 1;
    }

    private static boolean isTranslucent(TerrainPassKind kind) {
        return kind == TerrainPassKind.MAIN_TRANSLUCENT
                || kind == TerrainPassKind.SHADOW_TRANSLUCENT;
    }

    /**
     * (Re)builds the translucent emission order over the current visible cache. Runs
     * when the camera moved at least one block from the sort origin, when the store's
     * translucent generation moved (an upload or removal touched a section carrying
     * translucent quads), or when the visible cache's translucent fingerprint changed;
     * the origin itself only advances on the move, so a rebuild re-measures against
     * the same reference and the order of surviving sections is stable. The origin,
     * the fingerprint and the result belong to ONE pass's state, so the other pass's
     * camera and visible set cannot force this one to re-sort.
     */
    private void ensureTranslucentOrder(TranslucentOrder state, CameraPose pose,
                                        long translucentGeneration) {
        double dx = pose.x() - state.originX;
        double dy = pose.y() - state.originY;
        double dz = pose.z() - state.originZ;
        boolean moved = !state.originSet || dx * dx + dy * dy + dz * dz >= 1.0;
        if (!moved && translucentGeneration == state.sortedTranslucentGeneration
                && translucentVisibleCount == state.sortedVisibleCount
                && translucentVisibleHash == state.sortedVisibleHash) {
            return;
        }
        boolean canReusePacked = state.cachedPackedValid
                && translucentGeneration == state.sortedTranslucentGeneration
                && translucentVisibleCount == state.sortedVisibleCount
                && translucentVisibleHash == state.sortedVisibleHash;
        int prevCount = state.count;
        int prevPlanTotal = state.planCommandTotal;
        if (canReusePacked) {
            if (state.prevOrder.length < prevCount) {
                state.prevOrder = new int[Math.max(prevCount, Math.max(16, state.prevOrder.length * 2))];
            }
            System.arraycopy(state.order, 0, state.prevOrder, 0, prevCount);
            int prevPlanInts = prevPlanTotal * 4;
            if (state.prevPlan.length < prevPlanInts) {
                state.prevPlan = new int[Math.max(prevPlanInts, Math.max(64, state.prevPlan.length * 2))];
            }
            System.arraycopy(state.plan, 0, state.prevPlan, 0, prevPlanInts);
        }
        if (moved) {
            state.originX = pose.x();
            state.originY = pose.y();
            state.originZ = pose.z();
            state.originSet = true;
        }
        if (state.order.length < cacheCount) {
            int capacity = Math.max(cacheCount, Math.max(16, state.order.length * 2));
            state.order = Arrays.copyOf(state.order, capacity);
            state.orderScratch = new int[capacity];
            state.distances = Arrays.copyOf(state.distances, capacity);
            state.distanceScratch = new double[capacity];
        }
        int count = 0;
        for (int i = 0; i < cacheCount; i++) {
            TerrainSectionStore.LayerRange range =
                    cacheRanges[i][TerrainSectionStore.LAYER_TRANSLUCENT];
            if (range.axisQuadCount() == 0 && range.generalQuadCount() == 0) {
                continue;
            }
            SectionDesc desc = cacheDescs[i];
            double cx = desc.sectionX() * 16.0 + 8.0 - state.originX;
            double cy = desc.sectionY() * 16.0 + 8.0 - state.originY;
            double cz = desc.sectionZ() * 16.0 + 8.0 - state.originZ;
            state.order[count] = i;
            state.distances[count] = cx * cx + cy * cy + cz * cz;
            count++;
        }
        mergeSortBackToFront(state, 0, count);
        state.count = count;
        state.sortedTranslucentGeneration = translucentGeneration;
        state.sortedVisibleCount = translucentVisibleCount;
        state.sortedVisibleHash = translucentVisibleHash;
        state.rebuilds++;
        buildTranslucentPlans(state, count, translucentGeneration);
        boolean contentEqual = canReusePacked
                && count == prevCount
                && state.planCommandTotal == prevPlanTotal
                && Arrays.equals(state.order, 0, count, state.prevOrder, 0, count)
                && Arrays.equals(state.plan, 0, state.planCommandTotal * 4,
                        state.prevPlan, 0, prevPlanTotal * 4);
        if (contentEqual) {
            state.packedReuseOnEqualOrder++;
        } else {
            state.cachedPackedValid = false;
        }
    }

    /**
     * How many times the main or the shadow translucent pass rebuilt its order (one
     * re-sort plus one plan rebuild). A pass that keeps its order does not count.
     */
    int translucentSortRebuilds(TerrainPassKind kind) {
        return (int) (kind.isShadow() ? shadowTranslucent : mainTranslucent).rebuilds;
    }

    long translucentPackedReuseOnEqualOrder(TerrainPassKind kind) {
        return (kind.isShadow() ? shadowTranslucent : mainTranslucent).packedReuseOnEqualOrder;
    }

    /**
     * Builds the in-section emission plans for the current translucent order (BH-02):
     * for each entry whose section carries two or more translucent quads and has retained
     * centroids, the section's quads - axis quads numbered {@code 0..axisCount-1} in slab
     * order, general quads {@code axisCount..} - are sorted back-to-front by squared
     * distance from the sort origin to the quad centroid, ties keeping slab order, and
     * merged into maximal runs of slab-consecutive quads of one stream. Each run becomes
     * one packed command carrying the run's true firstQuad, so every fetch (quad record,
     * auxiliary columns - all indexed from the absolute quad index) reads exactly the
     * geometry it read before; only the issue order changes. Entries that do not qualify
     * keep plan count 0 and emit their layer ranges directly - including coplanar
     * sections (W2): when every translucent quad of a section lies on one plane, the
     * in-section order cannot change the blended result, so the section emits its one
     * or two range commands instead of up to one command per quad (a full water
     * section was 256).
     * <p>
     * The known worst case is a section whose sorted order alternates streams or slab
     * neighbours per quad: it produces one command per quad and, under a program pair
     * (Method A), one bind group per run. That is bounded by the section's translucent
     * quad count, and the sink's indirect budget falls back to direct draws past it -
     * the same fallback the unplanned emission already uses.
     */
    private void buildTranslucentPlans(TranslucentOrder state, int entries, long translucentGeneration) {
        if (state.planStart.length < entries) {
            int capacity = Math.max(entries, Math.max(16, state.planStart.length * 2));
            state.planStart = Arrays.copyOf(state.planStart, capacity);
            state.planCount = Arrays.copyOf(state.planCount, capacity);
            state.planQuads = Arrays.copyOf(state.planQuads, capacity);
        }
        int planUsed = 0;
        for (int e = 0; e < entries; e++) {
            state.planStart[e] = -1;
            state.planCount[e] = 0;
            state.planQuads[e] = 0L;
            int i = state.order[e];
            TerrainSectionStore.LayerRange range =
                    cacheRanges[i][TerrainSectionStore.LAYER_TRANSLUCENT];
            int axisCount = range.axisQuadCount();
            int quadCount = axisCount + range.generalQuadCount();
            float[] centroids = cacheCentroids[i];
            if (quadCount < 2 || cacheCoplanar[i] || state.distances[e] > 6400.0
                    || centroids == null || centroids.length < quadCount * 3) {
                continue;
            }
            SectionDesc desc = cacheDescs[i];
            int slot = cacheSlots[i];
            int axisBase = (int) (desc.axisSlabOffset() / 16L) + range.axisQuadOffset();
            int generalBase = (int) (desc.generalSlabOffset() / GeneralQuad.BYTE_SIZE)
                    + range.generalQuadOffset();
            CachedSectionPlan cached = (slot >= 0 && slot < state.sectionPlanCache.length)
                    ? state.sectionPlanCache[slot] : null;
            if (cached != null
                    && cached.generation == translucentGeneration
                    && cached.quadCount == quadCount
                    && cached.axisBase == axisBase
                    && cached.generalBase == generalBase) {
                double mdx = state.originX - cached.originX;
                double mdy = state.originY - cached.originY;
                double mdz = state.originZ - cached.originZ;
                double moveSq = mdx * mdx + mdy * mdy + mdz * mdz;
                if (moveSq == 0.0 || moveSq < cached.safeRadiusSq) {
                    int runCount = cached.packedRunWords >>> 2;
                    int neededInts = (planUsed + runCount) * 4;
                    if (state.plan.length < neededInts) {
                        int capacity = Math.max(neededInts, Math.max(64, state.plan.length * 2));
                        state.plan = Arrays.copyOf(state.plan, capacity);
                    }
                    System.arraycopy(cached.packedRuns, 0, state.plan, planUsed * 4, cached.packedRunWords);
                    state.planStart[e] = planUsed;
                    state.planCount[e] = runCount;
                    state.planQuads[e] = quadCount;
                    planUsed += runCount;
                    state.sectionPlanCacheHits++;
                    continue;
                }
            }
            if (state.quadOrder.length < quadCount) {
                int capacity = Math.max(quadCount, Math.max(16, state.quadOrder.length * 2));
                state.quadOrder = Arrays.copyOf(state.quadOrder, capacity);
                state.quadOrderScratch = new int[capacity];
                state.quadDistances = Arrays.copyOf(state.quadDistances, capacity);
                state.quadDistanceScratch = new double[capacity];
            }
            double baseX = desc.sectionX() * 16.0 - state.originX;
            double baseY = desc.sectionY() * 16.0 - state.originY;
            double baseZ = desc.sectionZ() * 16.0 - state.originZ;
            for (int q = 0; q < quadCount; q++) {
                double dx = baseX + centroids[q * 3];
                double dy = baseY + centroids[q * 3 + 1];
                double dz = baseZ + centroids[q * 3 + 2];
                state.quadOrder[q] = q;
                state.quadDistances[q] = dx * dx + dy * dy + dz * dz;
            }
            mergeSortQuadsBackToFront(state, 0, quadCount);
            // Exact triangle-inequality safe radius: no pair of distinct-centroid quads can flip
            // order while the camera stays strictly within 0.499 * min_k (r_{k-1} - r_k).
            double minGap = Double.POSITIVE_INFINITY;
            double prevDist = Math.sqrt(state.quadDistances[0]);
            for (int s = 1; s < quadCount; s++) {
                double curDist = Math.sqrt(state.quadDistances[s]);
                if (state.quadDistances[s - 1] == state.quadDistances[s]) {
                    int qa = state.quadOrder[s - 1] * 3;
                    int qb = state.quadOrder[s] * 3;
                    if (centroids[qa] != centroids[qb]
                            || centroids[qa + 1] != centroids[qb + 1]
                            || centroids[qa + 2] != centroids[qb + 2]) {
                        minGap = 0.0;
                        break;
                    }
                } else {
                    double gap = prevDist - curDist;
                    if (gap < minGap) {
                        minGap = gap;
                    }
                }
                prevDist = curDist;
            }
            double safeRadius = (minGap > 0.0 && Double.isFinite(minGap)) ? 0.499 * minGap : 0.0;
            int start = planUsed;
            int runStart = 0;
            for (int s = 1; s <= quadCount; s++) {
                boolean continues = false;
                if (s < quadCount) {
                    int prev = state.quadOrder[s - 1];
                    int current = state.quadOrder[s];
                    // A run continues while the sorted sequence walks one stream's slab
                    // range in ascending steps of one quad.
                    continues = current == prev + 1
                            && (current < axisCount) == (prev < axisCount);
                }
                if (continues) {
                    continue;
                }
                int first = state.quadOrder[runStart];
                int runLength = s - runStart;
                if (state.plan.length < (planUsed + 1) * 4) {
                    int capacity = Math.max((planUsed + 1) * 4,
                            Math.max(64, state.plan.length * 2));
                    state.plan = Arrays.copyOf(state.plan, capacity);
                }
                int base = planUsed * 4;
                state.plan[base] = runLength * 6;
                state.plan[base + 1] = first < axisCount
                        ? axisBase + first
                        : generalBase + (first - axisCount);
                state.plan[base + 2] = slot;
                state.plan[base + 3] = first < axisCount ? 0 : 1;
                planUsed++;
                runStart = s;
            }
            int runCount = planUsed - start;
            state.planStart[e] = start;
            state.planCount[e] = runCount;
            state.planQuads[e] = quadCount;

            if (slot >= 0) {
                if (slot >= state.sectionPlanCache.length) {
                    int newLen = Math.max(slot + 1, Math.max(16, state.sectionPlanCache.length * 2));
                    state.sectionPlanCache = Arrays.copyOf(state.sectionPlanCache, newLen);
                }
                CachedSectionPlan entry = cached != null ? cached : new CachedSectionPlan();
                entry.generation = translucentGeneration;
                entry.originX = state.originX;
                entry.originY = state.originY;
                entry.originZ = state.originZ;
                entry.safeRadiusSq = safeRadius * safeRadius;
                entry.quadCount = quadCount;
                entry.axisBase = axisBase;
                entry.generalBase = generalBase;
                int packedLen = runCount * 4;
                if (entry.packedRuns == null || entry.packedRuns.length < packedLen) {
                    int capacity = Math.max(packedLen,
                            Math.max(16, (entry.packedRuns == null ? 0 : entry.packedRuns.length) * 2));
                    entry.packedRuns = new int[capacity];
                }
                entry.packedRunWords = packedLen;
                System.arraycopy(state.plan, start * 4, entry.packedRuns, 0, packedLen);
                state.sectionPlanCache[slot] = entry;
            }
        }
        state.planCommandTotal = planUsed;
    }

    /**
     * Stable merge sort of {@code state.quadOrder[lo, hi)} by descending squared
     * distance in {@code state.quadDistances}; equal distances keep slab order (the merge
     * takes the left run on ties), so coplanar neighbours never swap between rebuilds.
     */
    private static final int MERGE_SORT_INSERTION_CUTOFF = 16;

    /**
     * Stable descending sort of parallel {@code (order, distances)} arrays over {@code [lo, hi)}.
     * Uses stable insertion sort for subarrays shorter than {@link #MERGE_SORT_INSERTION_CUTOFF}
     * and skips the scratch copy + merge pass when the two halves are already ordered
     * ({@code distances[mid - 1] >= distances[mid]}), preserving exact tie stability.
     */
    static void mergeSortDescendingStable(int[] order, double[] distances,
                                          int[] orderScratch, double[] distanceScratch,
                                          int lo, int hi) {
        int len = hi - lo;
        if (len < MERGE_SORT_INSERTION_CUTOFF) {
            for (int i = lo + 1; i < hi; i++) {
                int ord = order[i];
                double dist = distances[i];
                int j = i - 1;
                while (j >= lo && distances[j] < dist) {
                    order[j + 1] = order[j];
                    distances[j + 1] = distances[j];
                    j--;
                }
                order[j + 1] = ord;
                distances[j + 1] = dist;
            }
            return;
        }
        int mid = (lo + hi) >>> 1;
        mergeSortDescendingStable(order, distances, orderScratch, distanceScratch, lo, mid);
        mergeSortDescendingStable(order, distances, orderScratch, distanceScratch, mid, hi);
        if (distances[mid - 1] >= distances[mid]) {
            return;
        }
        // Copy only the left half into scratch; the right half is read in place.
        // The write cursor k always trails the right-read cursor j while any left
        // element remains, so in-place right reads are never overwritten early.
        // When the left run is exhausted k == j, so the remaining right tail is
        // already in its final position and needs no copy back.
        System.arraycopy(order, lo, orderScratch, lo, mid - lo);
        System.arraycopy(distances, lo, distanceScratch, lo, mid - lo);
        int i = lo;
        int j = mid;
        int k = lo;
        while (i < mid && j < hi) {
            if (distanceScratch[i] >= distances[j]) {
                order[k] = orderScratch[i];
                distances[k] = distanceScratch[i];
                i++;
            } else {
                order[k] = order[j];
                distances[k] = distances[j];
                j++;
            }
            k++;
        }
        while (i < mid) {
            order[k] = orderScratch[i];
            distances[k] = distanceScratch[i];
            i++;
            k++;
        }
    }

    private void mergeSortQuadsBackToFront(TranslucentOrder state, int lo, int hi) {
        mergeSortDescendingStable(state.quadOrder, state.quadDistances,
                state.quadOrderScratch, state.quadDistanceScratch, lo, hi);
    }

    /**
     * Stable merge sort of {@code state.order[lo, hi)} by descending distance.
     * Candidates are collected in cache order, and the merge takes the left run on ties,
     * so equal-distance sections keep descriptor (key) order.
     */
    private void mergeSortBackToFront(TranslucentOrder state, int lo, int hi) {
        mergeSortDescendingStable(state.order, state.distances,
                state.orderScratch, state.distanceScratch, lo, hi);
    }

    private static final int OPAQUE_SORT_BUCKETS = 128;
    private final int[] opaqueBucketCounts = new int[OPAQUE_SORT_BUCKETS];
    private final int[] opaqueBucketOffsets = new int[OPAQUE_SORT_BUCKETS];

    /**
     * Sorts visible section cache indices {@code [0, count)} front-to-back (ascending
     * squared distance from {@code pose} to each section centre) for opaque passes
     * on the CPU visible-set path - main passes (MAIN_SOLID / MAIN_CUTOUT) with the
     * view pose, shadow passes (SHADOW_SOLID / SHADOW_CUTOUT) with the shadow camera
     * pose - improving Early-Z rejection for heavy shader-pack gbuffer shaders on
     * integrated GPUs where GPU cull/Hi-Z is disabled.
     * Uses a single-pass O(N) 128-bucket counting sort instead of O(N log N) merge sort.
     */
    /**
     * The face-culling visibility mask for one section under one pose: bit f is set
     * when face bucket f can face the camera. A pure function of (pose, section
     * coords) - the exact expression the emit walk used to recompute per section in
     * both opaque passes, now evaluated once per cache build (prodscan6).
     */
    private static int faceVisMask(double poseX, double poseY, double poseZ, SectionDesc desc) {
        double sx0 = desc.sectionX() * 16.0;
        double sy0 = desc.sectionY() * 16.0;
        double sz0 = desc.sectionZ() * 16.0;
        return (poseX > sx0 ? 1 : 0)
                | (poseX < sx0 + 16.0 ? 2 : 0)
                | (poseY > sy0 ? 4 : 0)
                | (poseY < sy0 + 16.0 ? 8 : 0)
                | (poseZ > sz0 ? 16 : 0)
                | (poseZ < sz0 + 16.0 ? 32 : 0);
    }

    private void buildOpaqueFrontToBackOrder(CameraPose pose, int count) {
        if (opaqueOrder.length < count) {
            int capacity = Math.max(count, Math.max(16, opaqueOrder.length * 2));
            opaqueOrder = new int[capacity];
            opaqueOrderScratch = new int[capacity];
        }
        double px = pose.x();
        double py = pose.y();
        double pz = pose.z();
        int[] bucketCounts = opaqueBucketCounts;
        Arrays.fill(bucketCounts, 0);
        int[] bucketOf = opaqueOrderScratch;
        // Bucket by quantized squared distance (~16-block radial bands up to ~32 chunks).
        // Using sqrt-free bit-width / linear-near + coarse-far mapping keeps near sections
        // finely ordered for Early-Z while remaining strictly O(N).
        for (int i = 0; i < count; i++) {
            SectionDesc desc = cacheDescs[i];
            double cx = desc.sectionX() * 16.0 + 8.0 - px;
            double cy = desc.sectionY() * 16.0 + 8.0 - py;
            double cz = desc.sectionZ() * 16.0 + 8.0 - pz;
            double dSq = cx * cx + cy * cy + cz * cz;
            int b;
            if (!(dSq > 0.0)) {
                b = 0;
            } else if (dSq < 16384.0) { // within 128 blocks: fine 64 buckets (256 sq-block steps)
                b = (int) (dSq * (1.0 / 256.0));
                if (b >= 64) {
                    b = 63;
                }
            } else if (dSq >= 16384.0 + (OPAQUE_SORT_BUCKETS - 64) * 4096.0) {
                b = OPAQUE_SORT_BUCKETS - 1;
            } else { // 128..512+ blocks: 64 coarse buckets
                b = 64 + (int) ((dSq - 16384.0) * (1.0 / 4096.0));
                if (b >= OPAQUE_SORT_BUCKETS) {
                    b = OPAQUE_SORT_BUCKETS - 1;
                }
            }
            bucketOf[i] = b;
            bucketCounts[b]++;
        }
        int[] offsets = opaqueBucketOffsets;
        int sum = 0;
        for (int b = 0; b < OPAQUE_SORT_BUCKETS; b++) {
            offsets[b] = sum;
            sum += bucketCounts[b];
        }
        for (int i = 0; i < count; i++) {
            opaqueOrder[offsets[bucketOf[i]]++] = i;
        }
    }

    private void mergeSortFrontToBack(int lo, int hi) {
        if (hi - lo < 2) {
            return;
        }
        int mid = (lo + hi) >>> 1;
        mergeSortFrontToBack(lo, mid);
        mergeSortFrontToBack(mid, hi);
        System.arraycopy(opaqueOrder, lo, opaqueOrderScratch, lo, hi - lo);
        System.arraycopy(opaqueDistances, lo, opaqueDistanceScratch, lo, hi - lo);
        int i = lo;
        int j = mid;
        int k = lo;
        while (i < mid && j < hi) {
            if (opaqueDistanceScratch[i] <= opaqueDistanceScratch[j]) {
                opaqueOrder[k] = opaqueOrderScratch[i];
                opaqueDistances[k] = opaqueDistanceScratch[i];
                i++;
            } else {
                opaqueOrder[k] = opaqueOrderScratch[j];
                opaqueDistances[k] = opaqueDistanceScratch[j];
                j++;
            }
            k++;
        }
        while (i < mid) {
            opaqueOrder[k] = opaqueOrderScratch[i];
            opaqueDistances[k] = opaqueDistanceScratch[i];
            i++;
            k++;
        }
        while (j < hi) {
            opaqueOrder[k] = opaqueOrderScratch[j];
            opaqueDistances[k] = opaqueDistanceScratch[j];
            j++;
            k++;
        }
    }

    @Override
    public void gatherShadowBlockEntities(FrustumPlanes shadowFrustum, BlockEntitySink sink) {
        CameraPose shadowOrigin = world.shadowPose();
        if (shadowOrigin == null) {
            throw new IllegalStateException("shadow block entities gathered before the shadow view was prepared");
        }
        world.forEachBlockEntityIn(shadowFrustum, shadowOrigin,
                entry -> sink.accept(entry.blockX(), entry.blockY(), entry.blockZ(), entry.typeId()));
    }

    @Override
    public String diagnosticsSummary() {
        return "lane1 terrain: sections=" + world.store().sectionCount()
                + " visible=" + lastVisibleSections
                + " lastPassQuads=" + lastDrawnQuads
                + " axisBytes=" + world.store().axisUsedBytes()
                + " generalBytes=" + world.store().generalUsedBytes()
                + " auxBytes=" + world.store().auxUsedBytes()
                + " blockEntities=" + world.blockEntityCount();
    }

    /** Pass kind to store layer: SOLID kinds draw layer 0, CUTOUT layer 1, TRANSLUCENT layer 2. */
    static int layerOf(TerrainPassKind kind) {
        return switch (kind) {
            case MAIN_SOLID, SHADOW_SOLID -> TerrainSectionStore.LAYER_SOLID;
            case MAIN_CUTOUT, SHADOW_CUTOUT -> TerrainSectionStore.LAYER_CUTOUT;
            case MAIN_TRANSLUCENT, SHADOW_TRANSLUCENT -> TerrainSectionStore.LAYER_TRANSLUCENT;
        };
    }
}
