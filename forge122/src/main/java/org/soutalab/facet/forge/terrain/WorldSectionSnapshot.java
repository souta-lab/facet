package org.soutalab.facet.forge.terrain;

import it.unimi.dsi.fastutil.bytes.ByteList;
import it.unimi.dsi.fastutil.floats.FloatList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

import java.util.Arrays;

/**
 * One 16&sup3; section plus its 1-block apron, captured into flat primitive arrays (design
 * V040-FINAL-PLAN section 2.1: "18&sup3; flat arrays, zero allocation"). The apron exists so
 * face culling, light sampling and the leaf predicates read neighbours without ever going back
 * to the world; everything the mesher needs is in these arrays.
 * <p>
 * Layout: cell index {@code x + 18 * (z + 18 * y)} over snapshot coordinates 0..17; the inner
 * section occupies 1..16 on each axis. The arrays are reused for every fill. The primitive map for extra tint indices is
 * allocated lazily when a model first uses an index other than zero.
 * <p>
 * Contents per cell:
 * <ul>
 *   <li>{@code states}: the block-state table index (see {@link BlockFaceData}); 0 is air.</li>
 *   <li>{@code fluids}: the fluidlogged fluid's state table index, or 0 when the cell holds no
 *       logged fluid. Filled only when the Fluidlogged API is present (the scanner's probe).</li>
 *   <li>{@code blockLight} / {@code skyLight}: the cell's light levels, 0..15.</li>
 *   <li>{@code tintRgb}: the block's resolved tint colour as {@code 0xRRGGBB}, or
 *       {@link #NO_TINT} when the block takes no tint at this position. The scanner resolves
 *       biome and colour-handler tints so the mesher never calls back into the game.</li>
 * </ul>
 */
public final class WorldSectionSnapshot {
    public static final int SIZE = 18;
    public static final int INNER = 16;
    public static final int VOLUME = SIZE * SIZE * SIZE;
    public static final int NO_TINT = -1;

    private String[] ctmBiomes;

    void enableCtmBiomes() {
        if (ctmBiomes == null) {
            ctmBiomes = new String[VOLUME];
        }
    }

    void setCtmBiome(int i, String biome) {
        ctmBiomes[i] = biome;
    }

    String ctmBiome(int i) {
        return ctmBiomes == null ? null : ctmBiomes[i];
    }

    private int sectionX;
    private int sectionY;
    private int sectionZ;

    private final int[] states = new int[VOLUME];
    private final int[] fluids = new int[VOLUME];
    private final byte[] blockLight = new byte[VOLUME];
    private final byte[] skyLight = new byte[VOLUME];
    private boolean hasSkyLight = true;
    private final int[] tintRgb = new int[VOLUME];
    private Long2IntOpenHashMap extraTints;
    private int[] fluidTints;
    private final boolean[] neighborBrightness = new boolean[VOLUME];

    // The CTM mod pillar connection masks (#2006): for a cell whose state shows a
    // ctmv/pillar texture, the 6-bit same-state neighbour mask the scanner recorded
    // while filling (bit 1 << facing), ring cells included, so the mesher can decide
    // a pillar next to the section edge without widening the 18^3 snapshot. Lazily
    // allocated and partial-write like the dynamic store: a section with no pillar
    // cell never pays for it, and only the cells a fill wrote are cleared by the next.
    // -1 is no mask recorded; 0 is an isolated pillar.
    private byte[] pillarMasks;
    private int[] pillarTouched = new int[16];
    private int pillarTouchedCount;

    /** Set when a fill wrote a non-zero fluid; only then does the next fill clear {@code fluids}. */
    private boolean fluidsWritten;

    // The dynamic-model quad store (R-143): the baked quads of cells whose model reads
    // the extended state, captured per cell at fill time in the face table's pool
    // record layout (12 position floats, 4 meta ints - texture, packed normal, tint
    // index, shade|(alpha<<8) - 4 packed UV ints and 1 cull byte per quad), so the
    // mesher emits them through the exact code path pooled quads take. Lazily
    // allocated: a section with no dynamic-model cell never pays for the store, and
    // the record arrays only grow to the section's own dynamic quad total.
    private float[] dynPositions = new float[0];
    private int[] dynMeta = new int[0];
    private int[] dynUvs = new int[0];
    private byte[] dynCullFaces = new byte[0];
    private byte[] dynLayerFaces = new byte[0];
    private int dynQuadTotal;
    private int[] dynCellOffset;
    private int[] dynCellCount;
    // Per cell: the captured model answered isAmbientOcclusion(extended) == false (#2026).
    private boolean[] dynFlat;
    private int[] dynTouched = new int[16];
    private int dynTouchedCount;
    /** Set when a fill captured any dynamic quad; only then does the next fill clear the cell map. */
    private boolean dynWritten;

