package org.soutalab.facet.forge.terrain;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ChunkProviderClient;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.culling.ICamera;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.BlockRenderLayer;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import org.soutalab.facet.forge.FacetWorldCaches;
import org.soutalab.facet.forge.ShadowFrustumCamera;
import org.soutalab.facet.forge.light.MinecraftDynamicLightService;
import org.soutalab.facet.vulkan.FacetBackend;
import org.soutalab.facet.vulkan.FacetBackends;
import org.soutalab.facet.vulkan.LightmapIdSource;
import org.soutalab.facet.vulkan.VulkanTextureRegistry;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.vulkan.terrain.lane1.SectionGeometryRaw;
import org.soutalab.facet.FacetMod;
import org.soutalab.facet.forge.mixin.core.terrain.ActiveRenderInfoAccessor;
import org.soutalab.facet.forge.mixin.core.terrain.ChunkProviderClientAccessor;
import org.soutalab.facet.impl.compat.littletiles.LittleTilesTerrainAdapter;
import org.soutalab.facet.impl.render.terrain.sprite.SpriteUtil;

import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.ObjectIterator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The Lane 1 terrain driver (S2-b): facet's own replacement for the retired Celeritas world
 * renderer at the {@code RenderGlobal} seats. It polls the client's loaded-chunk set each tick
 * (no chunk tracker), snapshots changed sections on the render thread, meshes them on the S2-a
 * build scheduler, and uploads the finished geometry to the backend's Lane 1 store; the layer
 * draws themselves are one backend call per vanilla layer.
 * <p>
 * Residency is diffed, not event-driven: a section exists when its chunk is loaded and its
 * storage is non-empty. Block edits arrive through {@link #scheduleRebuildForBlockArea} (the
 * {@code markBlocksForUpdate} seat); everything else - chunk load, chunk unload, world change -
 * falls out of the per-tick diff. The opt-in event path (probe
 * {@code facet.terrain.eventResidency}, redesign PR-1) maintains the same sets from the
 * chunk load/unload events instead and keeps the diff as its one-time seed; with the probe
 * off, nothing in this class changes behaviour.
 */
public final class FacetTerrainDriver {

    /** Builds allowed in flight at once; the initial load streams in instead of hitching. */
    private static final int MAX_PENDING_BUILDS = 96;
    /**
     * Snapshots taken per frame at most. The snapshot is render-thread work (a direct
     * chunk-storage read since the Gate G1 fix, ~0.3-0.5 ms per section), and filling the
     * whole pending cap every frame made tick frames cost ~46 ms in the flight scene
     * while the backlog lasted. The flight's steady-state demand is ~3 sections/frame;
     * a budget of 12 drains a load backlog over a second or two without hitching frames.
     */
    private static final int MAX_SNAPSHOTS_PER_FRAME = 12;
    /**
     * Snapshots taken per frame at most once the world is loaded in (warmrise W1-4):
     * in steady flight the count cap is not the real bound - the wall budget below
     * is - and this only keeps one pathological fill from multiplying it.
     */
    private static final int MAX_SNAPSHOTS_PER_FRAME_FLIGHT = 4;
    /**
     * Wall budget for one frame's snapshot fills once the world is loaded in
     * (warmrise W1-4): the fixed count of 12 allowed up to ~6 ms of render-thread
     * fill per frame, which is what pinned stAsync at +3.1 ms in sustained flight
     * once the build supply outran the drain. 400 us of fills per frame still
     * drains 250-500 sections/s at flight frame rates, well above the true
     * new-section supply (~156/s after W1-1/W1-2). Overridable for validation
     * only, via {@code facet.lane1.snapshotBudgetUs}.
     */
    private static final long SNAPSHOT_BUDGET_NANOS =
            org.soutalab.facet.core.FacetDebugFlags.probeLong("facet.lane1.snapshotBudgetUs", 400L) * 1_000L;
    /**
     * Wall budget for one frame's snapshot fills while the world is still loading
     * in (few residents, q-facet-v040-0842). The flight budget above used to be
     * checked only once {@code resident >= 256}, so the load-in phase ran the full
     * count cap of 12 fills per frame with no wall bound at all - in exactly the
     * phase where a fill is most expensive (cold palette identity cache, first
     * {@code idOfState} resolutions, JIT), which is what let one join frame spend
     * 1713 ms inside stAsync in the item-21 leg. The load-in budget is larger
     * than the flight one so the initial fill still streams (at the steady
     * 0.3-0.5 ms per fill it admits 4-6 fills a frame and fills the pending cap
     * in ~20 frames), but a frame whose fills run cold stops after the first
     * issued build instead of paying all twelve. Overridable for validation
     * only, via {@code facet.lane1.snapshotBudgetLoadUs}.
     */
    private static final long SNAPSHOT_BUDGET_LOAD_NANOS =
            org.soutalab.facet.core.FacetDebugFlags.probeLong("facet.lane1.snapshotBudgetLoadUs", 2000L) * 1_000L;
    /**
     * Finished builds uploaded per frame at most. This must stay below
     * {@link #MAX_PENDING_BUILDS}: the drain can only ever see the pending map's
     * contents, so the old value of 160 could never bind and a cold-load backlog
     * of up to 96 finished builds landed in a single frame's upload work
     * (D-3 / q-facet-v040-0163). 24 drains a full backlog over four frames while
     * staying well above steady flight demand (~4/frame); unprocessed builds
     * simply stay pending for the next frame.
     */
    private static final int MAX_UPLOADS_PER_FRAME = 24;

    /** The live driver, for the F3 panel and the validation fixture's renderer evidence reads. */
    private static volatile FacetTerrainDriver instance;

    // ---- the video settings seat ----------------------------------------------------------------
    // Pushed by EngineSettingsBridge at config load and whenever the settings screen
    // applies a terrain value. Until the first push the driver behaves exactly as it did
    // before the seat existed: automatic thread count, property-driven build options.
    private static volatile int configuredMeshThreads;
    private static volatile MesherOptions configuredBuildOptions;

    /** Records the settings' mesh-builder values (threads: 0 = automatic). */
    public static void setMeshBuilderSettings(int meshThreads, MesherOptions buildOptions) {
        configuredMeshThreads = Math.max(0, meshThreads);
        configuredBuildOptions = buildOptions;
    }

    // ---- the pack block-settings seat (diagnosis T1-2f) -----------------------------------------
    // Pushed by ShaderPackAccess when a pack activates and cleared when it deactivates:
    // the pack's block.properties settings decide how the face table's mc_Entity column
    // is packed. Until the first push the column keeps the raw registry id.
    private static volatile org.soutalab.facet.shader.block_rendering.BlockRenderingSettings
            configuredPackBlockSettings;
    /** The settings the current face table was built with (identity-compared). */
    private org.soutalab.facet.shader.block_rendering.BlockRenderingSettings faceDataPackSettings;

    /** Records the active pack's block rendering settings (null when no pack is active). */
    public static void setPackBlockSettings(
            org.soutalab.facet.shader.block_rendering.BlockRenderingSettings settings) {
        configuredPackBlockSettings = settings;
    }

    /**
     * The active pack's block rendering settings as last pushed, or null when
     * no pack is active. Two readers share this seat: the frame-state feeder
     * resolves the held items' pack ids (item.properties) for heldItemId /
     * heldItemId2 (hunt L-H H1-08), and the entity-id brackets resolve
     * against it (hunt L-E D-5), beside the face table's own identity check
     * on the same seat.
     */
    public static org.soutalab.facet.shader.block_rendering.BlockRenderingSettings
            packBlockSettings() {
        return configuredPackBlockSettings;
    }

    // ---- the pack vertex-requirements seat (diagnosis T1-2) ------------------------------------
    // Pushed by ShaderPackAccess at the same three seats as the block settings:
    // the compiled pack's terrain vertex requirements. They steer both sides of
    // the auxiliary columns - the mesher emits them (through buildOptions) and
    // the resident store arms them (through the backend seat, applied in
    // ensureBuildSide). Until this seat existed the compiled requirements had
    // no production consumer: the mesher always ran with NONE and the store
    // was never told, so the columns were never generated.
    private static volatile org.soutalab.facet.core.shader.TerrainVertexRequirements
            configuredPackVertexRequirements;
    /** The requirements the backend store was last handed (NONE until the first hand-off). */
    private org.soutalab.facet.core.shader.TerrainVertexRequirements appliedPackVertexRequirements =
            org.soutalab.facet.core.shader.TerrainVertexRequirements.NONE;
    /** Whether the last applied build options were in pack-ON mode (forces remesh even when requirements are NONE). */
    private boolean appliedPackInUse;

    /** Records the active pack's terrain vertex requirements (null when no pack is active). */
    public static void setPackVertexRequirements(
            org.soutalab.facet.core.shader.TerrainVertexRequirements requirements) {
        configuredPackVertexRequirements = requirements;
    }

    /** The build options for the next mesh: the settings' ask, with the K2 leg arm's last word. */
    private MesherOptions buildOptions() {
        MesherOptions configured = configuredBuildOptions;
        MesherOptions base = configured == null
                ? MesherOptions.packOffFromProperty()
                : configured;
        if (MesherOptions.greedyPropertyDisables()) {
            base = base.withGreedyEnabled(false);
        }
        // The pack seat's overlay: while a pack is active its requirements -
        // and packInUse itself, the switch the options document as "a shader
        // pack is in use" - come from the compiled pack, not from the
        // settings' pack-OFF shape. The settings keep the leaf mode and the
        // greedy switch.
        org.soutalab.facet.core.shader.TerrainVertexRequirements packRequirements =
                configuredPackVertexRequirements;
        if (packRequirements != null) {
            // Greedy merging cannot be used with a shader pack: pack fragment shaders
            // sample gl_MultiTexCoord0 directly without Lane 1's per-cell fract() tiling.
            base = new MesherOptions(base.leafMode(), true, packRequirements, false);
        }
        return base;
    }

    /** The thread count a scheduler created now would use. */
    private static int resolvedMeshThreads() {
        int configured = configuredMeshThreads;
        // An explicit count is honoured as configured, including 1 (D-4 /
        // q-facet-v040-0161): the old Math.max(2, configured) silently turned a
        // user's "1" into 2 while the settings UI kept showing and saving 1.
        return configured > 0 ? Math.max(1, configured)
                : Math.max(2, Runtime.getRuntime().availableProcessors() - 2);
    }

    private WorldClient world;
    /** Reports accepted sections to mods that watch vanilla's chunk worker; made with the first one. */
    private ChunkWorkerSignal chunkWorkerSignal;
    private TerrainBuildScheduler scheduler;
    private ForgeBlockFaceData faceData;
    private AtlasSpriteIndex spriteIndex;
    /** Face-data build generation (R-125 instruments 1 and 4): 0 until the first build. */
    private volatile int faceDataGeneration;
    /**
     * Monotonic world/atlas epoch stamped into each build's issue-time staging
     * context. A worker that outlives a world switch or reload sees a changed epoch
     * and leaves its buffers on the raw path instead of staging into a newer pool.
     */
    private volatile long geometryEpoch;
    private int pushedTextureCellCount = -1;
    private FluidloggedProbe fluids;
    /** LittleTiles form-A seat: inert (one cached boolean per call site) when LT is absent. */
    private final LittleTilesTerrainAdapter littleTiles = new LittleTilesTerrainAdapter();

    /** Section keys (packed) whose geometry is in the backend store. */
    private final LongOpenHashSet resident = new LongOpenHashSet();
    /** Section keys the world currently has, recomputed by the per-tick diff. */
    private final LongOpenHashSet present = new LongOpenHashSet();
    /** Section keys waiting for a (re)build. */
    private final LongOpenHashSet dirty = new LongOpenHashSet();
    /** Sections built while their chunk's light was not yet populated; rebuilt once it is. */
    private final LongOpenHashSet awaitingLight = new LongOpenHashSet();
    /** Builds issued while one of the eight columns around the section was not loaded. */
    private final LongOpenHashSet issuedAtLoadedEdge = new LongOpenHashSet();
    /**
     * Resident sections whose liquid was meshed against a column that was not loaded: the missing water counted as air,
     * so the surface dips at that border and leaves a gap. Rebuilt once all eight columns around them are loaded.
     */
    private final LongOpenHashSet liquidAwaitingColumns = new LongOpenHashSet();

    /** Light-array fingerprint per resident section, taken when its mesh was built. */
    private final Long2IntOpenHashMap lightFingerprints = new Long2IntOpenHashMap();
    /** Worker-computed raw light fingerprints keyed by pending section, drained on completion. */
    private final Long2ObjectOpenHashMap<int[]> pendingRawFingerprints = new Long2ObjectOpenHashMap<>();
    /** Reusable per-layer scratch buffers for {@link #drawChunkLayer}. */
    private final float[] drawProjectionScratch = new float[16];
    private final float[] drawModelViewScratch = new float[16];
    private final double[] drawViewpointScratch = new double[3];
    private int lightSweepCursor;

    /**
     * The animated textures of the resident sections, registered per accepted build and
     * re-marked every tick for the visible-only animation gate (see
     * {@link AnimatedTextureActivity}): residency is the gate's set maintenance, so a
     * sprite stays in the set exactly while a section sampling it is in the store.
     */
    private final AnimatedTextureActivity animatedTextures = new AnimatedTextureActivity();

    /** Scratch for one section's animated texture indices, refilled per accepted build. */
    private int[] animatedScratch = new int[64];
    /** The resident keys as one flat array for the sweep, rebuilt only when residency changed. */
    private long[] sweepKeys;
    private boolean sweepKeysDirty = true;
    /** Gates the per-tick bookkeeping (diff, light promotion, fingerprint sweep) to client ticks. */
    private final TickGate tickGate = new TickGate();
    private final Long2ObjectOpenHashMap<CompletableFuture<MeshBuffers>> pending =
            new Long2ObjectOpenHashMap<>();
    /** Frame-counter stamp of each dirty key's current stay in {@link #dirty} (R-124 oldest-age readout). */
    private final Long2LongOpenHashMap dirtySinceFrame = new Long2LongOpenHashMap();
    /** Wall-clock stamp (millis) of each pending key's build issue (R-124 oldest-age readout). */
    private final Long2LongOpenHashMap pendingSinceMillis = new Long2LongOpenHashMap();
    /**
     * The face-data generation each pending build was issued against (BH3-2). A build's
     * buffers are baked from its generation's sprite index, and {@link #reload()} replaces
     * that index - the next {@link #ensureBuildSide()} advances {@link #faceDataGeneration} -
     * so the drain compares this stamp before it uploads. The default return value is -1, a
     * generation no issued build can carry (builds issue only after the first face-data
     * build, generation 1 and up), so an unstamped entry reads as stale, never as current.
     */
    private final Long2IntOpenHashMap pendingBuildGenerations = new Long2IntOpenHashMap();
    /** Builds the drain dropped because their face-data generation had moved on (BH3-2). */
    private long staleGenerationDrops;
    /** setupTerrain calls so far, counted at entry (R-124 layer (i): pairs with the harness's worldFrames). */
    private long setupTerrainCalls;
    /** Builds the drain dropped as failures so far, split by completion shape (R-124 path 3). */
    private long buildFailuresExceptional;
    private long buildFailuresCancelled;
    /** Snapshot fills that threw at issue time so far (BH7-1); the section is re-dirtied, never lost. */
    private long fillFailures;
    /** What failed builds actually threw (R-124 path 3 surface; fill failures join it, BH7-1). */
    private final BuildFailureSurface buildFailureSurface = new BuildFailureSurface();

    private int visibleSectionCount;

    /** Sections whose upload the store refused, with the frame at which a retry is due. */
    private final Long2LongOpenHashMap starvedUntil = new Long2LongOpenHashMap();
    /**
     * Slab-pressure eviction parameters (#1134 S3): when a slab refuses an upload
     * (e.g. the 192 MiB general slab saturating in dense modded biomes), evict up to
     * {@code MAX_SLAB_EVICTIONS_PER_FRAME} strictly farther / lower-priority resident
     * sections so deferred slab frees reclaim space for near-camera terrain instead of
     * starving it indefinitely.
     */
    static final int MAX_SLAB_EVICTIONS_PER_FRAME = 8;
    /**
     * Frames a section whose neighbourhood rows are still cold stays out of the
     * build picker's window after a deferral (q-facet-v040-2492). A deferred
     * section used to stay immediately schedulable: it is by construction among
     * the nearest dirty sections, so the picker handed it one of the frame's few
     * pick slots (four in flight) on every following frame and
     * {@code warmNeighbourhoodStates} re-priced its whole 3x3x3 neighbourhood on
     * the render thread each time, while the background row warmer - the only
     * thing that can change the answer - works asynchronously over many frames.
     * A window full of cold sections issued no snapshot at all that frame even
     * when warm sections stood ready farther out. Fifteen frames is far below
     * the warmer's cold-row latency (a single cold row measured ~90 ms of
     * warmer work) and far below the slab-refusal cooldown, so the section is
     * re-priced promptly once its rows can plausibly be warm, and its dirty age
     * is untouched: the deferral never un-dirtied it.
     */
    static final long COLD_DEFER_COOLDOWN_FRAMES = 15L;
    /**
     * Frames a still-present section stays out of the build picker's window after
     * its pending build completed exceptionally or was cancelled and the drain
     * re-queued it (issue #6863). Event residency runs the diff only once per
     * world, so the failed build must re-queue the section itself; without a
     * cooldown a section whose build always fails would take a snapshot slot and
     * pay a full scan every frame. Fifteen frames matches the cold-deferral
     * window: long enough to break a per-frame exception loop, short enough to
     * retry a genuinely transient failure promptly.
     */
    static final long BUILD_FAILURE_RETRY_COOLDOWN_FRAMES = 15L;
    static final long SLAB_EVICTED_COOLDOWN_FRAMES = 120L;
    static final long SLAB_REFUSED_RETRY_AFTER_EVICT_FRAMES = 4L;
    private final long[] evictKeysScratch = new long[MAX_SLAB_EVICTIONS_PER_FRAME];
    private final double[] evictDistancesScratch = new double[MAX_SLAB_EVICTIONS_PER_FRAME];
    private final long[] refusedKeysScratch = new long[MAX_UPLOADS_PER_FRAME];
    private double lastCameraX;
    private double lastCameraY;
    private double lastCameraZ;
    private long evictedUnderSlabPressure;

    /** Per-section block-entity bucket holding the section frustum box and its tile entities. */
    private static final class TileEntitySectionBucket {
        net.minecraft.util.math.AxisAlignedBB box;
        final ArrayList<TileEntity> entities = new ArrayList<>();
    }

    /**
     * The block-entity index the per-tick diff maintains for {@link #renderBlockEntities}:
     * tile entities that have a renderer, grouped by the section their render box is
     * contained in, so a frame can skip a whole section the camera cannot see instead of
     * walking every loaded tile entity twice per frame. Tile entities whose render box
     * escapes their section (an infinite box included) sit in
     * {@link #unsectionedTileEntities} and are always tested individually, exactly as the
     * old full walk tested everything. Tile entities whose renderer is a global
     * renderer ({@code TileEntitySpecialRenderer.isGlobalRenderer}, #5934) are
     * unsectioned too and are exempt from the frustum and Hi-Z tests in the drive:
     * vanilla drives them with no frustum test on the render box, so a contained
     * box must not let Facet cull a draw that is not bounded by that box.
     */
    private final Long2ObjectOpenHashMap<TileEntitySectionBucket> tileEntitiesBySection =
            new Long2ObjectOpenHashMap<>();
    /** Reusable bucket pool to avoid per-rebuild ArrayList/bucket allocations. */
    private final ArrayList<TileEntitySectionBucket> tileEntityBucketPool = new ArrayList<>();
    /** Tile entities the section index cannot early-out (see {@link #tileEntitiesBySection}). */
    private final List<TileEntity> unsectionedTileEntities = new ArrayList<>();
    /**
     * The block entities the current pass' main drive has already rendered -
     * the shadow supply sweep's exclusion set (R-176 ruling (d)): identity is
     * the only exact key (one block entity issues many draw calls, and the
     * capture ledger in facet-core cannot hold Minecraft objects), so the set
     * is identity-based and frame-local: {@link #renderBlockEntities} clears
     * it at the head of every pass and records each drive into it, the mixin
     * seat records its {@code setTileEntities} drives through
     * {@link #noteMainPassBlockEntityDriven}, and the sweep adds its own
     * drives as it makes them, so a block entity supplied twice in one pass -
     * by two candidate sources, or by the main drive and the sweep - is driven
     * exactly once. Nothing is allocated per frame beyond the set's own
     * growth; it is emptied, never rebuilt.
     */
    private final Set<TileEntity> mainDrivenBlockEntities =
            Collections.newSetFromMap(new IdentityHashMap<>());
    /**
     * The entities the current pass' main drive has already rendered - the
     * entity shadow supply sweep's exclusion set (R-176 Slice 3, ruling
     * (d)/(f)): the twin of {@link #mainDrivenBlockEntities} for the entity
     * loop, which lives in the mixin seat rather than in this driver. The
     * mixin clears it at the head of every pass' entity drive
     * ({@link #clearMainDrivenEntities}), records each drive into it
     * ({@link #noteMainPassEntityDriven}), and the sweep adds its own drives
     * as it makes them, so an entity is driven exactly once per pass.
     * Identity-based and frame-local for the same reasons as the
     * block-entity set; emptied, never rebuilt.
     */
    private final Set<net.minecraft.entity.Entity> mainDrivenEntities =
            Collections.newSetFromMap(new IdentityHashMap<>());
    /** #429 section 2 static block-entity bake seam (null until a geometry producer is attached). */
    private org.soutalab.facet.core.frame.StaticBlockEntityBake.GeometrySource staticBeGeometrySource;
    /** #429 section 2 per-pass static block-entity route census. */
    private final org.soutalab.facet.core.frame.StaticBlockEntityBake.Census staticBeBakeCensus =
            new org.soutalab.facet.core.frame.StaticBlockEntityBake.Census();
    /**
     * #1735 per-class block-entity render census, extended by the 1859 follow-up to
     * every drive seat: key is seat + render pass + TE class name -> {count, totalNanos,
     * maxNanos} over {@code TileEntityRendererDispatcher.render} calls, where seat is
     * {@code main} ({@link #renderBlockEntities}), {@code setTile} (the RenderGlobal
     * mixin seat's {@code setTileEntities} loop, home of Fairy Lights'
     * {@code FenceFastenerRepresentative}) or {@code shadow} (the shadow supply
     * sweep's re-drive). Accumulated only while the census gate is on (the pass split
     * timings, or the facet.debug.beClassCensus probe), so a normal frame pays
     * one boolean check. Cumulative for the life of the driver; printed as FACET_BE_CENSUS lines, whose {@code flTotalMs}
     * field is the single Fairy Lights total: every seat and pass summed over the
     * {@code BlockEntityFastener} and {@code FenceFastenerRepresentative} classes.
     */
    private final java.util.HashMap<String, long[]> beCensus = new java.util.HashMap<>();
    private long beCensusFrames;
    private long beCensusDrivenTotal;
    private long beCensusSetTileDriven;
    private long beCensusShadowDriven;
    private int beCensusSincePrint;
    /**
     * #1735 beWalk temporal reuse: memoized Hi-Z culling verdicts for the indexed
     * block-entity walk. Only the two backend occlusion queries (per-section and
     * per-TE) are memoized - never a TESR invocation, and never the per-TE frustum
     * test (render boxes can be dynamic). A verdict is reused only while the
     * tile-entity index generation is unchanged ({@link #resetTileEntityIndex}
     * bumps it and clears both maps, so any index rebuild or clear invalidates
     * every verdict) and the camera-motion budget holds: render-view position
     * delta under 1.0 block and look-direction dot over 0.999 against the
     * snapshot taken at the last full re-walk, with a hard cap of
     * {@link #BE_VERDICT_MEMO_MAX_REUSED_FRAMES} reused drives before a full
     * re-walk. Any budget breach re-walks fully that drive and re-snapshots.
     * Gated by the {@code facet.debug.beWalkVerdictMemo} probe (default off) so
     * the discriminating leg can A/B it against the identical jar.
     */
    private static final boolean BE_VERDICT_MEMO_PROBE =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.debug.beWalkVerdictMemo");
    static final int BE_VERDICT_MEMO_MAX_REUSED_FRAMES = 20;
    static final double BE_VERDICT_MEMO_MAX_POSITION_DELTA_SQ = 1.0;
    static final double BE_VERDICT_MEMO_MIN_LOOK_DOT = 0.999;
    private final Long2BooleanOpenHashMap beSectionVerdictMemo = new Long2BooleanOpenHashMap();
    private final Long2BooleanOpenHashMap beTeVerdictMemo = new Long2BooleanOpenHashMap();
    private long beVerdictGeneration;
    private boolean beMemoSnapshotValid;
    private double beMemoSnapX;
    private double beMemoSnapY;
    private double beMemoSnapZ;
    private double beMemoSnapLookX;
    private double beMemoSnapLookY;
    private double beMemoSnapLookZ;
    private int beMemoReusedDrives;
    private long beWalkReused;
    private long beWalkRewalked;
    /**
     * Probe gate for the #1735 per-TE-class census (probe
     * {@code facet.debug.beClassCensus}, default off): lets a discriminating
     * leg enable the census alone, without the pass-split timings (whose
     * brackets and reporting carry their own overhead and change the frame
     * being measured). Latched at class load like the other probes; while
     * off, every census seat pays one boolean check.
     */
    private static final boolean BE_CLASS_CENSUS_PROBE =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.debug.beClassCensus");

    /** The #1735 census is on when the pass-split timings are on or the probe gate is set. */
    private static boolean beCensusEnabled() {
        return BE_CLASS_CENSUS_PROBE
                || org.soutalab.facet.vulkan.FramePassTimings.passSplitEnabled();
    }
    /** Every tile entity the last index build saw, renderer or not; the freshness check. */
    private int tileEntityPopulation;
    /** Whether the index describes the current world at all (cleared on a world change). */
    private boolean tileEntityIndexBuilt;
    /** The loaded-list size a render-side index rebuild was last attempted for (C-1). */
    private int tileEntityIndexRebuildAttemptedFor = -1;
    /** The frame's camera for build prioritisation (D-7); null when the caller has none. */
    private net.minecraft.client.renderer.culling.ICamera buildCamera;
    /** setupTerrain calls so far; the refusal cooldown's clock. */
    private long frameCounter;

