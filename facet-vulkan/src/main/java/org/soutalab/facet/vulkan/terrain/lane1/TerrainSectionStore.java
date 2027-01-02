package org.soutalab.facet.vulkan.terrain.lane1;

import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.core.geometry.PackedAxisQuad;
import org.soutalab.facet.core.geometry.SectionDesc;
import org.soutalab.facet.core.shader.TerrainVertexRequirements;
import org.soutalab.facet.vulkan.FramePassTimings;
import org.soutalab.facet.vulkan.SectionQuadCensus;
import org.soutalab.facet.vulkan.VulkanContext;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.util.List;

/**
 * The Lane 1 section store (design V040-FINAL-PLAN section 2.1): every resident section's axis
 * quads (16 B), general quads (84 B) and - only while a pack asks for it - {@code mc_Entity}
 * auxiliary column (2 B per quad over both quad kinds) live in ONE slab shared by the main pass
 * and the shadow pass; there is no shadow-only geometry copy. Each section is described by the core
 * {@link SectionDesc} (64 B), which the cull stage reads from the descriptor region.
 * <p>
 * Per-layer ranges are not in the descriptor (it carries one range per slab by contract), so the
 * store keeps them in its own side table - {@link LayerRange} per section slot - which the cull
 * stage uploads next to the descriptors when it builds the indirect command stream.
 * <p>
 * Requirements changes (gap G-5) regenerate ONLY the auxiliary column: {@link
 * #setRequirements(TerrainVertexRequirements, long)} walks the resident sections, allocates or
 * releases each column and rewrites the descriptor's {@code mcEntityBase}; the axis and general
 * ranges never move, so a pack switch never re-uploads geometry. A section uploaded while its
 * column is missing is armed per the store's rule: its descriptor reports {@link
 * SectionDesc#NO_AUXILIARY} and the terrain shaders read the fallback entity id 0 - never garbage.
 * <p>
 * The per-corner smooth-light column (R-107, 8 B per quad over both quad kinds) also lives in
 * the auxiliary space, but it is NOT requirements-driven: every upload writes it and the
 * descriptor's {@code lightDataBase} (its offset in 4-byte words) points at it for the whole
 * residency; a requirements change preserves the base (see {@link #withAux}).
 * <p>
 * The {@code mc_midTexCoord} column (Q8 ruling, ledger D-137: 8 B per logical quad over both
 * quad kinds, axis quads first then general quads - the corner-light column's numbering) is
 * requirements-driven exactly like the {@code mc_Entity} column, but independent of it: it has
 * its own descriptor base ({@code midTexCoordBase}, in 8-byte entries), its own retained
 * source values, and its own materialize/release path in {@link #setRequirements}. Adding or
 * removing it never touches the light column's base or lifetime.
 * <p>
 * The {@code at_midBlock} column (16 B per logical quad over both quad kinds, same numbering)
 * follows the same discipline again, with its own descriptor base ({@code midBlockBase}, in
 * 4-byte words), retained source values and materialize/release path. The three
 * requirements-driven columns transition independently of each other.
 * <p>
 * The translucent layer's per-quad centroids are also retained (in host memory, not in a
 * slab): at upload the store reads the just-written translucent ranges back from the slab
 * segments and reduces each quad to its section-local centre - for an axis quad the centre
 * of the face rectangle in the vertex shader's own parametrization, for a general quad the
 * mean of its four corners. {@link TerrainDrawStage} orders a section's translucent quads
 * back-to-front from these centres (BH-02); nothing on the GPU ever reads them, and a
 * requirements change does not affect them (the geometry ranges never move).
 * <p>
 * All frees are timeline-deferred through the regions; the caller drives {@link
 * #collectCompleted(long)} with the scheduler's completed-submission watermark. That
 * watermark is the frees' own currency: the timeline values stamped here are submission
 * ordinals (the {@code submitSequence} the backend reads at upload/remove time), so only a
 * watermark in the same scale can ever collect them. A count of completion events (such as
 * the context's completion epoch) advances on a different scale and must never drive this
 * collection - under a rebuild burst it lags the stamps indefinitely and the slab stays
 * full while the submission side looks healthy. Methods are synchronized: mesher threads
 * hand geometry in, the render thread reads descriptors out.
 */
public final class TerrainSectionStore {

    public static final int LAYER_COUNT = 3;
    public static final int LAYER_SOLID = 0;
    public static final int LAYER_CUTOUT = 1;
    public static final int LAYER_TRANSLUCENT = 2;

    private static final long AXIS_ALIGNMENT = PackedAxisQuad.BYTE_SIZE;
    private static final long GENERAL_ALIGNMENT = GeneralQuad.BYTE_SIZE;
    // D-5 aux residual (q-facet-v040-0189): the mc_Entity column is allocated
    // 4-byte aligned with its size rounded up to a 4-byte multiple, like every
    // other aux column already is (light 8 B/quad @4, mid 8 B/quad @8,
    // mid-block 16 B/quad @4). That puts every aux range inside the
    // DeviceLocalSlabSpace transient-staging discipline, so the aux slab no
    // longer needs a persistent CPU shadow mirror; the at-most-one padding
    // short at the tail of an odd quad count is never read (the shaders read
    // exactly totalQuadCount ids) and uploads as the fallback entity id 0.
    private static final long AUX_ALIGNMENT = 4L;

    /** The slab allocation size for an mc_Entity column of {@code rawBytes} (see AUX_ALIGNMENT). */
    private static long auxAllocBytes(long rawBytes) {
        return (rawBytes + 3L) & ~3L;
    }

    /**
     * Copies one mc_Entity column into its {@link #AUX_ALIGNMENT}-rounded aux segment and
     * zeroes any alignment tail (an odd total quad count leaves one trailing short) so the
     * padded allocation uploads fallback entity id 0 instead of uninitialized transient-staging
     * bytes.
     */
    private static void copyAuxColumn(MemorySegment auxSegment, short[] ids, long auxAllocBytes) {
        MemorySegment.copy(ids, 0, auxSegment, ValueLayout.JAVA_SHORT, 0L, ids.length);
        long rawBytes = ids.length * 2L;
        for (long offset = rawBytes; offset < auxAllocBytes; offset += 2L) {
            auxSegment.set(ValueLayout.JAVA_SHORT, offset, (short) 0);
        }
    }
    private static final long LIGHT_ALIGNMENT = 4L;
    private static final long MID_ALIGNMENT = 8L;
    private static final long MID_BLOCK_ALIGNMENT = 4L;
    /** Bytes of corner-light column per quad (two packed ints, axis and general alike). */
    private static final long LIGHT_BYTES_PER_QUAD = 8L;
    /** Bytes of mid-texcoord column per logical quad (one vec2, axis and general alike). */
    private static final long MID_BYTES_PER_QUAD = 8L;
    /** Bytes of mid-block column per logical quad (four packed ints, axis and general alike). */
    private static final long MID_BLOCK_BYTES_PER_QUAD = 16L;

    /** One layer's slice of a section's slab ranges: quad offset (in quads) and count, per slab kind. */
    public record LayerRange(int axisQuadOffset, int axisQuadCount,
                             int generalQuadOffset, int generalQuadCount) {
        public static final LayerRange EMPTY = new LayerRange(0, 0, 0, 0);
    }

    /** Bumped on every residency change; the frontend gates its descriptor rewrite on it. */
    private long generation;
    /**
     * Fixed ring buffer of recent residency mutations (S-4 shadow map reuse): records the
     * section coordinates of each upload/removal so callers can distinguish near-camera
     * block edits from distant chunk arrivals during high-speed flight without allocating.
     */
    private static final int CHANGE_RING_SIZE = 256;
    private static final int CHANGE_RING_MASK = CHANGE_RING_SIZE - 1;
    /** Half-diagonal of a 16x16x16 section (8 * sqrt(3)), added to section-center distance checks. */
    private static final double SECTION_HALF_DIAGONAL = 8.0 * Math.sqrt(3.0);
    private final long[] changeRingGen = new long[CHANGE_RING_SIZE];
    private final int[] changeRingX = new int[CHANGE_RING_SIZE];
    private final int[] changeRingY = new int[CHANGE_RING_SIZE];
    private final int[] changeRingZ = new int[CHANGE_RING_SIZE];
    private int changeRingCursor;
    /**
     * Bumped only when an upload or removal touches a section that carries translucent
     * quads before or after the change (W2): the draw stage's translucent re-sort keys
     * on it, so opaque-only churn no longer forces a re-sort.
     */
    private long translucentGeneration;
    /** Cached key-ordered descriptor snapshot, rebuilt lazily after a residency change. */
    private List<SectionDesc> cachedDescriptors;
    /** Cached immutable resident snapshot for legacy callers, rebuilt lazily. */
    private ResidentSnapshot cachedSnapshot;
    /**
     * Legacy key-ordered arrays, built lazily only for callers of {@link #descriptors()},
     * {@link #writeDescriptors}, and {@link #writeLayerRanges}. Production hot paths use
     * the persistent stable slot table below so a single upload/removal never shifts other
     * sections' slot indices or forces O(N) re-staging.
     */
    private long[] sortedKeys = new long[64];
    private SectionDesc[] sortedDescs = new SectionDesc[64];
    private Resident[] sortedResidents = new Resident[64];
    // Reusable sort scratch for ensureSorted (census #15): filled, sorted and copied
    // out under the store monitor on every call, never retained or published.
    private Resident[] sortedTmp = new Resident[64];
    private int sortedCount;
    private boolean sortedDirty;

    // ---- Persistent stable slot table & delta-mutation ring ------------------------------------
    private static final int INITIAL_SLOT_CAP = 64;
    private static final int MUTATION_RING_SIZE = 4096;
    private static final int MUTATION_RING_MASK = MUTATION_RING_SIZE - 1;

    private Resident[] slotResidents = new Resident[INITIAL_SLOT_CAP];
    private SectionDesc[] slotDescs = new SectionDesc[INITIAL_SLOT_CAP];
    private LayerRange[][] slotLayers = new LayerRange[INITIAL_SLOT_CAP][];
    private int[][] slotFaceCounts = new int[INITIAL_SLOT_CAP][];
    private float[][] slotCentroids = new float[INITIAL_SLOT_CAP][];
    private boolean[] slotCoplanar = new boolean[INITIAL_SLOT_CAP];
    private int[] slotCoords = new int[INITIAL_SLOT_CAP * 3];
    private long[] slotOcclusionKeys = new long[INITIAL_SLOT_CAP];
    private int slotHighWater;

    private int[] freeSlots = new int[INITIAL_SLOT_CAP];
    private int freeTop;

    /**
     * Redesign PR-4 probe ({@code -Dfacet.debug.probes=facet.terrain.logicalRegions=true},
     * default on since final-form Step 1): slots are handed out by the {@link RegionSlotAllocator} in per-region
     * 256-slot blocks over the same stable slot table, instead of the flat free stack.
     * Read once at class load, like the other redesign probes; while off, none of the
     * region state below is touched and the table behaves exactly as before.
     */
    public static final boolean LOGICAL_REGIONS =
            true;
    private final RegionSlotAllocator regionSlots = new RegionSlotAllocator();

    /**
     * Final-form Step 6 probe ({@code -Dfacet.debug.probes=facet.terrain.regionHierarchy=true},
     * default on since final-form Step 1): the slab byte ledgers are {@link RegionArena} page pools instead of
     * {@link SlabRegion} run maps, and the cull side gains its two-tier forms (the GPU
     * two-stage cull is gated separately by {@code facet.terrain.twoStageGpuCull} and by
     * hardware in the frontend; the CPU two-tier walk in the draw stage reads this flag).
     * Read once at class load, like the other redesign probes; while off, the ledgers are
     * the historical SlabRegions and no cull path changes.
     */
    public static final boolean REGION_HIERARCHY =
            true;

    private int[] activeSlots = new int[INITIAL_SLOT_CAP];
    private int[] slotToActiveIdx = new int[INITIAL_SLOT_CAP];
    private int activeCount;

    private int[] translucentSlots = new int[INITIAL_SLOT_CAP];
    private int[] slotToTranslucentIdx = new int[INITIAL_SLOT_CAP];
    private int translucentCount;

    private final int[] mutationRingSlot = new int[MUTATION_RING_SIZE];
    /**
     * The store's mutation currency. Every write to the slot table - in
     * particular every change to {@code slotHighWater} and the per-layer quad
     * maxima - happens under this store's monitor and is followed, as the
     * last write of the same critical section, by a bump of this sequence
     * (slotPut / slotRemove / the mid-block apply seat). The field is
     * volatile so a reader may poll it without the monitor
     * ({@link #slotMutationSeqVolatile()}): observing the sequence unchanged
     * since a monitor-held sync proves the synced values still stand, because
     * any intervening mutation would have bumped the sequence before
     * releasing the monitor, and the volatile write makes that bump visible.
     */
    private volatile long slotMutationSeq;
    private int maxAxisLayerQuads;
    private int maxGeneralLayerQuads;

    {
        Arrays.fill(slotOcclusionKeys, Long.MIN_VALUE);
        Arrays.fill(slotToActiveIdx, -1);
        Arrays.fill(slotToTranslucentIdx, -1);
    }

    private static final class Resident {
        final long key;
        int slot = -1;
        SectionDesc desc;
        final LayerRange[] layers = new LayerRange[LAYER_COUNT];
        /** Per-face axis quad counts for SOLID (0..5) and CUTOUT (6..11): +X,-X,+Y,-Y,+Z,-Z. */
        final int[] axisFaceCounts = new int[12];
        short[] mcEntityIds; // retained so a later requirements change can materialize the column (G-5)
        float[] midTexCoords; // retained so a later requirements change can materialize the column (Q8)
        int[] midBlock; // retained so a later requirements change can materialize the column
        // Section-local centroids of the translucent quads (3 floats per quad, axis quads
        // first in slab order, then general quads), computed at upload from the upload's
        // own CPU-side arrays; the draw stage's in-section translucent ordering reads
        // them (BH-02). Beside them, whether every translucent quad of the section lies
        // on one shared plane (W2): coplanar sections need no in-section sort at all.
        float[] translucentCentroids;
        boolean translucentCoplanar;
        long axisBytes;
        long generalBytes;
        long auxBytes;
        long lightBytes;
        long midBytes;
        long midBlockBytes;

        Resident(long key) {
            this.key = key;
        }
    }

    /**
     * Step 4 (Cluster GPU Culling): callback invoked with the final draw-ordered axis quad
     * segment right before {@code flushAxis} so the frontend can pack 64-quad cluster AABBs
     * without any WC slab readback (contract TP-2).
     */
    @FunctionalInterface
    public interface ClusterBoundsSink {
        void publish(long axisOffsetBytes, MemorySegment axisSegment, int axisQuadCount);

        /**
         * Wave 16: fast bulk-copy path for worker-precomputed cluster bounds in a
         * reusable scratch array. Only the first {@code packedCount} words are this
         * section's; the array may be longer and its tail is stale.
         */
        default void publishPrecomputed(long axisOffsetBytes, int[] packedBounds, int packedCount) {
        }

        /** The staged form of {@link #publishPrecomputed}: bounds in a chunk slice. */
        default void publishPrecomputedSegment(long axisOffsetBytes, MemorySegment packedBounds,
                                               int packedCount) {
        }
    }

    private static final long CLUSTER_ALIGNMENT_MIN_SLAB_BYTES = 16L * 1024L * 1024L;

    private final SlabSpace axisSpace;
    private final SlabSpace generalSpace;
    private final SlabSpace auxSpace;
    private final long axisAlignment;
    private volatile ClusterBoundsSink clusterBoundsSink;
    private final SlabAllocator axisRegion;
    private final SlabAllocator generalRegion;
    private final SlabAllocator auxRegion;
    private final Long2ObjectOpenHashMap<Resident> sections = new Long2ObjectOpenHashMap<>();
    private TerrainVertexRequirements requirements = TerrainVertexRequirements.NONE;
    /** Upload refusals split by the region that could not fit (D11-a instrument). */
    private long refusedAxis;
    private long refusedGeneral;
    private long refusedAux;

    // Reusable upload write seats: every upload runs under this store's monitor, so one
    // configured writer/IO per path serves all calls without per-upload allocation. Each
    // upload clears its seat in a finally block, so no carrier array or staging chunk stays
    // reachable from the store once the call returns.
    private final GeometryUploadWriter geometryWriter = new GeometryUploadWriter();
    private final RawUploadWriter rawWriter = new RawUploadWriter();
    private final LegacyUploadIO legacyUploadIO = new LegacyUploadIO();
    private final StagedUploadIO stagedUploadIO = new StagedUploadIO();

    /**
     * @param axisSpace    slab space for the 16 B axis quads
     * @param generalSpace slab space for the 84 B general quads
     * @param auxSpace     slab space for the auxiliary columns (mc_Entity, corner light, mid-texcoord)
     */
    public TerrainSectionStore(SlabSpace axisSpace, SlabSpace generalSpace, SlabSpace auxSpace) {
        this.axisSpace = axisSpace;
        this.generalSpace = generalSpace;
        this.auxSpace = auxSpace;
        this.axisAlignment = axisSpace.capacity() >= CLUSTER_ALIGNMENT_MIN_SLAB_BYTES
                ? ClusterBoundsPacker.CLUSTER_ALIGNMENT_BYTES : AXIS_ALIGNMENT;
        this.axisRegion = newSlabLedger(axisSpace.capacity());
        this.generalRegion = newSlabLedger(generalSpace.capacity());
        this.auxRegion = newSlabLedger(auxSpace.capacity());
    }

    /** The slab byte ledger for one slab kind: the Step 6 page pool under its probe, else the historical run map. */
    public void setClusterBoundsSink(ClusterBoundsSink sink) {
        this.clusterBoundsSink = sink;
    }