    // The static block-entity quad store (#429 section 2 producer, PERF-BUG-HUNT C-3):
    // the baked quads of cells whose block entity the producer harvested at fill time,
    // in the same pool record layout as the dynamic-model store, so the mesher emits
    // them through the general path's own write. Kept separate from the dynamic store:
    // a cell's block-entity records are a function of its tile entity, not of its block
    // state, and a state that is both dynamic-model and block-entity-bearing must not
    // have the two record sets alias. Lazily allocated exactly like the dynamic store.
    private float[] bePositions = new float[0];
    private int[] beMeta = new int[0];
    private int[] beUvs = new int[0];
    private byte[] beCullFaces = new byte[0];
    private byte[] beLayerFaces = new byte[0];
    private int beQuadTotal;
    private int[] beCellOffset;
    private int[] beCellCount;
    private int[] beTouched = new int[4];
    private boolean[] beCutout = new boolean[4];
    private int beTouchedCount;
    /** Set when a fill captured any block-entity quad; only then does the next fill clear the cell map. */
    private boolean beWritten;

    public static int index(int x, int y, int z) {
        return x + SIZE * (z + SIZE * y);
    }

    /** Whether (x, y, z) is inside the inner 16&sup3; section (not the apron). */
    public static boolean isInner(int x, int y, int z) {
        return x >= 1 && x <= INNER && y >= 1 && y <= INNER && z >= 1 && z <= INNER;
    }

    /**
     * Begins a fill for a new section: records the coordinates. The cell arrays are not
     * pre-cleared (D11-b P1-4): the scanner's cell loop overwrites every one of the
     * 5,832 cells of {@code states}, {@code blockLight}, {@code skyLight}, {@code tintRgb}
     * and {@code neighborBrightness} on every fill, so clearing them first was 34,992
     * wasted element writes per section. The partial-write array {@code fluids} -
     * the scanner writes only the cells that hold a logged fluid - so it is cleared
     * here, but only when the previous fill actually wrote a fluid into it.
     */
    public void fill(int sectionX, int sectionY, int sectionZ) {
        if (ctmBiomes != null) {
            java.util.Arrays.fill(ctmBiomes, null);
        }
        this.sectionX = sectionX;
        this.sectionY = sectionY;
        this.sectionZ = sectionZ;
        this.hasSkyLight = true;
        if (fluidsWritten) {
            Arrays.fill(fluids, 0);
            fluidsWritten = false;
        }
        if (dynWritten) {
            // The dynamic store is partial-write like fluids: only the cells the
            // previous fill captured into are cleared, via the touched list.
            for (int t = 0; t < dynTouchedCount; t++) {
                dynCellOffset[dynTouched[t]] = 0;
                dynCellCount[dynTouched[t]] = 0;
                dynFlat[dynTouched[t]] = false;
            }
            dynTouchedCount = 0;
            dynQuadTotal = 0;
            dynWritten = false;
        }
        if (beWritten) {
            // The block-entity store is partial-write like the dynamic store: only the
            // cells the previous fill captured into are cleared, via the touched list.
            for (int t = 0; t < beTouchedCount; t++) {
                beCellOffset[beTouched[t]] = 0;
                beCellCount[beTouched[t]] = 0;
            }
            beTouchedCount = 0;
            beQuadTotal = 0;
            beWritten = false;
        }
        if (extraTints != null) {
            extraTints.clear();
        }
        for (int t = 0; t < pillarTouchedCount; t++) {
            pillarMasks[pillarTouched[t]] = -1;
        }
        pillarTouchedCount = 0;
    }

    public int sectionX() {
        return sectionX;
    }

    public int sectionY() {
        return sectionY;
    }

    public int sectionZ() {
        return sectionZ;
    }

    public void setHasSkyLight(boolean hasSkyLight) {
        this.hasSkyLight = hasSkyLight;
    }

