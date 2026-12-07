package org.soutalab.facet.vulkan.terrain.lane1;

import org.soutalab.facet.core.FacetDebugFlags;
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
        // Instrument: how many times this pass rebuilt its order (one re-sort plus one plan
        // rebuild), read by the contract tests and useful in a leg's census.
        long rebuilds;
    }

    private final TranslucentOrder mainTranslucent = new TranslucentOrder();
    private final TranslucentOrder shadowTranslucent = new TranslucentOrder();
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
        int[] opaqueOrder = new int[0];
        int[] opaqueOrderScratch = new int[0];
        double[] opaqueDistances = new double[0];
        double[] opaqueDistanceScratch = new double[0];
        boolean opaqueOrderValid;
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
        s.opaqueOrder = opaqueOrder;
        s.opaqueOrderScratch = opaqueOrderScratch;
        s.opaqueDistances = opaqueDistances;
        s.opaqueDistanceScratch = opaqueDistanceScratch;
        s.opaqueOrderValid = opaqueOrderValid;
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
        opaqueOrder = s.opaqueOrder;
        opaqueOrderScratch = s.opaqueOrderScratch;
        opaqueDistances = s.opaqueDistances;
        opaqueDistanceScratch = s.opaqueDistanceScratch;
        opaqueOrderValid = s.opaqueOrderValid;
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

    /**
     * C-1 experiment (PRODVANSCOUT-2026-12-07): probe name under
     * {@code -Dfacet.debug.probes} that skips the main path's second frustum AABB
     * test in {@link #recordTerrainDrawsInScope}. Default off. NOT semantically
     * neutral: {@code SectionVisibilityGraph.runMainBfs} already tests every
     * reached cell except the camera section's 3x3x3 neighbourhood (Chebyshev
     * distance &le; 1, seed included), so the retest's only filtering effect is
     * on that neighbourhood. Skipping it admits up to 27 frustum-outside
     * near-camera sections into the visible cache: presented pixels are
     * unchanged (the GPU clips them), but the visible-cache instruments
     * (visible count, translucentVisibleHash, lastVisibleSections) change.
     * The delta is measured, not hidden: with the probe off,
     * {@code lastC1RetestRejected} counts exactly the sections the retest
     * filtered out of the last cache build; with it on,
     * {@code lastC1NearAdmitted} counts the admitted neighbourhood sections
     * (the superset the delta is drawn from). Both surface in
     * {@link #diagnosticsSummary()}.
     */
    static final String C1_SKIP_MAIN_RETEST_PROBE = "facet.terrain.c1SkipMainRetest";

    private final boolean c1SkipMainRetest;
    private int lastC1RetestRejected;
    private int lastC1NearAdmitted;

    public TerrainDrawStage(TerrainWorld world, TerrainCullStage cullStage, DrawSink drawSink) {
        this.world = world;
        this.drawSink = drawSink;
        // Resolved once at construction (probeBool re-scans the probes property
        // on every call; the stage is rebuilt with its frontend, so a changed
        // -D value still takes effect then).
        this.c1SkipMainRetest = FacetDebugFlags.probeBool(C1_SKIP_MAIN_RETEST_PROBE);
    }

    /** Whether the C-1 skip-retest experiment is armed on this stage. */
    public boolean c1SkipMainRetest() {
        return c1SkipMainRetest;
    }

    /** Sections the main-path retest rejected in the last cache build (probe off). */
    public int lastC1RetestRejected() {
        return lastC1RetestRejected;
    }

    /** Neighbourhood sections admitted without a retest in the last build (probe on). */
    public int lastC1NearAdmitted() {
        return lastC1NearAdmitted;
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
        int[] visBits = visibilityGraph.computeShadowVisibility(view);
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
            if (gate >= 0.0f && !TerrainCullStage.sectionWithinDistance(pose, desc, gate)) {
                continue;
            }
            if (TerrainCullStage.shadowSectionVisible(culling, frustum, pose,
                    mainFrustum, mainPose,
                    shadowLightDirX, shadowLightDirY, shadowLightDirZ,
                    shadowDistance, desc)) {
                return true;
            }
        }
        return false;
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
        long generation = translucentOnly ? store.translucentGeneration() : store.generation();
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
        if (!java.util.Objects.equals(cachedFrustum, frustum) || cachedShadow != kind.isShadow()
                || (cachedTranslucentOnly && !translucentOnly)
                || cachedGeneration != generation || cachedShadowGate != gate
                || !java.util.Objects.equals(pose, cachedPose)
                || !java.util.Objects.equals(culling, cachedCulling)
                || cachedShadowDistance != shadowDistance
                || !java.util.Objects.equals(cachedMainFrustum, mainFrustum)
                || !java.util.Objects.equals(mainPose, cachedMainPose)) {
            org.soutalab.facet.vulkan.FramePassTimings.begin("tdsCacheBuild");
            // Read directly from the store's persistent stable slot table (zero array allocation).
            // When GPU indirect handled opaque passes, a translucent-only pass iterates ONLY the
            // compact translucentSlots list (~50-150 entries vs ~2,500) and skips opaque sorting.
            TerrainSectionStore.SlotView view = store.slotView();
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
            double poseX = pose.x();
            double poseY = pose.y();
            double poseZ = pose.z();
            int[] coords = view.sectionCoords;
            TerrainSectionStore.LayerRange[][] snapLayers = view.layers;
            int[][] snapFaceCounts = view.axisFaceCounts;
            float[][] snapCentroids = view.translucentCentroids;
            boolean[] snapCoplanar = view.translucentCoplanar;
            int[] visBits = shadowPass
                    ? visibilityGraph.computeShadowVisibility(view)
                    : visibilityGraph.computeMainVisibility(view, pose, frustum);
            // C-1 delta counters for this build (see C1_SKIP_MAIN_RETEST_PROBE).
            // The camera section uses the same floorDiv/floor derivation as
            // SectionVisibilityGraph.runMainBfs.
            int c1CamSX = Math.floorDiv((int) Math.floor(poseX), 16);
            int c1CamSY = Math.floorDiv((int) Math.floor(poseY), 16);
            int c1CamSZ = Math.floorDiv((int) Math.floor(poseZ), 16);
            int c1Rejected = 0;
            int c1Near = 0;
            for (int idx = 0; idx < candidateCount; idx++) {
                int slot = candidateSlots[idx];
                if ((visBits[slot >>> 5] & (1 << (slot & 31))) == 0) {
                    continue;
                }
                int cBase = slot * 3;
                if (!shadowPass && gate < 0.0f) {
                    if (c1SkipMainRetest) {
                        // C-1 experiment: trust the BFS bit. Only the camera
                        // section's 3x3x3 neighbourhood can differ from the
                        // retested set (the BFS tested every other reached
                        // cell with this same frustum and pose), so count the
                        // admitted neighbourhood sections as the delta's
                        // superset for the A/B leg to compare against.
                        if (Math.abs(coords[cBase] - c1CamSX) <= 1
                                && Math.abs(coords[cBase + 1] - c1CamSY) <= 1
                                && Math.abs(coords[cBase + 2] - c1CamSZ) <= 1) {
                            c1Near++;
                        }
                    } else if (!frustum.intersectsSectionAabb(
                            coords[cBase] * 16.0 - poseX,
                            coords[cBase + 1] * 16.0 - poseY,
                            coords[cBase + 2] * 16.0 - poseZ)) {
                        c1Rejected++;
                        continue;
                    }
                    SectionDesc desc = descriptors[slot];
                    cacheDescs[count] = desc;
                    cacheRanges[count] = snapLayers[slot];
                    cacheFaceCounts[count] = snapFaceCounts[slot];
                    cacheCentroids[count] = snapCentroids[slot];
                    cacheCoplanar[count] = snapCoplanar[slot];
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
                if (gate >= 0.0f && !TerrainCullStage.sectionWithinDistance(pose, desc, gate)) {
                    continue;
                }
                boolean visible = shadowPass
                        ? TerrainCullStage.shadowSectionVisible(culling, frustum, pose,
                                mainFrustum, mainPose,
                                shadowLightDirX, shadowLightDirY, shadowLightDirZ,
                                shadowDistance, desc)
                        : TerrainCullStage.sectionVisible(frustum, pose, desc);
                if (!visible) {
                    continue;
                }
                cacheDescs[count] = desc;
                cacheRanges[count] = snapLayers[slot];
                cacheFaceCounts[count] = snapFaceCounts[slot];
                cacheCentroids[count] = snapCentroids[slot];
                cacheCoplanar[count] = snapCoplanar[slot];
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
            if (count < cacheCount) {
                Arrays.fill(cacheDescs, count, cacheCount, null);
                Arrays.fill(cacheRanges, count, cacheCount, null);
                Arrays.fill(cacheCentroids, count, cacheCount, null);
            }
            cacheCount = count;
            lastC1RetestRejected = c1Rejected;
            lastC1NearAdmitted = c1Near;
            if (!translucentOnly && pose != null && count > 1) {
                // Shadow scopes rebuild with the shadow camera's pose too (PR #571
                // seat 3, shadow side): SHADOW_SOLID / SHADOW_CUTOUT are depth-only,
                // so the gain is Early-Z depth-write/bandwidth rejection only, but
                // the order is keyed to this scope's own pose like the main side.
                buildOpaqueFrontToBackOrder(pose, count);
                opaqueOrderValid = true;
            } else {
                opaqueOrderValid = false;
            }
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
        if (translucent) {
            ensureTranslucentOrder(sort, pose, store.translucentGeneration());
            org.soutalab.facet.vulkan.FramePassTimings.begin("tdsEmitPlanCopy");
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
            org.soutalab.facet.vulkan.FramePassTimings.end("tdsEmitPlanCopy");
        }
        int generalBase = cacheCount * 3;
        if (groupStreams && packed.length < (generalBase + cacheCount) * 4) {
            packed = Arrays.copyOf(packed, (generalBase + cacheCount) * 4);
        }
        int count = 0;
        int generalCount = 0;
        long quads = 0L;
        int emissionCount = translucent ? sort.count : cacheCount;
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
        org.soutalab.facet.vulkan.FramePassTimings.begin("tdsEmitWalk");
        boolean useOpaqueOrder = !translucent && opaqueOrderValid;
        boolean anyWatched = org.soutalab.facet.vulkan.SectionQuadCensus.hasWatchedSections();
        for (int e = 0; e < emissionCount; e++) {
            int i = translucent ? sort.order[e] : (useOpaqueOrder ? opaqueOrder[e] : e);
            SectionDesc desc = cacheDescs[i];
            int slot = cacheSlots[i];
            TerrainSectionStore.LayerRange range = cacheRanges[i][layer];
            // R-125 discriminator instrument 2 (CPU path): the commands actually issued
            // for a watched section's slot, captured where they are emitted - the packed
            // array the sink consumes is exactly this (firstQuad, count, slot, stream).
            boolean watched = anyWatched && org.soutalab.facet.vulkan.SectionQuadCensus.isWatched(
                    desc.sectionX(), desc.sectionY(), desc.sectionZ());
            if (translucent && sort.planCount[e] > 0) {
                // The section's in-section plan: copy its prebuilt runs into the packed
                // stream. The census notes the runs actually issued, as it does below.
                int planStart = sort.planStart[e] * 4;
                int planCommands = sort.planCount[e];
                org.soutalab.facet.vulkan.FramePassTimings.begin("tdsEmitPlanCopy");
                System.arraycopy(sort.plan, planStart, packed, count * 4,
                        planCommands * 4);
                org.soutalab.facet.vulkan.FramePassTimings.end("tdsEmitPlanCopy");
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
                int baseQuad = (int) (desc.axisSlabOffset() / 16L) + range.axisQuadOffset();
                int[] fc = faceCullActive ? cacheFaceCounts[i] : null;
                if (fc != null) {
                    int fcBase = layer * 6;
                    int visMask = shadowFaceKeepMask;
                    if (!kind.isShadow()) {
                        double sx0 = desc.sectionX() * 16.0;
                        double sy0 = desc.sectionY() * 16.0;
                        double sz0 = desc.sectionZ() * 16.0;
                        visMask = (pose.x() > sx0 ? 1 : 0)
                                | (pose.x() < sx0 + 16.0 ? 2 : 0)
                                | (pose.y() > sy0 ? 4 : 0)
                                | (pose.y() < sy0 + 16.0 ? 8 : 0)
                                | (pose.z() > sz0 ? 16 : 0)
                                | (pose.z() < sz0 + 16.0 ? 32 : 0);
                    }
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
                } else {
                    emit(count++, range.axisQuadCount(), baseQuad, slot, 0);
                    if (watched) {
                        org.soutalab.facet.vulkan.SectionQuadCensus.noteIssuedCommand(
                                desc.sectionX(), desc.sectionY(), desc.sectionZ(), layer, 0,
                                baseQuad, range.axisQuadCount(), slot, false);
                    }
                    quads += range.axisQuadCount();
                }
            }
            if (range.generalQuadCount() > 0) {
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
            }
        }
        org.soutalab.facet.vulkan.FramePassTimings.end("tdsEmitWalk");
        if (generalCount > 0) {
            org.soutalab.facet.vulkan.FramePassTimings.begin("tdsEmitCompact");
            System.arraycopy(packed, generalBase * 4, packed, count * 4, generalCount * 4);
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
                drawSink.draw(cmd, kind, packed, 0, count);
            }
        } else {
            // Method A (diagnosis T0-2): the axis and general streams unpack
            // through different fetch programs, so the variant is bound per
            // maximal same-stream run group and the sink draws each group under
            // its own binding. Grouped kinds cost at most two binds; translucent
            // kinds keep their back-to-front section order, one bind per run group.
            int start = 0;
            while (start < count) {
                boolean general = packed[start * 4 + 3] != 0;
                int end = start + 1;
                while (end < count && (packed[end * 4 + 3] != 0) == general) {
                    end++;
                }
                cmd.bindTerrainProgram(general ? generalVariant : program);
                drawSink.draw(cmd, kind, packed, start, end - start);
                start = end;
            }
        }
        lastVisibleSections = cacheCount;
        lastDrawnQuads = quads;
        Lane1SinkTrace.noteCpuPass(kind.isShadow() ? world.shadowFrameId() : world.mainFrameId(),
                layer, count, quads);
        ShadowVertexCensus.noteStagePass(kind.isShadow(), count, quads);
        org.soutalab.facet.vulkan.FramePassTimings.end("tdsSinkDraw");
    }

    private void emit(int index, int quadCount, int firstQuad, int slot, int stream) {
        int base = index * 4;
        packed[base] = quadCount * 6;
        packed[base + 1] = firstQuad;
        packed[base + 2] = slot;
        packed[base + 3] = stream;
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
        buildTranslucentPlans(state, count);
    }

    /**
     * How many times the main or the shadow translucent pass rebuilt its order (one
     * re-sort plus one plan rebuild). A pass that keeps its order does not count.
     */
    int translucentSortRebuilds(TerrainPassKind kind) {
        return (int) (kind.isShadow() ? shadowTranslucent : mainTranslucent).rebuilds;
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
    private void buildTranslucentPlans(TranslucentOrder state, int entries) {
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
            if (quadCount < 2 || cacheCoplanar[i] || centroids == null
                    || centroids.length < quadCount * 3) {
                continue;
            }
            if (state.quadOrder.length < quadCount) {
                int capacity = Math.max(quadCount, Math.max(16, state.quadOrder.length * 2));
                state.quadOrder = Arrays.copyOf(state.quadOrder, capacity);
                state.quadOrderScratch = new int[capacity];
                state.quadDistances = Arrays.copyOf(state.quadDistances, capacity);
                state.quadDistanceScratch = new double[capacity];
            }
            SectionDesc desc = cacheDescs[i];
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
            int slot = cacheSlots[i];
            int axisBase = (int) (desc.axisSlabOffset() / 16L) + range.axisQuadOffset();
            int generalBase = (int) (desc.generalSlabOffset() / GeneralQuad.BYTE_SIZE)
                    + range.generalQuadOffset();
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
            state.planStart[e] = start;
            state.planCount[e] = planUsed - start;
            state.planQuads[e] = quadCount;
        }
        state.planCommandTotal = planUsed;
    }

    /**
     * Stable merge sort of {@code state.quadOrder[lo, hi)} by descending squared
     * distance in {@code state.quadDistances}; equal distances keep slab order (the merge
     * takes the left run on ties), so coplanar neighbours never swap between rebuilds.
     */
    private void mergeSortQuadsBackToFront(TranslucentOrder state, int lo, int hi) {
        if (hi - lo < 2) {
            return;
        }
        int mid = (lo + hi) >>> 1;
        mergeSortQuadsBackToFront(state, lo, mid);
        mergeSortQuadsBackToFront(state, mid, hi);
        System.arraycopy(state.quadOrder, lo, state.quadOrderScratch, lo, hi - lo);
        System.arraycopy(state.quadDistances, lo, state.quadDistanceScratch, lo, hi - lo);
        int i = lo;
        int j = mid;
        int k = lo;
        while (i < mid && j < hi) {
            if (state.quadDistanceScratch[i] >= state.quadDistanceScratch[j]) {
                state.quadOrder[k] = state.quadOrderScratch[i];
                state.quadDistances[k] = state.quadDistanceScratch[i];
                i++;
            } else {
                state.quadOrder[k] = state.quadOrderScratch[j];
                state.quadDistances[k] = state.quadDistanceScratch[j];
                j++;
            }
            k++;
        }
        while (i < mid) {
            state.quadOrder[k] = state.quadOrderScratch[i];
            state.quadDistances[k] = state.quadDistanceScratch[i];
            i++;
            k++;
        }
        while (j < hi) {
            state.quadOrder[k] = state.quadOrderScratch[j];
            state.quadDistances[k] = state.quadDistanceScratch[j];
            j++;
            k++;
        }
    }

    /**
     * Stable merge sort of {@code state.order[lo, hi)} by descending distance.
     * Candidates are collected in cache order, and the merge takes the left run on ties,
     * so equal-distance sections keep descriptor (key) order.
     */
    private void mergeSortBackToFront(TranslucentOrder state, int lo, int hi) {
        if (hi - lo < 2) {
            return;
        }
        int mid = (lo + hi) >>> 1;
        mergeSortBackToFront(state, lo, mid);
        mergeSortBackToFront(state, mid, hi);
        System.arraycopy(state.order, lo, state.orderScratch, lo, hi - lo);
        System.arraycopy(state.distances, lo, state.distanceScratch, lo, hi - lo);
        int i = lo;
        int j = mid;
        int k = lo;
        while (i < mid && j < hi) {
            if (state.distanceScratch[i] >= state.distanceScratch[j]) {
                state.order[k] = state.orderScratch[i];
                state.distances[k] = state.distanceScratch[i];
                i++;
            } else {
                state.order[k] = state.orderScratch[j];
                state.distances[k] = state.distanceScratch[j];
                j++;
            }
            k++;
        }
        while (i < mid) {
            state.order[k] = state.orderScratch[i];
            state.distances[k] = state.distanceScratch[i];
            i++;
            k++;
        }
        while (j < hi) {
            state.order[k] = state.orderScratch[j];
            state.distances[k] = state.distanceScratch[j];
            j++;
            k++;
        }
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
        for (TerrainWorld.BlockEntityEntry entry : world.blockEntitiesIn(shadowFrustum, shadowOrigin)) {
            sink.accept(entry.blockX(), entry.blockY(), entry.blockZ(), entry.typeId());
        }
    }

    @Override
    public String diagnosticsSummary() {
        return "lane1 terrain: sections=" + world.store().sectionCount()
                + " visible=" + lastVisibleSections
                + " c1SkipRetest=" + c1SkipMainRetest
                + " c1RetestRejected=" + lastC1RetestRejected
                + " c1NearAdmitted=" + lastC1NearAdmitted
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