    public long axisAlignmentBytes() {
        return axisAlignment;
    }

    private static SlabAllocator newSlabLedger(long capacityBytes) {
        return REGION_HIERARCHY ? new RegionArena(capacityBytes) : new SlabRegion(capacityBytes);
    }

    public static long sectionKey(int sectionX, int sectionY, int sectionZ) {
        return ((long) (sectionX & 0x3FFFFF) << 42) | ((long) (sectionY & 0xFFFFF) << 22)
                | (long) (sectionZ & 0x3FFFFF);
    }

    public synchronized TerrainVertexRequirements requirements() {
        return requirements;
    }

    public synchronized int sectionCount() {
        return sections.size();
    }

    public synchronized boolean contains(int sectionX, int sectionY, int sectionZ) {
        return sections.containsKey(sectionKey(sectionX, sectionY, sectionZ));
    }

    /** Stable slot of a resident section, or {@code -1} when not resident (q-facet-v040-1105). */
    public synchronized int slotOf(int sectionX, int sectionY, int sectionZ) {
        Resident resident = sections.get(sectionKey(sectionX, sectionY, sectionZ));
        return resident == null ? -1 : resident.slot;
    }

    /** The descriptor of a resident section, or null when the section is not resident. */
    public synchronized SectionDesc descriptor(int sectionX, int sectionY, int sectionZ) {
        Resident resident = sections.get(sectionKey(sectionX, sectionY, sectionZ));
        return resident == null ? null : resident.desc;
    }

    /**
     * R-125 discriminator instrument 1 (R125-SAMPLING-DIAGNOSIS-2026-11-29 section 4): the
     * presented re-read. Reads the axis slab range the section's <em>current</em> descriptor
     * points at - the descriptor's offset and quad count, whose span is exactly the union of
     * the section's layer ranges (the upload packs the layers contiguously from the section
     * base) - and aggregates it into the census with the upload reading's key, so the
     * verification summary prints the two side by side. The upload reading describes the
     * slab as written; this one describes the slab as it stands at presentation time, so a
     * bucket that appears here but not there proves an overwrite after upload, and
     * agreement clears the slab at the moment the draw samples it. Called from the census'
     * print seat through the frontend; returns false when the section is not resident, or when
     * the slab space cannot provide its stored bytes for read-back (a transient device-local
     * space has no CPU copy after flush).
     */
    public synchronized boolean capturePresentedSlab(int sectionX, int sectionY, int sectionZ) {
        Resident resident = sections.get(sectionKey(sectionX, sectionY, sectionZ));
        if (resident == null || resident.desc == null) {
            return false;
        }
        int axisCount = resident.desc.axisQuadCount();
        java.util.Map<Long, Integer> aggregation = new java.util.HashMap<>();
        if (axisCount > 0) {
            MemorySegment segment = axisSpace.readSegment(resident.desc.axisSlabOffset(),
                    (long) axisCount * PackedAxisQuad.BYTE_SIZE);
            if (segment == null) {
                // The space has no stored CPU bytes (transient device-local staging was
                // dropped at flush): refuse rather than stage uninitialized memory.
                return false;
            }
            for (int i = 0; i < axisCount; i++) {
                PackedAxisQuad quad = PackedAxisQuad.readFrom(segment,
                        (long) i * PackedAxisQuad.BYTE_SIZE);
                aggregation.merge(SectionQuadCensus.aggKey(
                        quad.textureIndex(), quad.cellU(), quad.cellV()), 1, Integer::sum);
            }
        }
        SectionQuadCensus.notePresentedSlab(sectionX, sectionY, sectionZ, aggregation, axisCount);
        SectionQuadCensus.notePresentedGeneration(sectionX, sectionY, sectionZ, generation);
        return true;
    }

    /**
     * R-125 sampling instrument Part C: the general stream's presented re-read, the
     * counterpart of {@link #capturePresentedSlab} for the range the axis-only census
     * never observed. General quads carry no cell of their own - the vertex stage
     * restores atlas UVs from the sprite-rectangle table - so each quad's cell is
     * resolved here from the same table the frontend last pushed ({@code rectSnapshot},
     * four floats per index): the rect index follows the vertex stage's own rule
     * (index 0 is the fallback for any index outside the table), and the cell is the
     * rect's uvMin scaled by the corresponding atlas cell count and floored, the same reverse
     * derivation the sampling capture's general variant applies to the composed UV.
     * A path-census build whose general quads never reached residency - or a residency
     * whose generation moved past the build's - shows up as a divergence between this
     * reading, the path counts and the generation correspondence the census prints
     * beside them. Called from the census' print seat through the frontend, and only
     * while the sampling instrument is armed; returns false when the section is not
     * resident, or when the slab space cannot provide its stored bytes for read-back.
     */
    public synchronized boolean capturePresentedGeneralSlab(int sectionX, int sectionY, int sectionZ,
                                                            float[] rectSnapshot, float atlasCellsU, float atlasCellsV) {
        Resident resident = sections.get(sectionKey(sectionX, sectionY, sectionZ));
        if (resident == null || resident.desc == null) {
            return false;
        }
        int generalCount = resident.desc.generalQuadCount();
        java.util.Map<Long, Integer> aggregation = new java.util.HashMap<>();
        if (generalCount > 0) {
            MemorySegment segment = generalSpace.readSegment(resident.desc.generalSlabOffset(),
                    (long) generalCount * GeneralQuad.BYTE_SIZE);
            if (segment == null) {
                return false;
            }
            int rectCount = rectSnapshot == null ? 0 : rectSnapshot.length / 4;
            for (int i = 0; i < generalCount; i++) {
                // The textureIndex word sits at byte offset 48 of the 84-byte record
                // (GeneralQuad.writeTo); reading the word directly keeps the re-read
                // a pure census of the stored bytes.
                int textureIndex = segment.get(ValueLayout.JAVA_INT,
                        (long) i * GeneralQuad.BYTE_SIZE + 48L);
                int cellU = 0;
                int cellV = 0;
                if (rectCount > 0) {
                    int rectIndex = textureIndex > 0 && textureIndex < rectCount ? textureIndex : 0;
                    cellU = Math.max(0, (int) Math.floor(rectSnapshot[rectIndex * 4] * atlasCellsU));
                    cellV = Math.max(0, (int) Math.floor(rectSnapshot[rectIndex * 4 + 1] * atlasCellsV));
                }
                aggregation.merge(SectionQuadCensus.aggKey(textureIndex, cellU, cellV),
                        1, Integer::sum);
            }
        }
        SectionQuadCensus.notePresentedGeneralSlab(sectionX, sectionY, sectionZ,
                aggregation, generalCount);
        SectionQuadCensus.notePresentedGeneration(sectionX, sectionY, sectionZ, generation);
        return true;
    }

    /** The per-layer ranges of a resident section (the store side table the cull stage uploads). */
    public synchronized LayerRange[] layerRanges(int sectionX, int sectionY, int sectionZ) {
        Resident resident = sections.get(sectionKey(sectionX, sectionY, sectionZ));
        if (resident == null) {
            return null;
        }
        return resident.layers.clone();
    }

    /**
     * Uploads one section's geometry, replacing any previous residency of the same section (the old
     * ranges go back timeline-deferred under {@code timelineValue}). Returns the new descriptor.
     *
     * @throws IllegalStateException when a region cannot fit the geometry - the previous residency
     *                               is left untouched in that case
     */
    public synchronized SectionDesc upload(int sectionX, int sectionY, int sectionZ,
                                           SectionGeometry geometry, long timelineValue) {
        int[] axisCounts = new int[LAYER_COUNT];
        int[] generalCounts = new int[LAYER_COUNT];
        for (int layer = 0; layer < LAYER_COUNT; layer++) {
            axisCounts[layer] = geometry.axisLayer(layer).size();
            generalCounts[layer] = geometry.generalLayer(layer).size();
        }
        geometryWriter.configure(geometry);
        legacyUploadIO.configure(geometryWriter, geometryWriter);
        try {
            return doUpload(sectionX, sectionY, sectionZ, 0, axisCounts, generalCounts,
                    geometry.mcEntityIds(), geometry.midTexCoords(),
                    geometry.midBlock(), null, legacyUploadIO, timelineValue);
        } finally {
            geometryWriter.clear();
            legacyUploadIO.clear();
        }
    }

    /**
     * The raw upload (S2-b-perf CPU-4): the same residency change as {@link #upload}, but the
     * geometry arrives as the mesher's backing arrays ({@link SectionGeometryRaw}) and is
     * bulk-copied into the slab - axis words in one copy per layer, general quads as a
     * positions copy plus a meta copy each (the meta words are exactly the slab's bytes
     * 48..83). No per-quad objects are materialised. The carrier's arrays are borrowed:
     * everything the store keeps is copied out before this method returns - except the
     * three concatenated columns, which this method builds fresh and hands over to the
     * store's ownership (they are adopted, not cloned; see {@code doUpload}).
     *
     * @throws IllegalStateException when a region cannot fit the geometry - the previous residency
     *                               is left untouched in that case
     */
    public synchronized SectionDesc uploadRaw(int sectionX, int sectionY, int sectionZ,
                                              SectionGeometryRaw raw, long timelineValue) {
        // The light column writes as six bulk runs out of the carrier's per-layer
        // arrays (earlyS7): no concatenated column is materialised on this path.
        // A carrier holding no column writes nothing, exactly as the empty
        // concatenated column's zero-length loop did.
        rawWriter.configure(raw);
        legacyUploadIO.configure(rawWriter, raw.precomputedClusterBounds(), rawWriter);
        try {
            // columnsAdopted=true: the three concatenated columns above were
            // built fresh for this call and are adopted, not cloned (#1822 next41).
            return doUpload(sectionX, sectionY, sectionZ, raw.sectionFlags(), raw.axisCounts(),
                    raw.generalCounts(), raw.concatenatedAux(), raw.midTexCoords(),
                    raw.midBlockColumn(), raw.preparedFaceCounts(), legacyUploadIO,
                    timelineValue, true);
        } finally {
            rawWriter.clear();
            legacyUploadIO.clear();
        }
    }

    /** {@link #uploadCapped} outcome: the section was uploaded. */
    public static final int UPLOAD_OK = 0;
    /** {@link #uploadCapped} outcome: refused at the resident-section cap. */
    public static final int UPLOAD_REFUSED_CAP = 1;
    /** {@link #uploadCapped} outcome: refused because no region could fit the geometry. */
    public static final int UPLOAD_REFUSED_FIT = 2;

    /**
     * The frontend's upload as ONE atomic store operation (issue #446): the cap
     * check ({@code sectionCount} + {@code contains}) and the upload itself run
     * under this store's single monitor, instead of the frontend re-acquiring
     * the store three times per upload from inside its own synchronized method
     * (the double-lock form). Outcomes are reported as the {@code UPLOAD_*}
     * codes so the caller keeps its refusal accounting without a second lock;
     * the upload's own contract is unchanged - a cannot-fit upload leaves the
     * previous residency untouched.
     */
    public synchronized int uploadCapped(int sectionX, int sectionY, int sectionZ,
                                         SectionGeometry geometry, long timelineValue,
                                         int maxSections) {
        if (sections.size() >= maxSections
                && !sections.containsKey(sectionKey(sectionX, sectionY, sectionZ))) {
            return UPLOAD_REFUSED_CAP;
        }
        try {
            upload(sectionX, sectionY, sectionZ, geometry, timelineValue);
            return UPLOAD_OK;
        } catch (IllegalStateException cannotFit) {
            return UPLOAD_REFUSED_FIT;
        }
    }

    /** The raw-array counterpart of {@link #uploadCapped}. */
    public synchronized int uploadRawCapped(int sectionX, int sectionY, int sectionZ,
                                            SectionGeometryRaw raw, long timelineValue,
                                            int maxSections) {
        if (sections.size() >= maxSections
                && !sections.containsKey(sectionKey(sectionX, sectionY, sectionZ))) {
            return UPLOAD_REFUSED_CAP;
        }
        try {
            uploadRaw(sectionX, sectionY, sectionZ, raw, timelineValue);
            return UPLOAD_OK;
        } catch (IllegalStateException cannotFit) {
            return UPLOAD_REFUSED_FIT;
        }
    }

    /**
     * The staged upload (final-form Step 5): the same residency change as
     * {@link #uploadRaw}, but the payload already sits in a worker-filled
     * {@link StagingChunk}; the store allocates the same slab ranges and records
     * the column runs as buffer-to-buffer copies into them. No CPU copy of the
     * payload happens on this thread. The chunk's retirement is the caller's
     * business (the frontend retires it under {@code timelineValue}).
     * <p>
     * Requires every slab space to be a {@link DeviceLocalSlabSpace} (the staged
     * path exists to feed device-local slabs; zero-copy UMA slabs already write
     * their final memory directly) and the payload to carry worker-prepared face
     * counts - the face-bucketing fallback permutes slab bytes, which a chunk
     * cannot do after the fact, so it is refused up front rather than mid-upload.
     * <p>
     * The descriptor's three retained columns are adopted by the resident rather
     * than cloned: the production producer ({@code ZeroCopyStaging}) builds them
     * fresh per descriptor and the frontend consumes the descriptor once, so no
     * other reference observes the resident's arrays. A caller constructing a
     * descriptor itself transfers the columns' ownership on a successful upload.
     *
     * @throws IllegalStateException when the spaces are not device-local, the face
     *                               counts are missing, or a region cannot fit the
     *                               geometry - the previous residency is left
     *                               untouched in every case
     */
    public synchronized SectionDesc uploadStaged(int sectionX, int sectionY, int sectionZ,
                                                 StagedSectionUpload staged, long timelineValue) {
        if (!(axisSpace instanceof DeviceLocalSlabSpace)
                || !(generalSpace instanceof DeviceLocalSlabSpace)
                || !(auxSpace instanceof DeviceLocalSlabSpace)) {
            throw new IllegalStateException("staged uploads require device-local slab spaces");
        }
        if (staged.faceCounts() == null || staged.faceCounts().length < LAYER_COUNT * 4) {
            throw new IllegalStateException(
                    "staged upload without worker-prepared face counts for section "
                            + sectionX + "," + sectionY + "," + sectionZ);
        }
        DeviceLocalSlabSpace axisDevice = (DeviceLocalSlabSpace) axisSpace;
        DeviceLocalSlabSpace generalDevice = (DeviceLocalSlabSpace) generalSpace;
        DeviceLocalSlabSpace auxDevice = (DeviceLocalSlabSpace) auxSpace;
        stagedUploadIO.configure(axisDevice.context(), staged, axisDevice, generalDevice, auxDevice);
        try {
            // columnsAdopted=true: the staged descriptor's three columns are built
            // fresh per section in production and the descriptor is consumed once,
            // so the resident adopts them, not cloned.
            return doUpload(sectionX, sectionY, sectionZ, staged.sectionFlags(),
                    staged.axisCounts(), staged.generalCounts(),
                    staged.mcEntityIds(), staged.midTexCoords(), staged.midBlock(),
                    staged.faceCounts(), stagedUploadIO, timelineValue, true);
        } finally {
            stagedUploadIO.clear();
        }
    }

    /** The staged counterpart of {@link #uploadCapped}. */
    public synchronized int uploadStagedCapped(int sectionX, int sectionY, int sectionZ,
                                               StagedSectionUpload staged, long timelineValue,
                                               int maxSections) {
        if (sections.size() >= maxSections
                && !sections.containsKey(sectionKey(sectionX, sectionY, sectionZ))) {
            return UPLOAD_REFUSED_CAP;
        }
        try {
            uploadStaged(sectionX, sectionY, sectionZ, staged, timelineValue);
            return UPLOAD_OK;
        } catch (IllegalStateException cannotFit) {
            return UPLOAD_REFUSED_FIT;
        }
    }

    /** How one upload writes its quads into the slab segments, per layer. */
    private interface LayerWriter {
        void writeAxis(MemorySegment segment, int layer, int quadCursor, int count);

        void writeGeneral(MemorySegment segment, int layer, int quadCursor, int count);

        /**
         * The upload's translucent ordering data (BH-02 centroids plus the W2 coplanar
         * flag), reduced from the upload's own CPU-side arrays - never read back out of
         * the slab, whose write-combining host memory makes reads uncached round trips.
         */
        TranslucentMeta translucentMeta();
    }

    /** How one upload writes its per-corner light column into the light segment. */
    private interface LightWriter {
        void writeLight(MemorySegment segment);
    }

    /**
     * Reusable object-path writer: configured with one upload's geometry before
     * {@link #doUpload} and cleared afterwards so the store never retains the carrier.
     */
    private final class GeometryUploadWriter implements LayerWriter, LightWriter {
        private SectionGeometry geometry;
        private int[] cornerLight;

        void configure(SectionGeometry geometry) {
            this.geometry = geometry;
            this.cornerLight = geometry.cornerLight();
        }

        void clear() {
            this.geometry = null;
            this.cornerLight = null;
        }

        @Override
        public void writeLight(MemorySegment segment) {
            if (cornerLight.length > 0) {
                MemorySegment.copy(cornerLight, 0, segment, ValueLayout.JAVA_INT,
                        0L, cornerLight.length);
            }
        }

        @Override
        public void writeAxis(MemorySegment segment, int layer, int quadCursor, int count) {
            List<PackedAxisQuad> axis = geometry.axisLayer(layer);
            for (int i = 0; i < count; i++) {
                axis.get(i).writeTo(segment, (long) (quadCursor + i) * PackedAxisQuad.BYTE_SIZE);
            }
        }

        @Override
        public void writeGeneral(MemorySegment segment, int layer, int quadCursor, int count) {
            List<GeneralQuad> general = geometry.generalLayer(layer);
            for (int i = 0; i < count; i++) {
                general.get(i).writeTo(segment, (long) (quadCursor + i) * GeneralQuad.BYTE_SIZE);
            }
        }