    public boolean hasSkyLight() {
        return hasSkyLight;
    }

    byte[] skyLightArray() {
        return skyLight;
    }

    public void setCell(int index, int state, int blockLight, int skyLight, int tintRgb) {
        states[index] = state;
        this.blockLight[index] = (byte) blockLight;
        this.skyLight[index] = (byte) skyLight;
        this.tintRgb[index] = tintRgb;
    }

    public void setFluid(int index, int fluidState, int tint) {
        fluids[index] = fluidState;
        if (fluidState != 0) {
            fluidsWritten = true;
        }
        if (fluidTints == null && tint != NO_TINT) {
            fluidTints = new int[VOLUME];
            Arrays.fill(fluidTints, NO_TINT);
        }
        if (fluidTints != null) {
            fluidTints[index] = tint;
        }
    }

    public int fluidTintAt(int index) {
        return fluids[index] == 0 || fluidTints == null ? NO_TINT : fluidTints[index];
    }

    /**
     * Stores one dynamic-model cell's captured quad records (pool layout, see the
     * store's field comment). Called at most once per cell per fill, from the
     * scanner's capture; the lists are copied, never retained.
     */
    public void setDynamicCellQuads(int index, FloatList positions, IntList meta,
                                    IntList uvs, ByteList cullFaces, ByteList layerFaces) {
        setDynamicCellQuads(index, positions, meta, uvs, cullFaces, layerFaces, true);
    }

    /**
     * {@link #setDynamicCellQuads(int, FloatList, IntList, IntList, ByteList, ByteList)} with
     * the captured model's own {@code isAmbientOcclusion(extendedState)} answer, which vanilla's
     * {@code BlockModelRenderer.renderModel} asks per block: {@code false} sends the cell
     * through the flat lighter (see {@link #dynamicModelAmbientOcclusion}).
     */
    public void setDynamicCellQuads(int index, FloatList positions, IntList meta,
                                    IntList uvs, ByteList cullFaces, ByteList layerFaces,
                                    boolean modelAmbientOcclusion) {
        int count = cullFaces.size();
        if (count == 0) {
            return;
        }
        if (dynCellOffset == null) {
            dynCellOffset = new int[VOLUME];
            dynCellCount = new int[VOLUME];
            dynFlat = new boolean[VOLUME];
        }
        if (dynCellCount[index] == 0) {
            if (dynTouchedCount == dynTouched.length) {
                dynTouched = Arrays.copyOf(dynTouched, dynTouched.length * 2);
            }
            dynTouched[dynTouchedCount++] = index;
        }
        int need = dynQuadTotal + count;
        if (dynCullFaces.length < need) {
            int capacity = Math.max(need, Math.max(64, dynCullFaces.length * 2));
            dynPositions = Arrays.copyOf(dynPositions, capacity * 12);
            dynMeta = Arrays.copyOf(dynMeta, capacity * 4);
            dynUvs = Arrays.copyOf(dynUvs, capacity * 4);
            dynCullFaces = Arrays.copyOf(dynCullFaces, capacity);
            dynLayerFaces = Arrays.copyOf(dynLayerFaces, capacity);
        }
        dynCellOffset[index] = dynQuadTotal;
        dynCellCount[index] = count;
        dynFlat[index] = !modelAmbientOcclusion;
        int positionBase = dynQuadTotal * 12;
        for (int k = 0; k < count * 12; k++) {
            dynPositions[positionBase + k] = positions.getFloat(k);
        }
        int metaBase = dynQuadTotal * 4;
        for (int k = 0; k < count * 4; k++) {
            dynMeta[metaBase + k] = meta.getInt(k);
            dynUvs[metaBase + k] = uvs.getInt(k);
        }
        for (int k = 0; k < count; k++) {
            dynCullFaces[dynQuadTotal + k] = cullFaces.getByte(k);
            dynLayerFaces[dynQuadTotal + k] = layerFaces.getByte(k);
        }
        dynQuadTotal = need;
        dynWritten = true;
    }

    /**
     * Whether the model captured for the cell at {@code index} in this fill opts into ambient
     * occlusion; {@code true} for a cell with no capture. A dynamic state's table row keeps the
     * AO-on default (its model is never asked at table build), so this per-cell answer is the
     * one the mesher must use for the captured records (#2026).
     */
    public boolean dynamicModelAmbientOcclusion(int index) {
        return dynFlat == null || !dynFlat[index];
    }