    /** The G2-30 setup-statistics window; fed only while the pass split is on. */
    private final SetupStats setupStats = new SetupStats();
    /** The pass-split report window the setup statistics last drained beside. */
    private long lastStatsWindow;

    /**
     * FACET_TERRAIN_CENSUS instrument (gated since DS-9 / q-facet-v040-0172 by
     * {@code -Dfacet.vulkan.terrainCensusLog=true}; see TERRAIN_CENSUS_ENABLED):
     * while a world is set and the switch is on, setupTerrain prints the driver
     * census and the lane 1 diagnostics summary to stdout once a second, and
     * setWorld prints one engagement line.
     * The tag is exempt from the per-tag log limit (see FacetLogLimiter): the
     * line's own one-second throttle is its bound. It began as a one-run
     * diagnostic behind a dedicated -Dfacet.vulkan.terrainCensusLog switch, and
     * the 2026-12-03 Android run showed both halves of that shape failing: the
     * switch was a per-diagnosis launch argument no standard flag set carried,
     * and the limiter's 16-line cap cut the census fifteen seconds into the
     * run, where the silence was misread as the terrain setup path stopping
     * (FIX-ANDROID-TERRAIN7-2026-12-03) - so the census is a permanent
     * instrument now, in the same set as the present heartbeat. Reading guide:
     * no census line at all means the driver was never engaged (the
     * RenderGlobal seat upstream); census lines with terrainSetupCalls stuck
     * at 0 mean the same from inside; resident/pending growing while lane1
     * sections stay 0 puts the break at the upload seat; lane1 sections
     * present with drawCalls=0 puts it at the draw guards; the layerSplit
     * segment of the lane1 summary names, per layer, how many entries reached
     * the record seat against how many the not-recording guard refused - the
     * split that separates a whole-layer refusal from a pass that records but
     * presents nothing.
     */
    private long lastTerrainCensusPrintMillis;

    /**
     * Whether the terrain census prints (DS-9 / q-facet-v040-0172): the census line is
     * built by string-concatenating full driver/lane-1 state on the render thread, so
     * since DS-9 it is opt-in again through the census's original switch,
     * {@code -Dfacet.vulkan.terrainCensusLog=true} - a leg that diagnoses the terrain
     * setup path re-enables it with that one argument. Read once at class load; the
     * switch is a launch argument, not a runtime toggle.
     */
    private static final boolean TERRAIN_CENSUS_ENABLED =
            "true".equals(System.getProperty("facet.vulkan.terrainCensusLog"));

    private static void printWorldSetCensus() {
        if (TERRAIN_CENSUS_ENABLED) {
            System.out.println("[Facet] FACET_TERRAIN_CENSUS world set (terrain driver engaged)");
        }
    }
    /** Whether the current frame's setup work feeds {@link #setupStats}. */
    private boolean statsActive;
    /** This frame's snapshot / upload / refusal counts, filled by the sub-steps. */
    private int frameSnapshots;
    private int frameUploads;
    private int frameRefusals;

    /** The top-K window {@link #scheduleBuilds} fills per frame: the nearest schedulable sections. */
    private final long[] buildPickKeys = new long[MAX_SNAPSHOTS_PER_FRAME];
    private final double[] buildPickDistances = new double[MAX_SNAPSHOTS_PER_FRAME];

    /** Lane 4 distant LOD driver (lazily created only when enabled in FacetConfig.lod). */
    private org.soutalab.facet.forge.lod.FacetLodDriver lodDriver;
    private final LongOpenHashSet ingestedLodChunks = new LongOpenHashSet();

    /**
     * Event-driven residency (redesign PR-1, probe {@code facet.terrain.eventResidency}):
     * the ChunkProviderClient load/unload seats and the chunk-arrival render mark
     * maintain {@link #present}, {@link #loadedChunkColumns} and
     * {@link #populatedChunks} incrementally through {@link #onChunkLoaded} /
     * {@link #onChunkUnloaded} / {@link #reconcileArrivedColumn}, and the per-tick
     * {@link #diffLoadedSections} walk runs only once per world, to seed them.
     * Read once at class load like the terrain census switch - the probe is a launch
     * argument, not a runtime toggle. Off, the event entry points return at their head
     * and every set is diff-maintained exactly as before (the diff survives as the seed
     * and as {@link #tickEventResidency}'s probe-off arm).
     * <p>
     * The seat division is load-bearing: the load seat fires at {@code loadChunk}
     * return, when the chunk is freshly created and the chunk-data packet has not
     * filled it yet, so it owns the lifecycle bookkeeping (the block-entity index)
     * and registers only content that is already readable; an arrival's sections
     * register at the packet's own render mark, the first seat that runs after
     * {@code fillChunk}. The first form of this path read the storages at the load
     * seat only and starved in practice - the discrimination leg
     * (FFBLACK-DISCRIM-2026-12-08) measured present sections at 170 against the
     * diff path's 3218 in the same scene, recovering to 3302 with this probe off -
     * which is why the ffresidency-1208 containment reverted the default to opt-in
     * until the seat was reworked (FFRESIDENCY-2026-12-08,
     * FFRESIDENCY-FIX-2026-12-08). The reworked seat was verified by the
     * ffresidency-verify-1208 leg (parity drift 0, present count back at the
     * diff path's level, presented image normal), so the default is on again.
     */
    public static final boolean EVENT_RESIDENCY =
            true;
    /**
     * The light-fingerprint sweep's kill switch in event mode (probe
     * {@code facet.terrain.lightFingerprintSweep}, default on): the sweep stays as the
     * safety net for light changes no event reports, at a reduced cadence; setting the
     * probe to false stops it outright. Read only in event mode - the diff path keeps
     * its every-tick sweep and never consults this switch.
     */
    private static final boolean EVENT_LIGHT_SWEEP =
            org.soutalab.facet.core.FacetDebugFlags.probeBool(
                    "facet.terrain.lightFingerprintSweep", true);
    /** Event mode runs the light sweep one tick in this many (the diff path: every tick). */
    private static final int EVENT_LIGHT_SWEEP_PERIOD_TICKS = 4;
    /**
     * Shared section cache (redesign PR-2, probe {@code facet.terrain.sharedSectionCache},
     * default on since final-form Step 1): neighbourhood captures assemble views over
     * per-section clones the cache holds instead of re-cloning the whole
     * 3&times;3&times;3 for every build - the uncached per-build clone path is deleted,
     * so captures always go through the cache and every invalidation hook below runs
     * unconditionally. Read once at class load like the residency probe. The flag
     * remains as the probe's named switch; its off arm was the deleted path, and a
     * capture the cache form declines still falls back to the synchronous fill.
     * Invalidation rides the seats that already learn about world changes: the
     * residency events ({@link #applyColumnLoaded} / {@link #applyColumnUnloaded} /
     * {@link #removeResidentSectionData}), the block-area funnel
     * ({@link #scheduleRebuildForBlockArea}, which is also where chunk arrival /
     * unload / re-send notifications land in diff mode), light promotion
     * ({@link #promoteAwaitingLight}) and the light-fingerprint sweep.
     */
    public static final boolean SHARED_SECTION_CACHE =
            true;
    /**
     * Zero-copy staging (final-form Step 5, probe {@code facet.terrain.zeroCopyStaging},
     * default on): mesh workers write finished builds straight into chunks of the
     * backend's persistently mapped staging pool, and the drain hands the store a
     * descriptor the store records as buffer-to-buffer copies - the drain-side
     * {@link #toRaw} assembly and the slab spaces' transient staging copies are
     * skipped for those builds. Read once at class load like the other terrain
     * probes. Off, no stager is installed and every build takes the raw path
     * exactly as before; on, a build the pool cannot take (exhausted, oversized)
     * still takes the raw path - staging never refuses a build.
     */
    public static final boolean ZERO_COPY_STAGING =
            true;
    private final RawSectionCache sharedRawCache = new RawSectionCache();
    /** Whether the event-maintained sets hold their seeded state yet (event mode). */
    private boolean eventResidencySynced;
    /** Ticks since the last event-mode light sweep (the cadence divider). */
    private int eventSweepTicks;
    /**
     * Columns whose LOD ingest a load event queued, drained at the diff's per-tick cap:
     * the cap is a burst smoother for chunk-arrival storms, so the event path keeps it
     * as a queue instead of ingesting inside the packet handler.
     */
    private final it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue pendingLodIngest =
            new it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue();
    /**
     * How many tile entities the index took from each loaded column, recorded by
     * {@link #indexChunkTileEntities}: the event path removes exactly one column's
     * contribution on unload, and the population counter is a count, not a set, so the
     * per-column share has to be remembered to be subtracted again.
     */
    private final Long2IntOpenHashMap tileEntityPopulationByColumn = new Long2IntOpenHashMap();

    public FacetTerrainDriver() {
        instance = this;
        // #429 section 2 producer (PERF-BUG-HUNT C-3): the bake-shape store is the
        // router's geometry source - it reports geometry only for block entities the
        // producer actually harvested into a section snapshot, so a baked route can
        // never suppress a TESR whose shape was never produced.
        setStaticBlockEntityGeometrySource(
                org.soutalab.facet.forge.terrain.StaticBeBaker.STORE);
        pendingBuildGenerations.defaultReturnValue(-1);
        // Absent reads as "not starved": pickNearestBuilds compares the primitive
        // value directly, with no boxed lookup on the per-frame walk (warmrise W1-3).
        starvedUntil.defaultReturnValue(0L);
    }

    /** The live driver, or null before the world renderer exists. */
    public static FacetTerrainDriver instanceNullable() {
        return instance;
    }

    /** The live terrain backend description (same text as the /facet report). */
    public String getTerrainBackendDescription() {
        return org.soutalab.facet.forge.TerrainBackendStatus.describe();
    }

    /** Renderer evidence lines for the validation fixture and the F3 panel. */
    public java.util.List<String> getDebugStrings() {
        java.util.List<String> lines = new java.util.ArrayList<>();
        lines.add("Facet terrain driver (lane1): " + getTerrainBackendDescription());
        lines.add(getChunksDebugString());
        FacetBackend backend = FacetBackends.current();
        if (backend != null) {
            String diagnostics = backend.facet$lane1DiagnosticsSummary();
            if (!diagnostics.isEmpty()) {
                lines.add(diagnostics);
            }
        }
        lines.add(censusLine());
        lines.addAll(buildFailureSurface.detailLines());
        return lines;
    }

    /**
     * The driver's census line: set sizes plus the R-124 terminal readouts - the
     * awaiting-light population no census used to print, the setupTerrain call count
     * (read against the harness's world-frame count to tell a stopped world renderer
     * from a stopped call path), the cumulative build-failure split, and the oldest
     * queue ages (tail starvation and the pending reading's cross-check). When
     * LittleTiles is loaded, the form A adapter's census rides at the end (its
     * fragment is empty otherwise, keeping the line byte-identical without the mod).
     */
    String censusLine() {
        return "driver resident=" + resident.size() + " present=" + present.size()
                + " pending=" + pending.size() + " dirty=" + dirty.size()
                + " visible=" + visibleSectionCount
                + " awaitingLight=" + awaitingLight.size()
                + " terrainSetupCalls=" + setupTerrainCalls
                + " buildFailures=" + (buildFailuresExceptional + buildFailuresCancelled)
                + " buildFailuresExceptional=" + buildFailuresExceptional
                + " buildFailuresCancelled=" + buildFailuresCancelled
                + " fillFailures=" + fillFailures
                + " staleGenerationDrops=" + staleGenerationDrops
                + buildFailureSurface.censusFragment()
                + " oldestDirtyAgeFrames=" + oldestDirtyAgeFrames()
                + " oldestPendingAgeMs=" + oldestPendingAgeMillis()
                + (scheduler != null ? scheduler.buildTimingCensusFragment() : " meshDone=na")
                + littleTiles.censusFragment();
    }