        @Override
        public TranslucentMeta translucentMeta() {
            return TerrainSectionStore.translucentMeta(
                    geometry.axisLayer(LAYER_TRANSLUCENT),
                    geometry.generalLayer(LAYER_TRANSLUCENT));
        }
    }

    /**
     * Reusable raw-path writer: configured with one upload's carrier before
     * {@link #doUpload} and cleared afterwards so the store releases the borrowed arrays.
     */
    private final class RawUploadWriter implements LayerWriter, LightWriter {
        private SectionGeometryRaw raw;

        void configure(SectionGeometryRaw raw) {
            this.raw = raw;
        }

        void clear() {
            this.raw = null;
        }

        @Override
        public void writeLight(MemorySegment segment) {
            if (!raw.hasCornerLight()) {
                return;
            }
            int cursor = 0;
            for (int layer = 0; layer < LAYER_COUNT; layer++) {
                int words = raw.axisCounts()[layer] * 2;
                if (words > 0) {
                    MemorySegment.copy(raw.axisLight()[layer], 0, segment,
                            ValueLayout.JAVA_INT, (long) cursor * 4L, words);
                    cursor += words;
                }
            }
            for (int layer = 0; layer < LAYER_COUNT; layer++) {
                int words = raw.generalCounts()[layer] * 2;
                if (words > 0) {
                    MemorySegment.copy(raw.generalLight()[layer], 0, segment,
                            ValueLayout.JAVA_INT, (long) cursor * 4L, words);
                    cursor += words;
                }
            }
        }

        @Override
        public void writeAxis(MemorySegment segment, int layer, int quadCursor, int count) {
            if (count == 0) {
                return;
            }
            MemorySegment.copy(raw.axisWords()[layer], 0, segment, ValueLayout.JAVA_INT,
                    (long) quadCursor * PackedAxisQuad.BYTE_SIZE, count * 4);
        }

        @Override
        public void writeGeneral(MemorySegment segment, int layer, int quadCursor, int count) {
            if (count == 0) {
                return;
            }
            if (raw.generalWords() != null) {
                MemorySegment.copy(raw.generalWords()[layer], 0, segment, ValueLayout.JAVA_INT,
                        (long) quadCursor * GeneralQuad.BYTE_SIZE, count * GeneralQuad.WORD_COUNT);
                return;
            }
            float[] positions = raw.generalPositions()[layer];
            int[] meta = raw.generalMeta()[layer];
            for (int i = 0; i < count; i++) {
                long offset = (long) (quadCursor + i) * GeneralQuad.BYTE_SIZE;
                MemorySegment.copy(positions, i * 12, segment, ValueLayout.JAVA_FLOAT,
                        offset, 12);
                MemorySegment.copy(meta, i * 9, segment, ValueLayout.JAVA_INT,
                        offset + 48L, 9);
            }
        }

        @Override
        public TranslucentMeta translucentMeta() {
            if (raw.preparedTranslucent() != null) {
                return raw.preparedTranslucent();
            }
            return TerrainSectionStore.translucentMeta(
                    raw.axisWords()[LAYER_TRANSLUCENT],
                    raw.axisCounts()[LAYER_TRANSLUCENT],
                    raw.generalPositions()[LAYER_TRANSLUCENT],
                    raw.generalCounts()[LAYER_TRANSLUCENT]);
        }
    }

    /**
     * The write seats of one upload, abstracted so {@link #doUpload}'s residency
     * bookkeeping (allocation, refusal, descriptor, slot table, deferred release)
     * is shared verbatim by the two byte paths:
     * <ul>
     *   <li>the legacy path ({@link LegacyUploadIO}): the producer's arrays are
     *   copied into the slab spaces' segments and published by
     *   {@code flushRange};</li>
     *   <li>the staged path ({@link StagedUploadIO}, final-form Step 5): the bytes
     *   already sit in a {@link StagingChunk} the worker filled, so the write seats
     *   are no-ops and each flush seat instead records one {@code vkCmdCopyBuffer}
     *   run per column out of the chunk - the render thread copies nothing.</li>
     * </ul>
     * Flush seats keep the legacy path's exact call points (general after the layer
     * writes, axis and light after the face-bucketing decision), so a staged copy is
     * recorded only once the upload can no longer need the slab bytes permuted: the
     * staged path always arrives with worker-prepared face counts, and its bucketing
     * seats are {@code null} so the fallback can never run against a chunk.
     */
    private interface UploadIO {
        /** Acquires the geometry write targets (legacy: the axis/general slab segments). */
        void beginGeometry(long axisOffset, long axisBytes, long generalOffset, long generalBytes);

        void writeAxis(int layer, int quadCursor, int count);

        void writeGeneral(int layer, int quadCursor, int count);

        void flushGeneral(long offset, long bytes);

        /** The upload's translucent ordering data, reduced from its own CPU-side data (never the slab). */
        TranslucentMeta translucentMeta();

        /** The segment the watched-section census reads axis words back from; null when no axis column. */
        MemorySegment axisReadbackSegment();

        /** Wave 16: worker-precomputed cluster bounds, or null to fall back to scanning axisReadbackSegment(). */
        default int[] precomputedClusterBounds() {
            return null;
        }

        /** Wave 16 staged form: bounds in the staging chunk, or null for the array/fallback routes. */
        default MemorySegment precomputedClusterBoundsSegment() {
            return null;
        }

        /** Acquires the light write target (legacy: the aux space's light segment). */
        void beginLight(long lightOffset, long lightBytes);

        void writeLight();

        /** The segment the face-bucketing fallback permutes; null when this upload cannot bucket. */
        MemorySegment bucketAxisSegment();

        /** The light segment the face-bucketing fallback keeps in lockstep; may be null. */
        MemorySegment bucketLightSegment();

        void flushAxis(long offset, long bytes);

        void flushLight(long offset, long bytes);

        /** Writes the retained auxiliary column into its slab range and publishes it. */
        void writeAuxColumn(short[] ids, long auxOffset, long auxAllocBytes);

        /** Writes the retained mid-texcoord column into its slab range and publishes it. */
        void writeMidColumn(float[] values, long midOffset, long midBytes);

        /** Writes the retained mid-block column into its slab range and publishes it. */
        void writeMidBlockColumn(int[] values, long midBlockOffset, long midBlockBytes);
    }

    /** The legacy byte path: segment writes through the slab spaces, as before Step 5. */
    private final class LegacyUploadIO implements UploadIO {
        private LightWriter lightWriter;
        private LayerWriter writer;
        private int[] precomputedClusterBounds;
        private MemorySegment axisSegment;
        private MemorySegment generalSegment;
        private MemorySegment lightSegment;

        void configure(LightWriter lightWriter, LayerWriter writer) {
            configure(lightWriter, null, writer);
        }

        void configure(LightWriter lightWriter, int[] precomputedClusterBounds, LayerWriter writer) {
            this.lightWriter = lightWriter;
            this.writer = writer;
            this.precomputedClusterBounds = precomputedClusterBounds;
            this.axisSegment = null;
            this.generalSegment = null;
            this.lightSegment = null;
        }

        void clear() {
            this.lightWriter = null;
            this.writer = null;
            this.precomputedClusterBounds = null;
            this.axisSegment = null;
            this.generalSegment = null;
            this.lightSegment = null;
        }

        @Override
        public void beginGeometry(long axisOffset, long axisBytes, long generalOffset, long generalBytes) {
            axisSegment = axisBytes == 0L ? null : axisSpace.segment(axisOffset, axisBytes);
            generalSegment = generalBytes == 0L ? null : generalSpace.segment(generalOffset, generalBytes);
        }

        @Override
        public void writeAxis(int layer, int quadCursor, int count) {
            writer.writeAxis(axisSegment, layer, quadCursor, count);
        }

        @Override
        public void writeGeneral(int layer, int quadCursor, int count) {
            writer.writeGeneral(generalSegment, layer, quadCursor, count);
        }

        @Override
        public void flushGeneral(long offset, long bytes) {
            if (bytes > 0L) {
                generalSpace.flushRange(offset, bytes);
            }
        }

        @Override
        public TranslucentMeta translucentMeta() {
            return writer.translucentMeta();
        }

        @Override
        public MemorySegment axisReadbackSegment() {
            return axisSegment;
        }

        @Override
        public int[] precomputedClusterBounds() {
            return precomputedClusterBounds;
        }

        @Override
        public void beginLight(long lightOffset, long lightBytes) {
            lightSegment = lightBytes == 0L ? null : auxSpace.segment(lightOffset, lightBytes);
        }

        @Override
        public void writeLight() {
            lightWriter.writeLight(lightSegment);
        }

        @Override
        public MemorySegment bucketAxisSegment() {
            return axisSegment;
        }

        @Override
        public MemorySegment bucketLightSegment() {
            return lightSegment;
        }

        @Override
        public void flushAxis(long offset, long bytes) {
            axisSpace.flushRange(offset, bytes);
        }

        @Override
        public void flushLight(long offset, long bytes) {
            auxSpace.flushRange(offset, bytes);
        }

        @Override
        public void writeAuxColumn(short[] ids, long auxOffset, long auxAllocBytes) {
            MemorySegment auxSegment = auxSpace.segment(auxOffset, auxAllocBytes);
            copyAuxColumn(auxSegment, ids, auxAllocBytes);
            auxSpace.flushRange(auxOffset, auxAllocBytes);
        }

        @Override
        public void writeMidColumn(float[] values, long midOffset, long midBytes) {
            MemorySegment midSegment = auxSpace.segment(midOffset, midBytes);
            MemorySegment.copy(values, 0, midSegment, ValueLayout.JAVA_FLOAT, 0L, values.length);
            auxSpace.flushRange(midOffset, midBytes);
        }

        @Override
        public void writeMidBlockColumn(int[] values, long midBlockOffset, long midBlockBytes) {
            MemorySegment midBlockSegment = auxSpace.segment(midBlockOffset, midBlockBytes);
            MemorySegment.copy(values, 0, midBlockSegment, ValueLayout.JAVA_INT, 0L, values.length);
            auxSpace.flushRange(midBlockOffset, midBlockBytes);
        }
    }

    /**
     * The staged byte path (final-form Step 5): the worker already wrote the slab
     * payload into a {@link StagingChunk}; the write seats are no-ops and the flush
     * seats record each column as one buffer-to-buffer copy in the frame's upload
     * batch when its runs are contiguous (per-run copies otherwise). The copies
     * land in the same slab ranges {@link #doUpload} allocated,
     * in the same per-destination order the segment writes would have produced
     * (contract UO-1), and the chunk is retired by the frontend under the frame's
     * submit sequence once this upload returns (contract UO-2).
     */
    private final class StagedUploadIO implements UploadIO {
        private VulkanContext context;
        private StagedSectionUpload staged;
        private DeviceLocalSlabSpace axisDeviceSpace;
        private DeviceLocalSlabSpace generalDeviceSpace;
        private DeviceLocalSlabSpace auxDeviceSpace;
        private long axisOffset;
        private long generalOffset;
        private long lightOffset;

        void configure(VulkanContext context, StagedSectionUpload staged,
                       DeviceLocalSlabSpace axisDeviceSpace, DeviceLocalSlabSpace generalDeviceSpace,
                       DeviceLocalSlabSpace auxDeviceSpace) {
            this.context = context;
            this.staged = staged;
            this.axisDeviceSpace = axisDeviceSpace;
            this.generalDeviceSpace = generalDeviceSpace;
            this.auxDeviceSpace = auxDeviceSpace;
            this.axisOffset = 0L;
            this.generalOffset = 0L;
            this.lightOffset = 0L;
        }

        void clear() {
            this.context = null;
            this.staged = null;
            this.axisDeviceSpace = null;
            this.generalDeviceSpace = null;
            this.auxDeviceSpace = null;
            this.axisOffset = 0L;
            this.generalOffset = 0L;
            this.lightOffset = 0L;
        }

        @Override
        public void beginGeometry(long axisOffset, long axisBytes, long generalOffset, long generalBytes) {
            this.axisOffset = axisOffset;
            this.generalOffset = generalOffset;
        }

        @Override
        public void writeAxis(int layer, int quadCursor, int count) {
            // The bytes are already in the chunk; the copy is recorded at flushAxis.
        }

        @Override
        public void writeGeneral(int layer, int quadCursor, int count) {
            // The bytes are already in the chunk; the copy is recorded at flushGeneral.
        }

        @Override
        public void flushGeneral(long offset, long bytes) {
            long merged = contiguousStagedColumnBytes(staged.generalRunOffsets(),
                    staged.generalCounts(), null, GeneralQuad.BYTE_SIZE, bytes);
            if (merged > 0L) {
                context.uploadFromBuffer(generalDeviceSpace.deviceBuffer(), generalOffset,
                        staged.chunk().bufferHandle(), staged.generalRunOffset(0), merged, 0);
                return;
            }
            if (merged == 0L) {
                return;
            }
            int cursor = 0;
            for (int layer = 0; layer < LAYER_COUNT; layer++) {
                int count = staged.generalCounts()[layer];
                if (count > 0) {
                    context.uploadFromBuffer(generalDeviceSpace.deviceBuffer(),
                            generalOffset + (long) cursor * GeneralQuad.BYTE_SIZE,
                            staged.chunk().bufferHandle(), staged.generalRunOffset(layer),
                            (long) count * GeneralQuad.BYTE_SIZE, 0);
                }
                cursor += count;
            }
        }

        @Override
        public TranslucentMeta translucentMeta() {
            return staged.translucentMeta();
        }

        @Override
        public MemorySegment axisReadbackSegment() {
            return staged.axisReadbackSegment();
        }

        @Override
        public MemorySegment precomputedClusterBoundsSegment() {
            return staged.precomputedClusterBoundsSegment();
        }

        @Override
        public void beginLight(long lightOffset, long lightBytes) {
            this.lightOffset = lightOffset;
        }

        @Override
        public void writeLight() {
            // The bytes are already in the chunk; the copies are recorded at flushLight.
        }

        @Override
        public MemorySegment bucketAxisSegment() {
            return null;
        }

        @Override
        public MemorySegment bucketLightSegment() {
            return null;
        }

        @Override
        public void flushAxis(long offset, long bytes) {
            long merged = contiguousStagedColumnBytes(staged.axisRunOffsets(),
                    staged.axisCounts(), null, PackedAxisQuad.BYTE_SIZE, bytes);
            if (merged > 0L) {
                context.uploadFromBuffer(axisDeviceSpace.deviceBuffer(), axisOffset,
                        staged.chunk().bufferHandle(), staged.axisRunOffset(0), merged, 0);
                return;
            }
            if (merged == 0L) {
                return;
            }
            int cursor = 0;
            for (int layer = 0; layer < LAYER_COUNT; layer++) {
                int count = staged.axisCounts()[layer];
                if (count > 0) {
                    context.uploadFromBuffer(axisDeviceSpace.deviceBuffer(),
                            axisOffset + (long) cursor * PackedAxisQuad.BYTE_SIZE,
                            staged.chunk().bufferHandle(), staged.axisRunOffset(layer),
                            (long) count * PackedAxisQuad.BYTE_SIZE, 0);
                }
                cursor += count;
            }
        }

        @Override
        public void flushLight(long offset, long bytes) {
            long merged = contiguousStagedColumnBytes(staged.lightRunOffsets(),
                    staged.axisCounts(), staged.generalCounts(), LIGHT_BYTES_PER_QUAD, bytes);
            if (merged > 0L) {
                context.uploadFromBuffer(auxDeviceSpace.deviceBuffer(), lightOffset,
                        staged.chunk().bufferHandle(), staged.lightRunOffset(0), merged, 0);
                return;
            }
            if (merged == 0L) {
                return;
            }
            int cursor = 0;
            for (int run = 0; run < LAYER_COUNT * 2; run++) {
                int count = run < LAYER_COUNT
                        ? staged.axisCounts()[run]
                        : staged.generalCounts()[run - LAYER_COUNT];
                if (count > 0) {
                    context.uploadFromBuffer(auxDeviceSpace.deviceBuffer(),
                            lightOffset + (long) cursor * LIGHT_BYTES_PER_QUAD,
                            staged.chunk().bufferHandle(), staged.lightRunOffset(run),
                            (long) count * LIGHT_BYTES_PER_QUAD, 0);
                }
                cursor += count;
            }
        }

        @Override
        public void writeAuxColumn(short[] ids, long auxOffset, long auxAllocBytes) {
            context.uploadFromBuffer(auxDeviceSpace.deviceBuffer(), auxOffset,
                    staged.chunk().bufferHandle(), staged.auxRunOffset(),
                    staged.auxRunPaddedLength(), 0);
        }

        @Override
        public void writeMidColumn(float[] values, long midOffset, long midBytes) {
            context.uploadFromBuffer(auxDeviceSpace.deviceBuffer(), midOffset,
                    staged.chunk().bufferHandle(), staged.midRunOffset(), midBytes, 0);
        }

        @Override
        public void writeMidBlockColumn(int[] values, long midBlockOffset, long midBlockBytes) {
            context.uploadFromBuffer(auxDeviceSpace.deviceBuffer(), midBlockOffset,
                    staged.chunk().bufferHandle(), staged.midBlockRunOffset(), midBlockBytes, 0);
        }
    }

    private SectionDesc doUpload(int sectionX, int sectionY, int sectionZ, int sectionFlags,
                                 int[] axisCounts, int[] generalCounts, short[] mcEntityIds,
                                 float[] midTexCoords, int[] midBlock, int[] preparedFaceCounts,
                                 UploadIO io, long timelineValue) {
        return doUpload(sectionX, sectionY, sectionZ, sectionFlags, axisCounts, generalCounts,
                mcEntityIds, midTexCoords, midBlock, preparedFaceCounts, io, timelineValue, false);
    }