    /** The number of dynamic-model quads captured for the cell at {@code index} in this fill. */
    public int dynamicQuadCount(int index) {
        return dynCellCount == null ? 0 : dynCellCount[index];
    }

    /**
     * Reads dynamic quad {@code quadIndex} of the cell at {@code index} into {@code out},
     * unpacking exactly as {@code ForgeBlockFaceData.readGeneralQuad} unpacks a pool
     * record (the capture writes the same layout).
     */
    public void readDynamicQuad(int index, int quadIndex, BlockFaceData.ModelQuadView out) {
        int record = dynCellOffset[index] + quadIndex;
        System.arraycopy(dynPositions, record * 12, out.positions, 0, 12);
        out.textureIndex = dynMeta[record * 4];
        out.normalPacked = dynMeta[record * 4 + 1];
        out.tintIndex = dynMeta[record * 4 + 2];
        int shadeWord = dynMeta[record * 4 + 3];
        out.shade = shadeWord & 0xFF;
        out.alpha = (shadeWord >>> 8) & 0xFF;
        out.bakedLight = (shadeWord >>> 16) & 0xFF;
        System.arraycopy(dynUvs, record * 4, out.uvPacked, 0, 4);
        out.cullFace = dynCullFaces[record];
        out.layerFace = dynLayerFaces[record];
    }

    /**
     * Stores one block entity's harvested quad records (pool layout, see the store's
     * field comment). Called at most once per cell per fill, from the scanner's
     * block-entity capture; the lists are copied, never retained.
     */
    public void setBeCellQuads(int index, FloatList positions, IntList meta,
                               IntList uvs, ByteList cullFaces, ByteList layerFaces,
                               boolean cutout) {
        int count = cullFaces.size();
        if (count == 0) {
            return;
        }
        if (beCellOffset == null) {
            beCellOffset = new int[VOLUME];
            beCellCount = new int[VOLUME];
        }
        if (beCellCount[index] == 0) {
            if (beTouchedCount == beTouched.length) {
                beTouched = Arrays.copyOf(beTouched, beTouched.length * 2);
                beCutout = Arrays.copyOf(beCutout, beTouched.length);
            }
            beCutout[beTouchedCount] = cutout;
            beTouched[beTouchedCount++] = index;
        }
        int need = beQuadTotal + count;
        if (beCullFaces.length < need) {
            int capacity = Math.max(need, Math.max(64, beCullFaces.length * 2));
            bePositions = Arrays.copyOf(bePositions, capacity * 12);
            beMeta = Arrays.copyOf(beMeta, capacity * 4);
            beUvs = Arrays.copyOf(beUvs, capacity * 4);
            beCullFaces = Arrays.copyOf(beCullFaces, capacity);
            beLayerFaces = Arrays.copyOf(beLayerFaces, capacity);
        }
        beCellOffset[index] = beQuadTotal;
        beCellCount[index] = count;
        int positionBase = beQuadTotal * 12;
        for (int k = 0; k < count * 12; k++) {
            bePositions[positionBase + k] = positions.getFloat(k);
        }
        int metaBase = beQuadTotal * 4;
        for (int k = 0; k < count * 4; k++) {
            beMeta[metaBase + k] = meta.getInt(k);
            beUvs[metaBase + k] = uvs.getInt(k);
        }
        for (int k = 0; k < count; k++) {
            beCullFaces[beQuadTotal + k] = cullFaces.getByte(k);
            beLayerFaces[beQuadTotal + k] = layerFaces.getByte(k);
        }
        beQuadTotal = need;
        beWritten = true;
    }

    /** The number of block-entity quads captured for the cell at {@code index} in this fill. */
    public int beQuadCount(int index) {
        return beCellCount == null ? 0 : beCellCount[index];
    }

    /** Whether this fill captured any block-entity quads at all. */
    public boolean hasBeQuads() {
        return beWritten;
    }

    /** The snapshot cell indices that carry block-entity records in this fill. */
    public int beTouchedCell(int t) {
        return beTouched[t];
    }

    /** Whether the baked texture for this touched cell needs an alpha test. */
    public boolean beTouchedCutout(int t) {
        return beCutout[t];
    }

