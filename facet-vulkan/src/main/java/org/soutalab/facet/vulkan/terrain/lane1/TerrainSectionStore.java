package org.soutalab.facet.vulkan.terrain.lane1;

import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.core.geometry.PackedAxisQuad;
import org.soutalab.facet.core.geometry.SectionDesc;
import org.soutalab.facet.core.shader.TerrainVertexRequirements;
import org.soutalab.facet.vulkan.FramePassTimings;
import org.soutalab.facet.vulkan.SectionQuadCensus;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
    /** Cached immutable resident snapshot for the draw stage, rebuilt lazily (W2). */
    private ResidentSnapshot cachedSnapshot;
    /**
     * The resident keys and descriptors in key order, maintained incrementally: uploads and
     * removals insert/delete at the binary-searched position (one memmove per change)
     * instead of re-sorting the whole resident set on every generation change - during a
     * load stream the generation changes every frame, so the old stream().sorted() pass
     * over ~2,900 sections ran per frame (S2-b-perf CPU-4).
     */
    private long[] sortedKeys = new long[64];
    private SectionDesc[] sortedDescs = new SectionDesc[64];
    private Resident[] sortedResidents = new Resident[64];
    private int sortedCount;

    private static final class Resident {
        final long key;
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

    private final SlabSpace axisSpace;
    private final SlabSpace generalSpace;
    private final SlabSpace auxSpace;
    private final SlabRegion axisRegion;
    private final SlabRegion generalRegion;
    private final SlabRegion auxRegion;
    private final Map<Long, Resident> sections = new HashMap<>();
    private TerrainVertexRequirements requirements = TerrainVertexRequirements.NONE;
    /** Upload refusals split by the region that could not fit (D11-a instrument). */
    private long refusedAxis;
    private long refusedGeneral;
    private long refusedAux;

    /**
     * @param axisSpace    slab space for the 16 B axis quads
     * @param generalSpace slab space for the 84 B general quads
     * @param auxSpace     slab space for the auxiliary columns (mc_Entity, corner light, mid-texcoord)
     */
    public TerrainSectionStore(SlabSpace axisSpace, SlabSpace generalSpace, SlabSpace auxSpace) {
        this.axisSpace = axisSpace;
        this.generalSpace = generalSpace;
        this.auxSpace = auxSpace;
        this.axisRegion = new SlabRegion(axisSpace.capacity());
        this.generalRegion = new SlabRegion(generalSpace.capacity());
        this.auxRegion = new SlabRegion(auxSpace.capacity());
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
     * print seat through the frontend; returns false when the section is not resident.
     */
    public synchronized boolean capturePresentedSlab(int sectionX, int sectionY, int sectionZ) {
        Resident resident = sections.get(sectionKey(sectionX, sectionY, sectionZ));
        if (resident == null || resident.desc == null) {
            return false;
        }
        int axisCount = resident.desc.axisQuadCount();
        java.util.Map<Long, Integer> aggregation = new java.util.HashMap<>();
        if (axisCount > 0) {
            MemorySegment segment = axisSpace.segment(resident.desc.axisSlabOffset(),
                    (long) axisCount * PackedAxisQuad.BYTE_SIZE);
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
     * resident.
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
            MemorySegment segment = generalSpace.segment(resident.desc.generalSlabOffset(),
                    (long) generalCount * GeneralQuad.BYTE_SIZE);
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
        int[] cornerLight = geometry.cornerLight();
        return doUpload(sectionX, sectionY, sectionZ, axisCounts, generalCounts,
                geometry.mcEntityIds(), geometry.midTexCoords(),
                geometry.midBlock(), new LightWriter() {
                    @Override
                    public void writeLight(MemorySegment segment) {
                        if (cornerLight.length > 0) {
                            MemorySegment.copy(cornerLight, 0, segment, ValueLayout.JAVA_INT,
                                    0L, cornerLight.length);
                        }
                    }
                }, new LayerWriter() {
                    @Override
                    public void writeAxis(MemorySegment segment, int layer, int quadCursor, int count) {
                        List<PackedAxisQuad> axis = geometry.axisLayer(layer);
                        for (int i = 0; i < count; i++) {
                            axis.get(i).writeTo(segment,
                                    (long) (quadCursor + i) * PackedAxisQuad.BYTE_SIZE);
                        }
                    }

                    @Override
                    public void writeGeneral(MemorySegment segment, int layer, int quadCursor, int count) {
                        List<GeneralQuad> general = geometry.generalLayer(layer);
                        for (int i = 0; i < count; i++) {
                            general.get(i).writeTo(segment,
                                    (long) (quadCursor + i) * GeneralQuad.BYTE_SIZE);
                        }
                    }

                    @Override
                    public TranslucentMeta translucentMeta() {
                        return TerrainSectionStore.translucentMeta(
                                geometry.axisLayer(LAYER_TRANSLUCENT),
                                geometry.generalLayer(LAYER_TRANSLUCENT));
                    }
                }, timelineValue);
    }

    /**
     * The raw upload (S2-b-perf CPU-4): the same residency change as {@link #upload}, but the
     * geometry arrives as the mesher's backing arrays ({@link SectionGeometryRaw}) and is
     * bulk-copied into the slab - axis words in one copy per layer, general quads as a
     * positions copy plus a meta copy each (the meta words are exactly the slab's bytes
     * 48..83). No per-quad objects are materialised. The carrier's arrays are borrowed:
     * everything the store keeps is copied out before this method returns.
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
        LightWriter lightWriter;
        if (!raw.hasCornerLight()) {
            lightWriter = segment -> {
            };
        } else {
            lightWriter = segment -> {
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
            };
        }
        return doUpload(sectionX, sectionY, sectionZ, raw.axisCounts(), raw.generalCounts(),
                raw.concatenatedAux(), raw.midTexCoords(),
                raw.midBlockColumn(), lightWriter, new LayerWriter() {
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
                }, timelineValue);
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

    private SectionDesc doUpload(int sectionX, int sectionY, int sectionZ,
                                 int[] axisCounts, int[] generalCounts, short[] mcEntityIds,
                                 float[] midTexCoords, int[] midBlock,
                                 LightWriter lightWriter, LayerWriter writer, long timelineValue) {
        long key = sectionKey(sectionX, sectionY, sectionZ);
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
            axisOffset = axisBytes == 0L ? 0L : axisRegion.allocate(axisBytes, AXIS_ALIGNMENT);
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
            if (midBytes > 0L && midOffset < 0L) {
                refusedAux++;
            }
            if (midBlockBytes > 0L && midBlockOffset < 0L) {
                refusedAux++;
            }
            if (axisBytes > 0L && axisOffset >= 0L) {
                axisRegion.releaseDeferred(axisOffset, axisBytes, timelineValue);
            }
            if (generalBytes > 0L && generalOffset >= 0L) {
                generalRegion.releaseDeferred(generalOffset, generalBytes, timelineValue);
            }
            if (auxBytes > 0L && auxOffset >= 0L) {
                auxRegion.releaseDeferred(auxOffset, auxAllocBytes, timelineValue);
            }
            if (lightBytes > 0L && lightOffset >= 0L) {
                auxRegion.releaseDeferred(lightOffset, lightBytes, timelineValue);
            }
            if (midBytes > 0L && midOffset >= 0L) {
                auxRegion.releaseDeferred(midOffset, midBytes, timelineValue);
            }
            if (midBlockBytes > 0L && midBlockOffset >= 0L) {
                auxRegion.releaseDeferred(midBlockOffset, midBlockBytes, timelineValue);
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
        resident.mcEntityIds = mcEntityIds == null ? null : mcEntityIds.clone();
        resident.midTexCoords = midTexCoords == null ? null : midTexCoords.clone();
        resident.midBlock = midBlock == null ? null : midBlock.clone();

        MemorySegment axisSegment = axisBytes == 0L ? null : axisSpace.segment(axisOffset, axisBytes);
        MemorySegment generalSegment = generalBytes == 0L ? null
                : generalSpace.segment(generalOffset, generalBytes);
        int axisCursor = 0;
        int generalCursor = 0;
        FramePassTimings.begin("stSlabWrite");
        try {
            for (int layer = 0; layer < LAYER_COUNT; layer++) {
                resident.layers[layer] = new LayerRange(axisCursor, axisCounts[layer],
                        generalCursor, generalCounts[layer]);
                writer.writeAxis(axisSegment, layer, axisCursor, axisCounts[layer]);
                writer.writeGeneral(generalSegment, layer, generalCursor, generalCounts[layer]);
                axisCursor += axisCounts[layer];
                generalCursor += generalCounts[layer];
            }
            if (generalBytes > 0L) {
                generalSpace.flushRange(generalOffset, generalBytes);
            }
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
        TranslucentMeta translucentMeta = writer.translucentMeta();
        resident.translucentCentroids = translucentMeta.centroids();
        resident.translucentCoplanar = translucentMeta.coplanar();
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
        MemorySegment lightSegment = null;
        if (lightBytes > 0L) {
            lightSegment = auxSpace.segment(lightOffset, lightBytes);
            lightWriter.writeLight(lightSegment);
            lightDataBase = (int) (lightOffset / 4L);
        }
        // 6-direction face bucketing for SOLID & CUTOUT axis quads (coarse backface culling):
        // reorder axis quads (and parallel light / aux arrays) by face (+X,-X,+Y,-Y,+Z,-Z).
        if (axisSegment != null) {
            for (int layer = 0; layer < LAYER_TRANSLUCENT; layer++) {
                LayerRange lr = resident.layers[layer];
                if (lr != null && lr.axisQuadCount() > 0) {
                    bucketAxisQuadsByFace(axisSegment, lightSegment, lr.axisQuadOffset(),
                            lr.axisQuadCount(), layer, resident.axisFaceCounts,
                            resident.mcEntityIds, resident.midTexCoords, resident.midBlock);
                }
            }
            if (axisBytes > 0L) {
                axisSpace.flushRange(axisOffset, axisBytes);
            }
        }
        if (lightSegment != null) {
            auxSpace.flushRange(lightOffset, lightBytes);
        }
        int mcEntityBase = SectionDesc.NO_AUXILIARY;
        if (auxOffset >= 0L) {
            MemorySegment auxSegment = auxSpace.segment(auxOffset, auxAllocBytes);
            MemorySegment.copy(resident.mcEntityIds, 0, auxSegment, ValueLayout.JAVA_SHORT, 0L,
                    resident.mcEntityIds.length);
            auxSpace.flushRange(auxOffset, auxAllocBytes);
            mcEntityBase = (int) (auxOffset / 2L);
        }

        int midTexCoordBase = SectionDesc.NO_MID_TEXCOORD;
        if (midOffset >= 0L) {
            MemorySegment midSegment = auxSpace.segment(midOffset, midBytes);
            MemorySegment.copy(resident.midTexCoords, 0, midSegment, ValueLayout.JAVA_FLOAT, 0L,
                    resident.midTexCoords.length);
            auxSpace.flushRange(midOffset, midBytes);
            midTexCoordBase = (int) (midOffset / 8L);
        }
        int midBlockBase = SectionDesc.NO_MID_BLOCK;
        if (midBlockOffset >= 0L) {
            MemorySegment midBlockSegment = auxSpace.segment(midBlockOffset, midBlockBytes);
            MemorySegment.copy(resident.midBlock, 0, midBlockSegment, ValueLayout.JAVA_INT, 0L,
                    resident.midBlock.length);
            auxSpace.flushRange(midBlockOffset, midBlockBytes);
            midBlockBase = (int) (midBlockOffset / 4L);
        }
        FramePassTimings.end("stSlabWrite");
        resident.desc = new SectionDesc(sectionX, sectionY, sectionZ, 0,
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
            sortedPut(resident);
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
        generation++;
        recordSectionChange(sectionX, sectionY, sectionZ);
        cachedDescriptors = null;
        cachedSnapshot = null;
        long key = sectionKey(sectionX, sectionY, sectionZ);
        Resident previous = sections.remove(key);
        if (previous == null) {
            return false;
        }
        LayerRange removedTranslucent = previous.layers[LAYER_TRANSLUCENT];
        if (removedTranslucent.axisQuadCount() + removedTranslucent.generalQuadCount() > 0) {
            translucentGeneration++;
        }
        sortedRemove(key);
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
        // cached snapshot (which carries them) must not survive the switch.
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
                            MemorySegment.copy(ids, 0, auxSegment, ValueLayout.JAVA_SHORT, 0L,
                                    ids.length);
                            auxSpace.flushRange(auxOffset, auxAllocBytes);
                            resident.auxBytes = auxAllocBytes;
                            resident.desc = withAux(resident.desc, (int) (auxOffset / 2L));
                            sortedPut(resident);
                        }
                        // slab pressure: stays unarmed rather than failing the pack switch
                    }
                    // no source data: the section stays unarmed (fallback id 0), never garbage
                } else if (resident.desc.hasAuxiliaryColumn()) {
                    auxRegion.releaseDeferred((long) resident.desc.mcEntityBase() * 2L, resident.auxBytes,
                            timelineValue);
                    resident.auxBytes = 0L;
                    resident.desc = withAux(resident.desc, SectionDesc.NO_AUXILIARY);
                    sortedPut(resident);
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
                            sortedPut(resident);
                        }
                        // slab pressure: stays unarmed rather than failing the pack switch
                    }
                    // no source data: the section stays unarmed (NO_MID_TEXCOORD), never garbage
                } else if (resident.desc.hasMidTexCoordColumn()) {
                    auxRegion.releaseDeferred((long) resident.desc.midTexCoordBase() * 8L,
                            resident.midBytes, timelineValue);
                    resident.midBytes = 0L;
                    resident.desc = withMid(resident.desc, SectionDesc.NO_MID_TEXCOORD);
                    sortedPut(resident);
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
                            sortedPut(resident);
                        }
                        // slab pressure: stays unarmed rather than failing the pack switch
                    }
                    // no source data: the section stays unarmed (NO_MID_BLOCK), never garbage
                } else if (resident.desc.hasMidBlockColumn()) {
                    auxRegion.releaseDeferred((long) resident.desc.midBlockBase() * 4L,
                            resident.midBlockBytes, timelineValue);
                    resident.midBlockBytes = 0L;
                    resident.desc = withMidBlock(resident.desc, SectionDesc.NO_MID_BLOCK);
                    sortedPut(resident);
                }
            }
        }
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

    /** Snapshot of the resident descriptors, in key order - the cull stage's CPU-side input. */
    public synchronized List<SectionDesc> descriptors() {
        if (cachedDescriptors == null) {
            cachedDescriptors = List.of(Arrays.copyOf(sortedDescs, sortedCount));
        }
        return cachedDescriptors;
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
        int[] counts = new int[6];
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
        int[] offsets = new int[6];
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
        if (axisCount > 0) {
            MemorySegment words = MemorySegment.ofArray(axisWords);
            for (int i = 0; i < axisCount; i++) {
                axisCentroid(PackedAxisQuad.readFrom(words,
                        (long) i * PackedAxisQuad.BYTE_SIZE), centroids, i * 3, plane);
            }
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
        double halfU = quad.extentU() / 2.0;
        double halfV = quad.extentV() / 2.0;
        switch (quad.axis()) {
            case 0 -> {
                centroids[base] = quad.minX();
                centroids[base + 1] = (float) (quad.minY() + halfV);
                centroids[base + 2] = (float) (quad.minZ() + halfU);
            }
            case 1 -> {
                centroids[base] = (float) (quad.minX() + halfU);
                centroids[base + 1] = quad.minY();
                centroids[base + 2] = (float) (quad.minZ() + halfV);
            }
            default -> {
                centroids[base] = (float) (quad.minX() + halfU);
                centroids[base + 1] = (float) (quad.minY() + halfV);
                centroids[base + 2] = quad.minZ();
            }
        }
        plane.add(quad.axis(),
                quad.axis() == 0 ? quad.minX() : quad.axis() == 1 ? quad.minY() : quad.minZ(),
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
        int index = Arrays.binarySearch(sortedKeys, 0, sortedCount, key);
        return index >= 0 ? sortedResidents[index].layers : null;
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