    /**
     * The merged copy length for one staged column, or -1 to keep the per-run
     * copies. The producer lays a column's runs back-to-back in the chunk (axis
     * 16 B, general 84 B, light 8 B per quad, so no inter-run padding) and the
     * slab destination cursor walks the same runs in the same order, so one copy
     * from the first run's offset covers exactly the bytes the per-run copies
     * moved. The merge is taken only when the recorded offsets prove that
     * adjacency at runtime - every run, zero-count runs included, sitting at the
     * running cursor, and the run lengths summing to the column's allocated
     * {@code expectedBytes} - so no producer layout is assumed: a padded,
     * reordered or inconsistent layout falls back to the per-run copies
     * unchanged. Returns 0 for an empty column. {@code secondCounts} is the
     * light column's general-layer half (its runs follow the axis layers);
     * null for the single-kind columns.
     */
    static long contiguousStagedColumnBytes(long[] runOffsets, int[] firstCounts,
                                            int[] secondCounts, long bytesPerQuad,
                                            long expectedBytes) {
        int runs = firstCounts.length + (secondCounts == null ? 0 : secondCounts.length);
        if (runOffsets.length != runs || bytesPerQuad <= 0L || expectedBytes < 0L) {
            return -1L;
        }
        long cursor = runs == 0 ? 0L : runOffsets[0];
        long total = 0L;
        for (int run = 0; run < runs; run++) {
            int count = run < firstCounts.length
                    ? firstCounts[run] : secondCounts[run - firstCounts.length];
            if (count < 0 || runOffsets[run] != cursor) {
                return -1L;
            }
            long runBytes = (long) count * bytesPerQuad;
            cursor += runBytes;
            total += runBytes;
        }
        return total == expectedBytes ? total : -1L;
    }

    /**
     * @param columnsAdopted true only when the three column arrays were built fresh for this
     *                       one upload and no other reference to them exists: the raw path
     *                       ({@code uploadRaw}'s concatenations are created inside that call
     *                       from the carrier's per-layer arrays and never escape it) and the
     *                       staged path ({@code ZeroCopyStaging} builds each descriptor's
     *                       columns fresh and the descriptor is consumed once), so the
     *                       resident may take ownership of them instead of cloning. Every
     *                       other caller hands in arrays it owns and keeps reading, and must
     *                       pass false.
     */
    private SectionDesc doUpload(int sectionX, int sectionY, int sectionZ, int sectionFlags,
                                 int[] axisCounts, int[] generalCounts, short[] mcEntityIds,
                                 float[] midTexCoords, int[] midBlock, int[] preparedFaceCounts,
                                 UploadIO io, long timelineValue, boolean columnsAdopted) {
        long key = sectionKey(sectionX, sectionY, sectionZ);
        if (LOGICAL_REGIONS && !sections.containsKey(key)
                && !regionSlots.canAccommodate(sectionX, sectionY, sectionZ)) {
            // PR-4: the region span is capped at the descriptor table's capacity; a
            // section that cannot be seated is refused before any slab range is
            // taken, under the same cannot-fit contract as a full slab region (the
            // previous residency - here, absence - is left untouched).
            throw new IllegalStateException("terrain region slot span exhausted for section ("
                    + sectionX + ", " + sectionY + ", " + sectionZ + "): "
                    + RegionSlotAllocator.MAX_BLOCKS + " blocks of "
                    + RegionSlotAllocator.BLOCK_SLOTS + " slots are all live");
        }
        int axisCount = axisCounts[0] + axisCounts[1] + axisCounts[2];
        int generalCount = generalCounts[0] + generalCounts[1] + generalCounts[2];
        int quadTotal = axisCount + generalCount;
        long axisBytes = axisCount * PackedAxisQuad.BYTE_SIZE;
        long generalBytes = generalCount * GeneralQuad.BYTE_SIZE;
        boolean wantsAux = requirements.needsAuxiliaryColumn() && mcEntityIds.length == quadTotal
                && quadTotal > 0;
        long auxBytes = wantsAux ? quadTotal * 2L : 0L;
        long auxAllocBytes = auxAllocBytes(auxBytes);
        long lightBytes = (long) quadTotal * LIGHT_BYTES_PER_QUAD;
        boolean wantsMid = requirements.needsMidTexCoordColumn()
                && midTexCoords.length == quadTotal * 2
                && quadTotal > 0;
        long midBytes = wantsMid ? (long) quadTotal * MID_BYTES_PER_QUAD : 0L;
        boolean wantsMidBlock = requirements.needsMidBlockColumn()
                && midBlock.length == quadTotal * 4
                && quadTotal > 0;
        long midBlockBytes = wantsMidBlock ? (long) quadTotal * MID_BLOCK_BYTES_PER_QUAD : 0L;

        long axisOffset;
        long generalOffset;
        long auxOffset;
        long lightOffset;
        long midOffset;
        long midBlockOffset;
        FramePassTimings.begin("stSlabAlloc");
        try {
            axisOffset = axisBytes == 0L ? 0L : axisRegion.allocate(axisBytes, axisAlignment);
            generalOffset = generalBytes == 0L ? 0L : generalRegion.allocate(generalBytes, GENERAL_ALIGNMENT);
            auxOffset = auxBytes == 0L ? -1L : auxRegion.allocate(auxAllocBytes, AUX_ALIGNMENT);
            lightOffset = lightBytes == 0L ? 0L : auxRegion.allocate(lightBytes, LIGHT_ALIGNMENT);
            midOffset = midBytes == 0L ? -1L : auxRegion.allocate(midBytes, MID_ALIGNMENT);
            midBlockOffset = midBlockBytes == 0L ? -1L
                    : auxRegion.allocate(midBlockBytes, MID_BLOCK_ALIGNMENT);
        } finally {
            FramePassTimings.end("stSlabAlloc");
        }
        if ((axisBytes > 0L && axisOffset < 0L) || (generalBytes > 0L && generalOffset < 0L)
                || (auxBytes > 0L && auxOffset < 0L) || (lightBytes > 0L && lightOffset < 0L)
                || (midBytes > 0L && midOffset < 0L)
                || (midBlockBytes > 0L && midBlockOffset < 0L)) {
            // The refusal split by region (D11-a instrument): which slab actually turned
            // the upload away - the aggregate frontend count cannot tell a general-slab
            // exhaustion (the D10 regime) from an axis or auxiliary one.
            if (axisBytes > 0L && axisOffset < 0L) {
                refusedAxis++;
            }
            if (generalBytes > 0L && generalOffset < 0L) {
                refusedGeneral++;
            }
            if (auxBytes > 0L && auxOffset < 0L) {
                refusedAux++;
            }
            if (lightBytes > 0L && lightOffset < 0L) {
                refusedAux++;
            }
            if (midBytes > 0L && midOffset < 0L) {
                refusedAux++;
            }
            if (midBlockBytes > 0L && midBlockOffset < 0L) {
                refusedAux++;
            }
            // The ranges that did allocate were never written or published -
            // the refusal is decided before any slab write, descriptor or
            // copy names them - so they return at once instead of parking
            // timeline-deferred. Parking them let every refused retry park
            // another copy until collection passed, consuming the free space
            // whose absence refused the upload (the amplification half of
            // the 2026-12-21 pack-mode resident collapse; LodTileStore
            // already freed its partial allocation immediately).
            if (axisBytes > 0L && axisOffset >= 0L) {
                axisRegion.releaseImmediate(axisOffset, axisBytes);
            }
            if (generalBytes > 0L && generalOffset >= 0L) {
                generalRegion.releaseImmediate(generalOffset, generalBytes);
            }
            if (auxBytes > 0L && auxOffset >= 0L) {
                auxRegion.releaseImmediate(auxOffset, auxAllocBytes);
            }
            if (lightBytes > 0L && lightOffset >= 0L) {
                auxRegion.releaseImmediate(lightOffset, lightBytes);
            }
            if (midBytes > 0L && midOffset >= 0L) {
                auxRegion.releaseImmediate(midOffset, midBytes);
            }
            if (midBlockBytes > 0L && midBlockOffset >= 0L) {
                auxRegion.releaseImmediate(midBlockOffset, midBlockBytes);
            }
            throw new IllegalStateException("terrain slab cannot fit section (" + sectionX + ", "
                    + sectionY + ", " + sectionZ + "): axis " + axisBytes + " B, general "
                    + generalBytes + " B, aux " + auxBytes + " B, light " + lightBytes
                    + " B, mid " + midBytes + " B, midBlock " + midBlockBytes + " B");
        }

        Resident resident = new Resident(key);
        resident.axisBytes = axisBytes;
        resident.generalBytes = generalBytes;
        resident.auxBytes = auxAllocBytes;
        resident.lightBytes = lightBytes;
        resident.midBytes = midBytes;
        resident.midBlockBytes = midBlockBytes;
        // The aux columns are cloned on retention: bucketAxisQuadsByFace permutes
        // the resident's arrays in place (in lockstep with the slab's axis words)
        // further down this method, and the upload's callers own the arrays they
        // hand in - the raw-upload parity contract derives a second upload from
        // the same geometry after this call and reads the unpermuted column.
        // Final-form Step 1's clone removal was tried at integration and reverted
        // on exactly this evidence: ownership of the handed arrays does not
        // transfer, they are the upload's working storage. An empty column has
        // nothing to permute or own, so it is retained as the shared empty array.
        // The exceptions are the paths that pass columnsAdopted. The raw path's
        // three columns are concatenations built fresh inside uploadRaw for this
        // call alone - the parity contract re-reads the geometry's and the
        // carrier's own arrays, never these concatenations, and a repeat
        // uploadRaw of the same carrier builds new ones - so the resident adopts
        // them (#1822 next41). The staged path's columns are built fresh per
        // descriptor by ZeroCopyStaging and consumed once by the frontend; the
        // staged entry point requires worker-prepared face counts, so the
        // in-place permutation is skipped on that path and the adopted arrays
        // stay exactly as staged. In both cases the resident observes arrays no
        // other code can mutate, exactly as it did on the clone.
        resident.mcEntityIds = mcEntityIds == null ? null
                : mcEntityIds.length == 0 ? EmptyColumns.SHORTS
                : columnsAdopted ? mcEntityIds : mcEntityIds.clone();
        resident.midTexCoords = midTexCoords == null ? null
                : midTexCoords.length == 0 ? EmptyColumns.FLOATS
                : columnsAdopted ? midTexCoords : midTexCoords.clone();
        resident.midBlock = midBlock == null ? null
                : midBlock.length == 0 ? EmptyColumns.INTS
                : columnsAdopted ? midBlock : midBlock.clone();

        io.beginGeometry(axisOffset, axisBytes, generalOffset, generalBytes);
        int axisCursor = 0;
        int generalCursor = 0;
        FramePassTimings.begin("stSlabWrite");
        try {
            for (int layer = 0; layer < LAYER_COUNT; layer++) {
                resident.layers[layer] = new LayerRange(axisCursor, axisCounts[layer],
                        generalCursor, generalCounts[layer]);
                io.writeAxis(layer, axisCursor, axisCounts[layer]);
                io.writeGeneral(layer, generalCursor, generalCounts[layer]);
                axisCursor += axisCounts[layer];
                generalCursor += generalCounts[layer];
            }
            io.flushGeneral(generalOffset, generalBytes);
        } finally {
            FramePassTimings.end("stSlabWrite");
        }
        // BH-02 + W2: reduce the upload's translucent layer to per-quad centroids and
        // the coplanar flag, from the upload's own CPU-side arrays. The previous form
        // read the just-written slab words back for one shared derivation; the words
        // are the inputs verbatim, so the values are unchanged, but on the frontend's
        // write-combining host slabs every read-back quad was an uncached round trip
        // (warmrise seat 2). The watched census below still reads the slab - it is an
        // instrument over watched sections only, not the per-upload path.
        TranslucentMeta translucentMeta = io.translucentMeta();
        resident.translucentCentroids = translucentMeta.centroids();
        resident.translucentCoplanar = translucentMeta.coplanar();
        // The census reads the upload's own just-written axis words: the slab segment on
        // the legacy path, the staging chunk on the staged path. The chunk is the bytes
        // the recorded copies will move, so the reading describes exactly what the draw
        // will sample - and it is never a slab read-back (contract TP-2).
        MemorySegment axisSegment = io.axisReadbackSegment();
        if (SectionQuadCensus.isWatched(sectionX, sectionY, sectionZ)) {
            // R-125 instrument 2: read the just-written axis slab back and aggregate it by
            // (cellU, cellV, texture). Reading the stored words - not the upload's inputs -
            // is the point: the census must describe the geometry the draw will sample,
            // whichever upload form (object or raw) wrote it.
            java.util.Map<Long, Integer> aggregation = new java.util.HashMap<>();
            java.util.Map<Long, Integer> shapeAggregation = new java.util.HashMap<>();
            if (axisSegment != null) {
                for (int i = 0; i < axisCount; i++) {
                    PackedAxisQuad quad = PackedAxisQuad.readFrom(axisSegment,
                            (long) i * PackedAxisQuad.BYTE_SIZE);
                    aggregation.merge(SectionQuadCensus.aggKey(
                            quad.textureIndex(), quad.cellU(), quad.cellV()), 1, Integer::sum);
                    shapeAggregation.merge(SectionQuadCensus.shapeKey(
                            quad.textureIndex(), quad.axis(), quad.negativeFacing(),
                            quad.minY(), quad.extentV()), 1, Integer::sum);
                }
            }
            SectionQuadCensus.noteSlab(sectionX, sectionY, sectionZ, aggregation, axisCount);
            SectionQuadCensus.noteSlabShape(sectionX, sectionY, sectionZ, shapeAggregation);
        }
        FramePassTimings.begin("stSlabWrite");
        int lightDataBase = 0;
        if (lightBytes > 0L) {
            io.beginLight(lightOffset, lightBytes);
            io.writeLight();
            lightDataBase = (int) (lightOffset / 4L);
        }
        // 6-direction face bucketing for SOLID & CUTOUT axis quads (coarse backface culling):
        // when the mesh worker already bucketed the arrays (preparedFaceCounts != null), skip
        // render-thread bucketing and WC slab readbacks completely.
        if (axisBytes > 0L) {
            boolean usedPreparedFaceBuckets = preparedFaceCounts != null && preparedFaceCounts.length >= 12;
            if (usedPreparedFaceBuckets) {
                System.arraycopy(preparedFaceCounts, 0, resident.axisFaceCounts, 0, 12);
            } else {
                MemorySegment bucketAxis = io.bucketAxisSegment();
                if (bucketAxis == null) {
                    // The staged path cannot permute slab bytes after the fact; its entry
                    // point already refused uploads without prepared counts, so this is
                    // unreachable defense, not a fallback.
                    throw new IllegalStateException(
                            "upload without prepared face counts cannot bucket on this path");
                }
                MemorySegment bucketLight = io.bucketLightSegment();
                for (int layer = 0; layer < LAYER_TRANSLUCENT; layer++) {
                    LayerRange lr = resident.layers[layer];
                    if (lr != null && lr.axisQuadCount() > 0) {
                        bucketAxisQuadsByFace(bucketAxis, bucketLight, lr.axisQuadOffset(),
                                lr.axisQuadCount(), layer, resident.axisFaceCounts,
                                resident.mcEntityIds, resident.midTexCoords, resident.midBlock);
                    }
                }
            }
            ClusterBoundsSink cbSink = this.clusterBoundsSink;
            if (cbSink != null && axisAlignment == ClusterBoundsPacker.CLUSTER_ALIGNMENT_BYTES) {
                // The publish count derives from this upload's own axis quad count,
                // never from a scratch array's capacity: a reused scratch is longer
                // than a small section's bounds and its tail is the previous
                // section's words.
                int clusterWords = ClusterBoundsPacker.clusterCount(axisCount);
                int[] precomputed = usedPreparedFaceBuckets ? io.precomputedClusterBounds() : null;
                MemorySegment precomputedSegment = usedPreparedFaceBuckets
                        ? io.precomputedClusterBoundsSegment() : null;
                if (precomputed != null && clusterWords > 0) {
                    cbSink.publishPrecomputed(axisOffset, precomputed,
                            Math.min(clusterWords, precomputed.length));
                } else if (precomputedSegment != null && clusterWords > 0) {
                    cbSink.publishPrecomputedSegment(axisOffset, precomputedSegment,
                            Math.min(clusterWords,
                                    (int) (precomputedSegment.byteSize() / Integer.BYTES)));
                } else {
                    MemorySegment cbSeg = io.axisReadbackSegment();
                    if (cbSeg != null) {
                        cbSink.publish(axisOffset, cbSeg, axisCount);
                    }
                }
            }
            io.flushAxis(axisOffset, axisBytes);
        }
        if (lightBytes > 0L) {
            io.flushLight(lightOffset, lightBytes);
        }
        int mcEntityBase = SectionDesc.NO_AUXILIARY;
        if (auxOffset >= 0L) {
            io.writeAuxColumn(resident.mcEntityIds, auxOffset, auxAllocBytes);
            mcEntityBase = (int) (auxOffset / 2L);
        }

        int midTexCoordBase = SectionDesc.NO_MID_TEXCOORD;
        if (midOffset >= 0L) {
            io.writeMidColumn(resident.midTexCoords, midOffset, midBytes);
            midTexCoordBase = (int) (midOffset / 8L);
        }
        int midBlockBase = SectionDesc.NO_MID_BLOCK;
        if (midBlockOffset >= 0L) {
            io.writeMidBlockColumn(resident.midBlock, midBlockOffset, midBlockBytes);
            midBlockBase = (int) (midBlockOffset / 4L);
        }
        FramePassTimings.end("stSlabWrite");
        resident.desc = new SectionDesc(sectionX, sectionY, sectionZ, sectionFlags,
                axisOffset, generalOffset, axisCount, generalCount, lightDataBase, mcEntityBase,
                midTexCoordBase, midBlockBase);

        generation++;
        recordSectionChange(sectionX, sectionY, sectionZ);
        if (SectionQuadCensus.isWatched(sectionX, sectionY, sectionZ)) {
            // R-125 sampling instrument Part C: the store generation this residency was
            // established under, so the census can print it against the generation the
            // presented re-reads later observe (a build that never reached residency,
            // or a residency replaced after the build, separates the two).
            SectionQuadCensus.noteSlabGeneration(sectionX, sectionY, sectionZ, generation);
        }
        cachedDescriptors = null;
        cachedSnapshot = null;
        Resident previous = sections.put(key, resident);
        int previousTranslucent = previous == null ? 0
                : previous.layers[LAYER_TRANSLUCENT].axisQuadCount()
                        + previous.layers[LAYER_TRANSLUCENT].generalQuadCount();
        if (previousTranslucent > 0
                || axisCounts[LAYER_TRANSLUCENT] + generalCounts[LAYER_TRANSLUCENT] > 0) {
            translucentGeneration++;
        }
        FramePassTimings.begin("stSortedPut");
        try {
            slotPut(resident, previous, axisCounts, generalCounts);
            sortedDirty = true;
        } finally {
            FramePassTimings.end("stSortedPut");
        }
        if (previous != null) {
            releaseRanges(previous, timelineValue);
        }
        return resident.desc;
    }