    /** How many cells carry block-entity records in this fill. */
    public int beTouchedCount() {
        return beTouchedCount;
    }

    /**
     * Reads block-entity quad {@code quadIndex} of the cell at {@code index} into
     * {@code out}, unpacking exactly as {@link #readDynamicQuad} unpacks a dynamic
     * record (the capture writes the same layout).
     */
    public void readBeQuad(int index, int quadIndex, BlockFaceData.ModelQuadView out) {
        int record = beCellOffset[index] + quadIndex;
        System.arraycopy(bePositions, record * 12, out.positions, 0, 12);
        out.textureIndex = beMeta[record * 4];
        out.normalPacked = beMeta[record * 4 + 1];
        out.tintIndex = beMeta[record * 4 + 2];
        int shadeWord = beMeta[record * 4 + 3];
        out.shade = shadeWord & 0xFF;
        out.alpha = (shadeWord >>> 8) & 0xFF;
        out.bakedLight = (shadeWord >>> 16) & 0xFF;
        System.arraycopy(beUvs, record * 4, out.uvPacked, 0, 4);
        out.cullFace = beCullFaces[record];
        out.layerFace = beLayerFaces[record];
    }

    /** Records one pillar cell's same-state connection mask (see {@link #pillarMaskAt}). */
    void setPillarMask(int index, int mask) {
        if (pillarMasks == null) {
            pillarMasks = new byte[VOLUME];
            Arrays.fill(pillarMasks, (byte) -1);
        }
        if (pillarMasks[index] < 0) {
            if (pillarTouchedCount == pillarTouched.length) {
                pillarTouched = Arrays.copyOf(pillarTouched, pillarTouched.length * 2);
            }
            pillarTouched[pillarTouchedCount++] = index;
        }
        pillarMasks[index] = (byte) mask;
    }

    /**
     * The pillar connection mask recorded for the cell at {@code index} in this fill:
     * bit {@code 1 << facing} for each neighbour holding the same stored state, or -1
     * when the cell shows no pillar texture (or none was recorded).
     */
    int pillarMaskAt(int index) {
        return pillarMasks == null ? -1 : pillarMasks[index];
    }

    public int stateAt(int index) {
        return states[index];
    }

    public int stateAt(int x, int y, int z) {
        return states[index(x, y, z)];
    }

    public int fluidAt(int index) {
        return fluids[index];
    }

    public int blockLightAt(int index) {
        return blockLight[index] & 0xFF;
    }

    public int skyLightAt(int index) {
        return skyLight[index] & 0xFF;
    }

    /** Whether the state at {@code index} samples its render light from its neighbours. */
    public void setNeighborBrightness(int index, boolean value) {
        neighborBrightness[index] = value;
    }

    /**
     * Applies vanilla's render-light rule (World.getCombinedLight, via
     * getLightFromNeighborsFor) to the raw per-cell light in place: a cell whose state
     * uses neighbour brightness - air, leaves, and every other non-full-cube state -
     * takes the maximum light over its up/east/west/south/north neighbours instead of
     * its own stored value. Vanilla's getLightFromNeighborsFor samples exactly those
     * five cells; the DOWN neighbour is not read, so a bright cell below (a glowstone
     * floor under leaves, lava under a slab) does not brighten the cell above it.
     * The stored arrays in this fixture are a binary cast (15 in the open, 0 in every
     * shadowed cell, no propagation gradient), so raw face reads go black across whole
     * canopies; the neighbour maximum at the face cell is what vanilla samples. Called
     * once at the end of a fill, over the raw arrays.
     */
    public void applyRenderLightRule() {
        applyRenderLightRule(new byte[VOLUME], new byte[VOLUME]);
    }