    private static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFF) << 42) | ((long) (z & 0x3FFFFF) << 20) | (y & 0xFFFFF);
    }

    private static int keyX(long key) {
        int v = (int) (key >> 42) & 0x3FFFFF;
        return v >= 0x200000 ? v - 0x400000 : v;
    }

    private static int keyZ(long key) {
        int v = (int) (key >> 20) & 0x3FFFFF;
        return v >= 0x200000 ? v - 0x400000 : v;
    }

    private static int keyY(long key) {
        return (int) (key & 0xFFFFF);
    }

    /**
     * Queues a section for (re)build, stamping the start of its current stay in
     * {@link #dirty} for the oldest-age readout.
     *
     * @return true when the section was newly queued (a supply event for the caller's census)
     */
    private boolean markDirty(long k) {
        boolean added = dirty.add(k);
        if (added) {
            dirtySinceFrame.put(k, frameCounter);
            // A section content change may have removed the occluder of a block entity
            // currently culled inside it: pull those subjects due for an occlusion
            // retest (issue #429 section 1). markDirty is the single funnel every
            // section-content change passes through.
            FacetBackend backend = FacetBackends.current();
            if (backend != null) {
                backend.facet$noteOcclusionNeighborhoodChanged(keyX(k), keyY(k), keyZ(k));
            }
        }
        return added;
    }

    /** Removes a section from the build queue and from the age stamps with it. */
    private void unmarkDirty(long k) {
        dirty.remove(k);
        dirtySinceFrame.remove(k);
    }

    /** Frames since the longest-waiting dirty section entered the queue; 0 when the queue is empty. */
    long oldestDirtyAgeFrames() {
        if (dirtySinceFrame.isEmpty()) {
            return 0L;
        }
        long oldest = Long.MAX_VALUE;
        for (long stamp : dirtySinceFrame.values()) {
            oldest = Math.min(oldest, stamp);
        }
        return Math.max(0L, frameCounter - oldest);
    }

    /** Milliseconds since the oldest in-flight build was issued; 0 when nothing is in flight. */
    long oldestPendingAgeMillis() {
        if (pendingSinceMillis.isEmpty()) {
            return 0L;
        }
        long oldest = Long.MAX_VALUE;
        for (long stamp : pendingSinceMillis.values()) {
            oldest = Math.min(oldest, stamp);
        }
        return Math.max(0L, System.currentTimeMillis() - oldest);
    }

    /** Counts one build the drain is dropping, split by how its future completed. */
    private void noteBuildFailure(boolean exceptional) {
        if (exceptional) {
            buildFailuresExceptional++;
        } else {
            buildFailuresCancelled++;
        }
        if (statsActive) {
            setupStats.noteBuildFailure(exceptional);
        }
    }

    /**
     * The tick gate for the driver's per-tick bookkeeping: chunk loads, unloads and relights
     * land on client ticks, so the loaded-set diff and the light sweep are due only when the
     * world time actually advances - not on every render frame (ruling section 1.3, CPU-1/2).
     * While time is frozen (pause, lag) nothing is due; a world switch resets the gate so the
     * first frame of the new world always syncs.
     */
    static final class TickGate {
        private long lastAccepted = Long.MIN_VALUE;

        /** {@return true} exactly when {@code worldTime} differs from the last accepted value. */
        boolean advance(long worldTime) {
            if (worldTime == lastAccepted) {
                return false;
            }
            lastAccepted = worldTime;
            return true;
        }

        void reset() {
            lastAccepted = Long.MIN_VALUE;
        }
    }

    /**
     * The window counters behind {@code FACET_LANE1_SETUP_STATS} (G2-30's added
     * instruments): primitive counts the driver feeds only while the pass split is on,
     * drained into one line per pass-split report window. The line is the observation
     * seat for the P0 fixes - {@code markArea*} for the block-area expansion,
     * {@code terrainUpdateAllCalls} for the all-sections reload (the vanilla
     * notification path that used to trigger it was cut by P0-1, so the count
     * now reads only genuine reloads),
     * {@code refusedUploads} for the slab completion currency - and {@code tint*} carries
     * the scanner's tint share, accumulated there without brackets. The R-124 additions
     * split the dirty queue's supply by source ({@code dirtyAddedByDiff} for the loaded-set
     * diff, {@code dirtyAddedBySweep} for the light-fingerprint sweep; {@code markAreaAdded}
     * was already here) against the window's {@code snapshots} outflow, and count the builds
     * the drain dropped ({@code buildFailures*}) that used to leave no trace at all.
     * The warmrise additions split the supply once more: {@code markAreaSuppressed} counts
     * the whole-column arrivals whose neighbour fan-out W1-1 held back, {@code vanishRequeued}
     * carries the vanish fan-out's share out of {@code dirtyAddedByDiff}, and
     * {@code dirtyPurged} counts the never-built ghost entries W1-3 swept from the queue.
     * The q-facet-v040-0578 additions close the residency ledger: {@code vanishRemoved}
     * counts the resident sections the diff's vanish walk unloaded in the window, and
     * {@code presentLast} / {@code loadedColumnsLast} carry the diff's closing set sizes,
     * so a rising resident set can be split into loaded-set growth versus release-side
     * silence on the same line as {@code uploads}.
     */
    static final class SetupStats {
        private long frames;
        private long tickFrames;
        private long snapshots;
        private long snapshotsMax;
        private long snapshotAttempts;
        private long warmDeferrals;
        private long snapshotBudgetStops;
        private long snapshotBudgetSkipped;
        private long dirtySum;
        private long dirtyMax;
        private long pendingSum;
        private long uploads;
        private long uploadsMax;
        private long refusedUploads;
        private long markAreaCalls;
        private long markAreaAdded;
        private long markAreaSuppressed;
        private long dirtyAddedByDiff;
        private long vanishRequeued;
        private long vanishRemoved;
        private long dirtyPurged;
        private int presentLast = -1;
        private int loadedColumnsLast = -1;
        private long dirtyAddedBySweep;
        private long buildFailuresExceptional;
        private long buildFailuresCancelled;
        private long terrainUpdateAllCalls;

        void noteFrame(boolean tick, int frameSnapshots, int frameUploads, int frameRefusals,
                       int dirtySize, int pendingSize) {
            frames++;
            if (tick) {
                tickFrames++;
            }
            snapshots += frameSnapshots;
            snapshotsMax = Math.max(snapshotsMax, frameSnapshots);
            dirtySum += dirtySize;
            dirtyMax = Math.max(dirtyMax, dirtySize);
            pendingSum += pendingSize;
            uploads += frameUploads;
            uploadsMax = Math.max(uploadsMax, frameUploads);
            refusedUploads += frameRefusals;
        }

        void noteMarkArea(int added) {
            markAreaCalls++;
            markAreaAdded += added;
        }

        /** A whole-column arrival whose 3x3 fan-out W1-1 suppressed: a call, no supply. */
        void noteMarkAreaSuppressed() {
            markAreaCalls++;
            markAreaSuppressed++;
        }

        void noteDirtyAddedByDiff(int added) {
            dirtyAddedByDiff += added;
        }

        /** Vanish fan-out re-queues, split out of the diff supply (warmrise W1-5). */
        void noteVanishRequeued(int added) {
            vanishRequeued += added;
        }

        /** Never-built queue entries the diff purged as vanished ghosts (warmrise W1-5). */
        void noteDirtyPurged(int purged) {
            dirtyPurged += purged;
        }

        /**
         * Resident sections the diff's vanish walk actually unloaded from the store
         * (q-facet-v040-0578): the release side of the residency ledger, which no
         * window used to count - a rising resident set could not be split into
         * "the loaded set itself is still growing" versus "vanish removals are not
         * firing" from the setup line alone.
         */
        void noteVanishRemoved(int removed) {
            vanishRemoved += removed;
        }

        /** The diff's closing set sizes, kept as gauges (last diff of the window). */
        void noteDiffSets(int presentSize, int loadedColumns) {
            presentLast = presentSize;
            loadedColumnsLast = loadedColumns;
        }

        void noteDirtyAddedBySweep(int added) {
            dirtyAddedBySweep += added;
        }

        void noteBuildFailure(boolean exceptional) {
            if (exceptional) {
                buildFailuresExceptional++;
            } else {
                buildFailuresCancelled++;
            }
        }

        void noteSnapshotBudgetStop(int remaining) {
            snapshotBudgetStops++;
            snapshotBudgetSkipped += remaining;
        }

        void noteSnapshotAttempt(boolean deferred) {
            snapshotAttempts++;
            if (deferred) warmDeferrals++;
        }

        void noteTerrainUpdateAll() {
            terrainUpdateAllCalls++;
        }

        /** {@return the window's one line, resetting every counter}; null when no frame was counted. */
        String drainLine(long tintCells, long tintNanos) {
            if (frames == 0L) {
                return null;
            }
            String line = "frames=" + frames
                    + " tickFrames=" + tickFrames
                    + " snapshots=" + snapshots
                    + " snapshotsMax=" + snapshotsMax
                    + " snapshotAttempts=" + snapshotAttempts
                    + " warmDeferrals=" + warmDeferrals
                    + " snapshotBudgetStops=" + snapshotBudgetStops
                    + " snapshotBudgetSkipped=" + snapshotBudgetSkipped
                    + " dirtyAvg=" + (dirtySum / frames)
                    + " dirtyMax=" + dirtyMax
                    + " pendingAvg=" + (pendingSum / frames)
                    + " uploads=" + uploads
                    + " uploadsMax=" + uploadsMax
                    + " refusedUploads=" + refusedUploads
                    + " markAreaCalls=" + markAreaCalls
                    + " markAreaAdded=" + markAreaAdded
                    + " markAreaSuppressed=" + markAreaSuppressed
                    + " dirtyAddedByDiff=" + dirtyAddedByDiff
                    + " vanishRequeued=" + vanishRequeued
                    + " vanishRemoved=" + vanishRemoved
                    + " presentLast=" + presentLast
                    + " loadedColumnsLast=" + loadedColumnsLast
                    + " dirtyPurged=" + dirtyPurged
                    + " dirtyAddedBySweep=" + dirtyAddedBySweep
                    + " buildFailures=" + (buildFailuresExceptional + buildFailuresCancelled)
                    + " buildFailuresExceptional=" + buildFailuresExceptional
                    + " buildFailuresCancelled=" + buildFailuresCancelled
                    + " terrainUpdateAllCalls=" + terrainUpdateAllCalls
                    + " tintCells=" + tintCells
                    + " tintMs=" + String.format(java.util.Locale.ROOT, "%.3f", tintNanos / 1_000_000.0);
            frames = 0L;
            tickFrames = 0L;
            snapshots = 0L;
            snapshotsMax = 0L;
            snapshotAttempts = warmDeferrals = snapshotBudgetStops = snapshotBudgetSkipped = 0L;
            dirtySum = 0L;
            dirtyMax = 0L;
            pendingSum = 0L;
            uploads = 0L;
            uploadsMax = 0L;
            refusedUploads = 0L;
            markAreaCalls = 0L;
            markAreaAdded = 0L;
            markAreaSuppressed = 0L;
            dirtyAddedByDiff = 0L;
            vanishRequeued = 0L;
            vanishRemoved = 0L;
            dirtyPurged = 0L;
            dirtyAddedBySweep = 0L;
            buildFailuresExceptional = 0L;
            buildFailuresCancelled = 0L;
            terrainUpdateAllCalls = 0L;
            return line;
        }
    }

    // ------------------------------------------------------------------
    // Lifecycle (RenderGlobalMixin seats)
    // ------------------------------------------------------------------

    public void setWorld(WorldClient world) {
        if (this.world == world) {
            return;
        }
        // Any build issued for the old world must not stage into the new world's pool.
        geometryEpoch++;
        // Drop caches retaining or deriving from the old world before new-world lookups seed.
        FacetWorldCaches.resetWorldState();
        printWorldSetCensus();
        WorldJoinStateCensus.onWorldSet(world);
        FacetBackend backend = FacetBackends.current();
        updateDynamicLightService(backend, world != null);
        if (backend != null) {
            for (long k : resident) {
                backend.facet$lane1RemoveSection(keyX(k), keyY(k), keyZ(k));
            }
        }
        resident.clear();
        animatedTextures.clear();
        lightFingerprints.clear();
        present.clear();
        loadedChunkColumns.clear();
        populatedChunks.clear();
        awaitingLight.clear();
        issuedAtLoadedEdge.clear();
        liquidAwaitingColumns.clear();
        tileEntitiesBySection.clear();
        tileEntityBucketPool.clear();
        unsectionedTileEntities.clear();
        mainDrivenBlockEntities.clear();
        mainDrivenEntities.clear();
        tileEntityPopulation = 0;
        tileEntityIndexBuilt = false;
        tileEntityIndexRebuildAttemptedFor = -1;
        dirty.clear();
        dirtySinceFrame.clear();
        starvedUntil.clear();
        tickGate.reset();
        sweepKeysDirty = true;
        for (CompletableFuture<MeshBuffers> future : pending.values()) {
            discardPendingBuild(future);
        }
        pending.clear();
        pendingSinceMillis.clear();
        pendingBuildGenerations.clear();
        littleTiles.reset();
        ingestedLodChunks.clear();
        if (lodDriver != null) {
            lodDriver.onWorldUnload(backend);
        }
        // A world switch can rebuild the backend's tables against a new numbering
        // while faceData (and its rebuild seat above) survives: re-arm the table
        // push here too (DS-AUDIT F-3).
        pushedTextureCellCount = -1;
        pendingRawFingerprints.clear();
        sharedRawCache.clear();
        org.soutalab.facet.forge.terrain.StaticBeBaker.STORE.clear();
        org.soutalab.facet.impl.render.entity.EntityBearingChunks.clear(this.world);
        this.world = world;
        // The event path re-seeds from a fresh diff in the new world (its sets were
        // just cleared with everything else), and no ingest queued against the old
        // world may drain into the new one.
        eventResidencySynced = false;
        eventSweepTicks = 0;
        pendingLodIngest.clear();
        tileEntityPopulationByColumn.clear();
        if (world == null) {
            // Post-teardown world/run exit: emit the accumulated bake census once,
            // independent of the periodic/cadence gates.
            printFinalBakeCensus();
        } else if (faceData != null) {
            // A new world lifecycle on a surviving table: re-arm its final census seat.
            faceData.resetFinalBakeCensusLatch();
        }
    }

    /** Prints the end-of-run FACET_BAKE_CENSUS for the current table, if one was built. */
    public void printFinalBakeCensus() {
        ForgeBlockFaceData data = faceData;
        if (data != null) {
            data.printFinalBakeCensus();
        }
    }

    /**
     * The world-boundary half of dynamic-light wiring: install the Minecraft-backed gather for a
     * loaded world, remove it again when no world is loaded, and drop the CPU mirror's snapshot in
     * either direction. One push per world change keeps the per-frame path to the gather itself;
     * foreign or reduced backends simply take the interface's no-op default.
     */
    private static void updateDynamicLightService(FacetBackend backend, boolean worldActive) {
        MinecraftDynamicLightService.clearWorldSnapshot();
        if (backend != null) {
            backend.facet$setDynamicLightService(worldActive ? MinecraftDynamicLightService.INSTANCE : null);
        }
    }

    /** Retires the build scheduler when the configured mesh thread count has moved. */
    private void retireSchedulerIfThreadsChanged() {
        if (scheduler != null && scheduler.meshThreads() != resolvedMeshThreads()) {
            // The settings' thread count changed since this scheduler was built: retire
            // it (close drains every in-flight build on the old pools before returning)
            // so no old worker is still running when the next scheduler takes over.
            scheduler.close();
            scheduler = null;
        }
    }

    /**
     * A mesh-thread-count-only settings change (D-4 / q-facet-v040-0161): the pool is
     * resized, but already-built section meshes do not depend on how many threads built
     * them, so the face-data discard and the all-resident dirtying of {@link #reload()}
     * must not run for this change alone.
     */
    public void onMeshThreadsChanged() {
        retireSchedulerIfThreadsChanged();
    }

    /** Resource reload: the atlas changed, so every resident section is stale. */
    public void reload() {
        geometryEpoch++;
        if (org.soutalab.facet.vulkan.FramePassTimings.passSplitEnabled()) {
            setupStats.noteTerrainUpdateAll();
        }
        retireSchedulerIfThreadsChanged();
        faceData = null;
        dirty.addAll(resident);
        for (long k : resident) {
            if (!dirtySinceFrame.containsKey(k)) {
                dirtySinceFrame.put(k, frameCounter);
            }
        }
    }

    /**
     * {@code important} is intentionally unread: nearest-first selection already prioritizes nearby
     * player edits, and bypassing backpressure for mod-driven important bursts risks frame spikes and near-field starvation.
     */
    public void scheduleRebuildForBlockArea(int minX, int minY, int minZ,
                                            int maxX, int maxY, int maxZ, boolean important) {
        boolean stats = org.soutalab.facet.vulkan.FramePassTimings.passSplitEnabled();
        int added = 0;
        // A neighbor section joins only on an axis where the area actually touches
        // the shared face: a block on the low edge ((coord & 15) == 0) can change the
        // face the low neighbor shows, one on the high edge (== 15) the high
        // neighbor's. The old form expanded by one section on every axis
        // unconditionally, queueing up to 26 neighbors for a one-block change (P0-2).
        int x0 = minX >> 4, x1 = maxX >> 4;
        int y0 = minY >> 4, y1 = maxY >> 4;
        int z0 = minZ >> 4, z1 = maxZ >> 4;
        // The vanilla chunk-arrival notification (NetHandlerPlayClient.handleChunkData)
        // and chunk-unload notification (WorldClient.doPreChunk) both call
        // world.markBlockRangeForRenderUpdate(cx << 4, 0, cz << 4, (cx << 4) + 15, 256, (cz << 4) + 15).
        // RenderGlobal.markBlockRangeForRenderUpdate expands that box by +-1 block BEFORE
        // calling markBlocksForUpdate (RenderGlobal.java:2122), so live arrivals/unloads
        // reach this method as ((cx << 4) - 1, -1, (cz << 4) - 1) .. ((cx << 4) + 16, 257, (cz << 4) + 16),
        // where x1 - x0 == 2, z1 - z0 == 2, (minX & 15) == 15, (maxX & 15) == 0,
        // (minZ & 15) == 15, (maxZ & 15) == 0, and the column is (x0 + 1, z0 + 1).
        // Direct callers/tests may also pass the unexpanded single-column box.
        // Without matching the +-1-expanded shape, W1-1 suppression never matched live
        // arrivals (markAreaSuppressed=0, re-queueing all 8 resident neighbour columns
        // on every chunk arrival/unload — ~4x the real flight build supply).
        boolean unexpandedFullColumn = x0 == x1 && z0 == z1
                && minY <= 0 && maxY >= 255
                && (minX & 15) == 0 && (maxX & 15) == 15
                && (minZ & 15) == 0 && (maxZ & 15) == 15;
        boolean expandedFullColumn = (x1 - x0) == 2 && (z1 - z0) == 2
                && minY <= 0 && maxY >= 256
                && (minX & 15) == 15 && (maxX & 15) == 0
                && (minZ & 15) == 15 && (maxZ & 15) == 0;
        if (unexpandedFullColumn || expandedFullColumn) {
            int colX = expandedFullColumn ? x0 + 1 : x0;
            int colZ = expandedFullColumn ? z0 + 1 : z0;
            if (EVENT_RESIDENCY) {
                // Event mode owns column residency, but the two notifications
                // this box carries reach it in different states. The unload half
                // ran its provider call (and with it the residency event) before
                // the mark, so its residency is already applied. The arrival half
                // is the chunk-data packet's own mark, which fires after
                // fillChunk has written the block data the loadChunk seat read
                // too early - this box is the first seat that can read the
                // arrived column truthfully. Reconciling the one column against
                // its chunk as it now stands registers an arrival's sections; a
                // column the provider no longer holds reconciles to nothing, so
                // the neighbour fan-out the W1-1 suppression exists to skip
                // stays skipped either way.
                reconcileArrivedColumn(colX, colZ);
                if (stats) {
                    setupStats.noteMarkAreaSuppressed();
                }
                return;
            }
            // Diff mode has no chunk events: this notification (the arrival,
            // unload or re-send of the column, per the shape analysis above) is
            // the seat that learns the column's content may have been replaced,
            // so the cache drops the column here - before either early return
            // below, and before the fall-through re-queue assembles any
            // neighbourhood from it. (With the probe on, the event arm above
            // owns this box and this arm is never reached.)
            sharedRawCache.invalidateColumn(
                    net.minecraft.util.math.ChunkPos.asLong(colX, colZ), colX, colZ);
            boolean unknownColumn = !loadedChunkColumns.contains(
                    net.minecraft.util.math.ChunkPos.asLong(colX, colZ));
            boolean unloadedColumn = !unknownColumn && world != null
                    && world.getChunkProvider().getLoadedChunk(colX, colZ) == null;
            if (unknownColumn || unloadedColumn) {
                if (stats) {
                    setupStats.noteMarkAreaSuppressed();
                }
                return;
            }
        }
        if (!unexpandedFullColumn && !expandedFullColumn) {
            // A block-area change rewrites the edited sections' storage, the light
            // of every section within fifteen blocks (one section in each direction),
            // and the height map of the columns it lands in. x0..z1 here are still
            // the edited sections themselves - the face-touch expansion below has
            // not mutated them yet. (A full-column box that fell through above is a
            // chunk notification, not an edit: the column invalidation in that
            // branch already covered it, and widening it here would drop every
            // neighbour's slices on each arrival.)
            sharedRawCache.invalidateSectionBox(x0 - 1, Math.max(0, y0 - 1), z0 - 1,
                    x1 + 1, Math.min(15, y1 + 1), z1 + 1);
            for (int cx = x0; cx <= x1; cx++) {
                for (int cz = z0; cz <= z1; cz++) {
                    sharedRawCache.invalidateColumn(
                            net.minecraft.util.math.ChunkPos.asLong(cx, cz), cx, cz);
                }
            }
        }
        if ((minX & 15) == 0) x0--;
        if ((maxX & 15) == 15) x1++;
        if ((minY & 15) == 0) y0--;
        if ((maxY & 15) == 15) y1++;
        if ((minZ & 15) == 0) z0--;
        if ((maxZ & 15) == 15) z1++;
        for (int x = x0; x <= x1; x++) {
            for (int y = Math.max(0, y0); y <= Math.min(15, y1); y++) {
                for (int z = z0; z <= z1; z++) {
                    long k = key(x, y, z);
                    // Event mode: a block edit can flip a section's emptiness inside
                    // its loaded column with no chunk event behind it; reconcile the
                    // one storage before the present test, so a filled section joins
                    // the queue below and an emptied one leaves residency instead of
                    // being rebuilt (the diff re-derived this every tick).
                    boolean reconciled = EVENT_RESIDENCY && reconcileSectionEmptiness(x, y, z);
                    // A section whose build is in flight is re-queued in dirty
                    // all the same (R2-7): the in-flight build meshed a snapshot
                    // taken before this change, so treating it as the rebuild
                    // drops the change and the stale mesh stays resident.
                    // scheduleBuilds skips keys still in pending, so the rebuild
                    // is issued only once the in-flight build has drained - the
                    // two builds never race the same section.
                    if (present.contains(k) && markDirty(k)) {
                        added++;
                    } else if (reconciled) {
                        added++;
                    }
                }
            }
        }
        if (stats) {
            setupStats.noteMarkArea(added);
        }
    }

    /**
     * The entity-culling seat: an entity is culled only when its section exists in the world
     * but has no geometry yet and none is coming - residency, not frustum visibility (the draw
     * stage frustum-culls terrain itself; an entity culled on a stale visibility set would pop).
     */
    public boolean isEntityVisible(net.minecraft.entity.Entity entity) {
        // Everything Culling (Step 2/3, ledger R-173) + #1542: exempt players, riding/ridden,
        // glowing, ignoreFrustumCheck, and large/multi-block entities (GVCR2 aircraft/tanks,
        // Flan's vehicles) BEFORE the single-point section residency check so an aircraft or
        // vehicle whose origin sits in an empty/non-resident section never pops out.
        if (entity instanceof net.minecraft.entity.player.EntityPlayer
                || entity.isBeingRidden()
                || entity.isRiding()
                || entity.isGlowing()
                || entity.ignoreFrustumCheck) {
            return true;
        }
        net.minecraft.util.math.AxisAlignedBB box = entity.getRenderBoundingBox();
        if (entity.width >= 1.5f || entity.height >= 2.2f
                || (box != null && ((box.maxX - box.minX) >= 1.5 || (box.maxZ - box.minZ) >= 1.5
                || (box.maxY - box.minY) >= 2.2))) {
            return true;
        }
        int sx = net.minecraft.util.math.MathHelper.floor(entity.posX) >> 4;
        int sy = net.minecraft.util.math.MathHelper.floor(entity.posY) >> 4;
        int sz = net.minecraft.util.math.MathHelper.floor(entity.posZ) >> 4;
        long k = key(sx, sy, sz);
        if (!(resident.contains(k) || pending.containsKey(k) || dirty.contains(k)
                || !present.contains(k))) {
            return false;
        }
        FacetBackend backend = FacetBackends.current();
        if (backend == null || box == null) {
            return true;
        }
        // Coarse section-level skip only when the entity AABB stays within this single section.
        if ((net.minecraft.util.math.MathHelper.floor(box.minX) >> 4) == sx
                && (net.minecraft.util.math.MathHelper.floor(box.maxX) >> 4) == sx
                && (net.minecraft.util.math.MathHelper.floor(box.minY) >> 4) == sy
                && (net.minecraft.util.math.MathHelper.floor(box.maxY) >> 4) == sy
                && (net.minecraft.util.math.MathHelper.floor(box.minZ) >> 4) == sz
                && (net.minecraft.util.math.MathHelper.floor(box.maxZ) >> 4) == sz
                && !backend.facet$isSectionOcclusionVisible(sx, sy, sz)) {
            return false;
        }
        // Fine per-entity Hi-Z AABB query with velocity lead (high bit 0 = entity namespace).
        long entityKey = Integer.toUnsignedLong(entity.getEntityId());
        return backend.facet$queryBoxOcclusionVisible(
                entityKey,
                box.minX, box.minY, box.minZ,
                box.maxX, box.maxY, box.maxZ,
                entity.motionX, entity.motionY, entity.motionZ);
    }

    public int getVisibleChunkCount() {
        return visibleSectionCount;
    }

    public boolean isTerrainRenderComplete() {
        return pending.isEmpty() && dirty.isEmpty();
    }

    public String getChunksDebugString() {
        FacetBackend backend = FacetBackends.current();
        int sections = backend == null ? 0 : backend.facet$lane1SectionCount();
        return "C: " + visibleSectionCount + "/" + sections
                + " (lane1 pending=" + pending.size() + " dirty=" + dirty.size() + ")";
    }

    // ------------------------------------------------------------------
    // Per-frame work
    // ------------------------------------------------------------------

    /**
     * The setupTerrain seat: diff the loaded sections, schedule builds for what changed, and
     * upload what finished. Runs on the render thread before the layer draws.
     */
    public void setupTerrain(double cameraX, double cameraY, double cameraZ) {
        setupTerrain(cameraX, cameraY, cameraZ, null);
    }

    /**
     * The setupTerrain seat with the frame's camera. The camera is used for one thing
     * only: build prioritisation (D-7, q-facet-v040-0152). {@link #scheduleBuilds}
     * used to select purely by distance, so in flight the near sections behind the
     * camera - or anywhere outside the frustum - took the frame's snapshot slots
     * (steady-state 4 per frame under a 400 us budget) ahead of farther sections
     * the player was actually looking at, and visible candidates could be issued
     * zero slots in a frame. With the camera known, out-of-frustum sections are
     * deprioritised behind every in-frustum one; they still build, nearest first,
     * whenever the frame has slots the view does not need.
     */
    public void setupTerrain(double cameraX, double cameraY, double cameraZ,
                             net.minecraft.client.renderer.culling.ICamera camera) {
        this.buildCamera = camera;
        this.lastCameraX = cameraX;
        this.lastCameraY = cameraY;
        this.lastCameraZ = cameraZ;
        setupTerrainCalls++;
        if (world == null) {
            return;
        }
        WorldJoinStateCensus.poll(world);
        long censusNow = System.currentTimeMillis();
        if (TERRAIN_CENSUS_ENABLED && censusNow - lastTerrainCensusPrintMillis >= 1000L) {
            lastTerrainCensusPrintMillis = censusNow;
            FacetBackend backend = FacetBackends.current();
            System.out.println("[Facet] FACET_TERRAIN_CENSUS " + censusLine()
                    + (backend == null ? " lane1=[no backend]"
                            : " lane1=[" + backend.facet$lane1DiagnosticsSummary() + "]"));
        }
        // The setup statistics print on the pass split's own report cadence: when its
        // closed-window count moves, the accumulated window drains beside its line.
        long windows = org.soutalab.facet.vulkan.FramePassTimings.reportWindows();
        if (windows != lastStatsWindow) {
            lastStatsWindow = windows;
            String line = setupStats.drainLine(ForgeSectionScanner.drainTintCells(),
                    ForgeSectionScanner.drainTintNanos());
            if (line != null) {
                // The slab segment rides the same line (D11-a instrument): resident count,
                // per-slab occupancy and the refusal split, read live at the drain.
                FacetBackend backend = FacetBackends.current();
                String slab = backend == null ? "" : backend.facet$lane1SlabSummary();
                if (!slab.isEmpty()) {
                    line += " " + slab;
                }
                // The dynamic-model capture's cost segment rides the same line
                // (R-143): cells captured, quads baked, milliseconds spent in
                // getExtendedState + getQuads on the render thread.
                String dyn = ForgeBlockFaceData.drainDynamicCaptureStats();
                if (!dyn.isEmpty()) {
                    line += " " + dyn;
                }
                // Periodic print is opt-in (PeriodicLog, default off); the drain above runs either way.
                if (org.soutalab.facet.vulkan.PeriodicLog.enabled()) {
                    System.out.println("[Facet] FACET_LANE1_SETUP_STATS " + line);
                }
            }
        }
        statsActive = org.soutalab.facet.vulkan.FramePassTimings.passSplitEnabled();
        frameSnapshots = 0;
        frameUploads = 0;
        frameRefusals = 0;
        if (!ensureBuildSide()) {
            return;
        }
        // Lane 4 distant LOD per-frame update (zero overhead when disabled)
        if (org.soutalab.facet.forge.lod.FacetLodDriver.isConfiguredEnabled()) {
            if (lodDriver == null) {
                java.nio.file.Path cacheRoot = Minecraft.getMinecraft().gameDir.toPath().resolve("facet-lod");
                lodDriver = new org.soutalab.facet.forge.lod.FacetLodDriver(cacheRoot);
            }
            int nearRd = Minecraft.getMinecraft().gameSettings != null
                    ? Minecraft.getMinecraft().gameSettings.renderDistanceChunks : 12;
            lodDriver.updateFrame(world, cameraX, cameraY, cameraZ, nearRd, FacetBackends.current());
        } else if (lodDriver != null) {
            FacetBackend b = FacetBackends.current();
            if (b != null) {
                b.facet$lane4Configure(false,
                        org.soutalab.facet.forge.lod.FacetLodDriver.configuredDistanceChunks(), 12);
            }
        }
        // Per-tick bookkeeping: the loaded-set diff, the light promotion and the fingerprint
        // sweep only have new information when a client tick lands, so they run on tick
        // boundaries instead of re-scanning the whole resident set every render frame.
        // Drains and build scheduling stay per-frame (they are budgeted and event-shaped).
        // The st* brackets are the G2-30 rewiring of the pass split's dead slots onto these
        // real boundaries: inclusive and report-only, they never steer the work.
        boolean tick = tickGate.advance(world.getTotalWorldTime());
        if (tick) {
            org.soutalab.facet.vulkan.FramePassTimings.begin("stEvents");
            try {
                tickEventResidency();
                promoteAwaitingLight();
            } finally {
                org.soutalab.facet.vulkan.FramePassTimings.end("stEvents");
            }
            org.soutalab.facet.vulkan.FramePassTimings.begin("stUpdate");
            try {
                if (EVENT_LIGHT_SWEEP
                        && ++eventSweepTicks >= EVENT_LIGHT_SWEEP_PERIOD_TICKS) {
                    // Event mode keeps the sweep as the safety net for light changes
                    // no event reports, at a reduced cadence (and behind its kill
                    // switch): the residency sets it cross-checks no longer change
                    // by whole-world walks, so a quarter-rate pass still re-checks
                    // every resident section within a few seconds.
                    eventSweepTicks = 0;
                    sweepLightFingerprints();
                }
            } finally {
                org.soutalab.facet.vulkan.FramePassTimings.end("stUpdate");
            }
            if (LittleTilesTerrainAdapter.present()) {
                littleTiles.pollDirty(world, (sx, sy, sz) -> {
                    long k = key(sx, sy, sz);
                    if (present.contains(k)) {
                        markDirty(k);
                    }
                });
            }
        }
        org.soutalab.facet.vulkan.FramePassTimings.begin("stUpload");
        try {
            drainFinishedBuilds();
        } finally {
            org.soutalab.facet.vulkan.FramePassTimings.end("stUpload");
        }
        // The drain can append fresh sprite numbers (LittleTiles) after this frame's
        // push already ran in ensureBuildSide: re-check the gate so they reach the
        // backend in the same frame instead of one frame late (DS-AUDIT F-5). When
        // nothing grew this is a size comparison only.
        pushTextureCellTableIfGrown();
        scheduleBuilds(cameraX, cameraY, cameraZ);
        // True visGraph selection, not resident.size(): census visible= vs resident=
        // is the S4 discriminator for q-facet-v040-0768; -1 when no backend is running.
        FacetBackend visibleBackend = FacetBackends.current();
        visibleSectionCount = visibleBackend == null ? -1
                : visibleBackend.facet$lane1MainVisibleCount();
        if (statsActive) {
            setupStats.noteFrame(tick, frameSnapshots, frameUploads, frameRefusals,
                    dirty.size(), pending.size());
        }
    }

    private boolean ensureBuildSide() {
        if (scheduler == null) {
            int configured = configuredMeshThreads;
            scheduler = configured > 0
                    ? new TerrainBuildScheduler(resolvedMeshThreads())
                    : new TerrainBuildScheduler();
            fluids = FluidloggedProbe.resolve();
        }
        if (faceData != null && faceDataPackSettings != configuredPackBlockSettings) {
            // The pack changed under a built table (diagnosis T1-2f): the mc_Entity
            // column was packed against the previous settings. Drop the table - it is
            // rebuilt below against the current settings - and requeue every present
            // section so its slab rows are rewritten with the new ids.
            faceData = null;
            for (long k : present) {
                markDirty(k);
            }
        }
        boolean wantedPackInUse = configuredPackVertexRequirements != null;
        org.soutalab.facet.core.shader.TerrainVertexRequirements wantedRequirements =
                wantedPackInUse
                        ? configuredPackVertexRequirements
                        : org.soutalab.facet.core.shader.TerrainVertexRequirements.NONE;
        if (wantedPackInUse != appliedPackInUse
                || !wantedRequirements.equals(appliedPackVertexRequirements)) {
            // The pack's active state or vertex requirements changed (diagnosis T1-2):
            // hand the new set to the resident store - it materializes or releases the
            // auxiliary columns from retained values where it can - and requeue every
            // present section, so sections whose uploads predate the change are remeshed
            // with the pack-appropriate merging (1x1 unit quads when packInUse) and columns.
            // Until a backend exists there is no store to hand to (a fresh store starts at
            // NONE, so only a non-NONE or pack-ON want waits).
            FacetBackend backend = FacetBackends.current();
            if (backend != null) {
                backend.facet$lane1SetVertexRequirements(wantedRequirements);
                appliedPackInUse = wantedPackInUse;
                appliedPackVertexRequirements = wantedRequirements;
                for (long k : present) {
                    markDirty(k);
                }
            } else if (!wantedPackInUse && wantedRequirements
                    == org.soutalab.facet.core.shader.TerrainVertexRequirements.NONE) {
                appliedPackInUse = false;
                appliedPackVertexRequirements = wantedRequirements;
            }
        }
        if (faceData == null) {
            int atlasId = LightmapIdSource.atlasTextureId();
            var textures = VulkanTextureRegistry.captureStore();
            int width = textures.textureLevelParameter(atlasId, 0, GL11.GL_TEXTURE_WIDTH);
            int height = textures.textureLevelParameter(atlasId, 0, GL11.GL_TEXTURE_HEIGHT);
            // Wait for the level-0 allocation before baking permanent cell origins.
            if (width <= 0 || height <= 0) {
                return false;
            }
            spriteIndex = new AtlasSpriteIndex();
            spriteIndex.setAtlasSize(width, height);
            faceData = ForgeBlockFaceData.build(spriteIndex, configuredPackBlockSettings);
            faceDataPackSettings = configuredPackBlockSettings;
            faceDataGeneration++;
            // The new index renumbers every sprite: the animation ledger's entries name
            // indices of the previous numbering and are dropped, to be re-registered as
            // the resident sections' rebuilds are accepted.
            animatedTextures.clear();
            // The backend's cell/rect tables were pushed against the previous
            // numbering: re-arm the push even when the new index has the same size
            // (DS-AUDIT F-3 - the size-only gate would otherwise keep stale tables).
            pushedTextureCellCount = -1;
            noteFaceTableCensus(width, height);
        }
        pushTextureCellTableIfGrown();
        return true;
    }

    /**
     * R-125 instruments 1 and 5: notes the just-built face table into the censuses - the
     * watched states' baked (texture, cell) rows, the missing sprite's index and cell, the
     * sprite occupying cell (0, 0), and the watched state ids the mesher's path census
     * counts. The readings are taken from the built table and the index as they stand, so
     * the verification summary can be compared against the slab census of the same run.
     */
    private void noteFaceTableCensus(int width, int height) {
        var watched = new ArrayList<org.soutalab.facet.vulkan.FaceTableCensus.WatchedFace>();
        var watchedStateIds = new java.util.ArrayList<Integer>();
        for (String spec : org.soutalab.facet.vulkan.FaceTableCensus.watchSpecs()) {
            String[] fields = org.soutalab.facet.vulkan.FaceTableCensus.splitWatchSpec(spec);
            net.minecraft.block.Block block = null;
            int meta = -1;
            if (fields != null) {
                try {
                    meta = Integer.parseInt(fields[1]);
                    block = net.minecraft.block.Block.REGISTRY.getObject(
                            new net.minecraft.util.ResourceLocation(fields[0]));
                } catch (RuntimeException ignored) {
                    // Unparseable spec: reported unresolved below, like an unknown block.
                }
            }
            if (block == null || meta < 0) {
                watched.add(new org.soutalab.facet.vulkan.FaceTableCensus.WatchedFace(
                        spec, -1, null, null));
                continue;
            }
            int stateId = faceData.idOfState(block.getStateFromMeta(meta));
            int[] textures = new int[6];
            int[] cells = new int[6];
            for (int dir = 0; dir < 6; dir++) {
                textures[dir] = faceData.faceTexture(stateId, dir);
                cells[dir] = faceData.faceCell(stateId, dir);
            }
            watched.add(new org.soutalab.facet.vulkan.FaceTableCensus.WatchedFace(
                    spec, stateId, textures, cells));
            watchedStateIds.add(stateId);
        }
        net.minecraft.client.renderer.texture.TextureAtlasSprite missingSprite =
                Minecraft.getMinecraft().getTextureMapBlocks().getMissingSprite();
        net.minecraft.client.renderer.texture.TextureAtlasSprite atCell00 = spriteIndex.spriteAtCell(0);
        org.soutalab.facet.vulkan.FaceTableCensus.noteBuild(
                faceDataGeneration, width, height, spriteIndex.size(), watched,
                missingSprite == null ? null : missingSprite.getIconName(),
                spriteIndex.indexOf(missingSprite), spriteIndex.cellFor(missingSprite),
                atCell00 == null ? null : atCell00.getIconName(),
                spriteIndex.indexOf(atCell00), spriteIndex.spritesAtCell(0));
        int[] stateIds = new int[watchedStateIds.size()];
        for (int i = 0; i < stateIds.length; i++) {
            stateIds[i] = watchedStateIds.get(i);
        }
        org.soutalab.facet.vulkan.SectionQuadCensus.noteWatchedStates(stateIds);
        dumpWatchedPoolRanges(stateIds);
    }

    /**
     * R-143 attribution: for each watched state, the built pool's own general range
     * aggregated by (textureIndex, sprite name, cell). The mesher-side emission
     * census (emittedGeneral) and this build-side dump bracket the mesher's range
     * reads: a sprite present here but never emitted names the range bookkeeping,
     * a sprite absent here was never in the pool the table built.
     */
    private void dumpWatchedPoolRanges(int[] stateIds) {
        if (stateIds.length == 0 || faceData == null || spriteIndex == null) {
            return;
        }
        BlockFaceData.ModelQuadView view = new BlockFaceData.ModelQuadView();
        for (int stateId : stateIds) {
            int count = faceData.generalQuadCount(stateId);
            java.util.Map<Integer, Integer> byTexture = new java.util.TreeMap<>();
            for (int q = 0; q < count; q++) {
                faceData.readGeneralQuad(stateId, q, view);
                byTexture.merge(view.textureIndex, 1, Integer::sum);
            }
            StringBuilder line = new StringBuilder("[Facet] FACET_POOL_STATE_DUMP state=")
                    .append(stateId).append(" general=").append(count).append(" [");
            boolean first = true;
            for (java.util.Map.Entry<Integer, Integer> entry : byTexture.entrySet()) {
                if (!first) {
                    line.append(' ');
                }
                first = false;
                int tex = entry.getKey();
                net.minecraft.client.renderer.texture.TextureAtlasSprite sprite =
                        spriteIndex.spriteAt(tex);
                int cell = sprite == null ? 0 : spriteIndex.cellFor(sprite);
                line.append("tex=").append(tex)
                        .append(" sprite=").append(sprite == null ? "null" : sprite.getIconName())
                        .append(" cell=(")
                        .append(org.soutalab.facet.core.geometry.PackedAxisQuad.cellU(cell))
                        .append(',')
                        .append(org.soutalab.facet.core.geometry.PackedAxisQuad.cellV(cell))
                        .append("):")
                        .append(entry.getValue());
            }
            System.out.println(line.append(']'));
        }
    }

    /**
     * The general stream's shaders resolve a quad's texture index through the backend's texture-cell
     * table; push a fresh snapshot whenever meshing has indexed new sprites since the last push.
     */
    private void pushTextureCellTableIfGrown() {
        if (spriteIndex == null || spriteIndex.size() == pushedTextureCellCount) {
            return;
        }
        var backend = org.soutalab.facet.vulkan.FacetBackends.current();
        if (backend == null) {
            return;
        }
        backend.facet$setTextureCellTable(spriteIndex.cellTable());
        backend.facet$setTextureRectTable(spriteIndex.rectTable());
        // The R-125 rect-hash census names pattern rectangles by sprite; the names ride
        // with the same growth event as the tables they index.
        org.soutalab.facet.vulkan.AtlasRectHashCensus.noteSpriteNames(spriteIndex.spriteNames());
        pushedTextureCellCount = spriteIndex.size();
    }

    private final LongOpenHashSet populatedChunks = new LongOpenHashSet();

    /**
     * The chunk columns the loaded-set diff has registered as loaded (warmrise W1-1):
     * {@link #scheduleRebuildForBlockArea} reads it to tell a brand-new column's
     * arrival notification (whose neighbour fan-out is pure re-queue waste) from a
     * full-column re-send for a column the diff already knows. Rebuilt by every
     * {@link #diffLoadedSections} alongside {@link #populatedChunks}.
     */
    private final LongOpenHashSet loadedChunkColumns = new LongOpenHashSet();

    /**
     * Re-queues the six face neighbours of a section that emptied inside its
     * still-loaded chunk column (BH7-3, narrowed by warmrise W1-2): a neighbour
     * joins when it is still present and either resident or in flight - an
     * in-flight neighbour's snapshot was filled with the vanished section still
     * present and would bake the seam hole in when it lands (dirty survives the
     * drain, which never touches it on the success path). A neighbour that
     * vanishes later in the same diff cleans the mark up with its own
     * unmarkDirty and pending cancel.
     *
     * @return how many neighbours were newly queued
     */
    int requeueFaceNeighbours(int x, int y, int z) {
        int requeued = 0;
        for (int[] offset : FACE_NEIGHBOUR_OFFSETS) {
            int ny = y + offset[1];
            if (ny < 0 || ny > 15) {
                continue;
            }
            long nk = key(x + offset[0], ny, z + offset[2]);
            if (present.contains(nk)
                    && (resident.contains(nk) || pending.containsKey(nk))
                    && markDirty(nk)) {
                requeued++;
            }
        }
        return requeued;
    }

    /** The six face-neighbour offsets {@link #requeueFaceNeighbours} walks. */
    private static final int[][] FACE_NEIGHBOUR_OFFSETS = {
            {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    /**
     * Sweeps build-queue entries whose section is not in {@link #present} -
     * sections that were queued but vanished before ever becoming resident
     * (warmrise W1-3). Left in place, a ghost key costs the picker a scan slot
     * every frame for the rest of the session, and a ghost that does get picked
     * pays a full scanner fill for an unloaded chunk whose result the drain
     * then drops. Pending ghosts are cancelled through the same discard path
     * the vanish loop uses for residents.
     *
     * @return how many queue entries were purged (dirty plus pending)
     */
    int purgeVanishedGhosts() {
        int purged = 0;
        if (!dirty.isEmpty()) {
            LongIterator dirtyIt = dirty.iterator();
            while (dirtyIt.hasNext()) {
                long k = dirtyIt.nextLong();
                if (!present.contains(k)) {
                    dirtyIt.remove();
                    dirtySinceFrame.remove(k);
                    starvedUntil.remove(k);
                    purged++;
                }
            }
        }
        if (!pending.isEmpty()) {
            ObjectIterator<Long2ObjectMap.Entry<CompletableFuture<MeshBuffers>>> pendingIt =
                    pending.long2ObjectEntrySet().iterator();
            while (pendingIt.hasNext()) {
                Long2ObjectMap.Entry<CompletableFuture<MeshBuffers>> entry = pendingIt.next();
                // A fastutil entry is a live view of its table slot: read the key
                // and the value before the remove invalidates them.
                long k = entry.getLongKey();
                CompletableFuture<MeshBuffers> stale = entry.getValue();
                if (!present.contains(k)) {
                    pendingIt.remove();
                    pendingSinceMillis.remove(k);
                    pendingBuildGenerations.remove(k);
                    pendingRawFingerprints.remove(k);
                    discardPendingBuild(stale);
                    purged++;
                }
            }
        }
        return purged;
    }

    private void diffLoadedSections() {
        present.clear();
        populatedChunks.clear();
        loadedChunkColumns.clear();
        ChunkProviderClient provider = world.getChunkProvider();
        int lodIngestedThisTick = 0;
        boolean lodActive = lodDriver != null && org.soutalab.facet.forge.lod.FacetLodDriver.isConfiguredEnabled();
        // Rebuild the tile-entity index in the same chunk pass, or skip it altogether
        // when the index is already built as empty and the world carries no tile entities.
        boolean rebuildTeIndex = !(tileEntityIndexBuilt && tileEntityPopulation == 0
                && world.loadedTileEntityList.isEmpty());
        int matchedResident = 0;
        int addedByDiff = 0;
        if (provider instanceof ChunkProviderClientAccessor accessor) {
            if (rebuildTeIndex) {
                resetTileEntityIndex(true);
            }
            for (Chunk chunk : accessor.celeritas$getLoadedChunks().values()) {
                if (chunk == null) {
                    continue;
                }
                if (rebuildTeIndex) {
                    indexChunkTileEntities(chunk);
                }
                if (chunk.isEmpty()) {
                    continue;
                }
                long colKey = net.minecraft.util.math.ChunkPos.asLong(chunk.x, chunk.z);
                loadedChunkColumns.add(colKey);
                if (lodActive && lodIngestedThisTick < 32 && ingestedLodChunks.add(colKey)) {
                    lodDriver.onChunkLoaded(world, chunk);
                    lodIngestedThisTick++;
                }
                if (chunk.isLightPopulated()) {
                    populatedChunks.add(colKey);
                }
                ExtendedBlockStorage[] storages = chunk.getBlockStorageArray();
                for (int y = 0; y < storages.length; y++) {
                    ExtendedBlockStorage storage = storages[y];
                    if (storage != null && !storage.isEmpty()) {
                        long k = key(chunk.x, y, chunk.z);
                        if (present.add(k)) {
                            if (resident.contains(k)) {
                                matchedResident++;
                            } else if (!pending.containsKey(k) && markDirty(k)) {
                                addedByDiff++;
                            }
                        }
                    }
                }
            }
        } else if (rebuildTeIndex) {
            resetTileEntityIndex(false);
        }
        FacetBackend backend = FacetBackends.current();
        // Sections that vanished: unload from the store. Every distinct present key that
        // matched resident was counted above, so matchedResident == resident.size() proves
        // zero resident sections vanished and skips the full resident walk.
        int requeuedByVanish = 0;
        int removedByVanish = 0;
        if (matchedResident < resident.size()) {
            LongIterator residentIt = resident.iterator();
            while (residentIt.hasNext()) {
                long k = residentIt.nextLong();
                if (!present.contains(k)) {
                    removedByVanish++;
                    residentIt.remove();
                    removeResidentSectionData(k, backend);
                    // The scanner reads a 3x3x3 neighbourhood, so the vanished section
                    // was part of its neighbours' meshes: faces a neighbour culled
                    // against it stay culled - a hollow shell at the seam - unless the
                    // neighbour rebuilds (BH7-3). The fan-out is deliberately narrow
                    // (warmrise W1-2): a vanish whose chunk column itself unloaded gets
                    // none - the neighbours sit at the view's outer edge, unload within
                    // a second themselves, and re-queueing them was a quarter of all
                    // dirty supply in sustained flight. A section that emptied inside
                    // its still-loaded column (a block edit hollowed it out) re-queues
                    // only the six face neighbours, the ones the neighbour occlusion
                    // culling actually reads; the twenty diagonal neighbours share no
                    // face with it. Appearances deliberately get no fan-out: the light
                    // side of an appearance is R2-12's seat, and the block side costs
                    // overdraw only, except for liquids: see liquidAwaitingColumns.
                    int x = keyX(k), y = keyY(k), z = keyZ(k);
                    if (loadedChunkColumns.contains(
                            net.minecraft.util.math.ChunkPos.asLong(x, z))) {
                        requeuedByVanish += requeueFaceNeighbours(x, y, z);
                    }
                }
            }
        }
        // Queue entries whose section vanished before ever becoming resident:
        // the vanish loop above walks resident only, so a section queued at the
        // view edge and unloaded before its build ever issued would stay in the
        // queue forever (warmrise W1-3).
        int purgedGhosts = purgeVanishedGhosts();
        if (statsActive) {
            if (addedByDiff > 0) {
                setupStats.noteDirtyAddedByDiff(addedByDiff);
            }
            if (requeuedByVanish > 0) {
                setupStats.noteVanishRequeued(requeuedByVanish);
            }
            if (removedByVanish > 0) {
                setupStats.noteVanishRemoved(removedByVanish);
            }
            setupStats.noteDiffSets(present.size(), loadedChunkColumns.size());
            if (purgedGhosts > 0) {
                setupStats.noteDirtyPurged(purgedGhosts);
            }
        }
    }

    /**
     * Removes everything a resident section owns outside the {@link #resident} set
     * itself: the backend store entry, the animated-texture registration, the light
     * fingerprint, the queue entry and any in-flight build (discarded through the
     * same path a world switch uses). The caller removes the key from
     * {@link #resident} - the diff's vanish loop does it through its iterator, the
     * event path through the set - so the two vanish shapes share this one body and
     * cannot drift apart.
     */
    void removeResidentSectionData(long k, FacetBackend backend) {
        // The vanish funnel both residency modes share: the section's cached
        // slice describes storage the world no longer has at this key.
        sharedRawCache.invalidateSection(
                RawSectionCache.packSection(keyX(k), keyY(k), keyZ(k)));
        if (backend != null) {
            backend.facet$lane1RemoveSection(keyX(k), keyY(k), keyZ(k));
        }
        animatedTextures.removeSection(k);
        sweepKeysDirty = true;
        lightFingerprints.remove(k);
        liquidAwaitingColumns.remove(k);
        unmarkDirty(k);
        CompletableFuture<MeshBuffers> stale = pending.remove(k);
        if (stale != null) {
            pendingSinceMillis.remove(k);
            pendingBuildGenerations.remove(k);
            pendingRawFingerprints.remove(k);
            discardPendingBuild(stale);
        }
    }

    // ------------------------------------------------------------------
    // Event-driven residency (redesign PR-1; probe facet.terrain.eventResidency)
    // ------------------------------------------------------------------

    /**
     * A chunk finished loading (the ChunkProviderClient {@code loadChunk} seat; at the
     * seat's return the chunk is in the provider's map and marked loaded): indexes
     * the chunk's block entities and registers whatever content is already
     * readable. A freshly created chunk carries no block data yet - the chunk-data
     * packet fills it after this seat - so for the common arrival the registration
     * below lands nothing and the column's sections register at the packet's
     * render mark instead ({@link #reconcileArrivedColumn}); a chunk that arrives
     * pre-filled registers here in full, mirroring one pass of
     * {@link #diffLoadedSections} over that single chunk. Inert unless the
     * event-residency probe is on.
     */
    public void onChunkLoaded(Chunk chunk) {
        if (!EVENT_RESIDENCY || world == null || chunk == null || chunk.getWorld() != world) {
            return;
        }
        long colKey = net.minecraft.util.math.ChunkPos.asLong(chunk.x, chunk.z);
        // The block-entity index takes the chunk's entities first, mirroring the
        // diff's order (indexing precedes the empty-chunk skip there too). A column
        // the index already holds a share of is re-indexed from scratch: loadChunk
        // can be called again for a column that never unloaded (a chunk re-send),
        // and a second indexing on top of the first would double the population.
        if (tileEntityIndexBuilt) {
            if (tileEntityPopulationByColumn.containsKey(colKey)) {
                removeColumnTileEntities(colKey, chunk.x, chunk.z);
            }
            indexChunkTileEntities(chunk);
        }
        if (chunk.isEmpty()) {
            return;
        }
        applyColumnLoaded(colKey, chunk.isLightPopulated());
        ExtendedBlockStorage[] storages = chunk.getBlockStorageArray();
        int added = 0;
        for (int y = 0; y < storages.length; y++) {
            ExtendedBlockStorage storage = storages[y];
            if (storage != null && !storage.isEmpty()) {
                if (applySectionAppeared(key(chunk.x, y, chunk.z))) {
                    added++;
                }
            }
        }
        if (statsActive) {
            if (added > 0) {
                setupStats.noteDirtyAddedByDiff(added);
            }
            setupStats.noteDiffSets(present.size(), loadedChunkColumns.size());
        }
    }

    /**
     * A chunk left the provider's map (the ChunkProviderClient {@code unloadChunk}
     * seat; in 1.12.2 the removal from the map is synchronous inside that method, so
     * at the seat's return the column is already gone from the map the diff reads):
     * every section of the column gets the diff's vanish treatment, without the
     * face-neighbour fan-out - a whole-column unload is the case the fan-out
     * deliberately skips, and the column key leaving {@link #loadedChunkColumns} is
     * what the diff's own fan-out test reads. Inert unless the probe is on.
     */
    public void onChunkUnloaded(int cx, int cz) {
        if (!EVENT_RESIDENCY || world == null) {
            return;
        }
        applyColumnUnloaded(cx, cz);
    }

    /** Registers a freshly loaded column: the residency columns, light population and the LOD queue. */
    void applyColumnLoaded(long colKey, boolean lightPopulated) {
        // A load event can be a re-send of a column that never unloaded: whatever
        // the cache holds for it predates the new chunk object. The column key is
        // the chunk packing, so the coordinates decode straight out of it.
        sharedRawCache.invalidateColumn(colKey, (int) colKey, (int) (colKey >> 32));
        loadedChunkColumns.add(colKey);
        if (lightPopulated) {
            populatedChunks.add(colKey);
        } else {
            populatedChunks.remove(colKey);
        }
        if (ingestedLodChunks.add(colKey)) {
            pendingLodIngest.enqueue(colKey);
        }
        rebuildLiquidAround((int) colKey, (int) (colKey >> 32));
    }

    /** Whether the eight columns around ({@code cx}, {@code cz}) are loaded. */
    private boolean surroundingColumnsLoaded(int cx, int cz) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if ((dx != 0 || dz != 0) && !loadedChunkColumns.contains(
                        net.minecraft.util.math.ChunkPos.asLong(cx + dx, cz + dz))) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Queues the waiting liquid sections whose last missing neighbour is the column that just arrived. */
    private void rebuildLiquidAround(int cx, int cz) {
        if (liquidAwaitingColumns.isEmpty()) {
            return;
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if ((dx == 0 && dz == 0) || !surroundingColumnsLoaded(cx + dx, cz + dz)) {
                    continue;
                }
                for (int y = 0; y < 16; y++) {
                    long k = key(cx + dx, y, cz + dz);
                    if (liquidAwaitingColumns.remove(k) && present.contains(k)) {
                        markDirty(k);
                    }
                }
            }
        }
    }

    /** Remembers whether the build being issued for {@code k} sees all eight columns around it. */
    void noteBuildIssued(long k) {
        if (surroundingColumnsLoaded(keyX(k), keyZ(k))) {
            issuedAtLoadedEdge.remove(k);
        } else {
            issuedAtLoadedEdge.add(k);
        }
    }

    /** An accepted upload: a liquid border meshed against a missing column waits for it, or rebuilds if it came since. */
    void noteLiquidEdge(long k, boolean liquidAtEdge) {
        if (!issuedAtLoadedEdge.remove(k) || !liquidAtEdge) {
            liquidAwaitingColumns.remove(k);
        } else if (surroundingColumnsLoaded(keyX(k), keyZ(k))) {
            markDirty(k);
        } else {
            liquidAwaitingColumns.add(k);
        }
    }

    /**
     * Registers one section the world now has: {@link #present} gains it, and a section
     * neither resident nor in flight joins the build queue - the diff's per-section
     * rule, shared so the event path and the diff cannot drift apart.
     *
     * @return true when the section was newly queued
     */
    boolean applySectionAppeared(long k) {
        if (!present.add(k)) {
            return false;
        }
        return !resident.contains(k) && !pending.containsKey(k) && markDirty(k);
    }

    /** The unload bookkeeping at key level (what {@link #onChunkUnloaded} drives). */
    void applyColumnUnloaded(int cx, int cz) {
        long colKey = net.minecraft.util.math.ChunkPos.asLong(cx, cz);
        // The whole column leaves the cache with the residency sets, including
        // slices of sections that were never resident (captured only as some
        // neighbour's apron) and so never pass the vanish funnel below.
        sharedRawCache.invalidateColumn(colKey, cx, cz);
        loadedChunkColumns.remove(colKey);
        populatedChunks.remove(colKey);
        ingestedLodChunks.remove(colKey);
        FacetBackend backend = FacetBackends.current();
        int removed = 0;
        for (int y = 0; y < 16; y++) {
            long k = key(cx, y, cz);
            present.remove(k);
            awaitingLight.remove(k);
            if (resident.remove(k)) {
                removeResidentSectionData(k, backend);
                removed++;
            }
        }
        // Queue entries for sections that never became resident stay behind as
        // ghosts; the per-tick purge drops them, the same bound the diff path has
        // always given them (they can only be dropped once present no longer
        // contains them, which this method just established).
        removeColumnTileEntities(colKey, cx, cz);
        if (statsActive) {
            if (removed > 0) {
                setupStats.noteVanishRemoved(removed);
            }
            setupStats.noteDiffSets(present.size(), loadedChunkColumns.size());
        }
    }

    /**
     * Removes one column's contribution to the block-entity index: the section buckets
     * keyed by the column's sections leave with their buckets recycled to the pool,
     * unsectioned entities positioned in the column drop out of the flat list, and the
     * population counter loses exactly the share {@link #indexChunkTileEntities}
     * recorded for the column.
     */
    void removeColumnTileEntities(long colKey, int cx, int cz) {
        for (int y = 0; y < 16; y++) {
            TileEntitySectionBucket bucket = tileEntitiesBySection.remove(key(cx, y, cz));
            if (bucket != null) {
                bucket.entities.clear();
                bucket.box = null;
                tileEntityBucketPool.add(bucket);
            }
        }
        if (!unsectionedTileEntities.isEmpty()) {
            unsectionedTileEntities.removeIf(te -> {
                net.minecraft.util.math.BlockPos pos = te.getPos();
                return pos != null && (pos.getX() >> 4) == cx && (pos.getZ() >> 4) == cz;
            });
        }
        int recorded = tileEntityPopulationByColumn.remove(colKey);
        if (recorded != 0) {
            tileEntityPopulation -= recorded;
        }
    }

    /**
     * Reconciles one column's residency with its chunk's content as it stands now
     * (event mode): the arrival half of the full-column notification in
     * {@link #scheduleRebuildForBlockArea} is the chunk-data packet's own render
     * mark, which fires after {@code fillChunk} has written the block data into
     * the chunk the {@code loadChunk} seat returned empty - so this seat, not the
     * load seat, is where an arrival's sections can first be read truthfully.
     * Mirrors one pass of {@link #diffLoadedSections} over the single chunk: a
     * filled column registers with its non-empty sections (a section a re-send
     * emptied vanishes, a filled one appears), a column a re-send emptied
     * wholesale vanishes like an unload, and a column the provider no longer
     * holds - the unload half of the notification pair, whose residency the
     * unload event already applied - is left alone.
     */
    void reconcileArrivedColumn(int cx, int cz) {
        if (world == null) {
            return;
        }
        Chunk chunk = world.getChunkProvider().getLoadedChunk(cx, cz);
        if (chunk == null) {
            return;
        }
        long colKey = net.minecraft.util.math.ChunkPos.asLong(cx, cz);
        if (chunk.isEmpty()) {
            // A re-send can empty a column the events registered while it was
            // full; the diff would drop it from every set on its next pass.
            if (loadedChunkColumns.contains(colKey)) {
                applyColumnUnloaded(cx, cz);
            }
            return;
        }
        applyColumnLoaded(colKey, chunk.isLightPopulated());
        ExtendedBlockStorage[] storages = chunk.getBlockStorageArray();
        int added = 0;
        for (int y = 0; y < storages.length; y++) {
            ExtendedBlockStorage storage = storages[y];
            if (applySectionEmptiness(key(cx, y, cz), storage != null && !storage.isEmpty())) {
                added++;
            }
        }
        if (statsActive) {
            if (added > 0) {
                setupStats.noteDirtyAddedByDiff(added);
            }
            setupStats.noteDiffSets(present.size(), loadedChunkColumns.size());
        }
    }

    /**
     * Reconciles one section's residency with its chunk's actual storage (event mode):
     * block edits inside a loaded column change a section's emptiness without any
     * chunk event, and the diff used to re-derive it on the next tick - a section that
     * filled was invisible to {@link #scheduleRebuildForBlockArea} (it queues present
     * sections only) and a section that emptied stayed present. Reading the one
     * storage the rebuild box already touches restores the derivation at the seat
     * that needs it.
     *
     * @return true when the section was newly queued by the reconciliation
     */
    boolean reconcileSectionEmptiness(int x, int y, int z) {
        if (world == null) {
            return false;
        }
        Chunk chunk = world.getChunkProvider().getLoadedChunk(x, z);
        if (chunk == null) {
            return false;
        }
        long colKey = net.minecraft.util.math.ChunkPos.asLong(x, z);
        if (!loadedChunkColumns.contains(colKey) || chunk.isEmpty()) {
            // The column's registration does not match its content: either the
            // events never registered it (a column that filled without an
            // arrival the seats caught - the emptiness test below would refuse
            // it forever, the starvation shape) or its content is gone while
            // the registration stands. Reconcile the whole column from its
            // chunk first, then read the section's state as reconciled.
            reconcileArrivedColumn(x, z);
            if (!loadedChunkColumns.contains(colKey)) {
                return false;
            }
        }
        ExtendedBlockStorage[] storages = chunk.getBlockStorageArray();
        if (y < 0 || y >= storages.length) {
            return false;
        }
        ExtendedBlockStorage storage = storages[y];
        return applySectionEmptiness(key(x, y, z), storage != null && !storage.isEmpty());
    }

    /**
     * The emptiness transition at key level: a fill queues the section like an
     * appearance; an emptying runs the vanish treatment, with the face-neighbour
     * fan-out - the column is still loaded, which is exactly the diff's fan-out case.
     *
     * @return true when the section was newly queued
     */
    boolean applySectionEmptiness(long k, boolean nonEmpty) {
        if (nonEmpty) {
            return applySectionAppeared(k);
        }
        if (present.remove(k)) {
            awaitingLight.remove(k);
            if (resident.remove(k)) {
                removeResidentSectionData(k, FacetBackends.current());
                requeueFaceNeighbours(keyX(k), keyY(k), keyZ(k));
            }
        }
        return false;
    }

    /**
     * The event mode's per-tick bookkeeping: the full diff runs once per world to
     * seed the event-maintained sets (chunk events can fire before the first
     * setupTerrain of a world, and the seed makes those early arrivals fall out of
     * the same walk that used to run every tick); after that, a tick only drains the
     * LOD ingest queue at its cap and purges queue ghosts - the two pieces of the
     * diff whose inputs are not chunk-lifecycle events. The parity audit, when its
     * probe is on, re-derives the expected sets from the provider map and reports
     * whatever drift the events missed.
     */
    private void tickEventResidency() {
                if (!eventResidencySynced) {
            diffLoadedSections();
            eventResidencySynced = true;
            return;
        }
        drainPendingLodIngest();
        int purgedGhosts = purgeVanishedGhosts();
        if (statsActive && purgedGhosts > 0) {
            setupStats.noteDirtyPurged(purgedGhosts);
        }
            }

    /** Drains queued LOD ingests at the diff's per-tick cap, skipping columns that unloaded again. */
    private void drainPendingLodIngest() {
        if (pendingLodIngest.isEmpty()) {
            return;
        }
        boolean lodActive = lodDriver != null
                && org.soutalab.facet.forge.lod.FacetLodDriver.isConfiguredEnabled();
        int drained = 0;
        while (!pendingLodIngest.isEmpty() && drained < 32) {
            long colKey = pendingLodIngest.dequeueLong();
            drained++;
            if (!lodActive || !ingestedLodChunks.contains(colKey)) {
                continue;
            }
            // ChunkPos.asLong packs x in the low half and z in the high half.
            Chunk chunk = world.getChunkProvider().getLoadedChunk(
                    (int) colKey, (int) (colKey >> 32));
            if (chunk != null) {
                lodDriver.onChunkLoaded(world, chunk);
            }
        }
    }

    /**
     * The event-residency parity audit (probe {@code facet.terrain.eventResidencyParity},
     * opt-in, event mode only): rebuilds the expected residency sets from the
     * provider's loaded-chunk map - the diff's own inputs - and prints the drift
     * counts with a few sample keys. A nonzero drift is a missed lifecycle event (a
     * mod writing the chunk map directly, a light-population flip with no load
     * behind it), the failure mode that would make event residency lose terrain;
     * the audit is how a leg proves the events complete instead of assuming it.

    /**
     * Whether the block-entity index describes the loaded population right now.
     * <p>
     * C-1 (q-facet-v040-0154): the index was rebuilt only on the tick boundary, so a
     * tile entity that arrived or left mid-tick left the population check failing for
     * every remaining frame of that tick, and both consumers (the block-entity drive
     * and the shadow supply sweep) silently fell back to the unsectioned full walk -
     * the section culling vanished with no signal on exactly the frames where block
     * entities were being placed or broken. The render side now rebuilds the index
     * itself the first time it observes a new population value. The attempt is keyed
     * by that value: a world whose loaded list persistently disagrees with the chunk
     * maps pays one rebuild per population change and then walks exactly as before,
     * never a rebuild per frame.
     */
    private boolean tileEntityIndexCurrent() {
        if (world == null) {
            return false;
        }
        int loaded = world.loadedTileEntityList.size();
        if (tileEntityIndexBuilt && tileEntityPopulation == loaded) {
            return true;
        }
        if (tileEntityIndexRebuildAttemptedFor != loaded) {
            tileEntityIndexRebuildAttemptedFor = loaded;
            rebuildTileEntityIndex(world.getChunkProvider());
        }
        return tileEntityIndexBuilt && tileEntityPopulation == loaded;
    }

    /**
     * Rebuilds the block-entity index from the loaded chunks' own tile-entity maps, on
     * the tick boundary that already walks every loaded chunk for the section diff. The
     * world's loaded list is fed by the same chunk load/unload events, so the two
     * populations agree in steady state; {@link #renderBlockEntities} compares them and
     * falls back to the full walk whenever they disagree, so a population the index
     * somehow missed is rendered the old way for those frames, never dropped.
     * <p>
     * Classification happens here, at tick rate, not per frame: a tile entity joins a
     * section's list only when its render box is contained in that section (the one case
     * where the section's frustum verdict implies the box's). A box that cannot be asked
     * - null, or a mod box that throws when read - cannot be proven contained and goes
     * to the unsectioned list, which the frame tests individually as before.
     */
    private void resetTileEntityIndex(boolean built) {
        if (!tileEntitiesBySection.isEmpty()) {
            for (TileEntitySectionBucket bucket : tileEntitiesBySection.values()) {
                bucket.entities.clear();
                bucket.box = null;
                tileEntityBucketPool.add(bucket);
            }
            tileEntitiesBySection.clear();
        }
        if (!unsectionedTileEntities.isEmpty()) {
            unsectionedTileEntities.clear();
        }
        tileEntityPopulationByColumn.clear();
        tileEntityPopulation = 0;
        tileEntityIndexBuilt = built;
        // Any index rebuild or clear invalidates every memoized beWalk verdict.
        beVerdictGeneration++;
        beSectionVerdictMemo.clear();
        beTeVerdictMemo.clear();
        beMemoSnapshotValid = false;
    }

    private void indexChunkTileEntities(Chunk chunk) {
        java.util.Map<net.minecraft.util.math.BlockPos, TileEntity> teMap = chunk.getTileEntityMap();
        // The per-column share of the population this call is about to add, recorded
        // before the empty-map return so the map always holds the last indexing's
        // count for the column (the event path's unload removal subtracts it again).
        tileEntityPopulationByColumn.put(
                net.minecraft.util.math.ChunkPos.asLong(chunk.x, chunk.z), teMap.size());
        if (teMap.isEmpty()) {
            return;
        }
        for (TileEntity te : teMap.values()) {
            tileEntityPopulation++;
            net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer<?> renderer =
                    TileEntityRendererDispatcher.instance.getRenderer(te);
            if (renderer == null) {
                continue;
            }
            net.minecraft.util.math.BlockPos pos = te.getPos();
            boolean sectioned = false;
            if (pos != null && !isGlobalRenderer(renderer, te)) {
                int sx = pos.getX() >> 4;
                int sy = pos.getY() >> 4;
                int sz = pos.getZ() >> 4;
                net.minecraft.util.math.AxisAlignedBB box = null;
                try {
                    box = te.getRenderBoundingBox();
                } catch (RuntimeException ignored) {
                    // A box that throws when read cannot be proven contained.
                }
                if (renderBoxContainedInSection(box, sx, sy, sz)) {
                    long k = key(sx, sy, sz);
                    TileEntitySectionBucket bucket = tileEntitiesBySection.get(k);
                    if (bucket == null) {
                        int poolSize = tileEntityBucketPool.size();
                        bucket = poolSize > 0
                                ? tileEntityBucketPool.remove(poolSize - 1)
                                : new TileEntitySectionBucket();
                        bucket.box = new net.minecraft.util.math.AxisAlignedBB(
                                sx * 16.0, sy * 16.0, sz * 16.0,
                                sx * 16.0 + 16.0, sy * 16.0 + 16.0, sz * 16.0 + 16.0);
                        tileEntitiesBySection.put(k, bucket);
                    }
                    bucket.entities.add(te);
                    sectioned = true;
                }
            }
            if (!sectioned) {
                unsectionedTileEntities.add(te);
            }
        }
    }

    private void rebuildTileEntityIndex(ChunkProviderClient provider) {
        if (!(provider instanceof ChunkProviderClientAccessor accessor)) {
            resetTileEntityIndex(false);
            return;
        }
        resetTileEntityIndex(true);
        for (Chunk chunk : accessor.celeritas$getLoadedChunks().values()) {
            if (chunk == null) {
                continue;
            }
            indexChunkTileEntities(chunk);
        }
    }

    /**
     * Whether a tile entity's render box lies entirely inside its own section's cell -
     * the only case where the section's frustum verdict implies the box's: a box that
     * reaches past the cell (an infinite box included), or a null box, can be visible
     * while its section is not.
     */
    static boolean renderBoxContainedInSection(net.minecraft.util.math.AxisAlignedBB box,
                                               int sx, int sy, int sz) {
        if (box == null) {
            return false;
        }
        double minX = sx * 16.0;
        double minY = sy * 16.0;
        double minZ = sz * 16.0;
        return box.minX >= minX && box.maxX <= minX + 16.0
                && box.minY >= minY && box.maxY <= minY + 16.0
                && box.minZ >= minZ && box.maxZ <= minZ + 16.0;
    }

    /**
     * Whether the tile entity's renderer declares itself global for it
     * ({@code TileEntitySpecialRenderer.isGlobalRenderer}, #5934). A renderer
     * that throws when asked cannot prove it is global, so the answer is
     * false and the entity keeps the ordinary culling discipline.
     */
    static boolean isGlobalRenderer(TileEntity te) {
        return isGlobalRenderer(TileEntityRendererDispatcher.instance.getRenderer(te), te);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static boolean isGlobalRenderer(
            net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer renderer,
            TileEntity te) {
        if (renderer == null) {
            return false;
        }
        try {
            return renderer.isGlobalRenderer(te);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * The per-entity culling verdict of the main block-entity drive (#5934):
     * a global renderer is always driven (vanilla applies no frustum test to
     * it; distance limiting still happens inside
     * {@code TileEntityRendererDispatcher.render}), any other entity must
     * pass the camera's frustum test on its render box. A null camera drives
     * everything, as before.
     */
    static boolean blockEntityPassesFrustum(TileEntity te, ICamera camera) {
        if (camera == null) {
            return true;
        }
        return camera.isBoundingBoxInFrustum(te.getRenderBoundingBox()) || isGlobalRenderer(te);
    }

    /** Rebuilds sections that were meshed before their chunk's light was populated. */
    private void promoteAwaitingLight() {
        if (awaitingLight.isEmpty()) {
            return;
        }
        LongIterator it = awaitingLight.iterator();
        while (it.hasNext()) {
            long k = it.nextLong();
            if (!present.contains(k)) {
                it.remove();
                continue;
            }
            if (populatedChunks.contains(net.minecraft.util.math.ChunkPos.asLong(keyX(k), keyZ(k)))) {
                // The section was last captured while its column's light was
                // still unpopulated; that slice must not serve the rebuild this
                // promotion queues. (Neighbouring meshes that read this
                // column's light through their apron are the sweep's catch.)
                sharedRawCache.invalidateSection(
                        RawSectionCache.packSection(keyX(k), keyY(k), keyZ(k)));
                markDirty(k);
                it.remove();
            }
        }
    }

    /**
     * A cheap hash of the light a section's mesh was built from, over the same
     * footprint the mesher reads: the scanner fills an 18x18x18 region - the
     * section's own storage plus a one-block apron reaching into all eight
     * horizontal neighbours and both vertical ones. The centre chunk's own
     * storage and the two vertical neighbours are hashed in full; each
     * horizontal neighbour contributes, per vertical level, only the boundary
     * strip inside the apron (a full plane for an edge neighbour, the corner
     * column for a diagonal one), and where a neighbour level has no storage,
     * the height values its null-storage sky rule reads along that strip. The
     * horizontal part is R2-12: a pure relight next door fires no block-area
     * rebuild, so without it the change was invisible here and a brightness
     * step stayed at the chunk border. The integrated server relights chunks
     * after load (the save's arrays can arrive zeroed) and the client arrays
     * then change under a resident mesh; vanilla re-meshes on those updates,
     * so a changed fingerprint re-dirties the section. Swept in a rotating
     * window on tick boundaries so the whole resident set is re-checked every
     * second or so without a per-frame full pass.
     * <p>
     * This world-reading form serves the sweep. The build seat in {@link
     * #scheduleBuilds} records {@link ForgeSectionScanner#lastFillFingerprint()}
     * instead - the same chain over the same arrays, computed by the scanner over
     * the neighbourhood its fill gathered for the snapshot the build consumes.
     */
    private int lightFingerprint(int sx, int sy, int sz) {
        if (world == null) {
            return 0;
        }
        ChunkProviderClient provider = world.getChunkProvider();
        net.minecraft.world.chunk.Chunk chunk = provider != null
                ? provider.getLoadedChunk(sx, sz)
                : world.getChunk(sx, sz);
        if (chunk == null) {
            return 0;
        }
        net.minecraft.world.chunk.storage.ExtendedBlockStorage[] sections =
                chunk.getBlockStorageArray();
        int hash = 1;
        for (int dy = -1; dy <= 1; dy++) {
            int idx = sy + dy;
            if (idx < 0 || idx >= sections.length || sections[idx] == null) {
                hash = hash * 31 + 7;
                continue;
            }
            hash = hash * 31 + nibbleHash(sections[idx].getSkyLight());
            hash = hash * 31 + nibbleHash(sections[idx].getBlockLight());
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                hash = hash * 31 + neighborLightHash(provider, world, sx + dx, sz + dz, sy, dx, dz);
            }
        }
        return hash;
    }

    /**
     * One horizontal neighbour chunk's contribution to {@link #lightFingerprint}:
     * per vertical level beside the section, the boundary strip of its sky and
     * block light arrays inside the mesher's apron. The strip's local range is
     * the touching plane across the shared face and the full extent along it
     * (so a diagonal neighbour contributes its corner column). Where a level
     * has no storage, the scanner's sky answer for those cells comes from the
     * chunk height map, so the strip's height values are mixed in once, in
     * place of the absent arrays.
     */
    private int neighborLightHash(ChunkProviderClient provider, net.minecraft.world.World w,
                                  int cx, int cz, int sy, int dx, int dz) {
        net.minecraft.world.chunk.Chunk chunk = provider != null
                ? provider.getLoadedChunk(cx, cz)
                : w.getChunk(cx, cz);
        if (chunk == null) {
            return 11;
        }
        int x0 = dx < 0 ? 15 : 0;
        int x1 = dx > 0 ? 0 : 15;
        int z0 = dz < 0 ? 15 : 0;
        int z1 = dz > 0 ? 0 : 15;
        net.minecraft.world.chunk.storage.ExtendedBlockStorage[] sections =
                chunk.getBlockStorageArray();
        int hash = 1;
        boolean anyAbsent = false;
        for (int dy = -1; dy <= 1; dy++) {
            int idx = sy + dy;
            if (idx < 0 || idx >= sections.length || sections[idx] == null) {
                hash = hash * 31 + 7;
                anyAbsent = true;
                continue;
            }
            hash = hash * 31 + stripHash(sections[idx].getSkyLight(), x0, x1, z0, z1);
            hash = hash * 31 + stripHash(sections[idx].getBlockLight(), x0, x1, z0, z1);
        }
        if (anyAbsent) {
            hash = hash * 31 + heightStripHash(chunk, x0, x1, z0, z1);
        }
        return hash;
    }

    /** The strip's height values under the same chain the fingerprint uses. */
    private static int heightStripHash(net.minecraft.world.chunk.Chunk chunk,
                                       int x0, int x1, int z0, int z1) {
        int hash = 1;
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                hash = hash * 31 + chunk.getHeightValue(x, z);
            }
        }
        return hash;
    }

    /**
     * Hashes one axis-aligned strip of a light array: every cell with local x
     * in [x0, x1] and z in [z0, z1], at all sixteen y. The nibbles are packed
     * two to a byte in (y, z, x) order and run through {@link #fingerprintWords},
     * so the strip hash carries the same contract as a full array's: same bytes,
     * same value; a changed nibble inside the strip changes the value, and the
     * strip's extent is part of the input (different extents pack different
     * lengths). Cells outside the strip are not read.
     */
    static int stripHash(net.minecraft.world.chunk.NibbleArray array,
                         int x0, int x1, int z0, int z1) {
        if (array == null) {
            return 3;
        }
        return stripHash(array.getData(), x0, x1, z0, z1);
    }

    /**
     * The packing scratch {@link #stripHash} reuses (warmrise W1-4): the sweep
     * hashes six strips per section, and the old form allocated a fresh packed
     * array for every one (~92k arrays/s in flight). Sized for the widest real
     * strip (a 16x16 plane = 256 cells = 128 bytes) and grown on demand, so the
     * steady state allocates nothing. ThreadLocal because the fill and the sweep
     * are separate call seats; the packed bytes - and therefore every hash
     * value - are bit-identical to the allocating form.
     */
    private static final ThreadLocal<byte[]> STRIP_SCRATCH =
            ThreadLocal.withInitial(() -> new byte[128]);

    static int stripHash(byte[] data, int x0, int x1, int z0, int z1) {
        int cells = 16 * (x1 - x0 + 1) * (z1 - z0 + 1);
        int packedLength = (cells + 1) >>> 1;
        byte[] packed = STRIP_SCRATCH.get();
        if (packed.length < packedLength) {
            packed = new byte[packedLength];
            STRIP_SCRATCH.set(packed);
        }
        if (x0 == 0 && x1 == 15 && z0 == z1) {
            // Z-edge plane: each y-row's 16 x-nibbles are 8 contiguous bytes in NibbleArray layout.
            int zOff = z0 << 3;
            for (int y = 0; y < 16; y++) {
                System.arraycopy(data, (y << 7) | zOff, packed, y << 3, 8);
            }
            return fingerprintWords(packed, 128);
        }
        if (x0 == x1 && z0 == 0 && z1 == 15) {
            // X-edge plane: constant x column, pack consecutive (z, z+1) nibbles directly.
            int xByte = x0 >>> 1;
            int shift = (x0 & 1) << 2;
            for (int y = 0; y < 16; y++) {
                int yBase = (y << 7) | xByte;
                int outBase = y << 3;
                for (int z = 0; z < 16; z += 2) {
                    int n0 = (data[yBase | (z << 3)] >>> shift) & 15;
                    int n1 = (data[yBase | ((z + 1) << 3)] >>> shift) & 15;
                    packed[outBase | (z >>> 1)] = (byte) (n0 | (n1 << 4));
                }
            }
            return fingerprintWords(packed, 128);
        }
        if (x0 == x1 && z0 == z1) {
            // Diagonal corner column: 16 y-nibbles -> 8 bytes directly.
            int xzByte = (z0 << 3) | (x0 >>> 1);
            int shift = (x0 & 1) << 2;
            for (int y = 0; y < 16; y += 2) {
                int n0 = (data[(y << 7) | xzByte] >>> shift) & 15;
                int n1 = (data[((y + 1) << 7) | xzByte] >>> shift) & 15;
                packed[y >>> 1] = (byte) (n0 | (n1 << 4));
            }
            return fingerprintWords(packed, 8);
        }
        java.util.Arrays.fill(packed, 0, packedLength, (byte) 0);
        int i = 0;
        for (int y = 0; y < 16; y++) {
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    int index = (y << 8) | (z << 4) | x;
                    int b = data[index >> 1];
                    int nibble = (index & 1) == 0 ? b & 15 : (b >> 4) & 15;
                    if ((i & 1) == 0) {
                        packed[i >> 1] = (byte) nibble;
                    } else {
                        packed[i >> 1] |= (byte) (nibble << 4);
                    }
                    i++;
                }
            }
        }
        return fingerprintWords(packed, packedLength);
    }

    private static int nibbleHash(net.minecraft.world.chunk.NibbleArray array) {
        if (array == null) {
            return 3;
        }
        return fingerprintWords(array.getData());
    }

    /**
     * A word-parallel fingerprint of a light array's bytes. The old hash chained
     * {@code hash * 31 + b} over all 2,048 bytes: a serial dependency chain whose latency,
     * not the byte count, is what the sweep paid for (six arrays per section). Four
     * independent accumulators over 8-byte words break the chain. The value is an internal
     * change detector, recorded and compared only by this class, so the contract is just:
     * same bytes give the same value, and a changed byte changes the value (each accumulator
     * step is a bijection in the word, and the final mix is a bijection per accumulator).
     */
    static int fingerprintWords(byte[] data) {
        return fingerprintWords(data, data.length);
    }

    /**
     * The length-bounded form of {@link #fingerprintWords(byte[])}: folds the
     * first {@code length} bytes exactly as the whole-array form folds an array
     * of that length (the length itself is part of the mix), so a caller with a
     * reused scratch buffer gets bit-identical values with no copy.
     */
    static int fingerprintWords(byte[] data, int length) {
        long h0 = 0x9E3779B97F4A7C15L;
        long h1 = 0xC2B2AE3D27D4EB4FL;
        long h2 = 0x165667B19E3779F9L;
        long h3 = 0x85EBCA77C2B2AE63L;
        int words = length >>> 3;
        int w = 0;
        for (; w + 4 <= words; w += 4) {
            h0 = mixWord(h0, wordAt(data, w));
            h1 = mixWord(h1, wordAt(data, w + 1));
            h2 = mixWord(h2, wordAt(data, w + 2));
            h3 = mixWord(h3, wordAt(data, w + 3));
        }
        for (; w < words; w++) {
            h0 = mixWord(h0, wordAt(data, w));
        }
        int tail = length & 7;
        if (tail != 0) {
            long partial = 0L;
            for (int i = 0; i < tail; i++) {
                partial |= (long) (data[(words << 3) + i] & 0xFF) << (i * 8);
            }
            h1 = mixWord(h1, partial ^ ((long) tail << 56));
        }
        long combined = splitMix64(h0) ^ splitMix64(h1) ^ splitMix64(h2) ^ splitMix64(h3)
                ^ length;
        return (int) (combined ^ (combined >>> 32));
    }

    // One 64-bit little-endian load per word (earlyS7): the scalar form assembled the
    // word from eight byte loads with shifts - the fingerprint walks six arrays per
    // section, so the load shape is the sweep's inner loop. The view handle reads
    // exactly the word the assembly built (byte 0 is the low byte), so every
    // fingerprint value is unchanged.
    private static final java.lang.invoke.VarHandle WORD_VIEW =
            java.lang.invoke.MethodHandles.byteArrayViewVarHandle(long[].class,
                    java.nio.ByteOrder.LITTLE_ENDIAN);

    private static long wordAt(byte[] data, int wordIndex) {
        return (long) WORD_VIEW.get(data, wordIndex << 3);
    }

    private static long mixWord(long hash, long word) {
        return Long.rotateLeft(hash ^ word, 27) * 5L + 0x52DCE729L;
    }

    private static long splitMix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /** Wall budget per client tick for the rotating light-fingerprint consistency sweep (200 us). */
    private static final long LIGHT_SWEEP_BUDGET_NANOS = 200_000L;
    private static final int LIGHT_SWEEP_MAX_BATCH = 32;

    private void sweepLightFingerprints() {
        if (resident.isEmpty() || world == null) {
            return;
        }
        // The key array is rebuilt only when residency changed (diff removals, drain
        // uploads, world switches mark it dirty); the old code copied the whole resident
        // set into a fresh ArrayList on every frame.
        if (sweepKeysDirty || sweepKeys == null) {
            sweepKeys = resident.toLongArray();
            sweepKeysDirty = false;
        }
        int n = sweepKeys.length;
        int batch = Math.min(n, LIGHT_SWEEP_MAX_BATCH);
        int addedBySweep = 0;
        long budgetStart = System.nanoTime();
        int advanced = 0;
        for (int i = 0; i < batch; i++) {
            advanced = i + 1;
            long k = sweepKeys[(lightSweepCursor + i) % n];
            if (pending.containsKey(k) || dirty.contains(k)) {
                continue;
            }
            if (!lightFingerprints.containsKey(k)) {
                continue;
            }
            int recorded = lightFingerprints.get(k);
            int current = lightFingerprint(keyX(k), keyY(k), keyZ(k));
            if (current != recorded) {
                lightFingerprints.put(k, current);
                // The fingerprint covers the 3x3x3's light and heights: drop
                // that whole footprint, or the rebuild below would assemble
                // the same stale slices and record the same stale fingerprint
                // the sweep just rejected.
                sharedRawCache.invalidateNeighbourhoodOf(keyX(k), keyY(k), keyZ(k));
                if (markDirty(k)) {
                    addedBySweep++;
                }
            }
            if ((System.nanoTime() - budgetStart) >= LIGHT_SWEEP_BUDGET_NANOS) {
                break;
            }
        }
        if (statsActive && addedBySweep > 0) {
            setupStats.noteDirtyAddedBySweep(addedBySweep);
        }
        lightSweepCursor = (lightSweepCursor + advanced) % n;
    }

    private void scheduleBuilds(double cameraX, double cameraY, double cameraZ) {
        frameCounter++;
        if (dirty.isEmpty()) {
            return;
        }
        // Nearest first, so the view fills in around the camera instead of at the horizon.
        // The selection is stPrepare's seat: one unboxed pass over dirty keeping the
        // nearest schedulable sections in a fixed top-K window. The old form copied the
        // whole set into a boxed list and sorted all of it on every frame, to schedule at
        // most MAX_SNAPSHOTS_PER_FRAME of them. The frame's caps fold into the window
        // size: the pending cap can only shrink the count, never change which sections
        // the walk would have reached first.
        org.soutalab.facet.vulkan.FramePassTimings.begin("stPrepare");
        int limit = Math.min(snapshotFrameCap(resident.size()),
                MAX_PENDING_BUILDS - pending.size());
        int picks = limit > 0
                ? pickNearestBuilds(dirty, starvedUntil, pending.keySet(), frameCounter,
                        cameraX, cameraY, cameraZ, limit, buildPickKeys, buildPickDistances,
                        buildCamera == null ? null : this::sectionInBuildFrustum)
                : 0;
        org.soutalab.facet.vulkan.FramePassTimings.end("stPrepare");
        long budgetStart = System.nanoTime();
        int snapshots = 0;
        for (int i = 0; i < picks; i++) {
            // Charge warm-up even when a cold palette defers the build or capture fails.
            // Gate the next attempt so every continue path observes the same deadline.
            if (!snapshotAttemptAllowed(i, System.nanoTime() - budgetStart, resident.size())) {
                if (statsActive) setupStats.noteSnapshotBudgetStop(picks - i);
                break;
            }
            long k = buildPickKeys[i];
            if (pending.containsKey(k)) {
                // Re-dirtied while its build is in flight (R2-7): the picker
                // already excludes in-flight keys from the selection, and the
                // issue seat keeps the same refusal itself - issuing a second
                // build now would race the first and overwrite its future in
                // pending, losing its buffers and its upload. The key stays in
                // dirty; the frame after the in-flight build drains issues the
                // rebuild from the current world state.
                continue;
            }
            int sx = keyX(k), sy = keyY(k), sz = keyZ(k);
            // The cold-fill warm split (item 21, q-facet-v040-1321; background
            // form q-facet-v040-1362): queue the neighbourhood palettes' cold
            // lazy face-table rows for the background row warmer before
            // capturing, inside stAsync so the span stays honest. A section
            // whose rows are not all warm stays dirty and defers to a later
            // frame; the next pick still schedules if its rows are warm. A
            // single cold row measured ~90 ms of render-thread CPU, so no
            // render-thread budget could bound it - population moved off the
            // render thread instead.
            WorldSectionSnapshot snapshot = null;
            RawSectionNeighborhood raw = null;
            boolean usedRaw = false;
            boolean filled = false;
            boolean deferred = false;
            // The scan is stAsync's seat: the per-section world read the build waits
            // on, warm split included, so the span stays honest. A fill that throws
            // leaves the snapshot half-written: it is dropped, not returned to the
            // pool (the pre-pool code dropped it the same way). Once the build is
            // handed off, the scheduler's worker-release hook - success, failure, or
            // the cancellation an unload triggers - returns both snapshot and raw to
            // the pool only after the worker has finished using them.
            org.soutalab.facet.vulkan.FramePassTimings.begin("stAsync");
            try {
                boolean warm;
                boolean warmFailed = false;
                org.soutalab.facet.vulkan.FramePassTimings.begin("stWarm");
                try {
                    warm = ForgeSectionScanner.warmNeighbourhoodStates(
                            sharedRawCache, world, faceData, sx, sy, sz);
                } catch (Throwable warmFailure) {
                    fillFailures++;
                    buildFailureSurface.note(sx, sy, sz, warmFailure);
                    warm = false;
                    warmFailed = true;
                } finally {
                    org.soutalab.facet.vulkan.FramePassTimings.end("stWarm");
                }
                if (!warm) {
                    // The key was never un-dirtied, so a deferral leaves its dirty
                    // age and the markDirty funnel's side effects untouched. Both
                    // a cold-row deferral and a throwing scan move on to the
                    // next pick; this section retries next frame.
                    deferred = !warmFailed;
                } else {
                    unmarkDirty(k);
                    snapshots++;
                    snapshot = scheduler.acquireSnapshot();
                    raw = scheduler.acquireRawNeighborhood();
                    try {
                        org.soutalab.facet.vulkan.FramePassTimings.begin("stCapture");
                        try {
                            usedRaw = ForgeSectionScanner.captureRaw(
                                    sharedRawCache,
                                    raw, snapshot, world, faceData, fluids, sx, sy, sz);
                        } finally {
                            org.soutalab.facet.vulkan.FramePassTimings.end("stCapture");
                        }
                        if (!usedRaw) {
                            scheduler.releaseRawNeighborhood(raw);
                            raw = null;
                            org.soutalab.facet.vulkan.FramePassTimings.begin("stFill");
                            try {
                                ForgeSectionScanner.fill(snapshot, world, faceData, fluids, sx, sy, sz);
                            } finally {
                                org.soutalab.facet.vulkan.FramePassTimings.end("stFill");
                            }
                        }
                        filled = true;
                    } catch (Throwable fillFailure) {
                        if (raw != null) {
                            scheduler.releaseRawNeighborhood(raw);
                            raw = null;
                        }
                        // Isolate the failure to this section (BH7-1): without the
                        // catch the exception escaped scheduleBuilds - and because
                        // the key was already un-dirtied and never reached pending,
                        // a resident section whose fill keeps throwing lost its
                        // rebuild permanently (no path re-queues a resident
                        // section; the diff's appear loop skips residents).
                        // Re-dirty it instead, the recovery the upload-refusal path
                        // uses, and surface what threw on the build failure
                        // surface. The half-written snapshot is dropped per the
                        // discipline above. No starvedUntil cooldown: the section
                        // stays dirty and retries on the next pick (the drain's
                        // failed-future path, #6863, has no dirty seat left and
                        // adds one with a cooldown).
                        fillFailures++;
                        buildFailureSurface.note(sx, sy, sz, fillFailure);
                        markDirty(k);
                    }
                }
            } finally {
                org.soutalab.facet.vulkan.FramePassTimings.end("stAsync");
            }
            if (statsActive) setupStats.noteSnapshotAttempt(deferred);
            if (deferred) {
                // Cold deferral only: see COLD_DEFER_COOLDOWN_FRAMES.
                noteColdDeferral(starvedUntil, k, frameCounter);
                continue;
            }
            if (!filled) {
                continue;
            }
            // quickbench corpus capture (inert unless -Dfacet.quickbench.capture is set;
            // captureRaw falls back to sync fill whenever quickbench capture is enabled).
            if (!usedRaw) {
                QuickBenchCapture.offer(snapshot, faceData);
            }
            if (LittleTilesTerrainAdapter.present()) {
                littleTiles.triggerSection(world, sx, sy, sz);
            }
            noteBuildIssued(k);
            final RawSectionNeighborhood capturedRaw = raw;
            final int[] rawFpBox;
            if (capturedRaw == null) {
                rawFpBox = null;
                org.soutalab.facet.vulkan.FramePassTimings.begin("stLightFingerprint");
                try {
                    // The fingerprint of the data the build was actually issued from:
                    // the scanner computed it over the arrays its fill just gathered,
                    // instead of this seat re-walking the same six light arrays (plus
                    // the neighbour strips) out of the world a second time (earlyS7).
                    // The value is the same chain over the same bytes; the sweep below
                    // keeps re-reading the world through lightFingerprint, which has no
                    // fill to take the value from.
                    lightFingerprints.put(k, ForgeSectionScanner.lastFillFingerprint());
                } finally {
                    org.soutalab.facet.vulkan.FramePassTimings.end("stLightFingerprint");
                }
            } else {
                rawFpBox = new int[1];
                pendingRawFingerprints.put(k, rawFpBox);
            }
            if (!populatedChunks.contains(net.minecraft.util.math.ChunkPos.asLong(sx, sz))) {
                // The chunk's light is not populated yet: this mesh will carry zero light.
                // Queue a rebuild for when the light arrives (vanilla re-meshes on light
                // updates; without this the section stays dark forever).
                awaitingLight.add(k);
            } else {
                awaitingLight.remove(k);
            }
            final WorldSectionSnapshot capturedSnapshot = snapshot;
            final ForgeBlockFaceData capturedFaceData = faceData;
            final TerrainBuildScheduler buildScheduler = scheduler;
            final FacetBackend issueBackend = FacetBackends.current();
            final int issueFaceGeneration = faceDataGeneration;
            final long issueGeometryEpoch = geometryEpoch;
            final Consumer<MeshBuffers> issueStager = ZERO_COPY_STAGING
                    ? stagingConsumerForIssue(issueBackend, issueFaceGeneration, issueGeometryEpoch)
                    : null;
            final Runnable releaseBuildResources = () -> {
                buildScheduler.releaseSnapshot(capturedSnapshot);
                if (capturedRaw != null) {
                    if (capturedRaw.heldSlices != null) {
                        sharedRawCache.releaseAll(capturedRaw);
                    }
                    buildScheduler.releaseRawNeighborhood(capturedRaw);
                }
            };
            CompletableFuture<MeshBuffers> future;
            org.soutalab.facet.vulkan.FramePassTimings.begin("stBuildIssue");
            try {
                if (capturedRaw != null) {
                    future = buildScheduler.build(capturedSnapshot, capturedFaceData, buildOptions(),
                            () -> {
                                rawFpBox[0] = ForgeSectionScanner.computeRawFingerprint(capturedRaw);
                                ForgeSectionScanner.unpackRaw(capturedRaw, capturedSnapshot, capturedFaceData);
                            },
                            releaseBuildResources, issueStager);
                } else {
                    future = buildScheduler.build(capturedSnapshot, capturedFaceData, buildOptions(),
                            null, releaseBuildResources, issueStager);
                }
            } finally {
                org.soutalab.facet.vulkan.FramePassTimings.end("stBuildIssue");
            }
            pending.put(k, future);
            pendingSinceMillis.put(k, System.currentTimeMillis());
            pendingBuildGenerations.put(k, faceDataGeneration);
        }
        frameSnapshots = snapshots;
    }

    /**
     * Records a cold-row deferral's picker cooldown for {@code k}: the section
     * stays dirty (the deferral never un-dirtied it) but
     * {@link #pickNearestBuilds} skips it while {@code frameCounter} is below
     * the returned frame, the same skip a slab-refused section gets.
     *
     * @return the first frame counter at which the section is schedulable again
     */
    static long noteColdDeferral(Long2LongOpenHashMap starvedUntil, long k, long frameCounter) {
        long until = frameCounter + COLD_DEFER_COOLDOWN_FRAMES;
        starvedUntil.put(k, until);
        return until;
    }

    static boolean snapshotAttemptAllowed(int attempt, long elapsedNanos, int residents) {
        return attempt == 0 || elapsedNanos < snapshotBudgetNanos(residents);
    }

    /**
     * The per-frame snapshot cap by load state (warmrise W1-4): the full
     * {@link #MAX_SNAPSHOTS_PER_FRAME} while the world is still loading in (few
     * residents - the initial fill must not crawl), the flight cap once loaded,
     * where the wall budget in {@link #scheduleBuilds} is the real bound.
     */
    static int snapshotFrameCap(int residentCount) {
        return residentCount < 256
                ? MAX_SNAPSHOTS_PER_FRAME
                : MAX_SNAPSHOTS_PER_FRAME_FLIGHT;
    }

    /**
     * The per-frame snapshot wall budget by load state (q-facet-v040-0842): the
     * load-in budget while the world is still loading in (same 256-resident
     * boundary as {@link #snapshotFrameCap}), the flight budget once loaded.
     * Before this split the budget was not checked at all during load-in, so a
     * join frame could pay the full count cap of cold fills unbounded.
     */
    static long snapshotBudgetNanos(int residentCount) {
        return residentCount < 256
                ? SNAPSHOT_BUDGET_LOAD_NANOS
                : SNAPSHOT_BUDGET_NANOS;
    }


    /**
     * Selects the {@code limit} nearest schedulable sections out of {@code dirty} into
     * {@code outKeys} (their distances in {@code outDistances}), ascending by distance,
     * and returns how many were selected. A section on refusal cooldown is not
     * schedulable and never takes a slot - the same skip the old sorted walk applied when
     * it reached one: rebuilding it now would only be refused again, and the
     * snapshot+mesh cost is what starves the frame. A section whose build is already
     * in flight is not schedulable either (R2-7): it can be re-dirtied while its build
     * runs, and issuing a second build would race the first and overwrite its future
     * in pending, losing its buffers and its upload; the key stays in dirty and the
     * frame after the in-flight build drains issues the rebuild. One pass, one
     * distance per key, no boxing; the window holds at most {@code limit} entries, so
     * the pass stays linear in the dirty set however large it grows. Ties keep
     * set-iteration order, as the stable sort over the same iteration order did.
     * <p>
     * Once the window is full, a key whose raw squared distance is already at or
     * past the window's worst rank is pruned before the in-flight/cooldown probes
     * and the frustum test: the rank is the raw distance plus a non-negative
     * off-frustum penalty and nothing else, and a full window only ever replaces
     * its worst entry with a strictly smaller rank, so such a key could not have
     * entered however the skipped checks came out (a tie at the threshold keeps
     * the earlier-iterated entry, exactly as before). Both probes are pure reads
     * with no expiry or cleanup side effect to preserve, and excluded keys never
     * occupy the window, so the selected set and order are unchanged; a backlog
     * far larger than the window (join, teleport) stops paying two hash probes
     * and a frustum box test for every far key on every frame. While the worst
     * entry is itself off-frustum its rank carries the penalty and almost
     * nothing prunes, which is the exact bound without testing the frustum.
     */
    static int pickNearestBuilds(LongOpenHashSet dirty, Long2LongOpenHashMap starvedUntil,
                                 LongSet inFlight, long frameCounter,
                                 double cameraX, double cameraY,
                                 double cameraZ, int limit, long[] outKeys,
                                 double[] outDistances) {
        return pickNearestBuilds(dirty, starvedUntil, inFlight, frameCounter,
                cameraX, cameraY, cameraZ, limit, outKeys, outDistances, null);
    }

    /**
     * The distance window's off-frustum penalty (D-7): far above any real squared
     * distance in a loaded world (a 32-chunk view spans ~1e3 blocks, ~3e6 squared),
     * so every in-frustum candidate sorts ahead of every out-of-frustum one while
     * both classes stay nearest-first among themselves.
     */
    private static final double OFF_FRUSTUM_DISTANCE_PENALTY = 1.0e15;

    static int pickNearestBuilds(LongOpenHashSet dirty, Long2LongOpenHashMap starvedUntil,
                                 LongSet inFlight, long frameCounter,
                                 double cameraX, double cameraY,
                                 double cameraZ, int limit, long[] outKeys,
                                 double[] outDistances,
                                 java.util.function.LongPredicate inFrustum) {
        if (limit <= 0) {
            return 0;
        }
        int picks = 0;
        LongIterator it = dirty.iterator();
        while (it.hasNext()) {
            long k = it.nextLong();
            // Exact pruning once the window is full: rank is raw distance plus
            // a non-negative off-frustum penalty, and replacement needs a rank
            // strictly below the worst entry, so a raw distance at or past
            // that worst rank cannot enter. Skip both hash probes and the
            // frustum test for it. Before the window fills the probes run
            // first as before, so excluded keys pay no distance either.
            double rawDistance = -1.0;
            if (picks == limit) {
                rawDistance = distanceSq(k, cameraX, cameraY, cameraZ);
                if (rawDistance >= outDistances[limit - 1]) {
                    continue;
                }
            }
            if (inFlight.contains(k)) {
                continue;
            }
            // Primitive read (warmrise W1-3): the map's default return value is
            // 0 ("not starved"), so an absent key compares as never cooling down.
            if (starvedUntil.get(k) > frameCounter) {
                continue;
            }
            double d = rawDistance >= 0.0
                    ? rawDistance
                    : distanceSq(k, cameraX, cameraY, cameraZ);
            if (inFrustum != null && !inFrustum.test(k)) {
                d += OFF_FRUSTUM_DISTANCE_PENALTY;
            }
            if (picks < limit) {
                int at = picks++;
                while (at > 0 && outDistances[at - 1] > d) {
                    outKeys[at] = outKeys[at - 1];
                    outDistances[at] = outDistances[at - 1];
                    at--;
                }
                outKeys[at] = k;
                outDistances[at] = d;
            } else if (d < outDistances[limit - 1]) {
                int at = limit - 1;
                while (at > 0 && outDistances[at - 1] > d) {
                    outKeys[at] = outKeys[at - 1];
                    outDistances[at] = outDistances[at - 1];
                    at--;
                }
                outKeys[at] = k;
                outDistances[at] = d;
            }
        }
        return picks;
    }

    /**
     * Selects up to {@code limit} resident sections strictly farther (higher priority
     * distance, with out-of-frustum sections penalised by {@link #OFF_FRUSTUM_DISTANCE_PENALTY}
     * so off-screen sections evict first) than {@code minRefusedPriorityDistance}, ordered
     * farthest-first into {@code outKeys}/{@code outDistances}. Zero allocations.
     */
    static int pickFarthestEvictions(LongOpenHashSet resident,
                                     double cameraX, double cameraY, double cameraZ,
                                     double minRefusedPriorityDistance, int limit,
                                     long[] outKeys, double[] outDistances,
                                     java.util.function.LongPredicate inFrustum) {
        if (limit <= 0 || resident.isEmpty()) {
            return 0;
        }
        int picks = 0;
        LongIterator it = resident.iterator();
        while (it.hasNext()) {
            long k = it.nextLong();
            double d = distanceSq(k, cameraX, cameraY, cameraZ);
            if (inFrustum != null && !inFrustum.test(k)) {
                d += OFF_FRUSTUM_DISTANCE_PENALTY;
            }
            if (!(d > minRefusedPriorityDistance)) {
                continue;
            }
            if (picks < limit) {
                int at = picks++;
                while (at > 0 && outDistances[at - 1] < d) {
                    outKeys[at] = outKeys[at - 1];
                    outDistances[at] = outDistances[at - 1];
                    at--;
                }
                outKeys[at] = k;
                outDistances[at] = d;
            } else if (d > outDistances[limit - 1]) {
                int at = limit - 1;
                while (at > 0 && outDistances[at - 1] < d) {
                    outKeys[at] = outKeys[at - 1];
                    outDistances[at] = outDistances[at - 1];
                    at--;
                }
                outKeys[at] = k;
                outDistances[at] = d;
            }
        }
        return picks;
    }

    long evictedUnderSlabPressure() {
        return evictedUnderSlabPressure;
    }

    /** D-7: whether the section's box intersects the frame camera's frustum (zero-alloc on Frustum). */
    private boolean sectionInBuildFrustum(long k) {
        net.minecraft.client.renderer.culling.ICamera camera = buildCamera;
        if (camera == null) {
            return true;
        }
        int sx = keyX(k), sy = keyY(k), sz = keyZ(k);
        double minX = sx * 16.0;
        double minY = sy * 16.0;
        double minZ = sz * 16.0;
        if (camera instanceof net.minecraft.client.renderer.culling.Frustum frustum) {
            return frustum.isBoxInFrustum(minX, minY, minZ, minX + 16.0, minY + 16.0, minZ + 16.0);
        }
        return camera.isBoundingBoxInFrustum(new net.minecraft.util.math.AxisAlignedBB(
                minX, minY, minZ, minX + 16.0, minY + 16.0, minZ + 16.0));
    }

    private static double distanceSq(long k, double cameraX, double cameraY, double cameraZ) {
        double dx = keyX(k) * 16.0 + 8.0 - cameraX;
        double dy = keyY(k) * 16.0 + 8.0 - cameraY;
        double dz = keyZ(k) * 16.0 + 8.0 - cameraZ;
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * BH3-2's drain gate. A completed build whose face-data generation no longer equals the
     * current one was baked against the sprite index {@link #reload()} has since replaced;
     * uploading it would install the mesh as resident and have it read under the new atlas
     * until some unrelated change happened to re-dirty the section - a permanent visual
     * defect, not a transient one. The drop returns the buffers to the scheduler's pool
     * (the same release the upload path's finally performs), counts itself on the census
     * line, and re-dirties a still-present section so the next {@link #scheduleBuilds()}
     * re-issues it against the current generation.
     *
     * @return true when the build was dropped as stale and must not be uploaded
     */
    boolean dropStaleBuild(long k, MeshBuffers buffers, int buildGeneration) {
        if (buildGeneration == faceDataGeneration) {
            return false;
        }
        staleGenerationDrops++;
        scheduler.releaseBuffers(buffers);
        if (present.contains(k)) {
            markDirty(k);
        }
        return true;
    }

    /**
     * The issue-time staging hook (final-form Step 5): captures the backend and the
     * geometry generation a build was issued against, and stages only while that
     * exact backend is still current and neither generation has moved. A stale
     * build returns without touching any pool, so it travels the raw path (or is
     * dropped by the drain) instead of writing into a successor backend's pool.
     */
    Consumer<MeshBuffers> stagingConsumerForIssue(
            FacetBackend issuedBackend, int issuedFaceGeneration, long issuedGeometryEpoch) {
        return buffers -> {
            if (issuedBackend == null
                    || FacetBackends.current() != issuedBackend
                    || faceDataGeneration != issuedFaceGeneration
                    || geometryEpoch != issuedGeometryEpoch) {
                return;
            }
            if (LittleTilesTerrainAdapter.present()) {
                // The drain appends LittleTiles geometry after staging would have
                // frozen the bytes; those builds stay raw.
                return;
            }
            org.soutalab.facet.vulkan.terrain.lane1.StagingChunkPool pool =
                    issuedBackend.facet$lane1StagingPool();
            if (pool != null && !pool.isClosed()) {
                ZeroCopyStaging.tryStage(buffers, pool);
            }
        };
    }

    /**
     * Drops one pending build out of the drain's reach (a vanished section, a world
     * switch): cancels it, and returns its buffers when it had already finished (F-7).
     * A build still in flight keeps its buffers until it completes; the scheduler's
     * completion guarantee returns them when the late completion is refused, so no
     * discard path strands a checked-out {@link MeshBuffers} outside the pool. The
     * build's snapshot and raw neighbourhood are not released here either: cancellation
     * completes the future immediately, and the scheduler's worker-release hook returns
     * them only after the worker has finished reading them.
     */
    void discardPendingBuild(CompletableFuture<MeshBuffers> future) {
        if (future.cancel(false)) {
            return;
        }
        // cancel refused the future, so it had already completed. An exceptional
        // completion returned its buffers at the throw seat; a normal completion is
        // still carrying them, and this discard is their only way back to the pool.
        if (!future.isCancelled() && !future.isCompletedExceptionally() && scheduler != null) {
            MeshBuffers buffers = future.getNow(null);
            if (buffers != null) {
                scheduler.releaseBuffers(buffers);
            }
        }
    }

    private static final long UPLOAD_BUDGET_NANOS = 400_000L;

    /**
     * Whether this frame's drain may process one more completed build
     * (S3 tail hunt CH-1, audit seats C1/C2 in S3TAIL-AUDIT-CHUNK-2026-12-09).
     * {@code processed} counts every build the drain has actually processed
     * this frame - accepted uploads, slab refusals, stale drops and cancelled
     * or exceptional completions alike - not only accepted uploads. Two
     * structural holes are closed by counting that way and by consulting
     * this check before every build, the first one included:
     * C1: the old check was {@code uploads > 0 && elapsed >= budget}, so the
     * frame's first upload never faced the wall budget at all, even though
     * that one upload pays the store's full synchronous cost (slab
     * allocation scans, retained-array clones, the slab copy itself).
     * C2: only successes advanced {@code uploads}, so under slab pressure a
     * frame could pay the toRaw + allocation-scan cost of refusal after
     * refusal - up to the whole pending cap - without either the count cap
     * or the wall budget ever firing.
     * An upload remains atomic once started; this check only decides
     * whether the drain starts another one.
     */
    static boolean drainWithinFrameBudget(int processed, long elapsedNanos) {
        return processed < MAX_UPLOADS_PER_FRAME && elapsedNanos < UPLOAD_BUDGET_NANOS;
    }

    /**
     * Re-queues one still-present section whose pending build was dropped as
     * cancelled or exceptional (issue #6863). Event residency does not re-diff
     * present sections after its one-time seed, so without this seat a section
     * that was neither resident nor pending stayed a permanent visual hole until
     * an edit or reload. The picker cooldown keeps a deterministically failing
     * section off the per-frame snapshot walk. A section that left {@link #present}
     * (an unload, a world switch) is not re-queued: its cancelled build was the
     * vanish itself.
     */
    private void requeueFailedBuild(long k) {
        if (!present.contains(k)) {
            return;
        }
        markDirty(k);
        starvedUntil.put(k, frameCounter + BUILD_FAILURE_RETRY_COOLDOWN_FRAMES);
    }

    private void drainFinishedBuilds() {
        FacetBackend backend = FacetBackends.current();
        if (backend == null) {
            return;
        }
        int uploads = 0;
        int processed = 0;
        int refusedThisDrain = 0;
        double minRefusedPriorityDist = Double.POSITIVE_INFINITY;
        long budgetStart = System.nanoTime();
        ObjectIterator<Long2ObjectMap.Entry<CompletableFuture<MeshBuffers>>> it =
                pending.long2ObjectEntrySet().iterator();
        while (it.hasNext() && uploads < MAX_UPLOADS_PER_FRAME) {
            if (!drainWithinFrameBudget(processed, System.nanoTime() - budgetStart)) {
                break;
            }
            Long2ObjectMap.Entry<CompletableFuture<MeshBuffers>> entry = it.next();
            CompletableFuture<MeshBuffers> future = entry.getValue();
            if (!future.isDone()) {
                continue;
            }
            // The key is taken before the remove, not after: a fastutil entry is a
            // live view of its table slot, and the iterator's remove invalidates it
            // (its index becomes -1), so getLongKey() after the remove throws
            // ArrayIndexOutOfBoundsException. While pending was a java.util.HashMap
            // the entry was a detached node and this order was harmless; item 22's
            // fastutil conversion made it a deterministic crash on the first
            // completed build the drain touched (2026-12-01, both fixtures).
            long k = entry.getLongKey();
            // CH-1 (C2): every build removed here is processed by this frame,
            // whatever its outcome - success, refusal, stale drop, cancelled or
            // exceptional - so it advances the frame's drain budget counter.
            processed++;
            it.remove();
            pendingSinceMillis.remove(k);
            int buildGeneration = pendingBuildGenerations.remove(k);
            int[] rawFpBox = pendingRawFingerprints.remove(k);
            if (!future.isCancelled() && !future.isCompletedExceptionally() && rawFpBox != null) {
                lightFingerprints.put(k, rawFpBox[0]);
            }
            if (future.isCancelled()) {
                // The silent drop, counted (R-124 path 3): a cancelled or
                // exception-completed build used to vanish here with no counter,
                // no re-dirty and no log, so a section whose mesh always throws
                // looped diff -> issue -> drop forever, invisible to every readout.
                // Issue #6863: the drop must also re-queue a still-present section;
                // event residency's diff runs only once per world, so there is no
                // next-tick diff to notice the missing build.
                noteBuildFailure(false);
                requeueFailedBuild(k);
                continue;
            }
            if (future.isCompletedExceptionally()) {
                noteBuildFailure(true);
                // The count alone could not say what threw: surface the exception
                // itself (type, section, stack head) before dropping the build.
                // The section is not lost: a still-present one is re-queued here
                // with a picker cooldown (issue #6863). Event residency's diff
                // runs only once per world, so the old "next tick's diff re-queues
                // every present section" premise left an exception-looping section
                // a permanent hole until an edit or reload; the cooldown keeps the
                // retry from taking a snapshot slot every frame.
                buildFailureSurface.note(keyX(k), keyY(k), keyZ(k), buildError(future));
                requeueFailedBuild(k);
                continue;
            }
            MeshBuffers buffers = future.getNow(null);
            if (buffers == null) {
                continue;
            }
            if (dropStaleBuild(k, buffers, buildGeneration)) {
                continue;
            }
            try {
                if (present.contains(k)) {
                    boolean littleTilesAppend = LittleTilesTerrainAdapter.present() && spriteIndex != null;
                    if (littleTilesAppend) {
                        littleTiles.appendTo(buffers, world, keyX(k), keyY(k), keyZ(k), spriteIndex);
                    }
                    // Final-form Step 5: a build the worker staged travels as chunk
                    // copies - unless the LittleTiles append above rewrote the
                    // buffers after the chunk was filled (the chunk holds the
                    // pre-append bytes), in which case the staged form is dropped
                    // here and the raw path below carries the final buffers, as it
                    // does for every unstaged build. A staged upload the backend
                    // refuses lands in the same refusal tail as a raw one.
                    org.soutalab.facet.vulkan.terrain.lane1.StagedSectionUpload staged =
                            littleTilesAppend ? null : buffers.takeStagedUpload();
                    if (littleTilesAppend) {
                        buffers.discardStagedUpload();
                    }
                    boolean uploaded;
                    if (staged != null) {
                        // q-facet-v040-0884 discrimination instrument: the staged
                        // path skips toRaw, so the corner-light census reads the
                        // buffers here instead (same arrays, same values).
                        CornerLightCensus.note(buffers);
                        uploaded = backend.facet$lane1UploadSectionStaged(keyX(k), keyY(k), keyZ(k), staged);
                    } else {
                        SectionGeometryRaw raw;
                        org.soutalab.facet.vulkan.FramePassTimings.begin("stToRaw");
                        try {
                            raw = toRaw(buffers);
                        } finally {
                            org.soutalab.facet.vulkan.FramePassTimings.end("stToRaw");
                        }
                        uploaded = backend.facet$lane1UploadSectionRaw(keyX(k), keyY(k), keyZ(k), raw);
                    }
                    if (uploaded && backend.facet$lane1HasSection(keyX(k), keyY(k), keyZ(k))) {
                        boolean newlyResident = resident.add(k);
                        noteSectionAnimatedTextures(k, buffers);
                        noteLiquidEdge(k, buffers.liquidAtEdge());
                        // R-125 instrument 4: the build stamp of the accepted upload, so a
                        // resident section's face-table generation is a reading, not a guess.
                        org.soutalab.facet.vulkan.SectionQuadCensus.noteBuildStamp(
                                keyX(k), keyY(k), keyZ(k), faceDataGeneration,
                                world == null ? -1L : world.getTotalWorldTime());
                        // Only a residency change invalidates the sweep key array
                        // (D-1 / q-facet-v040-0160): a re-upload of an already
                        // resident section leaves the key set identical, so the
                        // old unconditional mark rebuilt the whole array on the
                        // next tick for nothing.
                        if (newlyResident) {
                            sweepKeysDirty = true;
                        }
                        starvedUntil.remove(k);
                        uploads++;
                        if (chunkWorkerSignal == null) {
                            chunkWorkerSignal = new ChunkWorkerSignal();
                        }
                        chunkWorkerSignal.sectionBuilt(world, keyX(k), keyY(k), keyZ(k));
                    } else {
                        // The store refused the upload (slab pressure): keep the section
                        // dirty so it is rebuilt and retried once space frees, instead of
                        // marking a residency that does not exist (a permanent hole). The
                        // refusal must be read off the upload's own outcome, not off
                        // hasSection: a refused RE-upload of an already-resident section
                        // leaves the old geometry resident, so presence alone reported
                        // success and the rebuilt mesh was dropped with no retry queued -
                        // a block edit under slab pressure (the pack footprint: aux, mid
                        // and midBlock columns per section) never reached the screen
                        // until an unrelated full requeue (pack toggle) rebuilt it. The
                        // retry waits out a cooldown so a full slab cannot turn into a
                        // rebuild-every-frame churn (Gate G1 measured 8,146 refusals).
                        markDirty(k);
                        starvedUntil.put(k, frameCounter + 30L);
                        frameRefusals++;
                        if (refusedThisDrain < refusedKeysScratch.length) {
                            refusedKeysScratch[refusedThisDrain++] = k;
                        }
                        double refusedDist = distanceSq(k, lastCameraX, lastCameraY, lastCameraZ);
                        if (buildCamera != null && !sectionInBuildFrustum(k)) {
                            refusedDist += OFF_FRUSTUM_DISTANCE_PENALTY;
                        }
                        if (refusedDist < minRefusedPriorityDist) {
                            minRefusedPriorityDist = refusedDist;
                        }
                    }
                }
            } finally {
                scheduler.releaseBuffers(buffers);
            }
        }
        if (refusedThisDrain > 0 && !resident.isEmpty()) {
            int evictCount = pickFarthestEvictions(
                    resident, lastCameraX, lastCameraY, lastCameraZ,
                    minRefusedPriorityDist, MAX_SLAB_EVICTIONS_PER_FRAME,
                    evictKeysScratch, evictDistancesScratch,
                    buildCamera != null ? this::sectionInBuildFrustum : null);
            int evicted = 0;
            for (int i = 0; i < evictCount; i++) {
                long farKey = evictKeysScratch[i];
                if (resident.remove(farKey)) {
                    removeResidentSectionData(farKey, backend);
                    if (present.contains(farKey)) {
                        markDirty(farKey);
                        starvedUntil.put(farKey, frameCounter + SLAB_EVICTED_COOLDOWN_FRAMES);
                    }
                    evicted++;
                    evictedUnderSlabPressure++;
                }
            }
            if (evicted > 0) {
                for (int i = 0; i < refusedThisDrain; i++) {
                    starvedUntil.put(refusedKeysScratch[i],
                            frameCounter + SLAB_REFUSED_RETRY_AFTER_EVICT_FRAMES);
                }
            }
        }
        frameUploads = uploads;
    }

    /**
     * Registers one accepted build's animated textures in the animation gate's ledger:
     * the build's distinct sampled textures, filtered to the sprites carrying animation
     * metadata (the same population vanilla's animation list is built from). Runs before
     * the buffers return to the pool, while their distinct set still describes this build.
     */
    private void noteSectionAnimatedTextures(long k, MeshBuffers buffers) {
        if (spriteIndex == null) {
            animatedTextures.removeSection(k);
            return;
        }
        int distinct = buffers.distinctTextureCount();
        if (distinct > animatedScratch.length) {
            animatedScratch = new int[distinct];
        }
        int count = 0;
        for (int i = 0; i < distinct; i++) {
            int index = buffers.distinctTextureAt(i);
            TextureAtlasSprite sprite = spriteIndex.spriteAt(index);
            if (sprite != null && sprite.hasAnimationMetadata()) {
                animatedScratch[count++] = index;
            }
        }
        animatedTextures.setSection(k, animatedScratch, count);
    }

    /**
     * The per-tick upkeep of the visible-only animation gate: re-marks every animated
     * sprite the resident sections sample, so the gate's consume-once activity flags are
     * fed for as long as the geometry using them is in the store. Without this feed the
     * flags were set only as a side effect of building (UV queries), and terrain
     * animation froze once building settled.
     * <p>
     * The feed's owner is the tick consumption side, not the render frame:
     * {@code TextureAtlasMixin.facet$animateOnlyVisible} calls this at the head of every
     * animation pass. It used to be called from {@code setupTerrain} when the frame's
     * tick gate advanced - once per render frame at most - while the gate consumes one
     * flag per client tick, so a frame that ran {@code m >= 2} catch-up ticks dropped
     * the resident sprites on {@code m - 1} of them (seat 3A of NEON-PORTAL-B2-RULING
     * 2026-11-30 section 4.1: the dropped ticks are what the portal's 32-frame cycle
     * aliased into the R-161 "freeze"). Fed per pass, every pass finds the flags set,
     * however many ticks one frame runs. The flags are idempotent, and with the option
     * off the vanilla pass ticks every sprite and the flags are never read, so nothing
     * is marked.
     */
    public void markAnimatedTexturesActive() {
        if (spriteIndex == null || animatedTextures.activeCount() == 0
                || !FacetMod.options().performance.animateOnlyVisibleTextures) {
            return;
        }
        animatedTextures.forEachActive(index -> {
            TextureAtlasSprite sprite = spriteIndex.spriteAt(index);
            if (sprite != null) {
                SpriteUtil.markSpriteActive(sprite);
            }
        });
    }

    /**
     * The completion error of an exception-completed build future, for the failure
     * surface: {@code getNow} rethrows it as a {@link java.util.concurrent.CompletionException}
     * (or a {@link java.util.concurrent.CancellationException}); the surface unwraps.
     * Null when the future did not in fact complete exceptionally.
     */
    private static Throwable buildError(CompletableFuture<?> future) {
        try {
            future.getNow(null);
            return null;
        } catch (java.util.concurrent.CompletionException | java.util.concurrent.CancellationException e) {
            return e;
        }
    }

    /**
     * The upload carrier in the mesher's own storage shape (S2-b-perf CPU-4): references to
     * the pooled buffers' backing arrays, consumed synchronously by the store's bulk copy
     * before the buffers return to the pool in the caller's finally - the old form built a
     * record and two list copies per quad on this thread. The per-corner light column
     * (R-107) rides per layer in the buffers' own light arrays (earlyS7): the store
     * bulk-copies the six runs straight into the light segment, so the concatenated
     * column copy {@code MeshBuffers.cornerLightColumn()} built per upload is gone.
     */
    private static SectionGeometryRaw toRaw(MeshBuffers buffers) {
        // q-facet-v040-0884 discrimination instrument (probe-gated, no-op off).
        CornerLightCensus.note(buffers);
        if (!buffers.faceBucketsPrepared()) {
            buffers.prepareFaceBuckets();
        }
        if (buffers.translucentMeta() == null) {
            // The build task prepares the reduction on the worker thread; a null here
            // means a post-build append (LittleTiles, on this drain thread) invalidated
            // it, so re-prepare against the final counts before the raw is built.
            buffers.prepareTranslucentMeta();
        }
        if (org.soutalab.facet.vulkan.terrain.lane1.ClusterBoundsPacker.CLUSTER_CULL_ENABLED
                && buffers.precomputedClusterBounds() == null
                && buffers.axisTotal() > 0) {
            // Worker already precomputed cluster bounds for unstaged builds; a null here
            // means a post-build append (LittleTiles) or direct caller invalidated them.
            buffers.prepareClusterBounds();
        }
        // The carrier's per-layer components are the buffers' own wrapper arrays,
        // handed over by reference through the ByLayer accessors: re-wrapping them
        // here used to allocate twelve small arrays (~0.5 KB) per section upload
        // (#1822 census, facet-perfalloc-1220 candidate 3). The raw's borrowed-array
        // contract already covers this shape - it is consumed synchronously by
        // uploadRaw before the buffers return to the pool, and the backing arrays
        // were always shared this way; only the wrappers are new in being shared.
        return new SectionGeometryRaw(
                buffers.axisWordsByLayer(),
                buffers.axisCounts(),
                buffers.axisAuxByLayer(),
                buffers.auxEnabled(),
                null, null,
                buffers.generalCounts(),
                buffers.axisLightByLayer(),
                buffers.generalLightByLayer(),
                buffers.axisMidByLayer(),
                buffers.generalMidByLayer(),
                buffers.midEnabled(),
                buffers.generalAuxByLayer(),
                buffers.axisMidBlockByLayer(),
                buffers.generalMidBlockByLayer(),
                buffers.midBlockEnabled(),
                buffers.generalWordsByLayer(),
                buffers.translucentMeta(),
                buffers.preparedFaceCounts(),
                buffers.sectionFlags(),
                buffers.precomputedClusterBounds());
    }

    // ------------------------------------------------------------------
    // Draws (RenderGlobalMixin seats)
    // ------------------------------------------------------------------

    /**
     * The viewpoint the frame's model-view matrix encodes: the world-space point
     * the matrix maps to the view origin, recovered as {@code -R^-1 t} from the
     * matrix's rotation R and translation t (column-major, the order
     * {@code ActiveRenderInfo} stores). The backend strips the model-view
     * translation and re-derives every terrain vertex position from the pose
     * handed to it, so the pose must be this viewpoint exactly: the identity
     * {@code mv * v == mvZero * (v - viewpoint)} is what pairs the pose with the
     * translation-free matrix.
     * <p>
     * Deriving the viewpoint from the matrix replaces the earlier reconstruction
     * (interpolated feet plus eye height, advanced 0.05 along the look vector in
     * first person - the two halves of the 2026-11-29 draw-y displacement and
     * the 2026-11-30 selection-frame offset). The matrix already composes every
     * term {@code EntityRenderer.orientCamera} applies: the eye height, the
     * first-person nudge, hurt and bobbing rotations, and the third-person
     * pullback - up to four blocks, shortened by orientCamera's own obstacle
     * raycast, a value no reconstruction from the entity position can reproduce.
     * Dropping it displaced the terrain against everything drawn through the
     * matrices themselves (entities, the selection box) by the pullback in
     * third person (R2-6). With the derivation, the eye-height addition and the
     * manual nudge are removed together: keeping either would count its term
     * twice.
     *
     * @return a fresh {@code [x, y, z]} viewpoint, or null when the matrix is
     *         not a usable rigid transform (never written, or non-finite), in
     *         which case the caller keeps its fallback pose
     */
    public static double[] viewpointFromModelView(float[] modelView) {
        double[] out = new double[3];
        return viewpointFromModelView(modelView, out) ? out : null;
    }

    static boolean viewpointFromModelView(float[] modelView, double[] out) {
        double t0 = modelView[12];
        double t1 = modelView[13];
        double t2 = modelView[14];
        // The rotation's first column has unit length in a rigid transform. A
        // matrix no frame has written yet is all zeros; reject anything far
        // from unit rather than deriving a viewpoint from garbage.
        double c0 = modelView[0];
        double c1 = modelView[1];
        double c2 = modelView[2];
        double length = Math.sqrt(c0 * c0 + c1 * c1 + c2 * c2);
        if (!(length > 0.5 && length < 1.5)) {
            return false;
        }
        double px = -(modelView[0] * t0 + modelView[1] * t1 + modelView[2] * t2);
        double py = -(modelView[4] * t0 + modelView[5] * t1 + modelView[6] * t2);
        double pz = -(modelView[8] * t0 + modelView[9] * t1 + modelView[10] * t2);
        if (!Double.isFinite(px) || !Double.isFinite(py) || !Double.isFinite(pz)) {
            return false;
        }
        out[0] = px;
        out[1] = py;
        out[2] = pz;
        return true;
    }

    /**
     * The renderBlockLayer seat: one backend draw for the vanilla layers, nothing for others.
     * The camera position handed to the backend is the model-view's own viewpoint
     * (see {@link #viewpointFromModelView}); the camera arguments carry the
     * interpolated feet position and serve only as the fallback for a frame
     * whose matrix was never written.
     */
    public void drawChunkLayer(BlockRenderLayer layer, double cameraX, double cameraY, double cameraZ) {
        // Facet has a single cutout layer (the mesher does not split mipped from
        // unmipped), and vanilla issues both CUTOUT_MIPPED and CUTOUT calls every
        // frame (premise verified via the FACET_BLOCKLAYER log), so the cutout
        // layer is drawn on the CUTOUT_MIPPED call only - mapping both calls to it
        // drew every cutout quad twice (NEON-G1-DEPTH-RULING section 1.4).
        int ordinal = switch (layer) {
            case SOLID -> 0;
            case CUTOUT_MIPPED -> 1;
            case CUTOUT -> -1;
            case TRANSLUCENT -> 2;
            default -> -1;
        };
        if (ordinal < 0) {
            return;
        }
        FacetBackend backend = FacetBackends.current();
        if (backend == null) {
            return;
        }
        float[] projection = this.drawProjectionScratch;
        float[] modelView = this.drawModelViewScratch;
        java.nio.FloatBuffer projBuf = ActiveRenderInfoAccessor.getProjectionMatrix();
        java.nio.FloatBuffer mvBuf = ActiveRenderInfoAccessor.getModelViewMatrix();
        projBuf.get(0, projection, 0, 16);
        mvBuf.get(0, modelView, 0, 16);
        // Vanilla's ActiveRenderInfo.MODELVIEW (built by EntityRenderer.orientCamera)
        // carries NO world translation - only local terms (the 0.05 nudge, pitch/yaw
        // rotations, the -eyeHeight drop and any third-person boom). viewpointFromModelView
        // therefore yields the camera's world-axis offset from the entity's feet, not an
        // absolute world coordinate; compose feet + offset so terrain stays anchored to
        // the player's world position (matching ShaderFrameStateFeeder's cameraPosition).
        double[] viewpoint = this.drawViewpointScratch;
        boolean hasViewpoint = viewpointFromModelView(modelView, viewpoint);
        double originX = hasViewpoint ? cameraX + viewpoint[0] : cameraX;
        double originY = hasViewpoint ? cameraY + viewpoint[1] : cameraY;
        double originZ = hasViewpoint ? cameraZ + viewpoint[2] : cameraZ;
        if (ordinal == 0) {
            // The frame's first layer call: republish the coloured lights a mod
            // (Colored Lux) gathered for this frame into the backend's native
            // light-grid seat, ahead of the frame preparation the first draw
            // triggers (q-facet-v041-0062). Later layers reuse the same seat.
            org.soutalab.facet.forge.light.LuxColoredLightFeed.publish(
                    backend, originX, originY, originZ);
        }
        backend.facet$lane1DrawLayer(ordinal, projection, modelView, originX, originY, originZ);
    }

    /**
     * The block-entity seat inside renderEntities: every loaded tile entity with a renderer,
     * frustum-tested against the pass camera, drawn through the vanilla dispatcher (whose draws
     * ride the backend's immediate capture like any other mod draw).
     * <p>
     * The walk runs over the per-tick section index (see {@link #rebuildTileEntityIndex}):
     * a section the camera cannot see is skipped whole, and only the tile entities in
     * visible sections - plus the unsectioned ones, whose boxes escape their section -
     * pay the per-entity renderer and bounding-box calls the old full walk paid for every
     * loaded tile entity on both passes. When the index does not describe the loaded
     * population, {@link #tileEntityIndexCurrent} first rebuilds it on the spot (C-1);
     * only when it still does not describe the population (the first frames, a world
     * change, a persistent list/map disagreement) does the full walk below run instead -
     * over a snapshot, like the index path, because the walk calls arbitrary mod
     * renderers (see {@link #walkLoadedTileEntities}).
     */

    /** Records one timed dispatcher render into the #1735 census under its seat and pass. */
    private void noteBeCensus(String seat, int pass, TileEntity te, long elapsed) {
        String key = seat + '|' + pass + '|' + te.getClass().getName();
        long[] slot = beCensus.get(key);
        if (slot == null) {
            slot = new long[3];
            beCensus.put(key, slot);
        }
        slot[0]++;
        slot[1] += elapsed;
        if (elapsed > slot[2]) {
            slot[2] = elapsed;
        }
    }

    private static boolean isFairyLightsFastenerClass(String className) {
        return className.endsWith(".BlockEntityFastener")
                || className.endsWith(".FenceFastenerRepresentative");
    }

    /** Times one main-seat dispatcher render into the #1735 census (untimed unless the census is on). */
    private void renderBlockEntityTimed(TileEntity te, float partialTicks, boolean census, int pass) {
        if (!census) {
            TileEntityRendererDispatcher.instance.render(te, partialTicks, -1);
            return;
        }
        boolean flWindow = isFairyLightsFastenerClass(te.getClass().getName());
        if (flWindow) {
            org.soutalab.facet.core.FlSplitCensus.beginWindow();
        }
        long start = System.nanoTime();
        TileEntityRendererDispatcher.instance.render(te, partialTicks, -1);
        long elapsed = System.nanoTime() - start;
        if (flWindow) {
            org.soutalab.facet.core.FlSplitCensus.endWindow(elapsed);
        }
        noteBeCensus("main", pass, te, elapsed);
    }

    /**
     * Times one {@code setTileEntities}-seat dispatcher render into the #1735 census:
     * the RenderGlobal mixin seat calls this for its loop, which is where Fairy
     * Lights' {@code FenceFastenerRepresentative} (one dummy TE whose renderer draws
     * every fence fastener in the client) is driven - outside the main census seat
     * until this follow-up. The census gate is read here so the seat pays one
     * boolean check per drive while the census is off.
     */
    public void renderSetTileBlockEntityTimed(TileEntity te, float partialTicks, int pass) {
        if (!beCensusEnabled()) {
            TileEntityRendererDispatcher.instance.render(te, partialTicks, -1);
            return;
        }
        boolean flWindow = isFairyLightsFastenerClass(te.getClass().getName());
        if (flWindow) {
            org.soutalab.facet.core.FlSplitCensus.beginWindow();
        }
        long start = System.nanoTime();
        TileEntityRendererDispatcher.instance.render(te, partialTicks, -1);
        long elapsed = System.nanoTime() - start;
        if (flWindow) {
            org.soutalab.facet.core.FlSplitCensus.endWindow(elapsed);
        }
        noteBeCensus("setTile", pass, te, elapsed);
        beCensusSetTileDriven++;
    }

    /** Times one shadow-sweep dispatcher render into the #1735 census (seat {@code shadow}). */
    private void renderShadowBlockEntityTimed(TileEntity te, float partialTicks, int pass, boolean census) {
        if (!census) {
            TileEntityRendererDispatcher.instance.render(te, partialTicks, -1);
            return;
        }
        boolean flWindow = isFairyLightsFastenerClass(te.getClass().getName());
        if (flWindow) {
            org.soutalab.facet.core.FlSplitCensus.beginWindow();
        }
        long start = System.nanoTime();
        TileEntityRendererDispatcher.instance.render(te, partialTicks, -1);
        long elapsed = System.nanoTime() - start;
        if (flWindow) {
            org.soutalab.facet.core.FlSplitCensus.endWindow(elapsed);
        }
        noteBeCensus("shadow", pass, te, elapsed);
        beCensusShadowDriven++;
    }

    /**
     * Emits the cumulative #1735 census line: driven TE totals per seat, the render
     * total split by seat and by render pass, the single Fairy Lights total
     * ({@code flTotalMs}/{@code flN}: BlockEntityFastener + FenceFastenerRepresentative
     * over every seat and pass, shadow re-drives included), plus the top classes by
     * total time with their seat and pass in the key.
     */
    private void printBeCensus(int pass) {
        java.util.ArrayList<java.util.Map.Entry<String, long[]>> entries =
                new java.util.ArrayList<>(beCensus.entrySet());
        entries.sort((a, b) -> Long.compare(b.getValue()[1], a.getValue()[1]));
        long totalNanos = 0L;
        long flNanos = 0L;
        long flCount = 0L;
        java.util.HashMap<String, long[]> seatTotals = new java.util.HashMap<>();
        java.util.TreeMap<Integer, long[]> passTotals = new java.util.TreeMap<>();
        for (java.util.Map.Entry<String, long[]> e : entries) {
            long[] v = e.getValue();
            totalNanos += v[1];
            String key = e.getKey();
            int firstSep = key.indexOf('|');
            int secondSep = key.indexOf('|', firstSep + 1);
            String seat = key.substring(0, firstSep);
            int entryPass = Integer.parseInt(key.substring(firstSep + 1, secondSep));
            String className = key.substring(secondSep + 1);
            long[] seatSlot = seatTotals.computeIfAbsent(seat, k -> new long[2]);
            seatSlot[0] += v[0];
            seatSlot[1] += v[1];
            long[] passSlot = passTotals.computeIfAbsent(entryPass, k -> new long[2]);
            passSlot[0] += v[0];
            passSlot[1] += v[1];
            if (isFairyLightsFastenerClass(className)) {
                flCount += v[0];
                flNanos += v[1];
            }
        }
        StringBuilder line = new StringBuilder("[Facet] FACET_BE_CENSUS pass=").append(pass)
                .append(" frames=").append(beCensusFrames)
                .append(" drivenTotal=").append(beCensusDrivenTotal)
                .append(" setTileDriven=").append(beCensusSetTileDriven)
                .append(" shadowDriven=").append(beCensusShadowDriven)
                .append(" renderTotalMs=").append(totalNanos / 1_000_000L)
                .append(" flTotalMs=").append(flNanos / 1_000_000L)
                .append(" flN=").append(flCount)
                .append(" beWalkReused=").append(beWalkReused)
                .append(" beWalkRewalked=").append(beWalkRewalked);
        long[] flSplit = org.soutalab.facet.core.FlSplitCensus.totals();
        line.append(" flSplit=callLists:").append(flSplit[1])
                .append(",ms=").append(flSplit[2] / 1_000_000L)
                .append(";immediateVerts:").append(flSplit[3])
                .append(",ms=").append(flSplit[4] / 1_000_000L)
                .append(";selfMs=").append(flSplit[5] / 1_000_000L);
        for (java.util.Map.Entry<String, long[]> e : seatTotals.entrySet()) {
            line.append(" seat_").append(e.getKey())
                    .append(":n=").append(e.getValue()[0])
                    .append(",ms=").append(e.getValue()[1] / 1_000_000L);
        }
        for (java.util.Map.Entry<Integer, long[]> e : passTotals.entrySet()) {
            line.append(" pass").append(e.getKey())
                    .append(":n=").append(e.getValue()[0])
                    .append(",ms=").append(e.getValue()[1] / 1_000_000L);
        }
        int shown = 0;
        for (java.util.Map.Entry<String, long[]> e : entries) {
            if (shown++ >= 12) {
                break;
            }
            long[] v = e.getValue();
            line.append(' ').append(e.getKey())
                    .append(":n=").append(v[0])
                    .append(",ms=").append(v[1] / 1_000_000L)
                    .append(",maxMs=").append(v[2] / 1_000_000L);
        }
        System.out.println(line.toString());
    }

    /**
     * Decides whether this indexed walk may reuse the memoized Hi-Z verdicts
     * (#1735 temporal reuse). On a reuse drive it returns true and the memo
     * maps are consulted first. On a re-walk drive it clears the maps,
     * re-snapshots the render-view position and look direction, and returns
     * false; the walk then re-pays every query and repopulates the maps.
     */
    private boolean beVerdictMemoReuseDrive(float partialTicks) {
        if (!BE_VERDICT_MEMO_PROBE) {
            return false;
        }
        net.minecraft.entity.Entity view =
                net.minecraft.client.Minecraft.getMinecraft().getRenderViewEntity();
        if (view == null) {
            beMemoSnapshotValid = false;
            return false;
        }
        double px = view.prevPosX + (view.posX - view.prevPosX) * partialTicks;
        double py = view.prevPosY + (view.posY - view.prevPosY) * partialTicks;
        double pz = view.prevPosZ + (view.posZ - view.prevPosZ) * partialTicks;
        net.minecraft.util.math.Vec3d look = view.getLook(partialTicks);
        if (beMemoSnapshotValid && beMemoReusedDrives < BE_VERDICT_MEMO_MAX_REUSED_FRAMES) {
            double dx = px - beMemoSnapX;
            double dy = py - beMemoSnapY;
            double dz = pz - beMemoSnapZ;
            double dot = look.x * beMemoSnapLookX + look.y * beMemoSnapLookY
                    + look.z * beMemoSnapLookZ;
            if (dx * dx + dy * dy + dz * dz < BE_VERDICT_MEMO_MAX_POSITION_DELTA_SQ
                    && dot > BE_VERDICT_MEMO_MIN_LOOK_DOT) {
                beMemoReusedDrives++;
                beWalkReused++;
                return true;
            }
        }
        beSectionVerdictMemo.clear();
        beTeVerdictMemo.clear();
        beMemoSnapX = px;
        beMemoSnapY = py;
        beMemoSnapZ = pz;
        beMemoSnapLookX = look.x;
        beMemoSnapLookY = look.y;
        beMemoSnapLookZ = look.z;
        beMemoReusedDrives = 0;
        beMemoSnapshotValid = true;
        beWalkRewalked++;
        return false;
    }

    /** Section Hi-Z verdict, memoized under the #1735 temporal-reuse window when {@code reuse}. */
    private boolean sectionOcclusionVisibleMemo(FacetBackend backend, long sectionKey, boolean reuse) {
        if (reuse && beSectionVerdictMemo.containsKey(sectionKey)) {
            return beSectionVerdictMemo.get(sectionKey);
        }
        boolean visible = backend.facet$isSectionOcclusionVisible(
                keyX(sectionKey), keyY(sectionKey), keyZ(sectionKey));
        if (BE_VERDICT_MEMO_PROBE) {
            beSectionVerdictMemo.put(sectionKey, visible);
        }
        return visible;
    }

    /** Per-TE Hi-Z verdict, memoized under the #1735 temporal-reuse window when {@code reuse}. */
    private boolean teOcclusionVisibleMemo(FacetBackend backend, long key,
                                           net.minecraft.util.math.AxisAlignedBB box, boolean reuse) {
        if (reuse && beTeVerdictMemo.containsKey(key)) {
            return beTeVerdictMemo.get(key);
        }
        boolean visible = backend.facet$queryBoxOcclusionVisible(
                key, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, 0.0, 0.0, 0.0);
        if (BE_VERDICT_MEMO_PROBE) {
            beTeVerdictMemo.put(key, visible);
        }
        return visible;
    }

    public void renderBlockEntities(ICamera camera, float partialTicks) {
        if (world == null) {
            return;
        }
        int pass = net.minecraftforge.client.MinecraftForgeClient.getRenderPass();
        // A new pass' block-entity drive begins here: the shadow supply
        // sweep's driven set starts empty, and this drive - plus the mixin
        // seat's setTileEntities drives, recorded through
        // noteMainPassBlockEntityDriven - fills it before the sweep reads it
        // at the end of the same renderEntities call.
        mainDrivenBlockEntities.clear();
        if (pass == 0) {
            staticBeBakeCensus.reset();
        }
        boolean beCensusOn = beCensusEnabled();
        if (beCensusOn) {
            org.soutalab.facet.vulkan.FramePassTimings.begin("bePreDraw");
        }
        TileEntityRendererDispatcher.instance.preDrawBatch();
        if (beCensusOn) {
            org.soutalab.facet.vulkan.FramePassTimings.end("bePreDraw");
            org.soutalab.facet.vulkan.FramePassTimings.begin("beWalk");
        }
        if (!tileEntityIndexCurrent()) {
            walkLoadedTileEntities(world.loadedTileEntityList, te -> {
                if (te.shouldRenderInPass(pass)
                        && TileEntityRendererDispatcher.instance.getRenderer(te) != null
                        && blockEntityPassesFrustum(te, camera)) {
                    mainDrivenBlockEntities.add(te);
                    if (shouldInvokeStaticBeTesr(te)) {
                        renderBlockEntityTimed(te, partialTicks, beCensusOn, pass);
                    }
                }
            });
        } else {
            FacetBackend backend = FacetBackends.current();
            boolean memoReuse = backend != null && beVerdictMemoReuseDrive(partialTicks);
            ObjectIterator<Long2ObjectMap.Entry<TileEntitySectionBucket>> it =
                    tileEntitiesBySection.long2ObjectEntrySet().fastIterator();
            while (it.hasNext()) {
                Long2ObjectMap.Entry<TileEntitySectionBucket> entry = it.next();
                long sectionKey = entry.getLongKey();
                TileEntitySectionBucket bucket = entry.getValue();
                boolean bucketInFrustum = camera == null || camera.isBoundingBoxInFrustum(bucket.box);
                // Everything Culling Step 2: skip the entire section's block entities when
                // the shared Hi-Z pyramid confirmed this section is occluded.
                boolean sectionOcclusionVisible = backend == null
                        || sectionOcclusionVisibleMemo(backend, sectionKey, memoReuse);
                ArrayList<TileEntity> bucketEntities = bucket.entities;
                for (int i = 0, n = bucketEntities.size(); i < n; i++) {
                    TileEntity te = bucketEntities.get(i);
                    if (!te.shouldRenderInPass(pass)) {
                        continue;
                    }
                    // #5934: a global renderer is exempt from every culling
                    // test in this seat. The index keeps globals unsectioned,
                    // so one can only appear here if its renderer changed
                    // after indexing; the exemption is applied anyway so the
                    // seat's discipline does not depend on that timing.
                    boolean globalRenderer = isGlobalRenderer(te);
                    if (!globalRenderer && (!bucketInFrustum || !sectionOcclusionVisible)) {
                        continue;
                    }
                    net.minecraft.util.math.AxisAlignedBB box = te.getRenderBoundingBox();
                    if (!globalRenderer && camera != null && !camera.isBoundingBoxInFrustum(box)) {
                        continue;
                    }
                    // Everything Culling Step 3: per-block-entity Hi-Z test.
                    // Bit 37 sits in the unused upper bits of 1.12.2 BlockPos.toLong()'s 12-bit Y
                    // field (valid world Y is 0..255), keeping Entity IDs (bits 0..31) disjoint
                    // without clobbering X's sign bit (bit 63).
                    if (!globalRenderer && backend != null && box != null
                            && !TileEntity.INFINITE_EXTENT_AABB.equals(box)
                            && !teOcclusionVisibleMemo(
                                    backend, (1L << 37) | te.getPos().toLong(), box, memoReuse)) {
                        continue;
                    }
                    mainDrivenBlockEntities.add(te);
                    if (shouldInvokeStaticBeTesr(te)) {
                        renderBlockEntityTimed(te, partialTicks, beCensusOn, pass);
                    }
                }
            }
            for (TileEntity te : unsectionedTileEntities) {
                if (te.shouldRenderInPass(pass)
                        && blockEntityPassesFrustum(te, camera)) {
                    mainDrivenBlockEntities.add(te);
                    if (shouldInvokeStaticBeTesr(te)) {
                        renderBlockEntityTimed(te, partialTicks, beCensusOn, pass);
                    }
                }
            }
        }
        if (beCensusOn) {
            org.soutalab.facet.vulkan.FramePassTimings.end("beWalk");
            org.soutalab.facet.vulkan.FramePassTimings.begin("beDrawBatch");
        }
        TileEntityRendererDispatcher.instance.drawBatch(pass);
        if (beCensusOn) {
            org.soutalab.facet.vulkan.FramePassTimings.end("beDrawBatch");
            beCensusFrames++;
            beCensusDrivenTotal += mainDrivenBlockEntities.size();
            if (++beCensusSincePrint >= 60) {
                beCensusSincePrint = 0;
                printBeCensus(pass);
            }
        }
    }

    /** Attaches or clears the #429 section 2 baked-geometry producer for static block entities. */
    public void setStaticBlockEntityGeometrySource(
            org.soutalab.facet.core.frame.StaticBlockEntityBake.GeometrySource source) {
        this.staticBeGeometrySource = source;
    }

    /** Returns the per-frame #429 section 2 route census recorded during {@link #renderBlockEntities}. */
    public org.soutalab.facet.core.frame.StaticBlockEntityBake.Census staticBlockEntityBakeCensus() {
        return staticBeBakeCensus;
    }

    private boolean shouldInvokeStaticBeTesr(TileEntity te) {
        net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer<?> renderer =
                TileEntityRendererDispatcher.instance.getRenderer(te);
        noteStaticBeFreshness(te, renderer);
        return StaticBlockEntityRouter.shouldInvokeTesr(
                te,
                renderer,
                staticBeGeometrySource,
                staticBeBakeCensus);
    }

    /**
     * The producer's freshness wiring (#429 section 2, PERF-BUG-HUNT C-3): the
     * producer's record of a block entity can go stale without a block change -
     * the Christmas chest window opens and closes by the calendar, a dragon skull
     * gains power, a lid finishes opening. The per-frame route walk already visits
     * every rendered block entity, so it recomputes the cheap signature here and,
     * when the store has not seen that signature, queues the section for a remesh.
     * The router itself switches the route back to the TESR on the same frame (the
     * stored entry no longer matches), so a stale bake is never drawn while the
     * remesh is in flight.
     */
    private void noteStaticBeFreshness(TileEntity te,
            net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer<?> renderer) {
        if (renderer == null || te == null || te.getWorld() == null
                || !StaticBlockEntityRouter.isVanillaRenderer(renderer.getClass())) {
            return;
        }
        String signature = org.soutalab.facet.forge.terrain.StaticBeBaker.signature(
                te, renderer.getClass());
        if (signature == null) {
            return;
        }
        net.minecraft.util.math.BlockPos pos = te.getPos();
        if (org.soutalab.facet.forge.terrain.StaticBeBaker.STORE.noteStale(
                pos.getX(), pos.getY(), pos.getZ(),
                renderer.getClass().getSimpleName(), signature)) {
            markDirty(key(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4));
        }
    }

    /**
     * Records one block entity the main pass drove outside
     * {@link #renderBlockEntities} - the mixin seat's {@code setTileEntities}
     * loop - into the shadow supply sweep's driven set.
     */
    public void noteMainPassBlockEntityDriven(TileEntity te) {
        mainDrivenBlockEntities.add(te);
    }

    /** One shadow supply sweep's census: frustum hits, split by who drove them, and failures. */
    public record ShadowSweepOutcome(long frustumHits, long mainDriven, long driven, long failures) {
        static final ShadowSweepOutcome ZERO = new ShadowSweepOutcome(0L, 0L, 0L, 0L);
    }

    /** The sweep's drive seam: renders one block entity through the vanilla dispatcher. */
    @FunctionalInterface
    interface BlockEntityDrive {
        void render(TileEntity te);
    }

    /**
     * The shadow supply sweep (R-176 Slice 2, ruling (a)/(c)/(d)): drives,
     * through the vanilla dispatcher and under the caller's sweep bracket, the
     * block entities inside the shadow frustum that this pass' main drive did
     * not drive - the casters whose geometry the pack's shadow window can only
     * consume if somebody issues the draw, which the game's own pass never
     * does for casters outside its frustum. The drive form is the main pass'
     * own ({@code render(te, partialTicks, -1)}): the dispatcher's own
     * distance cutoff (64 m by default) stays in force, and the matrices and
     * dispatcher viewer state stay at the main viewpoint - only the culling
     * camera differs. Every drive is isolated per block entity: a throwing
     * renderer costs that one caster its shadow, never the frame.
     * <p>
     * Candidates come from the same live index the main drive walks (with the
     * same full-walk fallback while the index does not describe the loaded
     * population), plus the mixin seat's extra candidates (RenderGlobal's
     * {@code setTileEntities}). A candidate counts as a frustum hit when it
     * passes the pass predicate and the renderer check and its render box
     * reaches the supply distance and intersects the shadow frustum; the census is noted into the capture
     * session beside the outcome. A candidate supplied by two sources is
     * driven exactly once (the driven set is marked before the drive); the
     * census attributes a doubly-supplied hit to the main side, as the set
     * cannot tell a sweep mark from a main mark after the fact - the
     * exactly-once drive, the invariant that matters, is exact.
     *
     * @param session the open capture session the census is noted into, or
     *                null to count only into the returned outcome
     */
    public ShadowSweepOutcome renderShadowSupplyBlockEntities(
            ShadowFrustumCamera shadowCamera, float partialTicks, int pass,
            Iterable<TileEntity> extraCandidates,
            org.soutalab.facet.vulkan.pack.Lane2CaptureSession session) {
        boolean[] batchOpen = {false};
        boolean censusOn = beCensusEnabled();
        ShadowSweepOutcome outcome = sweepShadowSupply(shadowCamera, pass, extraCandidates,
                session, te -> {
                    if (!batchOpen[0]) {
                        TileEntityRendererDispatcher.instance.preDrawBatch();
                        batchOpen[0] = true;
                    }
                    renderShadowBlockEntityTimed(te, partialTicks, pass, censusOn);
                });
        if (batchOpen[0]) {
            TileEntityRendererDispatcher.instance.drawBatch(pass);
        }
        return outcome;
    }

    /** The sweep over this driver's live index; the drive is injected so the contract tests can record it. */
    ShadowSweepOutcome sweepShadowSupply(ShadowFrustumCamera shadowCamera, int pass,
                                         Iterable<TileEntity> extraCandidates,
                                         org.soutalab.facet.vulkan.pack.Lane2CaptureSession session,
                                         BlockEntityDrive drive) {
        if (world == null) {
            return ShadowSweepOutcome.ZERO;
        }
        ShadowSweep sweep = new ShadowSweep(shadowCamera, pass, mainDrivenBlockEntities, session,
                shadowCamera::isWithinSupplyDistance, drive);
        if (!tileEntityIndexCurrent()) {
            sweep.considerWalked(world.loadedTileEntityList);
        } else {
            for (TileEntitySectionBucket bucket : tileEntitiesBySection.values()) {
                if (bucket.box != null && !shadowCamera.isBoundingBoxInFrustum(bucket.box)) {
                    continue;
                }
                sweep.considerIndexed(bucket.entities);
            }
            sweep.considerIndexed(unsectionedTileEntities);
        }
        if (extraCandidates != null) {
            sweep.considerWalked(extraCandidates);
        }
        return sweep.outcome();
    }

    /**
     * One sweep's per-candidate accounting (R-176 Slice 2): the pass
     * predicate, the renderer check (for the candidate sources that do not
     * guarantee one), the shadow frustum test, the driven set's
     * exactly-once mark, and the isolated drive. Kept apart from the driver
     * so the contract tests can run the whole discipline over stub block
     * entities with a recording drive.
     */
    static final class ShadowSweep {
        private final ICamera shadowCamera;
        private final int pass;
        private final Set<TileEntity> drivenSet;
        private final org.soutalab.facet.vulkan.pack.Lane2CaptureSession session;
        private final Predicate<AxisAlignedBB> withinSupplyDistance;
        private final BlockEntityDrive drive;
        private long frustumHits;
        private long mainDriven;
        private long driven;
        private long failures;

        ShadowSweep(ICamera shadowCamera, int pass, Set<TileEntity> drivenSet,
                    org.soutalab.facet.vulkan.pack.Lane2CaptureSession session,
                    Predicate<AxisAlignedBB> withinSupplyDistance, BlockEntityDrive drive) {
            this.shadowCamera = shadowCamera;
            this.pass = pass;
            this.drivenSet = drivenSet;
            this.session = session;
            this.withinSupplyDistance = withinSupplyDistance;
            this.drive = drive;
        }

        /** Candidates the section index supplies: membership already proves a renderer exists. */
        void considerIndexed(Iterable<TileEntity> candidates) {
            for (TileEntity te : candidates) {
                consider(te, false);
            }
        }

        /**
         * Candidates from a raw walk: the renderer check is the walker's own, as in
         * the main drive. The walk runs over a snapshot taken at walk start, the
         * same discipline as the main drive's fallback walk
         * ({@link FacetTerrainDriver#walkLoadedTileEntities}): the walk calls
         * arbitrary mod code - the pass predicate, the render box, and above all
         * the drive's renderers - which may load or unload tile entities while it
         * runs, and iterating a live source (the world's loaded list, or
         * RenderGlobal's {@code setTileEntities}) directly throws
         * ConcurrentModificationException in that case (the R-122 defect, observed
         * again on this sweep with a pack active - the sweep is the one walk the
         * main path's snapshot move did not reach). The population visited is the
         * one present when the walk starts, the same semantics the per-tick index
         * gives the indexed path.
         */
        void considerWalked(Iterable<TileEntity> candidates) {
            walkTileEntitySnapshot(candidates, te -> consider(te, true));
        }

        private void consider(TileEntity te, boolean requireRenderer) {
            if (!te.shouldRenderInPass(pass)) {
                return;
            }
            if (requireRenderer
                    && TileEntityRendererDispatcher.instance.getRenderer(te) == null) {
                return;
            }
            net.minecraft.util.math.AxisAlignedBB box;
            try {
                box = te.getRenderBoundingBox();
            } catch (Throwable failure) {
                // A box that throws when read cannot be frustum-tested; the
                // failure is this one block entity's, counted and isolated.
                noteFailure();
                return;
            }
            if (box == null || !withinSupplyDistance.test(box)
                    || !shadowCamera.isBoundingBoxInFrustum(box)) {
                return;
            }
            frustumHits++;
            if (session != null) {
                session.noteShadowSweepFrustumHit();
            }
            if (!drivenSet.add(te)) {
                mainDriven++;
                if (session != null) {
                    session.noteShadowSweepMainDriven();
                }
                return;
            }
            try {
                drive.render(te);
                driven++;
                if (session != null) {
                    session.noteShadowSweepDriven();
                }
            } catch (Throwable failure) {
                noteFailure();
            }
        }

        private void noteFailure() {
            failures++;
            if (session != null) {
                session.noteShadowSweepFailure();
            }
        }

        ShadowSweepOutcome outcome() {
            return new ShadowSweepOutcome(frustumHits, mainDriven, driven, failures);
        }
    }

    /**
     * Empties the entity shadow supply sweep's driven set: the mixin seat
     * calls this at the head of every pass' entity drive, before the loop's
     * first drive can record into it.
     */
    public void clearMainDrivenEntities() {
        mainDrivenEntities.clear();
    }

    /**
     * Records one entity the main pass drove - the mixin seat's entity loop
     * calls this at its renderEntityStatic seat - into the entity shadow
     * supply sweep's driven set.
     */
    public void noteMainPassEntityDriven(net.minecraft.entity.Entity entity) {
        mainDrivenEntities.add(entity);
    }

    /** One entity shadow supply sweep's census: shadow-camera hits, split by who drove them, and failures. */
    public record EntityShadowSweepOutcome(long frustumHits, long mainDriven, long driven, long failures) {
        static final EntityShadowSweepOutcome ZERO = new EntityShadowSweepOutcome(0L, 0L, 0L, 0L);
    }

    /**
     * The entity sweep's renderability verdict, re-based on the shadow
     * camera: the production verdict is the main drive's own gates with the
     * viewpoint swapped - the render manager's shouldRender against the
     * shadow frustum (in place of the main pass' subchunk visibility walk,
     * which only knows the main frustum), the main drive's riding bypass,
     * and its world-bounds sanity (inside the world height, over a loaded
     * block). The first-person exclusion is deliberately NOT part of the
     * verdict: lifting it is ruling (f)'s second difference, and it lives
     * here, in the verdict's definition, rather than as a special case in
     * the sweep.
     */
    @FunctionalInterface
    public interface EntityShadowGate {
        boolean shouldRender(net.minecraft.entity.Entity entity);
    }

    /** The entity sweep's drive seam: renders one entity through the vanilla render manager. */
    @FunctionalInterface
    public interface EntityDrive {
        void render(net.minecraft.entity.Entity entity);
    }

    /**
     * The entity shadow supply sweep (R-176 Slice 3, ruling (f)): drives,
     * through the vanilla render manager and under the caller's sweep
     * bracket, the entities the shadow camera finds renderable that this
     * pass' main drive did not drive - the casters whose geometry the pack's
     * shadow window can only consume if somebody issues the draw, which the
     * game's own pass never does for casters outside its frustum. The drive
     * form is the main pass' own ({@code renderEntityStatic(entity,
     * partialTicks, false)}): the matrices and the render manager's viewer
     * state stay at the main viewpoint - only the culling camera differs -
     * and the drive appends nothing to the outline or multipass lists, which
     * are the main pass' own bookkeeping. Every drive is isolated per
     * entity: a throwing renderer costs that one caster its shadow, never
     * the frame.
     * <p>
     * Candidates are the pass' gathered entity list - the same cached set
     * the main drive walked - supplied by the mixin seat. A candidate counts
     * as a hit when the gate's verdict accepts it; the census is noted into
     * the capture session beside the outcome.
     *
     * @param session the open capture session the census is noted into, or
     *                null to count only into the returned outcome
     */
    public EntityShadowSweepOutcome renderShadowSupplyEntities(
            Iterable<net.minecraft.entity.Entity> candidates,
            org.soutalab.facet.vulkan.pack.Lane2CaptureSession session,
            EntityShadowGate gate, EntityDrive drive) {
        return new EntityShadowSweep(mainDrivenEntities, session, gate, drive).sweep(candidates);
    }

    /**
     * One entity sweep's per-candidate accounting (R-176 Slice 3): the
     * shadow-camera verdict, the driven set's exactly-once mark, and the
     * isolated drive - the entity twin of {@link ShadowSweep}, kept apart
     * from the driver so the contract tests can run the whole discipline
     * over stub entities with a recording drive.
     */
    static final class EntityShadowSweep {
        private final Set<net.minecraft.entity.Entity> drivenSet;
        private final org.soutalab.facet.vulkan.pack.Lane2CaptureSession session;
        private final EntityShadowGate gate;
        private final EntityDrive drive;
        private long frustumHits;
        private long mainDriven;
        private long driven;
        private long failures;

        EntityShadowSweep(Set<net.minecraft.entity.Entity> drivenSet,
                          org.soutalab.facet.vulkan.pack.Lane2CaptureSession session,
                          EntityShadowGate gate, EntityDrive drive) {
            this.drivenSet = drivenSet;
            this.session = session;
            this.gate = gate;
            this.drive = drive;
        }

        EntityShadowSweepOutcome sweep(Iterable<net.minecraft.entity.Entity> candidates) {
            for (net.minecraft.entity.Entity entity : candidates) {
                consider(entity);
            }
            return outcome();
        }

        private void consider(net.minecraft.entity.Entity entity) {
            boolean renderable;
            try {
                renderable = gate.shouldRender(entity);
            } catch (Throwable failure) {
                // A verdict that throws when evaluated (a renderer's
                // shouldRender is guest code) cannot be frustum-tested; the
                // failure is this one entity's, counted and isolated.
                noteFailure();
                return;
            }
            if (!renderable) {
                return;
            }
            frustumHits++;
            if (session != null) {
                session.noteShadowEntitySweepFrustumHit();
            }
            if (!drivenSet.add(entity)) {
                mainDriven++;
                if (session != null) {
                    session.noteShadowEntitySweepMainDriven();
                }
                return;
            }
            try {
                drive.render(entity);
                driven++;
                if (session != null) {
                    session.noteShadowEntitySweepDriven();
                }
            } catch (Throwable failure) {
                noteFailure();
            }
        }

        private void noteFailure() {
            failures++;
            if (session != null) {
                session.noteShadowEntitySweepFailure();
            }
        }

        EntityShadowSweepOutcome outcome() {
            return new EntityShadowSweepOutcome(frustumHits, mainDriven, driven, failures);
        }
    }

    /**
     * Walks the world's loaded tile entities over a snapshot taken at walk start.
     * The walk's action calls arbitrary mod renderers, which may load or unload tile
     * entities while it runs; iterating the live list directly throws
     * ConcurrentModificationException in that case (ledger R-122 - bundle M moved the
     * main path to snapshot iteration, and this fallback walk is the same discipline).
     * The population visited is the one present when the walk starts - the same
     * semantics the per-tick index gives the main path - and when nothing mutates
     * during the walk, the visited set and order are exactly the live list's.
     */
    private static final ThreadLocal<TileEntitySnapshotScratch> TILE_ENTITY_SNAPSHOT_SCRATCH =
            ThreadLocal.withInitial(TileEntitySnapshotScratch::new);

    private static final class TileEntitySnapshotScratch {
        final ArrayList<TileEntity> list = new ArrayList<>();
        boolean inUse;
    }

    private static void walkTileEntitySnapshot(Iterable<TileEntity> candidates, Consumer<TileEntity> action) {
        TileEntitySnapshotScratch scratch = TILE_ENTITY_SNAPSHOT_SCRATCH.get();
        if (scratch.inUse) {
            ArrayList<TileEntity> fallback = new ArrayList<>();
            for (TileEntity te : candidates) {
                fallback.add(te);
            }
            for (int i = 0, n = fallback.size(); i < n; i++) {
                action.accept(fallback.get(i));
            }
            return;
        }
        ArrayList<TileEntity> snapshot = scratch.list;
        scratch.inUse = true;
        try {
            snapshot.clear();
            if (candidates instanceof java.util.Collection<TileEntity> col) {
                snapshot.addAll(col);
            } else {
                for (TileEntity te : candidates) {
                    snapshot.add(te);
                }
            }
            for (int i = 0, n = snapshot.size(); i < n; i++) {
                action.accept(snapshot.get(i));
            }
        } finally {
            snapshot.clear();
            scratch.inUse = false;
        }
    }

    static void walkLoadedTileEntities(List<TileEntity> loaded, Consumer<TileEntity> action) {
        walkTileEntitySnapshot(loaded, action);
    }
}