    /** Removes a section; its ranges return timeline-deferred. Returns false when it was not resident. */
    public synchronized boolean remove(int sectionX, int sectionY, int sectionZ, long timelineValue) {
        // The R-125 section readings describe the resident section only; a removal ends
        // the residency whether or not this call found the section in the map.
        SectionQuadCensus.clearSection(sectionX, sectionY, sectionZ);
        long key = sectionKey(sectionX, sectionY, sectionZ);
        Resident previous = sections.remove(key);
        if (previous == null) {
            return false;
        }
        generation++;
        recordSectionChange(sectionX, sectionY, sectionZ);
        cachedDescriptors = null;
        cachedSnapshot = null;
        LayerRange removedTranslucent = previous.layers[LAYER_TRANSLUCENT];
        if (removedTranslucent.axisQuadCount() + removedTranslucent.generalQuadCount() > 0) {
            translucentGeneration++;
        }
        slotRemove(previous.slot);
        sortedDirty = true;
        releaseRanges(previous, timelineValue);
        return true;
    }

    /**
     * Switches the active vertex requirements (gap G-5): only auxiliary columns change. Sections
     * that gain a requirement get a column materialized from their retained values; sections that
     * lose it release theirs timeline-deferred. Geometry ranges never move. The mc_Entity column
     * and the mid-texcoord column transition independently of each other, and neither transition
     * touches the corner-light column.
     */
    public synchronized void setRequirements(TerrainVertexRequirements newRequirements, long timelineValue) {
        if (newRequirements.equals(requirements)) {
            return;
        }
        boolean wasAux = requirements.needsAuxiliaryColumn();
        boolean wantsAux = newRequirements.needsAuxiliaryColumn();
        boolean wasMid = requirements.needsMidTexCoordColumn();
        boolean wantsMid = newRequirements.needsMidTexCoordColumn();
        boolean wasMidBlock = requirements.needsMidBlockColumn();
        boolean wantsMidBlock = newRequirements.needsMidBlockColumn();
        requirements = newRequirements;
        if (wasAux == wantsAux && wasMid == wantsMid && wasMidBlock == wantsMidBlock) {
            return;
        }
        // Descriptors are rewritten in place below without a generation bump, so the
        // cached snapshot and descriptor list (which carry them) must not survive the switch.
        cachedDescriptors = null;
        cachedSnapshot = null;
        for (Resident resident : sections.values()) {
            if (wasAux != wantsAux) {
                if (wantsAux) {
                    short[] ids = resident.mcEntityIds;
                    if (ids != null && ids.length != 0 && ids.length == resident.desc.totalQuadCount()) {
                        long auxBytes = ids.length * 2L;
                        long auxAllocBytes = auxAllocBytes(auxBytes);
                        long auxOffset = auxRegion.allocate(auxAllocBytes, AUX_ALIGNMENT);
                        if (auxOffset >= 0L) {
                            MemorySegment auxSegment = auxSpace.segment(auxOffset, auxAllocBytes);
                            copyAuxColumn(auxSegment, ids, auxAllocBytes);
                            auxSpace.flushRange(auxOffset, auxAllocBytes);
                            resident.auxBytes = auxAllocBytes;
                            resident.desc = withAux(resident.desc, (int) (auxOffset / 2L));
                            slotDescs[resident.slot] = resident.desc;
                        }
                        // slab pressure: stays unarmed rather than failing the pack switch
                    }
                    // no source data: the section stays unarmed (fallback id 0), never garbage
                } else if (resident.desc.hasAuxiliaryColumn()) {
                    auxRegion.releaseDeferred((long) resident.desc.mcEntityBase() * 2L, resident.auxBytes,
                            timelineValue);
                    resident.auxBytes = 0L;
                    resident.desc = withAux(resident.desc, SectionDesc.NO_AUXILIARY);
                    slotDescs[resident.slot] = resident.desc;
                }
            }
            if (wasMid != wantsMid) {
                if (wantsMid) {
                    float[] values = resident.midTexCoords;
                    int total = resident.desc.totalQuadCount();
                    if (values != null && total > 0 && values.length == total * 2) {
                        long midBytes = (long) total * MID_BYTES_PER_QUAD;
                        long midOffset = auxRegion.allocate(midBytes, MID_ALIGNMENT);
                        if (midOffset >= 0L) {
                            MemorySegment midSegment = auxSpace.segment(midOffset, midBytes);
                            MemorySegment.copy(values, 0, midSegment, ValueLayout.JAVA_FLOAT, 0L,
                                    values.length);
                            auxSpace.flushRange(midOffset, midBytes);
                            resident.midBytes = midBytes;
                            resident.desc = withMid(resident.desc, (int) (midOffset / 8L));
                            slotDescs[resident.slot] = resident.desc;
                        }
                        // slab pressure: stays unarmed rather than failing the pack switch
                    }
                    // no source data: the section stays unarmed (NO_MID_TEXCOORD), never garbage
                } else if (resident.desc.hasMidTexCoordColumn()) {
                    auxRegion.releaseDeferred((long) resident.desc.midTexCoordBase() * 8L,
                            resident.midBytes, timelineValue);
                    resident.midBytes = 0L;
                    resident.desc = withMid(resident.desc, SectionDesc.NO_MID_TEXCOORD);
                    slotDescs[resident.slot] = resident.desc;
                }
            }
            if (wasMidBlock != wantsMidBlock) {
                if (wantsMidBlock) {
                    int[] values = resident.midBlock;
                    int total = resident.desc.totalQuadCount();
                    if (values != null && total > 0 && values.length == total * 4) {
                        long bytes = (long) total * MID_BLOCK_BYTES_PER_QUAD;
                        long offset = auxRegion.allocate(bytes, MID_BLOCK_ALIGNMENT);
                        if (offset >= 0L) {
                            MemorySegment segment = auxSpace.segment(offset, bytes);
                            MemorySegment.copy(values, 0, segment, ValueLayout.JAVA_INT, 0L,
                                    values.length);
                            auxSpace.flushRange(offset, bytes);
                            resident.midBlockBytes = bytes;
                            resident.desc = withMidBlock(resident.desc, (int) (offset / 4L));
                            slotDescs[resident.slot] = resident.desc;
                        }
                        // slab pressure: stays unarmed rather than failing the pack switch
                    }
                    // no source data: the section stays unarmed (NO_MID_BLOCK), never garbage
                } else if (resident.desc.hasMidBlockColumn()) {
                    auxRegion.releaseDeferred((long) resident.desc.midBlockBase() * 4L,
                            resident.midBlockBytes, timelineValue);
                    resident.midBlockBytes = 0L;
                    resident.desc = withMidBlock(resident.desc, SectionDesc.NO_MID_BLOCK);
                    slotDescs[resident.slot] = resident.desc;
                }
            }
        }
        slotMutationSeq += MUTATION_RING_SIZE + 1;
        sortedDirty = true;
        cachedDescriptors = null;
    }

    /** Drives the regions' deferred-free collection with the slab completion currency. */
    public synchronized void collectCompleted(long completedTimelineValue) {
        axisRegion.collectCompleted(completedTimelineValue);
        generalRegion.collectCompleted(completedTimelineValue);
        auxRegion.collectCompleted(completedTimelineValue);
    }

    /** Writes every resident descriptor, in key order, into {@code out} at {@code offset}; returns the count. */
    public synchronized int writeDescriptors(MemorySegment out, long offset) {
        return writeDescriptors(out, offset, null);
    }

    /**
     * Writes every resident descriptor in key order into {@code out} at {@code offset}, and when
     * {@code outSectionKeys} is non-null also populates each slot's occlusion section key in the
     * same pass (avoiding a separate readback pass over the staging buffer).
     */
    public synchronized int writeDescriptors(MemorySegment out, long offset, long[] outSectionKeys) {
        ensureSorted();
        long cursor = offset;
        for (int i = 0; i < sortedCount; i++) {
            SectionDesc desc = sortedDescs[i];
            desc.writeTo(out, cursor);
            if (outSectionKeys != null) {
                outSectionKeys[i] = OcclusionCullManager.sectionKey(
                        desc.sectionX(), desc.sectionY(), desc.sectionZ());
            }
            cursor += SectionDesc.BYTE_SIZE;
        }
        return sortedCount;
    }

    record LayerRangeCapacity(int axisQuads, int generalQuads) {}

    /** Writes three layer ranges per section in descriptor slot order (48 bytes per slot)
     * and returns the largest draw in each stream. */
    public synchronized LayerRangeCapacity writeLayerRanges(MemorySegment segment) {
        ensureSorted();
        long offset = 0L;
        int axisQuads = 0;
        int generalQuads = 0;
        for (int i = 0; i < sortedCount; i++) {
            LayerRange[] ranges = sortedResidents[i].layers;
            for (int layer = 0; layer < LAYER_COUNT; layer++) {
                LayerRange range = ranges[layer];
                if (range == null) {
                    range = LayerRange.EMPTY;
                }
                segment.set(ValueLayout.JAVA_INT, offset, range.axisQuadOffset());
                segment.set(ValueLayout.JAVA_INT, offset + 4, range.axisQuadCount());
                segment.set(ValueLayout.JAVA_INT, offset + 8, range.generalQuadOffset());
                segment.set(ValueLayout.JAVA_INT, offset + 12, range.generalQuadCount());
                offset += 16;
                axisQuads = Math.max(axisQuads, range.axisQuadCount());
                generalQuads = Math.max(generalQuads, range.generalQuadCount());
            }
        }
        return new LayerRangeCapacity(axisQuads, generalQuads);
    }

    /**
     * The descriptor currently resident in stable slot {@code slot}, or {@code null}
     * when the slot is vacant or out of range. Slot-indexed, unlike
     * {@link #descriptors()} (key order): callers holding a section slot - the
     * indirect commands' firstInstance, the GPU descriptor array index - must
     * read expected state through here, never through the key-ordered list.
     */
    public synchronized SectionDesc slotDescriptor(int slot) {
        return slot >= 0 && slot < slotDescs.length ? slotDescs[slot] : null;
    }

    /** Snapshot of the resident descriptors, in key order - the cull stage's CPU-side input. */
    public synchronized List<SectionDesc> descriptors() {
        if (cachedDescriptors == null) {
            ensureSorted();
            cachedDescriptors = List.of(Arrays.copyOf(sortedDescs, sortedCount));
        }
        return cachedDescriptors;
    }

    // ---- Persistent stable slot table API (O(k) delta sync & zero-alloc CPU view) -------------

    /** Zero-allocation view of the persistent stable slot table for {@link TerrainDrawStage}. */
    public static final class SlotView {
        public long generation;
        public long translucentGeneration;
        public SectionDesc[] descs;
        public LayerRange[][] layers;
        public int[][] axisFaceCounts;
        public float[][] translucentCentroids;
        public boolean[] translucentCoplanar;
        public int[] sectionCoords;
        public int[] activeSlots;
        public int activeCount;
        public int[] translucentSlots;
        public int translucentCount;
        public int slotHighWater;
        /** PR-4 region directory (all zero while the logical-regions probe is off). */
        public int regionLiveBlocks;
        public int regionPooledBlocks;
        public int regionOverflowSections;
    }

    private final SlotView reusableSlotView = new SlotView();

    record ResidentQuads(long axis, long general) {}

    /**
     * {@return the quads every resident section holds in {@code layer}}. Counted under this store's monitor: a pass
     * that is recorded on the frame worker runs while the game thread uploads and removes sections, and a walk over
     * {@link #slotView()} would meet a slot whose section has just gone.
     */
    synchronized ResidentQuads residentQuads(int layer) {
        long axis = 0L;
        long general = 0L;
        for (int i = 0; i < activeCount; i++) {
            LayerRange range = slotLayers[activeSlots[i]][layer];
            if (range != null) {
                axis += range.axisQuadCount();
                general += range.generalQuadCount();
            }
        }
        return new ResidentQuads(axis, general);
    }

    /** Returns a zero-allocation view of the persistent stable slot table. */
    public synchronized SlotView slotView() {
        SlotView v = reusableSlotView;
        v.generation = generation;
        v.translucentGeneration = translucentGeneration;
        v.descs = slotDescs;
        v.layers = slotLayers;
        v.axisFaceCounts = slotFaceCounts;
        v.translucentCentroids = slotCentroids;
        v.translucentCoplanar = slotCoplanar;
        v.sectionCoords = slotCoords;
        v.activeSlots = activeSlots;
        v.activeCount = activeCount;
        v.translucentSlots = translucentSlots;
        v.translucentCount = translucentCount;
        v.slotHighWater = slotHighWater;
        v.regionLiveBlocks = LOGICAL_REGIONS ? regionSlots.liveBlockCount() : 0;
        v.regionPooledBlocks = LOGICAL_REGIONS ? regionSlots.pooledBlockCount() : 0;
        v.regionOverflowSections = LOGICAL_REGIONS ? regionSlots.overflowCount() : 0;
        return v;
    }

    private SlotView cachedImmutableSlotView;
    private long cachedImmutableSlotViewKey = Long.MIN_VALUE;
    // #1822: the SlotView built over the arrays of the current
    // captureSlotTableSnapshot clone, and the snapshot it was built from.
    // Both snapshot seats clone the same eight slot-table arrays under the
    // same monitor; while a capture clone for the current mutation key
    // exists, the view seat wraps those arrays instead of cloning a second
    // set, and a view-seat clone seeds the capture cache so a later capture
    // in the same epoch reuses it. The shared arrays are private clones no
    // consumer mutates, exactly like each seat's own clone was.
    private SlotView sharedSnapshotView;
    private SlotTableSnapshot sharedSnapshotViewSource;

    /**
     * Returns an immutable, thread-safe {@link SlotView} whose backing arrays never alias the
     * store's live mutated tables. Cached across frames while {@code slotMutationSeq} and
     * {@code generation} are unchanged (zero allocation on steady-state frames), and defensively
     * cloned once per slot-table mutation so worker-thread terrain culling/recording cannot race
     * with MC-thread chunk loads or unloads.
     */
    // alloc2790: see the reuse note in snapshotSlotView(). Element equality
    // over the live prefix is the exact condition under which the previous
    // clone already holds this epoch's table contents.
    private static <T> T[] reuseOrCopy(T[] prev, T[] live, int len) {
        if (prev != null && prev.length == len
                && Arrays.equals(prev, 0, len, live, 0, len)) {
            return prev;
        }
        return Arrays.copyOf(live, len);
    }

    private static int[] reuseOrCopy(int[] prev, int[] live, int len) {
        if (prev != null && prev.length == len
                && Arrays.equals(prev, 0, len, live, 0, len)) {
            return prev;
        }
        return Arrays.copyOf(live, len);
    }

    private static boolean[] reuseOrCopy(boolean[] prev, boolean[] live, int len) {
        if (prev != null && prev.length == len
                && Arrays.equals(prev, 0, len, live, 0, len)) {
            return prev;
        }
        return Arrays.copyOf(live, len);
    }