    /**
     * The render-light rule over caller-provided scratch: the two arrays receive a copy of
     * the raw light before the in-place maximum pass, so a caller that applies the rule
     * repeatedly (the build scheduler, once per build on a worker) passes thread-local
     * scratch instead of cloning both arrays per section. The scratch arrays must hold at
     * least {@link #VOLUME} bytes; their previous contents are irrelevant.
     */
    public void applyRenderLightRule(byte[] scratchSky, byte[] scratchBlock) {
        if (!hasSkyLight) {
            // The provider has no sky light (nether/end): Chunk.getLightFor
            // answers sky 0 there, but the scanner's null-storage height
            // rule and out-of-world rule write sky 15 into air cells
            // (above the nether ceiling, above end islands). Drop that
            // sky here, the one seat every build passes through before
            // meshing, so face and corner light never sample it.
            java.util.Arrays.fill(skyLight, (byte) 0);
        }
        System.arraycopy(skyLight, 0, scratchSky, 0, VOLUME);
        System.arraycopy(blockLight, 0, scratchBlock, 0, VOLUME);
        for (int y = 0; y < SIZE; y++) {
            for (int z = 0; z < SIZE; z++) {
                for (int x = 0; x < SIZE; x++) {
                    int idx = index(x, y, z);
                    if (!neighborBrightness[idx]) {
                        continue;
                    }
                    int maxSky = 0;
                    int maxBlock = 0;
                    // TerrainDirs.DOWN (0) is excluded: vanilla reads up/east/west/
                    // south/north only (see the method doc).
                    for (int dir = TerrainDirs.UP; dir < 6; dir++) {
                        int nx = x + TerrainDirs.DX[dir];
                        int ny = y + TerrainDirs.DY[dir];
                        int nz = z + TerrainDirs.DZ[dir];
                        if (nx < 0 || ny < 0 || nz < 0 || nx >= SIZE || ny >= SIZE || nz >= SIZE) {
                            continue;
                        }
                        int nIdx = idx + offset(dir);
                        int sky = scratchSky[nIdx] & 0xFF;
                        if (sky > maxSky) {
                            maxSky = sky;
                        }
                        int block = scratchBlock[nIdx] & 0xFF;
                        if (block > maxBlock) {
                            maxBlock = block;
                        }
                    }
                    skyLight[idx] = (byte) maxSky;
                    blockLight[idx] = (byte) maxBlock;
                }
            }
        }
    }

    /** The light of the cell a face points into: the neighbour cell along {@code dir}. */
    public int faceBlockLight(int index, int dir) {
        return blockLightAt(index + offset(dir)) & 0xFF;
    }

    public int faceSkyLight(int index, int dir) {
        return skyLightAt(index + offset(dir)) & 0xFF;
    }

    public int tintAt(int index) {
        return tintRgb[index];
    }

    void setExtraTint(int index, int tintIndex, int tint) {
        if (extraTints == null) {
            extraTints = new Long2IntOpenHashMap();
            extraTints.defaultReturnValue(NO_TINT);
        }
        extraTints.put(tintKey(index, tintIndex), tint);
    }

    /** A tint {@code captureLiveCells} resolved, index 0 included; {@link #NO_TINT} when it stored none. */
    int liveTintAt(int index, int tintIndex) {
        return extraTints == null ? NO_TINT : extraTints.get(tintKey(index, tintIndex));
    }

    public int tintAt(int index, int tintIndex) {
        if (tintIndex == 0) {
            return tintAt(index);
        }
        return tintIndex == -1 || extraTints == null
                ? NO_TINT : extraTints.get(tintKey(index, tintIndex));
    }

    private static long tintKey(int index, int tintIndex) {
        return ((long) index << 32) | Integer.toUnsignedLong(tintIndex);
    }

    /** The flat index offset of one step along {@code dir}. */
    public static int offset(int dir) {
        return TerrainDirs.DX[dir] + SIZE * (TerrainDirs.DZ[dir] + SIZE * TerrainDirs.DY[dir]);
    }

    // The backing arrays, exposed for the mesher's word-parallel passes. Callers must not retain
    // or mutate them outside a fill/mesh cycle.

    public int[] states() {
        return states;
    }

    public int[] fluids() {
        return fluids;
    }

    /**
     * Whether the current fill logged any fluid at all. The flag is exact, not a hint:
     * {@link #setFluid} is the only writer of the {@code fluids} array and sets the flag
     * whenever it writes a non-zero entry, and {@link #fill} clears array and flag
     * together - so a false answer means every entry is zero and a consumer can skip
     * the array entirely instead of scanning it for the first non-zero entry
     * (earlyS7 rank 6).
     */
    public boolean hasFluids() {
        return fluidsWritten;
    }

    public byte[] blockLight() {
        return blockLight;
    }

    public byte[] skyLight() {
        return skyLight;
    }

    public int[] tintRgb() {
        return tintRgb;
    }
}