    public synchronized SlotView snapshotSlotView() {
        long key = slotMutationSeq ^ (generation * 0x9E3779B97F4A7C15L);
        SlotView cached = cachedImmutableSlotView;
        if (cached != null && cachedImmutableSlotViewKey == key) {
            return cached;
        }
        // The capture seat's key is this seat's key plus the translucent
        // generation term, so a capture clone valid under its key holds
        // exactly the tables this call would clone; wrapping it is never
        // staler than this seat's own cache could be.
        long captureKey = key ^ (translucentGeneration * 0xC2B2AE3D27D4EB4FL);
        SlotTableSnapshot snap = cachedSlotTableSnapshot;
        if (snap != null && cachedSlotTableSnapshotKey == captureKey) {
            if (sharedSnapshotViewSource != snap) {
                SlotView v = new SlotView();
                v.generation = snap.generation();
                v.translucentGeneration = snap.translucentGeneration();
                v.descs = snap.descs();
                v.layers = snap.layers();
                v.axisFaceCounts = snap.axisFaceCounts();
                v.translucentCentroids = snap.translucentCentroids();
                v.translucentCoplanar = snap.translucentCoplanar();
                v.sectionCoords = snap.sectionCoords();
                v.activeSlots = snap.activeSlots();
                v.activeCount = snap.activeCount();
                v.translucentSlots = snap.translucentSlots();
                v.translucentCount = snap.translucentCount();
                v.slotHighWater = snap.slotHighWater();
                v.regionLiveBlocks = LOGICAL_REGIONS ? regionSlots.liveBlockCount() : 0;
                v.regionPooledBlocks = LOGICAL_REGIONS ? regionSlots.pooledBlockCount() : 0;
                v.regionOverflowSections = LOGICAL_REGIONS ? regionSlots.overflowCount() : 0;
                sharedSnapshotView = v;
                sharedSnapshotViewSource = snap;
            }
            cachedImmutableSlotView = sharedSnapshotView;
            cachedImmutableSlotViewKey = key;
            return sharedSnapshotView;
        }
        int hw = slotHighWater;
        int ac = activeCount;
        int tc = translucentCount;
        // alloc2790: a mutation epoch change does not imply every table
        // changed. The previous view's arrays are private clones that no
        // consumer mutates and that already carry exactly this snapshot's
        // shallow-copy isolation (nested arrays are shared with the live
        // tables either way), so an array whose live prefix is element-equal
        // to the previous clone is reused instead of cloned again. Only the
        // tables that actually changed pay a clone. The equality scan is
        // allocation-free and runs under this store's monitor, so the live
        // tables cannot change mid-scan.
        SlotView prev = cachedImmutableSlotView;
        SlotView v = new SlotView();
        v.generation = generation;
        v.translucentGeneration = translucentGeneration;
        v.descs = reuseOrCopy(prev == null ? null : prev.descs, slotDescs, hw);
        v.layers = reuseOrCopy(prev == null ? null : prev.layers, slotLayers, hw);
        v.axisFaceCounts = reuseOrCopy(prev == null ? null : prev.axisFaceCounts, slotFaceCounts, hw);
        v.translucentCentroids = reuseOrCopy(prev == null ? null : prev.translucentCentroids, slotCentroids, hw);
        v.translucentCoplanar = reuseOrCopy(prev == null ? null : prev.translucentCoplanar, slotCoplanar, hw);
        v.sectionCoords = reuseOrCopy(prev == null ? null : prev.sectionCoords, slotCoords, hw * 3);
        v.activeSlots = reuseOrCopy(prev == null ? null : prev.activeSlots, activeSlots, ac);
        v.activeCount = ac;
        v.translucentSlots = reuseOrCopy(prev == null ? null : prev.translucentSlots, translucentSlots, tc);
        v.translucentCount = tc;
        v.slotHighWater = hw;
        v.regionLiveBlocks = LOGICAL_REGIONS ? regionSlots.liveBlockCount() : 0;
        v.regionPooledBlocks = LOGICAL_REGIONS ? regionSlots.pooledBlockCount() : 0;
        v.regionOverflowSections = LOGICAL_REGIONS ? regionSlots.overflowCount() : 0;
        cachedImmutableSlotView = v;
        cachedImmutableSlotViewKey = key;
        // Seed the capture seat with this clone (see the shared-view fields
        // above): a capture later in this mutation epoch returns a snapshot
        // over these same arrays instead of cloning a second set. The
        // capture counter only counts clones a capture itself pays for, so
        // a seeded epoch reads as a capture cache hit there.
        cachedSlotTableSnapshot = new SlotTableSnapshot(
                generation, translucentGeneration, slotMutationSeq,
                v.descs, v.layers, v.axisFaceCounts, v.translucentCentroids,
                v.translucentCoplanar, v.sectionCoords, v.activeSlots, ac,
                v.translucentSlots, tc, hw);
        cachedSlotTableSnapshotKey = key ^ (translucentGeneration * 0xC2B2AE3D27D4EB4FL);
        return v;
    }

    /**
     * Immutable slot-indexed snapshot of the live section store for worker-thread terrain
     * culling and draw emission (P-3). All top-level slot arrays are defensively copied under
     * this store's monitor so subsequent Frame N+1 uploads, removals, or capacity growth cannot
     * race with Frame N recording on the pack worker thread.
     */
    public record SlotTableSnapshot(
            long generation,
            long translucentGeneration,
            long slotMutationSeq,
            SectionDesc[] descs,
            LayerRange[][] layers,
            int[][] axisFaceCounts,
            float[][] translucentCentroids,
            boolean[] translucentCoplanar,
            int[] sectionCoords,
            int[] activeSlots,
            int activeCount,
            int[] translucentSlots,
            int translucentCount,
            int slotHighWater) {

        /** Empty snapshot with zero active sections. */
        public static final SlotTableSnapshot EMPTY = new SlotTableSnapshot(
                0L, 0L, 0L,
                new SectionDesc[0], new LayerRange[0][], new int[0][],
                new float[0][], new boolean[0], new int[0],
                new int[0], 0, new int[0], 0, 0);
    }

    private SlotTableSnapshot cachedSlotTableSnapshot;
    private long cachedSlotTableSnapshotKey = Long.MIN_VALUE;

    // #1822 seat-1 discriminator: mutation-key change counter for the clone below.
    // Opt-in via -Dfacet.debug.slotTableSnapshotCounter=true; when off, the only cost
    // is one static boolean read per capture. When on, every 600 captures one summary
    // line is printed: calls (= captureSlotTableSnapshot invocations, one per packed
    // frame), keyChanges (invocations that paid the 8-array clone) and cloneBytes
    // (shallow array bytes cloned on those changes: 4 B per reference/int element,
    // 1 B per boolean element, plus a 16 B header per array - element payloads of the
    // nested arrays are shared with the live tables and are not cloned).
    private static boolean slotTableSnapshotCounterEnabled =
            DebugProps.bool("facet.debug.slotTableSnapshotCounter");

    /** Test hook: toggle the #1822 counter without a JVM property. */
    static void setSlotTableSnapshotCounterEnabledForTest(boolean enabled) {
        slotTableSnapshotCounterEnabled = enabled;
    }
    private static final java.util.concurrent.atomic.AtomicLong SNAPSHOT_CALLS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong SNAPSHOT_KEY_CHANGES =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong SNAPSHOT_CLONE_BYTES =
            new java.util.concurrent.atomic.AtomicLong();

    /** #1822 counter readings (all zero unless the counter property is on). */
    public static long[] slotTableSnapshotCounterReadings() {
        return new long[]{
                SNAPSHOT_CALLS.get(), SNAPSHOT_KEY_CHANGES.get(), SNAPSHOT_CLONE_BYTES.get()};
    }

    /** Test hook: zero the #1822 counter readings. */
    public static void resetSlotTableSnapshotCounter() {
        SNAPSHOT_CALLS.set(0L);
        SNAPSHOT_KEY_CHANGES.set(0L);
        SNAPSHOT_CLONE_BYTES.set(0L);
    }

    /**
     * Captures a consistent, defensively cloned {@link SlotTableSnapshot} under this store's
     * monitor (P-3). Unlike {@link #slotView()}, the returned snapshot never aliases live arrays
     * and is safe to hand across threads to a render worker.
     *
     * <p>The clone is memoized on the same mutation key {@link #snapshotSlotView()} trusts:
     * every write to the slot tables funnels through {@code slotPut} / {@code slotRemove}
     * (each bumps {@code slotMutationSeq}, and their only callers bump {@code generation}
     * first) or through the requirements switch's replace-in-place path (which advances
     * {@code slotMutationSeq} by a ring-sized stride). While the key is unchanged the tables
     * are unchanged, so the previous snapshot - already a private clone that no consumer
     * mutates - is returned as-is and a steady-state frame clones nothing. The snapshot is
     * immutable by construction (a record over arrays only this method creates), so sharing
     * one instance across frames is safe.
     */
    public synchronized SlotTableSnapshot captureSlotTableSnapshot() {
        long key = slotMutationSeq ^ (generation * 0x9E3779B97F4A7C15L)
                ^ (translucentGeneration * 0xC2B2AE3D27D4EB4FL);
        SlotTableSnapshot cached = cachedSlotTableSnapshot;
        if (cached != null && cachedSlotTableSnapshotKey == key) {
            if (slotTableSnapshotCounterEnabled) {
                long calls = SNAPSHOT_CALLS.incrementAndGet();
                if (calls % 600L == 0L) {
                    printSlotTableSnapshotCounter(calls);
                }
            }
            return cached;
        }
        int hw = slotHighWater;
        int ac = activeCount;
        int tc = translucentCount;
        if (slotTableSnapshotCounterEnabled) {
            long calls = SNAPSHOT_CALLS.incrementAndGet();
            SNAPSHOT_KEY_CHANGES.incrementAndGet();
            // Shallow bytes of the 8 arrays cloned below (see field comment).
            SNAPSHOT_CLONE_BYTES.addAndGet(
                    8L * 16L + 4L * hw + 4L * hw + 4L * hw + 4L * hw
                            + hw + 12L * hw + 4L * ac + 4L * tc);
            if (calls % 600L == 0L) {
                printSlotTableSnapshotCounter(calls);
            }
        }
        SectionDesc[] descsCopy = Arrays.copyOf(slotDescs, hw);
        LayerRange[][] layersCopy = Arrays.copyOf(slotLayers, hw);
        int[][] faceCountsCopy = Arrays.copyOf(slotFaceCounts, hw);
        float[][] centroidsCopy = Arrays.copyOf(slotCentroids, hw);
        boolean[] coplanarCopy = Arrays.copyOf(slotCoplanar, hw);
        int[] coordsCopy = Arrays.copyOf(slotCoords, hw * 3);
        int[] activeCopy = Arrays.copyOf(activeSlots, ac);
        int[] translucentCopy = Arrays.copyOf(translucentSlots, tc);
        SlotTableSnapshot snapshot = new SlotTableSnapshot(
                generation,
                translucentGeneration,
                slotMutationSeq,
                descsCopy,
                layersCopy,
                faceCountsCopy,
                centroidsCopy,
                coplanarCopy,
                coordsCopy,
                activeCopy,
                ac,
                translucentCopy,
                tc,
                hw);
        cachedSlotTableSnapshot = snapshot;
        cachedSlotTableSnapshotKey = key;
        return snapshot;
    }

    private static void printSlotTableSnapshotCounter(long calls) {
        long changes = SNAPSHOT_KEY_CHANGES.get();
        long bytes = SNAPSHOT_CLONE_BYTES.get();
        System.out.println("[Facet] FACET_SLOTTABLE_SNAPSHOT_COUNTER calls=" + calls
                + " keyChanges=" + changes
                + " cloneBytes=" + bytes
                + " changesPerCall=" + (calls == 0L ? 0.0d : (double) changes / (double) calls)
                + " bytesPerChange=" + (changes == 0L ? 0L : bytes / changes));
    }

    public synchronized long slotMutationSeq() {
        return slotMutationSeq;
    }

    /**
     * Lock-free read of {@link #slotMutationSeq()} for change detection only:
     * callers compare it against the sequence of a previous monitor-held sync
     * and skip re-acquiring the monitor when it is unchanged. It must never
     * be used to read the values the sequence guards - those reads still take
     * the monitor (see the field's contract).
     */
    public long slotMutationSeqVolatile() {
        return slotMutationSeq;
    }

    public synchronized int slotHighWater() {
        return slotHighWater;
    }

    /** PR-4 A/B readings: live region blocks (0 while the probe is off). */
    public synchronized int regionLiveBlocks() {
        return regionSlots.liveBlockCount();
    }

    /** PR-4 A/B readings: released blocks held for whole-block reuse. */
    public synchronized int regionPooledBlocks() {
        return regionSlots.pooledBlockCount();
    }

    /** PR-4 A/B readings: sections seated in the inert overflow block. */
    public synchronized int regionOverflowSections() {
        return regionSlots.overflowCount();
    }

    /**
     * PR-4 A/B readings: slots inside the span that hold no live section - pooled
     * whole blocks plus the unfilled tails of live blocks. This is the region
     * form's span inflation, stated next to {@link #slotHighWater()} and the live
     * section count so an A/B leg can read the span/live ratio directly.
     */
    public synchronized int regionHoleSlots() {
        return slotHighWater - activeCount;
    }

    /** Writes the GPU region table (see {@link RegionSlotAllocator#writeRecords}). */
    public synchronized void writeRegionRecords(MemorySegment out) {
        regionSlots.writeRecords(out);
    }

    public synchronized int maxAxisLayerQuads() {
        return maxAxisLayerQuads;
    }

    public synchronized int maxGeneralLayerQuads() {
        return maxGeneralLayerQuads;
    }

    /**
     * Collects slots mutated since {@code sinceSeq} into {@code outSlots}.
     * Returns 0 when nothing changed, {@code >0} for the number of entries written to {@code outSlots},
     * or {@code -1} when the caller must perform a full sync of {@code [0, slotHighWater)}.
     */
    public synchronized int collectDirtySlots(long sinceSeq, int[] outSlots) {
        if (sinceSeq == slotMutationSeq) {
            return 0;
        }
        long delta = slotMutationSeq - sinceSeq;
        if (sinceSeq < 0L || delta <= 0L || delta > MUTATION_RING_SIZE || delta > outSlots.length) {
            return -1;
        }
        int n = (int) delta;
        for (int i = 0; i < n; i++) {
            long seq = sinceSeq + 1L + i;
            outSlots[i] = mutationRingSlot[(int) (seq & MUTATION_RING_MASK)];
        }
        return n;
    }

    /** Writes one slot's 64 B descriptor and 48 B layer ranges into staging at slot offset (zeros if vacant). */
    public synchronized void writeSlotDescriptorAndRanges(int slot, MemorySegment descOut, MemorySegment rangesOut) {
        long descOff = (long) slot * SectionDesc.BYTE_SIZE;
        long rangeOff = (long) slot * 48L;
        Resident r = slot < slotResidents.length ? slotResidents[slot] : null;
        if (r == null) {
            for (long o = 0L; o < SectionDesc.BYTE_SIZE; o += 8L) {
                descOut.set(ValueLayout.JAVA_LONG, descOff + o, 0L);
            }
            if (rangesOut != null) {
                for (long o = 0L; o < 48L; o += 8L) {
                    rangesOut.set(ValueLayout.JAVA_LONG, rangeOff + o, 0L);
                }
            }
            return;
        }
        r.desc.writeTo(descOut, descOff);
        if (rangesOut != null) {
            for (int layer = 0; layer < LAYER_COUNT; layer++) {
                LayerRange range = r.layers[layer];
                if (range == null) {
                    range = LayerRange.EMPTY;
                }
                long base = rangeOff + layer * 16L;
                rangesOut.set(ValueLayout.JAVA_INT, base, range.axisQuadOffset());
                rangesOut.set(ValueLayout.JAVA_INT, base + 4L, range.axisQuadCount());
                rangesOut.set(ValueLayout.JAVA_INT, base + 8L, range.generalQuadOffset());
                rangesOut.set(ValueLayout.JAVA_INT, base + 12L, range.generalQuadCount());
            }
        }
    }

    /** Writes one slot's 12 int face counts into {@code faceCountsOut} at slot offset (zeros if vacant). */
    public synchronized void writeSlotFaceCounts(int slot, MemorySegment faceCountsOut) {
        long off = (long) slot * 12L * Integer.BYTES;
        Resident r = slot < slotResidents.length ? slotResidents[slot] : null;
        if (r == null) {
            for (long o = 0L; o < 48L; o += 8L) {
                faceCountsOut.set(ValueLayout.JAVA_LONG, off + o, 0L);
            }
            return;
        }
        MemorySegment.copy(r.axisFaceCounts, 0, faceCountsOut, ValueLayout.JAVA_INT, off, 12);
    }

    /** Returns the precomputed occlusion key for {@code slot}, or {@code Long.MIN_VALUE} if vacant. */
    public synchronized long slotOcclusionKey(int slot) {
        return slot < slotOcclusionKeys.length ? slotOcclusionKeys[slot] : Long.MIN_VALUE;
    }

    /** Full-table write of {@code [0, slotHighWater)} descriptors, ranges, and occlusion keys. */
    public synchronized int writeAllSlotDescriptorsAndRanges(MemorySegment descOut, MemorySegment rangesOut,
                                                             long[] outOcclusionKeys) {
        int count = slotHighWater;
        for (int s = 0; s < count; s++) {
            writeSlotDescriptorAndRanges(s, descOut, rangesOut);
            if (outOcclusionKeys != null && s < outOcclusionKeys.length) {
                outOcclusionKeys[s] = slotOcclusionKeys[s];
            }
        }
        return count;
    }

    /** Full-table write of {@code [0, slotHighWater)} face counts into {@code faceCountsOut}. */
    public synchronized int writeAllSlotFaceCounts(MemorySegment faceCountsOut) {
        int count = slotHighWater;
        for (int s = 0; s < count; s++) {
            writeSlotFaceCounts(s, faceCountsOut);
        }
        return count;
    }

    private void ensureSlotCapacity(int needed) {
        if (needed <= slotResidents.length) {
            return;
        }
        int oldCap = slotResidents.length;
        int newCap = Math.max(needed, oldCap * 2);
        slotResidents = Arrays.copyOf(slotResidents, newCap);
        slotDescs = Arrays.copyOf(slotDescs, newCap);
        slotLayers = Arrays.copyOf(slotLayers, newCap);
        slotFaceCounts = Arrays.copyOf(slotFaceCounts, newCap);
        slotCentroids = Arrays.copyOf(slotCentroids, newCap);
        slotCoplanar = Arrays.copyOf(slotCoplanar, newCap);
        slotCoords = Arrays.copyOf(slotCoords, newCap * 3);
        slotOcclusionKeys = Arrays.copyOf(slotOcclusionKeys, newCap);
        Arrays.fill(slotOcclusionKeys, oldCap, newCap, Long.MIN_VALUE);
        freeSlots = Arrays.copyOf(freeSlots, newCap);
        activeSlots = Arrays.copyOf(activeSlots, newCap);
        slotToActiveIdx = Arrays.copyOf(slotToActiveIdx, newCap);
        Arrays.fill(slotToActiveIdx, oldCap, newCap, -1);
        translucentSlots = Arrays.copyOf(translucentSlots, newCap);
        slotToTranslucentIdx = Arrays.copyOf(slotToTranslucentIdx, newCap);
        Arrays.fill(slotToTranslucentIdx, oldCap, newCap, -1);
    }

    private void slotPut(Resident resident, Resident previous, int[] axisCounts, int[] generalCounts) {
        int slot;
        if (previous != null) {
            slot = previous.slot;
        } else if (LOGICAL_REGIONS) {
            // PR-4: the section's region block seats it (batched per-region
            // allocation); the span follows the allocator, compacting on block
            // release instead of only ever growing.
            SectionDesc placed = resident.desc;
            slot = regionSlots.acquire(placed.sectionX(), placed.sectionY(), placed.sectionZ());
            if (slot < 0) {
                throw new IllegalStateException(
                        "region slot allocation failed after the capacity pre-check");
            }
            slotHighWater = regionSlots.span();
            ensureSlotCapacity(slotHighWater);
        } else if (freeTop > 0) {
            slot = freeSlots[--freeTop];
        } else {
            slot = slotHighWater++;
            ensureSlotCapacity(slotHighWater);
        }
        resident.slot = slot;
        slotResidents[slot] = resident;
        SectionDesc desc = resident.desc;
        slotDescs[slot] = desc;
        slotLayers[slot] = resident.layers;
        slotFaceCounts[slot] = resident.axisFaceCounts;
        slotCentroids[slot] = resident.translucentCentroids;
        slotCoplanar[slot] = resident.translucentCoplanar;
        int cBase = slot * 3;
        slotCoords[cBase] = desc.sectionX();
        slotCoords[cBase + 1] = desc.sectionY();
        slotCoords[cBase + 2] = desc.sectionZ();
        slotOcclusionKeys[slot] = OcclusionCullManager.sectionKey(
                desc.sectionX(), desc.sectionY(), desc.sectionZ());
        if (slotToActiveIdx[slot] < 0) {
            slotToActiveIdx[slot] = activeCount;
            activeSlots[activeCount++] = slot;
        }
        boolean hasTranslucent = axisCounts[LAYER_TRANSLUCENT] + generalCounts[LAYER_TRANSLUCENT] > 0;
        int tIdx = slotToTranslucentIdx[slot];
        if (hasTranslucent && tIdx < 0) {
            slotToTranslucentIdx[slot] = translucentCount;
            translucentSlots[translucentCount++] = slot;
        } else if (!hasTranslucent && tIdx >= 0) {
            int lastSlot = translucentSlots[--translucentCount];
            translucentSlots[tIdx] = lastSlot;
            slotToTranslucentIdx[lastSlot] = tIdx;
            slotToTranslucentIdx[slot] = -1;
        }
        for (int layer = 0; layer < LAYER_COUNT; layer++) {
            if (axisCounts[layer] > maxAxisLayerQuads) {
                maxAxisLayerQuads = axisCounts[layer];
            }
            if (generalCounts[layer] > maxGeneralLayerQuads) {
                maxGeneralLayerQuads = generalCounts[layer];
            }
        }
        slotMutationSeq++;
        mutationRingSlot[(int) (slotMutationSeq & MUTATION_RING_MASK)] = slot;
    }

    private void slotRemove(int slot) {
        if (slot < 0 || slot >= slotResidents.length || slotResidents[slot] == null) {
            return;
        }
        slotResidents[slot] = null;
        slotDescs[slot] = null;
        slotLayers[slot] = null;
        slotFaceCounts[slot] = null;
        slotCentroids[slot] = null;
        slotCoplanar[slot] = false;
        slotOcclusionKeys[slot] = Long.MIN_VALUE;
        int aIdx = slotToActiveIdx[slot];
        if (aIdx >= 0) {
            int lastSlot = activeSlots[--activeCount];
            activeSlots[aIdx] = lastSlot;
            slotToActiveIdx[lastSlot] = aIdx;
            slotToActiveIdx[slot] = -1;
        }
        int tIdx = slotToTranslucentIdx[slot];
        if (tIdx >= 0) {
            int lastSlot = translucentSlots[--translucentCount];
            translucentSlots[tIdx] = lastSlot;
            slotToTranslucentIdx[lastSlot] = tIdx;
            slotToTranslucentIdx[slot] = -1;
        }
        if (LOGICAL_REGIONS) {
            // PR-4: the seat returns to its region block; a block whose last
            // section left is released whole and the span compacts from the top.
            regionSlots.release(slot);
            if (activeCount == 0) {
                regionSlots.clear();
                slotHighWater = 0;
            } else {
                slotHighWater = regionSlots.span();
            }
        } else if (activeCount == 0) {
            slotHighWater = 0;
            freeTop = 0;
        } else {
            freeSlots[freeTop++] = slot;
        }
        slotMutationSeq++;
        mutationRingSlot[(int) (slotMutationSeq & MUTATION_RING_MASK)] = slot;
    }

    private void ensureSorted() {
        if (!sortedDirty) {
            return;
        }
        int n = activeCount;
        if (sortedKeys.length < n) {
            int cap = Math.max(n, sortedKeys.length * 2);
            sortedKeys = new long[cap];
            sortedDescs = new SectionDesc[cap];
            sortedResidents = new Resident[cap];
            sortedTmp = new Resident[cap];
        }
        Resident[] tmp = sortedTmp;
        for (int i = 0; i < n; i++) {
            tmp[i] = slotResidents[activeSlots[i]];
        }
        Arrays.sort(tmp, 0, n, (a, b) -> Long.compare(a.key, b.key));
        for (int i = 0; i < n; i++) {
            sortedResidents[i] = tmp[i];
            sortedKeys[i] = tmp[i].key;
            sortedDescs[i] = tmp[i].desc;
        }
        // Drop the scratch references so removed residents are not pinned by the reuse.
        Arrays.fill(tmp, 0, n, null);
        if (n < sortedCount) {
            Arrays.fill(sortedDescs, n, sortedCount, null);
            Arrays.fill(sortedResidents, n, sortedCount, null);
        }
        sortedCount = n;
        sortedDirty = false;
    }

    /**
     * One immutable residency view for the draw stage (W2): the key-ordered descriptors
     * with their layer ranges, translucent centroids and coplanar flags as parallel
     * arrays, all consistent under one generation. The arrays are freshly built per
     * snapshot and never mutated afterwards (a re-upload replaces the resident, not its
     * arrays), so the reader may retain the snapshot for a whole pass.
     */
    public record ResidentSnapshot(long generation, long translucentGeneration,
                                   SectionDesc[] descs, LayerRange[][] layers,
                                   float[][] translucentCentroids,
                                   boolean[] translucentCoplanar,
                                   int[][] axisFaceCounts,
                                   int[] sectionCoords) {
    }

    private int[] translucentSlotsCache;
    private long translucentSlotsCacheGeneration = -1L;

    /**
     * Slot indices of residents with translucent geometry, for the current
     * generation, built lazily on first demand and cached until the next
     * residency change. The only consumer is the translucent-only candidate
     * iteration in the draw stage, which engages only when GPU indirect
     * culling is active — so paths that never draw translucent-only
     * (integrated GPUs, where culling is off) never pay the build that
     * PR #576 originally charged to every snapshot rebuild.
     */
    public synchronized int[] translucentSlots() {
        if (translucentSlotsCache == null
                || translucentSlotsCacheGeneration != generation) {
            int count = 0;
            for (int i = 0; i < sortedCount; i++) {
                LayerRange tr = sortedResidents[i].layers[LAYER_TRANSLUCENT];
                if (tr != null && tr.axisQuadCount() + tr.generalQuadCount() > 0) {
                    count++;
                }
            }
            int[] slots = new int[count];
            int ti = 0;
            for (int i = 0; i < sortedCount && ti < count; i++) {
                LayerRange tr = sortedResidents[i].layers[LAYER_TRANSLUCENT];
                if (tr != null && tr.axisQuadCount() + tr.generalQuadCount() > 0) {
                    slots[ti++] = i;
                }
            }
            translucentSlotsCache = slots;
            translucentSlotsCacheGeneration = generation;
        }
        return translucentSlotsCache;
    }

    // Reusable scratch arrays for synchronized bucketAxisQuadsByFace (avoid per-upload GC churn).
    private byte[] bucketFaces = new byte[0];
    private int[] bucketDstOf = new int[0];
    private long[] bucketTmpAxis = new long[0];
    private int[] bucketTmpLight = new int[0];
    private short[] bucketTmpEntity = new short[0];
    private float[] bucketTmpMid = new float[0];
    private int[] bucketTmpMidBlock = new int[0];
    private final int[] bucketFaceCounts = new int[6];
    private final int[] bucketFaceOffsets = new int[6];

    /**
     * Stable O(N) 6-bucket counting sort of axis quads in {@code [quadStart, quadStart + count)}
     * by facing direction ({@code 0=+X, 1=-X, 2=+Y, 3=-Y, 4=+Z, 5=-Z}), keeping parallel
     * per-quad light and auxiliary columns in exact lockstep.
     */
    private void bucketAxisQuadsByFace(MemorySegment axisSegment, MemorySegment lightSegment,
                                       int quadStart, int count, int layer,
                                       int[] outFaceCounts, short[] mcEntityIds,
                                       float[] midTexCoords, int[] midBlock) {
        int baseIdx = layer * 6;
        int[] counts = bucketFaceCounts;
        int[] offsets = bucketFaceOffsets;
        Arrays.fill(counts, 0);
        Arrays.fill(offsets, 0);
        if (bucketFaces.length < count) {
            bucketFaces = new byte[count];
            bucketDstOf = new int[count];
        }
        byte[] faces = bucketFaces;
        int distinct = 0;
        for (int i = 0; i < count; i++) {
            int word0 = axisSegment.get(ValueLayout.JAVA_INT, (long) (quadStart + i) * 16L);
            int axis = (word0 >>> 18) & 3;
            int neg = (word0 >>> 20) & 1;
            int face = Math.min(5, axis * 2 + neg);
            faces[i] = (byte) face;
            if (counts[face]++ == 0) {
                distinct++;
            }
        }
        System.arraycopy(counts, 0, outFaceCounts, baseIdx, 6);
        if (distinct <= 1) {
            return;
        }
        int sum = 0;
        for (int f = 0; f < 6; f++) {
            offsets[f] = sum;
            sum += counts[f];
        }
        int[] dstOf = bucketDstOf;
        for (int i = 0; i < count; i++) {
            dstOf[i] = offsets[faces[i]]++;
        }
        if (bucketTmpAxis.length < count * 2) {
            bucketTmpAxis = new long[count * 2];
        }
        long[] tmpAxis = bucketTmpAxis;
        for (int i = 0; i < count; i++) {
            long srcOff = (long) (quadStart + i) * 16L;
            int d = dstOf[i] * 2;
            tmpAxis[d] = axisSegment.get(ValueLayout.JAVA_LONG, srcOff);
            tmpAxis[d + 1] = axisSegment.get(ValueLayout.JAVA_LONG, srcOff + 8L);
        }
        for (int i = 0; i < count; i++) {
            long dstOff = (long) (quadStart + i) * 16L;
            axisSegment.set(ValueLayout.JAVA_LONG, dstOff, tmpAxis[i * 2]);
            axisSegment.set(ValueLayout.JAVA_LONG, dstOff + 8L, tmpAxis[i * 2 + 1]);
        }
        if (lightSegment != null) {
            if (bucketTmpLight.length < count * 2) {
                bucketTmpLight = new int[count * 2];
            }
            int[] tmpLight = bucketTmpLight;
            for (int i = 0; i < count; i++) {
                long srcOff = (long) (quadStart + i) * 8L;
                int d = dstOf[i] * 2;
                tmpLight[d] = lightSegment.get(ValueLayout.JAVA_INT, srcOff);
                tmpLight[d + 1] = lightSegment.get(ValueLayout.JAVA_INT, srcOff + 4L);
            }
            for (int i = 0; i < count; i++) {
                long dstOff = (long) (quadStart + i) * 8L;
                lightSegment.set(ValueLayout.JAVA_INT, dstOff, tmpLight[i * 2]);
                lightSegment.set(ValueLayout.JAVA_INT, dstOff + 4L, tmpLight[i * 2 + 1]);
            }
        }
        if (mcEntityIds != null && quadStart + count <= mcEntityIds.length) {
            if (bucketTmpEntity.length < count) {
                bucketTmpEntity = new short[count];
            }
            short[] tmp = bucketTmpEntity;
            for (int i = 0; i < count; i++) {
                tmp[dstOf[i]] = mcEntityIds[quadStart + i];
            }
            System.arraycopy(tmp, 0, mcEntityIds, quadStart, count);
        }
        if (midTexCoords != null && (quadStart + count) * 2 <= midTexCoords.length) {
            if (bucketTmpMid.length < count * 2) {
                bucketTmpMid = new float[count * 2];
            }
            float[] tmp = bucketTmpMid;
            for (int i = 0; i < count; i++) {
                int s = (quadStart + i) * 2;
                int d = dstOf[i] * 2;
                tmp[d] = midTexCoords[s];
                tmp[d + 1] = midTexCoords[s + 1];
            }
            System.arraycopy(tmp, 0, midTexCoords, quadStart * 2, count * 2);
        }
        if (midBlock != null && (quadStart + count) * 4 <= midBlock.length) {
            if (bucketTmpMidBlock.length < count * 4) {
                bucketTmpMidBlock = new int[count * 4];
            }
            int[] tmp = bucketTmpMidBlock;
            for (int i = 0; i < count; i++) {
                int s = (quadStart + i) * 4;
                int d = dstOf[i] * 4;
                tmp[d] = midBlock[s];
                tmp[d + 1] = midBlock[s + 1];
                tmp[d + 2] = midBlock[s + 2];
                tmp[d + 3] = midBlock[s + 3];
            }
            System.arraycopy(tmp, 0, midBlock, quadStart * 4, count * 4);
        }
    }

    /**
     * The current resident snapshot, rebuilt lazily after a residency change (or a
     * requirements change, which rewrites descriptors in place) and shared until the
     * next one: the per-frame reader takes this one synchronized call instead of one
     * lookup per visible section.
     */
    public synchronized ResidentSnapshot snapshot() {
        if (cachedSnapshot == null || cachedSnapshot.generation() != generation) {
            ensureSorted();
            SectionDesc[] descs = new SectionDesc[sortedCount];
            LayerRange[][] layers = new LayerRange[sortedCount][];
            float[][] centroids = new float[sortedCount][];
            boolean[] coplanar = new boolean[sortedCount];
            int[][] faceCounts = new int[sortedCount][];
            int[] sectionCoords = new int[sortedCount * 3];
            for (int i = 0; i < sortedCount; i++) {
                Resident resident = sortedResidents[i];
                SectionDesc desc = resident.desc;
                descs[i] = desc;
                layers[i] = resident.layers;
                centroids[i] = resident.translucentCentroids;
                coplanar[i] = resident.translucentCoplanar;
                faceCounts[i] = resident.axisFaceCounts;
                int cBase = i * 3;
                sectionCoords[cBase] = desc.sectionX();
                sectionCoords[cBase + 1] = desc.sectionY();
                sectionCoords[cBase + 2] = desc.sectionZ();
            }
            cachedSnapshot = new ResidentSnapshot(generation, translucentGeneration,
                    descs, layers, centroids, coplanar, faceCounts, sectionCoords);
        }
        return cachedSnapshot;
    }

    /** Bumped only when an upload or removal touches a section carrying translucent quads. */
    public synchronized long translucentGeneration() {
        return translucentGeneration;
    }

    /** Inserts or replaces one resident in the key-ordered parallel arrays. */
    private void sortedPut(Resident resident) {
        long key = resident.key;
        int index = Arrays.binarySearch(sortedKeys, 0, sortedCount, key);
        if (index >= 0) {
            sortedDescs[index] = resident.desc;
            sortedResidents[index] = resident;
            return;
        }
        int insertion = -index - 1;
        if (sortedCount == sortedKeys.length) {
            sortedKeys = Arrays.copyOf(sortedKeys, sortedKeys.length * 2);
            sortedDescs = Arrays.copyOf(sortedDescs, sortedDescs.length * 2);
            sortedResidents = Arrays.copyOf(sortedResidents, sortedResidents.length * 2);
        }
        System.arraycopy(sortedKeys, insertion, sortedKeys, insertion + 1, sortedCount - insertion);
        System.arraycopy(sortedDescs, insertion, sortedDescs, insertion + 1, sortedCount - insertion);
        System.arraycopy(sortedResidents, insertion, sortedResidents, insertion + 1, sortedCount - insertion);
        sortedKeys[insertion] = key;
        sortedDescs[insertion] = resident.desc;
        sortedResidents[insertion] = resident;
        sortedCount++;
    }

    /** Removes one key from the key-ordered parallel arrays, if present. */
    private void sortedRemove(long key) {
        int index = Arrays.binarySearch(sortedKeys, 0, sortedCount, key);
        if (index < 0) {
            return;
        }
        int tail = sortedCount - index - 1;
        System.arraycopy(sortedKeys, index + 1, sortedKeys, index, tail);
        System.arraycopy(sortedDescs, index + 1, sortedDescs, index, tail);
        System.arraycopy(sortedResidents, index + 1, sortedResidents, index, tail);
        sortedCount--;
        sortedDescs[sortedCount] = null;
        sortedResidents[sortedCount] = null;
    }


    private static int countOverlaps(java.util.List<long[]> ranges) {
        ranges.sort(java.util.Comparator.comparingLong(r -> r[0]));
        int overlaps = 0;
        long maxEnd = -1L;
        for (long[] range : ranges) {
            if (range[0] < maxEnd) {
                overlaps++;
            }
            maxEnd = Math.max(maxEnd, range[1]);
        }
        return overlaps;
    }


    /** The residency generation: unchanged while no section was uploaded or removed. */
    public synchronized long generation() {
        return generation;
    }

    private void recordSectionChange(int sectionX, int sectionY, int sectionZ) {
        int slot = changeRingCursor & CHANGE_RING_MASK;
        changeRingGen[slot] = generation;
        changeRingX[slot] = sectionX;
        changeRingY[slot] = sectionY;
        changeRingZ[slot] = sectionZ;
        changeRingCursor = (changeRingCursor + 1) & CHANGE_RING_MASK;
    }

    /**
     * Whether any section uploaded or removed strictly after {@code sinceGeneration} has a
     * bounding sphere intersecting the sphere of {@code radiusBlocks} around
     * {@code (camX, camY, camZ)}. Conservatively returns {@code true} if more than
     * {@link #CHANGE_RING_SIZE} mutations occurred since {@code sinceGeneration}.
     */
    public synchronized boolean hasChangeWithin(long sinceGeneration,
                                                double camX, double camY, double camZ,
                                                double radiusBlocks) {
        if (generation == sinceGeneration) {
            return false;
        }
        long delta = generation - sinceGeneration;
        if (delta < 0L || delta > CHANGE_RING_SIZE) {
            return true;
        }
        double limit = Math.max(0.0, radiusBlocks) + SECTION_HALF_DIAGONAL;
        double limitSq = limit * limit;
        for (int i = 1; i <= (int) delta; i++) {
            int slot = (changeRingCursor - i) & CHANGE_RING_MASK;
            if (changeRingGen[slot] <= sinceGeneration) {
                continue;
            }
            double cx = changeRingX[slot] * 16.0 + 8.0;
            double cy = changeRingY[slot] * 16.0 + 8.0;
            double cz = changeRingZ[slot] * 16.0 + 8.0;
            double dx = cx - camX;
            double dy = cy - camY;
            double dz = cz - camZ;
            if (dx * dx + dy * dy + dz * dz <= limitSq) {
                return true;
            }
        }
        return false;
    }

    /**
     * The per-layer ranges of a resident section, WITHOUT the defensive copy
     * {@link #layerRanges} makes: the draw stage reads them on the render thread inside the
     * store's own call frame and never retains or mutates the array.
     */
    public synchronized LayerRange[] layerRangesRef(int sectionX, int sectionY, int sectionZ) {
        Resident resident = sections.get(sectionKey(sectionX, sectionY, sectionZ));
        return resident == null ? null : resident.layers;
    }

    /**
     * The retained section-local centroids of a resident section's translucent quads:
     * three floats per quad, the axis quads first (in slab order), then the general quads
     * (in slab order) - the same sequence the translucent {@link LayerRange} pair walks.
     * The array is the resident's own; callers must not mutate it. Null when the section
     * is not resident; an empty array when it carries no translucent quads.
     */
    public synchronized float[] translucentCentroidsRef(int sectionX, int sectionY, int sectionZ) {
        Resident resident = sections.get(sectionKey(sectionX, sectionY, sectionZ));
        return resident == null ? null : resident.translucentCentroids;
    }

    /**
     * The translucent ordering data of one upload: the BH-02 per-quad centroids plus
     * the W2 coplanar flag, reduced from the upload's own CPU-side arrays.
     */
    public record TranslucentMeta(float[] centroids, boolean coplanar) {
        private static final TranslucentMeta EMPTY = new TranslucentMeta(new float[0], true);
    }

    /** Plane-agreement tolerance for a general quad's corners (W2 design). */
    private static final float COPLANAR_EPSILON = 1.0e-3f;

    /** Object-form reduction: the geometry's translucent layer lists, in slab order. */
    private static TranslucentMeta translucentMeta(List<PackedAxisQuad> axisQuads,
                                                   List<GeneralQuad> generalQuads) {
        int axisCount = axisQuads.size();
        int generalCount = generalQuads.size();
        if (axisCount + generalCount == 0) {
            return TranslucentMeta.EMPTY;
        }
        float[] centroids = new float[(axisCount + generalCount) * 3];
        PlaneTracker plane = new PlaneTracker();
        for (int i = 0; i < axisCount; i++) {
            axisCentroid(axisQuads.get(i), centroids, i * 3, plane);
        }
        for (int i = 0; i < generalCount; i++) {
            GeneralQuad quad = generalQuads.get(i);
            generalCentroid(quad.cornerX(0), quad.cornerY(0), quad.cornerZ(0),
                    quad.cornerX(1), quad.cornerY(1), quad.cornerZ(1),
                    quad.cornerX(2), quad.cornerY(2), quad.cornerZ(2),
                    quad.cornerX(3), quad.cornerY(3), quad.cornerZ(3),
                    centroids, (axisCount + i) * 3, plane);
        }
        return new TranslucentMeta(centroids, plane.coplanar());
    }

    /**
     * Raw-form reduction: the carrier's translucent words (four ints per axis quad) and
     * corner positions (twelve floats per general quad), both plain Java arrays.
     */
    private static TranslucentMeta translucentMeta(int[] axisWords, int axisCount,
                                                   float[] generalPositions, int generalCount) {
        if (axisCount + generalCount == 0) {
            return TranslucentMeta.EMPTY;
        }
        float[] centroids = new float[(axisCount + generalCount) * 3];
        PlaneTracker plane = new PlaneTracker();
        reduceRawAxis(axisWords, axisCount, centroids, plane);
        for (int i = 0; i < generalCount; i++) {
            int base = i * 12;
            generalCentroid(generalPositions[base], generalPositions[base + 1],
                    generalPositions[base + 2], generalPositions[base + 3],
                    generalPositions[base + 4], generalPositions[base + 5],
                    generalPositions[base + 6], generalPositions[base + 7],
                    generalPositions[base + 8], generalPositions[base + 9],
                    generalPositions[base + 10], generalPositions[base + 11],
                    centroids, (axisCount + i) * 3, plane);
        }
        return new TranslucentMeta(centroids, plane.coplanar());
    }

    /** Reduces a completed worker mesh before publishing it to the upload thread. */
    public static TranslucentMeta reducePackedTranslucent(int[] axisWords, int axisCount,
                                                         int[] generalWords, int generalCount) {
        if (axisCount + generalCount == 0) {
            return TranslucentMeta.EMPTY;
        }
        float[] centroids = new float[(axisCount + generalCount) * 3];
        PlaneTracker plane = new PlaneTracker();
        reduceRawAxis(axisWords, axisCount, centroids, plane);
        for (int i = 0; i < generalCount; i++) {
            int base = i * GeneralQuad.WORD_COUNT;
            generalCentroid(Float.intBitsToFloat(generalWords[base]),
                    Float.intBitsToFloat(generalWords[base + 1]), Float.intBitsToFloat(generalWords[base + 2]),
                    Float.intBitsToFloat(generalWords[base + 3]), Float.intBitsToFloat(generalWords[base + 4]),
                    Float.intBitsToFloat(generalWords[base + 5]), Float.intBitsToFloat(generalWords[base + 6]),
                    Float.intBitsToFloat(generalWords[base + 7]), Float.intBitsToFloat(generalWords[base + 8]),
                    Float.intBitsToFloat(generalWords[base + 9]), Float.intBitsToFloat(generalWords[base + 10]),
                    Float.intBitsToFloat(generalWords[base + 11]), centroids, (axisCount + i) * 3, plane);
        }
        return new TranslucentMeta(centroids, plane.coplanar());
    }

    private static void reduceRawAxis(int[] axisWords, int axisCount, float[] centroids, PlaneTracker plane) {
        // #1822: decode word0/word1 straight out of the array. The previous form
        // materialised one PackedAxisQuad record per quad (plus a MemorySegment
        // wrapper per call) on the per-build worker path; the centroid derivation
        // reads only the min corner, the axis and the two extents, all of which
        // live in word0/word1, so the record was pure transient churn.
        for (int i = 0; i < axisCount; i++) {
            axisCentroid(axisWords[i * 4], axisWords[i * 4 + 1], centroids, i * 3, plane);
        }
    }

    /**
     * One axis quad's centroid, following the vertex shader's parametrization exactly
     * (the derivation the deleted slab read-back used, value for value): the quad lies
     * in the plane at its min corner along its axis, and spans {@code extentU} /
     * {@code extentV} along the other two axes (axis 0: U is Z and V is Y; axis 1: U is
     * X and V is Z; axis 2: U is X and V is Y), so the centre is the min corner plus
     * half-extents off the plane. The quad's plane also joins the coplanar test.
     */
    private static void axisCentroid(PackedAxisQuad quad, float[] centroids, int base,
                                     PlaneTracker plane) {
        axisCentroid(quad.word0(), quad.word1(), centroids, base, plane);
    }

    /**
     * The word form of {@link #axisCentroid(PackedAxisQuad, float[], int, PlaneTracker)}:
     * the field decodes are {@link PackedAxisQuad}'s own (min corner and axis in
     * word 0, extents in word 1), so the values are identical by construction.
     */
    private static void axisCentroid(int word0, int word1, float[] centroids, int base,
                                     PlaneTracker plane) {
        int minX = word0 & 0x3F;
        int minY = (word0 >>> 6) & 0x3F;
        int minZ = (word0 >>> 12) & 0x3F;
        int axis = (word0 >>> 18) & 0x3;
        double halfU = ((word1 & 0xF) + 1) / 2.0;
        double halfV = (((word1 >>> 6) & 0xF) + 1) / 2.0;
        switch (axis) {
            case 0 -> {
                centroids[base] = minX;
                centroids[base + 1] = (float) (minY + halfV);
                centroids[base + 2] = (float) (minZ + halfU);
            }
            case 1 -> {
                centroids[base] = (float) (minX + halfU);
                centroids[base + 1] = minY;
                centroids[base + 2] = (float) (minZ + halfV);
            }
            default -> {
                centroids[base] = (float) (minX + halfU);
                centroids[base + 1] = (float) (minY + halfV);
                centroids[base + 2] = minZ;
            }
        }
        plane.add(axis,
                axis == 0 ? minX : axis == 1 ? minY : minZ,
                true);
    }

    /** One general quad's centroid: the mean of the four corners, accumulated in double as before. */
    private static void generalCentroid(float x0, float y0, float z0,
                                        float x1, float y1, float z1,
                                        float x2, float y2, float z2,
                                        float x3, float y3, float z3,
                                        float[] centroids, int base, PlaneTracker plane) {
        double cx = 0.0;
        double cy = 0.0;
        double cz = 0.0;
        cx += x0;
        cy += y0;
        cz += z0;
        cx += x1;
        cy += y1;
        cz += z1;
        cx += x2;
        cy += y2;
        cz += z2;
        cx += x3;
        cy += y3;
        cz += z3;
        centroids[base] = (float) (cx / 4.0);
        centroids[base + 1] = (float) (cy / 4.0);
        centroids[base + 2] = (float) (cz / 4.0);
        plane.addGeneral(x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3);
    }

    /**
     * The one plane a translucent layer's quads must share for the layer to count as
     * coplanar (W2): the first quad fixes the plane (axis + coordinate) and every
     * later quad must lie on it. Axis-quad plane coordinates compare exactly - they
     * come out of the same mesher arithmetic - while a comparison involving a general
     * quad allows the corner tolerance. A layer of at most one quad is trivially
     * coplanar. Every doubt resolves to not coplanar: a false verdict only costs the
     * per-quad sort, while a wrong coplanar verdict would skip a sort that mattered.
     */
    private static final class PlaneTracker {
        private int axis = -1;
        private float coord;
        private boolean exact;
        private boolean coplanar = true;

        void add(int quadAxis, float planeCoord, boolean planeExact) {
            if (!coplanar) {
                return;
            }
            if (axis < 0) {
                axis = quadAxis;
                coord = planeCoord;
                exact = planeExact;
                return;
            }
            if (quadAxis != axis) {
                coplanar = false;
            } else if (exact && planeExact) {
                if (planeCoord != coord) {
                    coplanar = false;
                }
            } else if (Math.abs(planeCoord - coord) > COPLANAR_EPSILON) {
                coplanar = false;
            }
        }

        /** A general quad's plane is the axis its four corners share, if they share one. */
        void addGeneral(float x0, float y0, float z0,
                        float x1, float y1, float z1,
                        float x2, float y2, float z2,
                        float x3, float y3, float z3) {
            if (!coplanar) {
                return;
            }
            if (within(x0, x1) && within(x0, x2) && within(x0, x3)) {
                add(0, x0, false);
            } else if (within(y0, y1) && within(y0, y2) && within(y0, y3)) {
                add(1, y0, false);
            } else if (within(z0, z1) && within(z0, z2) && within(z0, z3)) {
                add(2, z0, false);
            } else {
                coplanar = false;
            }
        }

        private static boolean within(float a, float b) {
            return Math.abs(a - b) <= COPLANAR_EPSILON;
        }

        boolean coplanar() {
            return coplanar;
        }
    }

    /**
     * The same live ranges as {@link #layerRangesRef(int, int, int)}, addressed by the packed
     * section key: the cull rebuild already holds each descriptor's key, so it binary-searches
     * the key-ordered arrays instead of hashing a boxed key through the residency map.
     */
    public synchronized LayerRange[] layerRangesRef(long key) {
        Resident resident = sections.get(key);
        return resident == null ? null : resident.layers;
    }

    public long axisUsedBytes() {
        return axisRegion.usedBytes();
    }

    public long generalUsedBytes() {
        return generalRegion.usedBytes();
    }

    public long auxUsedBytes() {
        return auxRegion.usedBytes();
    }

    /** Axis-slab bytes parked in deferred releases not yet collected (#3484). */
    public long axisPendingFreeBytes() {
        return axisRegion.pendingFreeBytes();
    }

    /** General-slab bytes parked in deferred releases not yet collected (#3484). */
    public long generalPendingFreeBytes() {
        return generalRegion.pendingFreeBytes();
    }

    /** Auxiliary-slab bytes parked in deferred releases not yet collected (#3484). */
    public long auxPendingFreeBytes() {
        return auxRegion.pendingFreeBytes();
    }

    /** Uploads the axis slab turned away (D11-a refusal split). */
    public synchronized long refusedAxis() {
        return refusedAxis;
    }

    /** Uploads the general slab turned away (D11-a refusal split). */
    public synchronized long refusedGeneral() {
        return refusedGeneral;
    }

    /** Uploads the auxiliary slab turned away (D11-a refusal split). */
    public synchronized long refusedAux() {
        return refusedAux;
    }

    public SlabSpace axisSpace() {
        return axisSpace;
    }

    public SlabSpace generalSpace() {
        return generalSpace;
    }

    public SlabSpace auxSpace() {
        return auxSpace;
    }

    private void releaseRanges(Resident resident, long timelineValue) {
        if (resident.axisBytes > 0L) {
            axisRegion.releaseDeferred(resident.desc.axisSlabOffset(), resident.axisBytes, timelineValue);
        }
        if (resident.generalBytes > 0L) {
            generalRegion.releaseDeferred(resident.desc.generalSlabOffset(), resident.generalBytes, timelineValue);
        }
        if (resident.auxBytes > 0L && resident.desc.hasAuxiliaryColumn()) {
            auxRegion.releaseDeferred((long) resident.desc.mcEntityBase() * 2L, resident.auxBytes, timelineValue);
        }
        if (resident.lightBytes > 0L) {
            auxRegion.releaseDeferred((long) resident.desc.lightDataBase() * 4L, resident.lightBytes,
                    timelineValue);
        }
        if (resident.midBytes > 0L && resident.desc.hasMidTexCoordColumn()) {
            auxRegion.releaseDeferred((long) resident.desc.midTexCoordBase() * 8L, resident.midBytes,
                    timelineValue);
        }
        if (resident.midBlockBytes > 0L && resident.desc.hasMidBlockColumn()) {
            auxRegion.releaseDeferred((long) resident.desc.midBlockBase() * 4L,
                    resident.midBlockBytes, timelineValue);
        }
    }

    private static SectionDesc withAux(SectionDesc desc, int mcEntityBase) {
        return new SectionDesc(desc.sectionX(), desc.sectionY(), desc.sectionZ(), desc.flags(),
                desc.axisSlabOffset(), desc.generalSlabOffset(), desc.axisQuadCount(),
                desc.generalQuadCount(), desc.lightDataBase(), mcEntityBase, desc.midTexCoordBase(),
                desc.midBlockBase());
    }

    private static SectionDesc withMid(SectionDesc desc, int midTexCoordBase) {
        return new SectionDesc(desc.sectionX(), desc.sectionY(), desc.sectionZ(), desc.flags(),
                desc.axisSlabOffset(), desc.generalSlabOffset(), desc.axisQuadCount(),
                desc.generalQuadCount(), desc.lightDataBase(), desc.mcEntityBase(), midTexCoordBase,
                desc.midBlockBase());
    }

    private static SectionDesc withMidBlock(SectionDesc desc, int midBlockBase) {
        return new SectionDesc(desc.sectionX(), desc.sectionY(), desc.sectionZ(), desc.flags(),
                desc.axisSlabOffset(), desc.generalSlabOffset(), desc.axisQuadCount(),
                desc.generalQuadCount(), desc.lightDataBase(), desc.mcEntityBase(),
                desc.midTexCoordBase(), midBlockBase);
    }
}
