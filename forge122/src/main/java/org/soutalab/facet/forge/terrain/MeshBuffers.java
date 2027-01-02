package org.soutalab.facet.forge.terrain;

import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.core.geometry.PackedAxisQuad;
import org.soutalab.facet.vulkan.terrain.lane1.EmptyColumns;
import org.soutalab.facet.vulkan.terrain.lane1.StagedSectionUpload;
import org.soutalab.facet.vulkan.terrain.lane1.TerrainSectionStore;

import java.util.Arrays;

/**
 * The reusable output of one section mesh: axis quads and general quads, each grouped by layer
 * (SOLID, CUTOUT, TRANSLUCENT in that order) so the section store can lay a section's quads down
 * as one contiguous, layer-ordered range per slab. Buffers grow to the largest section seen and
 * are reused for later builds. Translucent ordering metadata belongs to the completed
 * mesh and can outlive the pooled buffers.
 * <p>
 * Axis quads are stored as their four packed words. When the mesh ran with an auxiliary column
 * (a pack asked for {@code mc_Entity}), a parallel {@code short} per quad of both kinds is
 * stored in the matching {@code aux} arrays; otherwise they stay empty. General quads are
 * stored raw (12 position floats + texture/light/normal/flags + 4 packed UV words + the baked
 * shade word, the 84 B contract) and materialise as {@link GeneralQuad} only on demand - the
 * store writes them into slab segments straight from these arrays.
 * <p>
 * Every quad of both kinds also carries its per-corner smooth light (R-107): two {@code int}s
 * holding the four corners' packed fields (corner {@code c} at word {@code c >> 1}, bits
 * {@code (c & 1) * 16}: sky sum 6 bits, block sum 6 bits, AO 4 bits - see
 * {@link SectionMesher}). The 16 B / 84 B quad records stay byte-identical; the corner light
 * travels in this parallel column and the store lays it into the slab's auxiliary space.
 * <p>
 * When the mesh ran with a mid-texcoord column (a pack asked for {@code mc_midTexCoord}),
 * every quad of both kinds also carries two {@code float}s in the {@code mid} arrays: the
 * centre of the original quad's UVs in atlas space, computed by the mesher from the face's
 * own UV data at production time (Q8 ruling, ledger D-137) - never derived later from the
 * packed quads' rectified coordinates.
 * <p>
 * When the mesh ran with a mid-block column (a pack asked for {@code at_midBlock}), every
 * quad of both kinds also carries four {@code int}s in the {@code midBlock} arrays: one
 * packed value per corner (the corner's block-centre offset in 1/64-block units as three
 * signed bytes, and the block's light emission in the top byte), computed by the mesher
 * from the corner's own block at production time.
 */
public final class MeshBuffers {
    private final int[][] axisWords = new int[TerrainLayer.COUNT][];
    private final int[] axisCounts = new int[TerrainLayer.COUNT];
    private final short[][] axisAux = new short[TerrainLayer.COUNT][];
    private final int[][] axisLight = new int[TerrainLayer.COUNT][];
    private final float[][] axisMid = new float[TerrainLayer.COUNT][];
    private final int[][] axisMidBlock = new int[TerrainLayer.COUNT][];
    private final int[][] generalWords = new int[TerrainLayer.COUNT][];
    private final short[][] generalAux = new short[TerrainLayer.COUNT][];
    private final int[][] generalLight = new int[TerrainLayer.COUNT][];
    private final float[][] generalMid = new float[TerrainLayer.COUNT][];
    private final int[][] generalMidBlock = new int[TerrainLayer.COUNT][];
    private final int[] generalCounts = new int[TerrainLayer.COUNT];
    private boolean auxEnabled;
    private boolean midEnabled;
    private boolean midBlockEnabled;
    private int sectionFlags;

    // The distinct texture indices this build's quads sample, in first-use order. The
    // animation gate's residency ledger (AnimatedTextureActivity) is fed from this set:
    // a section's sprites are known exactly here, where every quad of both kinds passes,
    // and nowhere downstream - the upload arrays carry the indices only inside the packed
    // quad words. Membership is a stamp walk (one int per index, stamped with the build's
    // serial), so noting costs one array read per quad and allocates nothing once warm.
    private int[] textureStamps = new int[256];
    private int textureStampSerial = 1;
    private int[] distinctTextures = new int[64];
    private int distinctTextureCount;

    private TerrainSectionStore.TranslucentMeta translucentMeta;
    // Worker-owned cluster-bounds scratch: capacity grows to the largest section
    // these pooled buffers mesh and is kept across builds; count 0 means no valid
    // bounds for the current build (never prepared, invalidated, or disabled).
    private final org.soutalab.facet.vulkan.terrain.lane1.ClusterBoundsPacker.Scratch
            clusterBoundsScratch =
            new org.soutalab.facet.vulkan.terrain.lane1.ClusterBoundsPacker.Scratch();
    private final int[] preparedFaceCounts = new int[12];
    private boolean faceBucketsPrepared;
    // Worker-local scratch for prepareFaceBuckets() (zero GC once pooled buffers are warm).
    private final int[] bucketCounts = new int[6];
    private final int[] bucketOffsets = new int[6];
    private byte[] bucketFaces = new byte[0];
    private int[] bucketDstOf = new int[0];
    private int[] bucketTmpAxis = new int[0];
    private int[] bucketTmpLight = new int[0];
    private short[] bucketTmpAux = new short[0];
    private float[] bucketTmpMid = new float[0];
    private int[] bucketTmpMidBlock = new int[0];

    public MeshBuffers() {
        for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
            axisWords[layer] = new int[256 * 4];
            axisAux[layer] = new short[256];
            axisLight[layer] = new int[256 * 2];
            axisMid[layer] = new float[256 * 2];
            axisMidBlock[layer] = new int[256 * 4];
            generalWords[layer] = new int[256 * GeneralQuad.WORD_COUNT];
            generalAux[layer] = new short[256];
            generalLight[layer] = new int[256 * 2];
            generalMid[layer] = new float[256 * 2];
            generalMidBlock[layer] = new int[256 * 4];
        }
    }

    /** Clears all counts for a new build, without a mid-block column. */
    public void reset(boolean aux, boolean mid) {
        reset(aux, mid, false);
    }

    /**
     * Clears all counts for a new build. {@code aux} decides whether aux values are
     * recorded; {@code mid} whether mid-texcoord values are; {@code midBlock} whether
     * mid-block values are.
     */
    public void reset(boolean aux, boolean mid, boolean midBlock) {
        Arrays.fill(axisCounts, 0);
        Arrays.fill(generalCounts, 0);
        translucentMeta = null;
        clusterBoundsScratch.clear();
        faceBucketsPrepared = false;
        this.auxEnabled = aux;
        this.midEnabled = mid;
        this.midBlockEnabled = midBlock;
        this.sectionFlags = 0;
        this.liquidAtEdge = false;
        distinctTextureCount = 0;
        if (++textureStampSerial == Integer.MAX_VALUE) {
            Arrays.fill(textureStamps, 0);
            textureStampSerial = 1;
        }
    }

    /** Records one quad's texture index in this build's distinct set (first use only). */
    private void noteTextureIndex(int textureIndex) {
        if (textureIndex < 0) {
            return;
        }
        if (textureIndex >= textureStamps.length) {
            int length = textureStamps.length;
            while (textureIndex >= length) {
                length *= 2;
            }
            textureStamps = Arrays.copyOf(textureStamps, length);
        }
        if (textureStamps[textureIndex] == textureStampSerial) {
            return;
        }
        textureStamps[textureIndex] = textureStampSerial;
        if (distinctTextureCount == distinctTextures.length) {
            distinctTextures = Arrays.copyOf(distinctTextures, distinctTextures.length * 2);
        }
        distinctTextures[distinctTextureCount++] = textureIndex;
    }

    /** How many distinct texture indices this build's quads sample. */
    public int distinctTextureCount() {
        return distinctTextureCount;
    }

    /** The {@code i}-th distinct texture index this build samples, in first-use order. */
    public int distinctTextureAt(int i) {
        return distinctTextures[i];
    }

    public boolean auxEnabled() {
        return auxEnabled;
    }

    /** {@return whether a liquid face touches the section's horizontal border}: its shape depends on the next column. */
    public boolean liquidAtEdge() {
        return liquidAtEdge;
    }

    void noteLiquidAtEdge() {
        this.liquidAtEdge = true;
    }

    private boolean liquidAtEdge;

    public int sectionFlags() {
        return sectionFlags;
    }

    public void setSectionFlags(int sectionFlags) {
        this.sectionFlags = sectionFlags;
    }

    public boolean midEnabled() {
        return midEnabled;
    }

    public boolean midBlockEnabled() {
        return midBlockEnabled;
    }

    /** The neutral mid-block scratch for producers that carry no mid-block values. */
    private static final int[] NO_MID_BLOCK = new int[4];

    /** Adds an axis quad from a producer that carries no mid-block values. */
    public void addAxisQuad(int layer, PackedAxisQuad quad, short aux,
                            int cornerLight0, int cornerLight1, float midU, float midV) {
        addAxisQuad(layer, quad, aux, cornerLight0, cornerLight1, midU, midV, NO_MID_BLOCK);
    }

    public void addAxisQuad(int layer, PackedAxisQuad quad, short aux,
                            int cornerLight0, int cornerLight1, float midU, float midV,
                            int[] midBlock) {
        appendAxisQuadWords(layer, quad.word0(), quad.word1(), quad.word2(), quad.word3(),
                aux, cornerLight0, cornerLight1, midU, midV, midBlock);
        noteTextureIndex(quad.textureIndex());
    }

    /** Adds an axis quad directly from its four packed words without allocating {@link PackedAxisQuad}. */
    public void addAxisQuadWords(int layer, int word0, int word1, int word2, int word3,
                                 int textureIndex, short aux,
                                 int cornerLight0, int cornerLight1, float midU, float midV,
                                 int[] midBlock) {
        appendAxisQuadWords(layer, word0, word1, word2, word3,
                aux, cornerLight0, cornerLight1, midU, midV, midBlock);
        noteTextureIndex(textureIndex);
    }

    private void appendAxisQuadWords(int layer, int word0, int word1, int word2, int word3,
                                     short aux, int cornerLight0, int cornerLight1,
                                     float midU, float midV, int[] midBlock) {
        int count = axisCounts[layer];
        int needed = (count + 1) * 4;
        if (needed > axisWords[layer].length) {
            axisWords[layer] = Arrays.copyOf(axisWords[layer], axisWords[layer].length * 2);
            axisAux[layer] = Arrays.copyOf(axisAux[layer], axisAux[layer].length * 2);
            axisLight[layer] = Arrays.copyOf(axisLight[layer], axisLight[layer].length * 2);
            axisMid[layer] = Arrays.copyOf(axisMid[layer], axisMid[layer].length * 2);
            axisMidBlock[layer] = Arrays.copyOf(axisMidBlock[layer], axisMidBlock[layer].length * 2);
        }
        int base = count * 4;
        int[] words = axisWords[layer];
        words[base] = word0;
        words[base + 1] = word1;
        words[base + 2] = word2;
        words[base + 3] = word3;
        axisAux[layer][count] = aux;
        int lightBase = count * 2;
        int[] light = axisLight[layer];
        light[lightBase] = cornerLight0;
        light[lightBase + 1] = cornerLight1;
        float[] mid = axisMid[layer];
        mid[lightBase] = midU;
        mid[lightBase + 1] = midV;
        if (midBlockEnabled) {
            int[] mb = axisMidBlock[layer];
            mb[base] = midBlock[0];
            mb[base + 1] = midBlock[1];
            mb[base + 2] = midBlock[2];
            mb[base + 3] = midBlock[3];
        }
        axisCounts[layer] = count + 1;
        clusterBoundsScratch.clear();
        if (layer == TerrainSectionStore.LAYER_TRANSLUCENT) {
            // A post-build append (the LittleTiles drain append) invalidates the
            // worker-prepared translucent reduction; toRaw re-prepares on demand.
            translucentMeta = null;
        } else {
            faceBucketsPrepared = false;
        }
    }

    /**
     * Adds a general quad from a producer that carries neither an entity id nor
     * mid-block values: the quad reads the defined fallbacks (entity -1, the neutral
     * mid-block) when a pack asks for those columns.
     */
    public void addGeneralQuad(int layer, float[] positions, int textureIndex, int lightWord,
                               int normalPacked, int flags, int[] uvPacked, int shade,
                               int cornerLight0, int cornerLight1, float midU, float midV) {
        addGeneralQuad(layer, positions, textureIndex, lightWord, normalPacked, flags,
                uvPacked, shade, GeneralQuad.NO_ALPHA, cornerLight0, cornerLight1, midU, midV,
                (short) 0, NO_MID_BLOCK);
    }

    /**
     * Adds one general quad with an explicit baked vertex-colour alpha byte (0..255), packed
     * into the shade meta word's second byte - the same packing {@link GeneralQuad} writes
     * into its shade word. Callers building geometry without a baked quad (fluids, the crack
     * overlay) use the plainer form and stay opaque, matching vanilla's own alpha for that
     * geometry.
     */
    public void addGeneralQuad(int layer, float[] positions, int textureIndex, int lightWord,
                               int normalPacked, int flags, int[] uvPacked, int shade, int alpha,
                               int cornerLight0, int cornerLight1, float midU, float midV) {
        addGeneralQuad(layer, positions, textureIndex, lightWord, normalPacked, flags,
                uvPacked, shade, alpha, cornerLight0, cornerLight1, midU, midV,
                (short) 0, NO_MID_BLOCK);
    }

    /**
     * Adds a general quad whose producer carries an entity id and mid-block values but
     * no baked alpha: the quad stays opaque (NO_ALPHA) while the aux and mid-block
     * columns receive the producer's real values.
     */
    public void addGeneralQuad(int layer, float[] positions, int textureIndex, int lightWord,
                               int normalPacked, int flags, int[] uvPacked, int shade,
                               int cornerLight0, int cornerLight1, float midU, float midV,
                               short aux, int[] midBlock) {
        addGeneralQuad(layer, positions, textureIndex, lightWord, normalPacked, flags,
                uvPacked, shade, GeneralQuad.NO_ALPHA, cornerLight0, cornerLight1, midU, midV,
                aux, midBlock);
    }

    public void addGeneralQuad(int layer, float[] positions, int textureIndex, int lightWord,
                               int normalPacked, int flags, int[] uvPacked, int shade, int alpha,
                               int cornerLight0, int cornerLight1, float midU, float midV,
                               short aux, int[] midBlock) {
        if (shade < 0 || shade > 255 || alpha < 0 || alpha > 255) {
            throw new IllegalArgumentException(
                    "shade and alpha must be byte values 0..255: " + shade + ", " + alpha);
        }
        int count = generalCounts[layer];
        if ((count + 1) * GeneralQuad.WORD_COUNT > generalWords[layer].length) {
            generalWords[layer] = Arrays.copyOf(generalWords[layer], generalWords[layer].length * 2);
            generalAux[layer] = Arrays.copyOf(generalAux[layer], generalAux[layer].length * 2);
            generalLight[layer] = Arrays.copyOf(generalLight[layer], generalLight[layer].length * 2);
            generalMid[layer] = Arrays.copyOf(generalMid[layer], generalMid[layer].length * 2);
            generalMidBlock[layer] = Arrays.copyOf(generalMidBlock[layer], generalMidBlock[layer].length * 2);
        }
        int[] words = generalWords[layer];
        int base = count * GeneralQuad.WORD_COUNT;
        for (int i = 0; i < 12; i++) {
            words[base + i] = Float.floatToRawIntBits(positions[i]);
        }
        int meta = base + 12;
        words[meta] = textureIndex;
        words[meta + 1] = lightWord;
        words[meta + 2] = normalPacked;
        words[meta + 3] = flags;
        System.arraycopy(uvPacked, 0, words, meta + 4, 4);
        words[meta + 8] = shade | (alpha << 8);
        generalAux[layer][count] = aux;
        generalLight[layer][count * 2] = cornerLight0;
        generalLight[layer][count * 2 + 1] = cornerLight1;
        generalMid[layer][count * 2] = midU;
        generalMid[layer][count * 2 + 1] = midV;
        if (midBlockEnabled) {
            System.arraycopy(midBlock, 0, generalMidBlock[layer], count * 4, 4);
        }
        generalCounts[layer] = count + 1;
        if (layer == TerrainSectionStore.LAYER_TRANSLUCENT) {
            translucentMeta = null;
        }
        noteTextureIndex(textureIndex);
    }

    /**
     * Adds one general quad whose sprite tiles across {@code tileU x tileV} cells (1..16)
     * when {@code tileU > 1 || tileV > 1}, packing the tile header into word 20's spare bits.
     */
    public void addTiledGeneralQuad(int layer, float[] positions, int textureIndex, int lightWord,
                                    int normalPacked, int flags, int[] uvPacked, int shade, int alpha,
                                    int tileU, int tileV,
                                    int cornerLight0, int cornerLight1, float midU, float midV,
                                    short aux, int[] midBlock) {
        addGeneralQuad(layer, positions, textureIndex, lightWord, normalPacked, flags,
                uvPacked, shade, alpha, cornerLight0, cornerLight1, midU, midV, aux, midBlock);
        if (tileU > 1 || tileV > 1) {
            int base = (generalCounts[layer] - 1) * GeneralQuad.WORD_COUNT;
            generalWords[layer][base + 20] = GeneralQuad.packTiledShadeWord(shade, alpha, tileU, tileV);
        }
    }

    // The raw backing arrays, for the store's zero-materialisation upload path
    // (SectionGeometryRaw). The arrays are live: they grow by replacement and their counts
    // reset on the next build, so a reader must consume them synchronously and retain
    // nothing - the upload chain does exactly that before the buffers return to the pool.

    // The per-layer wrapper arrays themselves, for FacetTerrainDriver.toRaw: the raw
    // carrier's components are exactly these wrappers, so handing them over directly
    // saves the twelve fresh wrapper arrays (ten T[][] layer tables plus the two
    // int[3] count arrays, ~0.5 KB) the driver used to allocate per section upload to
    // re-wrap what already exists in this shape. Same borrowed-array contract as the
    // per-layer accessors below: live, consumed synchronously by uploadRaw, never
    // retained - and the record constructor's null-filling cannot fire here because
    // every layer slot is initialised in the constructor and only ever replaced by a
    // grown array, never by null.

    /** All layers' packed axis words, indexed by layer. */
    public int[][] axisWordsByLayer() {
        return axisWords;
    }

    /** The per-layer axis quad counts, indexed by layer (live; reset on the next build). */
    public int[] axisCounts() {
        return axisCounts;
    }

    /** All layers' axis auxiliary columns, indexed by layer. */
    public short[][] axisAuxByLayer() {
        return axisAux;
    }

    /** All layers' axis per-corner light columns, indexed by layer. */
    public int[][] axisLightByLayer() {
        return axisLight;
    }

    /** All layers' axis mid-texcoord columns, indexed by layer. */
    public float[][] axisMidByLayer() {
        return axisMid;
    }

    /** All layers' axis mid-block columns, indexed by layer. */
    public int[][] axisMidBlockByLayer() {
        return axisMidBlock;
    }

    /** All layers' packed general quads, indexed by layer. */
    public int[][] generalWordsByLayer() {
        return generalWords;
    }

    /** All layers' general auxiliary columns, indexed by layer. */
    public short[][] generalAuxByLayer() {
        return generalAux;
    }

    /** All layers' general per-corner light columns, indexed by layer. */
    public int[][] generalLightByLayer() {
        return generalLight;
    }

    /** All layers' general mid-texcoord columns, indexed by layer. */
    public float[][] generalMidByLayer() {
        return generalMid;
    }

    /** All layers' general mid-block columns, indexed by layer. */
    public int[][] generalMidBlockByLayer() {
        return generalMidBlock;
    }

    /** The per-layer general quad counts, indexed by layer (live; reset on the next build). */
    public int[] generalCounts() {
        return generalCounts;
    }

    /** One layer's packed axis words: {@code axisCount(layer) * 4} valid entries. */
    public int[] axisWords(int layer) {
        return axisWords[layer];
    }

    /** One layer's auxiliary column values: {@code axisCount(layer)} valid entries. */
    public short[] axisAuxArray(int layer) {
        return axisAux[layer];
    }

    /** One layer's axis per-corner light words: {@code axisCount(layer) * 2} valid entries. */
    public int[] axisLightArray(int layer) {
        return axisLight[layer];
    }

    /** One layer's general per-corner light words: {@code generalCount(layer) * 2} valid entries. */
    public int[] generalLightArray(int layer) {
        return generalLight[layer];
    }

    /**
     * Stable O(N) 6-direction face bucketing of SOLID & CUTOUT axis quads on the mesh worker
     * thread (over ordinary cached Java arrays), keeping parallel light and auxiliary arrays in
     * exact lockstep so the render thread's upload never reads back slab memory.
     */
    void prepareFaceBuckets() {
        Arrays.fill(preparedFaceCounts, 0);
        for (int layer = 0; layer < TerrainSectionStore.LAYER_TRANSLUCENT; layer++) {
            int count = axisCounts[layer];
            if (count <= 0) {
                continue;
            }
            int[] words = axisWords[layer];
            int[] counts = bucketCounts;
            Arrays.fill(counts, 0);
            if (bucketFaces.length < count) {
                bucketFaces = new byte[count];
                bucketDstOf = new int[count];
            }
            byte[] faces = bucketFaces;
            boolean alreadySorted = true;
            int prevFace = 0;
            for (int i = 0; i < count; i++) {
                int word0 = words[i * 4];
                int axis = (word0 >>> 18) & 3;
                int neg = (word0 >>> 20) & 1;
                int face = Math.min(5, axis * 2 + neg);
                faces[i] = (byte) face;
                counts[face]++;
                if (face < prevFace) {
                    alreadySorted = false;
                }
                prevFace = face;
            }
            System.arraycopy(counts, 0, preparedFaceCounts, layer * 6, 6);
            if (alreadySorted) {
                continue;
            }
            int[] offsets = bucketOffsets;
            int sum = 0;
            for (int f = 0; f < 6; f++) {
                offsets[f] = sum;
                sum += counts[f];
            }
            int[] dstOf = bucketDstOf;
            for (int i = 0; i < count; i++) {
                dstOf[i] = offsets[faces[i]]++;
            }
            int wordLen = count * 4;
            if (bucketTmpAxis.length < wordLen) {
                bucketTmpAxis = new int[wordLen];
            }
            int[] tmpAxis = bucketTmpAxis;
            for (int i = 0; i < count; i++) {
                int s = i * 4;
                int d = dstOf[i] * 4;
                tmpAxis[d] = words[s];
                tmpAxis[d + 1] = words[s + 1];
                tmpAxis[d + 2] = words[s + 2];
                tmpAxis[d + 3] = words[s + 3];
            }
            System.arraycopy(tmpAxis, 0, words, 0, wordLen);

            int[] light = axisLight[layer];
            int lightLen = count * 2;
            if (light != null && light.length >= lightLen) {
                if (bucketTmpLight.length < lightLen) {
                    bucketTmpLight = new int[lightLen];
                }
                int[] tmpLight = bucketTmpLight;
                for (int i = 0; i < count; i++) {
                    int s = i * 2;
                    int d = dstOf[i] * 2;
                    tmpLight[d] = light[s];
                    tmpLight[d + 1] = light[s + 1];
                }
                System.arraycopy(tmpLight, 0, light, 0, lightLen);
            }
            if (auxEnabled) {
                short[] aux = axisAux[layer];
                if (bucketTmpAux.length < count) {
                    bucketTmpAux = new short[count];
                }
                short[] tmp = bucketTmpAux;
                for (int i = 0; i < count; i++) {
                    tmp[dstOf[i]] = aux[i];
                }
                System.arraycopy(tmp, 0, aux, 0, count);
            }
            if (midEnabled) {
                float[] mid = axisMid[layer];
                int midLen = count * 2;
                if (bucketTmpMid.length < midLen) {
                    bucketTmpMid = new float[midLen];
                }
                float[] tmp = bucketTmpMid;
                for (int i = 0; i < count; i++) {
                    int s = i * 2;
                    int d = dstOf[i] * 2;
                    tmp[d] = mid[s];
                    tmp[d + 1] = mid[s + 1];
                }
                System.arraycopy(tmp, 0, mid, 0, midLen);
            }
            if (midBlockEnabled) {
                int[] mb = axisMidBlock[layer];
                int mbLen = count * 4;
                if (bucketTmpMidBlock.length < mbLen) {
                    bucketTmpMidBlock = new int[mbLen];
                }
                int[] tmp = bucketTmpMidBlock;
                for (int i = 0; i < count; i++) {
                    int s = i * 4;
                    int d = dstOf[i] * 4;
                    tmp[d] = mb[s];
                    tmp[d + 1] = mb[s + 1];
                    tmp[d + 2] = mb[s + 2];
                    tmp[d + 3] = mb[s + 3];
                }
                System.arraycopy(tmp, 0, mb, 0, mbLen);
            }
        }
        faceBucketsPrepared = true;
    }

    boolean faceBucketsPrepared() {
        return faceBucketsPrepared;
    }

    int[] preparedFaceCounts() {
        return faceBucketsPrepared ? preparedFaceCounts : null;
    }

    void prepareTranslucentMeta() {
        int layer = TerrainSectionStore.LAYER_TRANSLUCENT;
        translucentMeta = TerrainSectionStore.reducePackedTranslucent(
                axisWords[layer], axisCounts[layer], generalWords[layer], generalCounts[layer]);
    }

    TerrainSectionStore.TranslucentMeta translucentMeta() {
        return translucentMeta;
    }

    void clearTranslucentMeta() {
        translucentMeta = null;
    }

    /**
     * Pre-packs 64-quad cluster AABBs from the worker-side axis quad arrays (after
     * {@link #prepareFaceBuckets()}) when cluster culling is enabled, so UMA / raw
     * uploads avoid reading back from {@code VulkanSlabSpace} on the client thread.
     */
    void prepareClusterBounds() {
        prepareClusterBounds(org.soutalab.facet.vulkan.terrain.lane1.ClusterBoundsPacker.CLUSTER_CULL_ENABLED);
    }

    void prepareClusterBounds(boolean enabled) {
        if (enabled) {
            org.soutalab.facet.vulkan.terrain.lane1.ClusterBoundsPacker
                    .packSectionInto(axisWords, axisCounts, clusterBoundsScratch);
        } else {
            clusterBoundsScratch.clear();
        }
    }

    /**
     * The current build's pre-packed cluster bounds in the reusable scratch, or null
     * when none are valid. Borrowed like every other backing array here: only the
     * first {@link #precomputedClusterBoundsCount()} words are this build's, the
     * array may be longer (stale tail), and the next build on these buffers
     * overwrites it - the upload consumes it synchronously before pool return.
     */
    int[] precomputedClusterBounds() {
        return clusterBoundsScratch.count() > 0 ? clusterBoundsScratch.words() : null;
    }

    /** How many leading words of {@link #precomputedClusterBounds()} are valid. */
    int precomputedClusterBoundsCount() {
        return clusterBoundsScratch.count();
    }

    void clearPrecomputedClusterBounds() {
        clusterBoundsScratch.clear();
    }

    // The zero-copy staged form of this build (final-form Step 5): the same bytes,
    // already written into a staging chunk by the worker that meshed them. Null on
    // the legacy path. Ownership travels with the buffers: the drain takes it (and
    // the frontend settles the chunk), or the pool return discards it.
    private StagedSectionUpload stagedUpload;

    /** The staged form of this build, or null when the build was not staged. */
    public StagedSectionUpload stagedUpload() {
        return stagedUpload;
    }

    /** Attaches the staged form (worker side, once per build). */
    public void setStagedUpload(StagedSectionUpload stagedUpload) {
        this.stagedUpload = stagedUpload;
    }

    /** Takes the staged form out (drain side); the buffers no longer reference it. */
    public StagedSectionUpload takeStagedUpload() {
        StagedSectionUpload taken = stagedUpload;
        stagedUpload = null;
        return taken;
    }

    /** Discards the staged form if one is still attached, returning its chunk to the pool. */
    public void discardStagedUpload() {
        StagedSectionUpload staged = stagedUpload;
        stagedUpload = null;
        if (staged != null) {
            staged.discard();
        }
    }

    /** One layer's packed general quads, in slab word order. */
    public int[] generalWords(int layer) {
        return generalWords[layer];
    }

    /** A position snapshot for callers that inspect the mesh as separate columns. */
    public float[] generalPositions(int layer) {
        float[] positions = new float[generalCounts[layer] * 12];
        for (int quad = 0; quad < generalCounts[layer]; quad++) {
            for (int i = 0; i < 12; i++) {
                positions[quad * 12 + i] =
                        Float.intBitsToFloat(generalWords[layer][quad * GeneralQuad.WORD_COUNT + i]);
            }
        }
        return positions;
    }

    /** A metadata snapshot for callers that inspect the mesh as separate columns. */
    public int[] generalMeta(int layer) {
        int[] meta = new int[generalCounts[layer] * 9];
        for (int quad = 0; quad < generalCounts[layer]; quad++) {
            System.arraycopy(generalWords[layer], quad * GeneralQuad.WORD_COUNT + 12,
                    meta, quad * 9, 9);
        }
        return meta;
    }

    /** One layer's axis mid-texcoord values: {@code axisCount(layer) * 2} valid entries. */
    public float[] axisMidArray(int layer) {
        return axisMid[layer];
    }

    /** One layer's general mid-texcoord values: {@code generalCount(layer) * 2} valid entries. */
    public float[] generalMidArray(int layer) {
        return generalMid[layer];
    }

    /** One layer's general auxiliary column values: {@code generalCount(layer)} valid entries. */
    public short[] generalAuxArray(int layer) {
        return generalAux[layer];
    }

    /** One layer's axis mid-block values: {@code axisCount(layer) * 4} valid entries. */
    public int[] axisMidBlockArray(int layer) {
        return axisMidBlock[layer];
    }

    /** One layer's general mid-block values: {@code generalCount(layer) * 4} valid entries. */
    public int[] generalMidBlockArray(int layer) {
        return generalMidBlock[layer];
    }

    public int axisCount(int layer) {
        return axisCounts[layer];
    }

    public int axisTotal() {
        return axisCounts[0] + axisCounts[1] + axisCounts[2];
    }

    public int generalCount(int layer) {
        return generalCounts[layer];
    }

    public int generalTotal() {
        return generalCounts[0] + generalCounts[1] + generalCounts[2];
    }

    public PackedAxisQuad axisQuad(int layer, int i) {
        int base = i * 4;
        int[] words = axisWords[layer];
        return new PackedAxisQuad(words[base], words[base + 1], words[base + 2], words[base + 3]);
    }

    public short axisAux(int layer, int i) {
        return axisAux[layer][i];
    }

    public short generalAux(int layer, int i) {
        return generalAux[layer][i];
    }

    /** One quad's packed mid-block value for corner {@code c} (0..3). */
    public int axisMidBlock(int layer, int i, int c) {
        return axisMidBlock[layer][i * 4 + c];
    }

    /** One quad's packed mid-block value for corner {@code c} (0..3). */
    public int generalMidBlock(int layer, int i, int c) {
        return generalMidBlock[layer][i * 4 + c];
    }

    /** One axis quad's packed per-corner light word ({@code which} is 0 or 1). */
    public int axisCornerLight(int layer, int i, int which) {
        return axisLight[layer][i * 2 + which];
    }

    /** One general quad's packed per-corner light word ({@code which} is 0 or 1). */
    public int generalCornerLight(int layer, int i, int which) {
        return generalLight[layer][i * 2 + which];
    }

    public GeneralQuad generalQuad(int layer, int i) {
        float[] positions = new float[12];
        int base = i * GeneralQuad.WORD_COUNT;
        for (int cornerWord = 0; cornerWord < 12; cornerWord++) {
            positions[cornerWord] = Float.intBitsToFloat(generalWords[layer][base + cornerWord]);
        }
        int meta = base + 12;
        int[] m = generalWords[layer];
        int[] uvPacked = new int[4];
        System.arraycopy(m, meta + 4, uvPacked, 0, 4);
        int shadeWord = m[meta + 8];
        return new GeneralQuad(positions, m[meta], m[meta + 1], m[meta + 2], m[meta + 3], uvPacked,
                shadeWord & 0xFF, (shadeWord >>> 8) & 0xFF);
    }

    /** One layer's axis quads as a list, in emission order - the store's input shape. */
    public java.util.List<PackedAxisQuad> axisLayerList(int layer) {
        java.util.List<PackedAxisQuad> out = new java.util.ArrayList<>(axisCounts[layer]);
        for (int i = 0; i < axisCounts[layer]; i++) {
            out.add(axisQuad(layer, i));
        }
        return out;
    }

    /** One layer's general quads as a list, in emission order. */
    public java.util.List<GeneralQuad> generalLayerList(int layer) {
        java.util.List<GeneralQuad> out = new java.util.ArrayList<>(generalCounts[layer]);
        for (int i = 0; i < generalCounts[layer]; i++) {
            out.add(generalQuad(layer, i));
        }
        return out;
    }

    /**
     * The auxiliary column for the whole section: the per-quad {@code mc_Entity} ids in the
     * store's layout - every axis quad's id in layer order (SOLID, CUTOUT, TRANSLUCENT)
     * first, then every general quad's - matching the corner-light column's numbering.
     * Empty when the mesh ran without an auxiliary column.
     */
    public short[] auxColumn() {
        if (!auxEnabled) {
            return EmptyColumns.SHORTS;
        }
        short[] out = new short[axisTotal() + generalTotal()];
        int cursor = 0;
        for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
            System.arraycopy(axisAux[layer], 0, out, cursor, axisCounts[layer]);
            cursor += axisCounts[layer];
        }
        for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
            System.arraycopy(generalAux[layer], 0, out, cursor, generalCounts[layer]);
            cursor += generalCounts[layer];
        }
        return out;
    }

    /**
     * The mid-block column for the whole section, in the store's layout: every axis quad's
     * four packed ints in layer order first, then every general quad's four - (axisTotal +
     * generalTotal) * 4 ints. Empty when the mesh ran without a mid-block column.
     */
    public int[] midBlockColumn() {
        if (!midBlockEnabled) {
            return EmptyColumns.INTS;
        }
        int[] out = new int[(axisTotal() + generalTotal()) * 4];
        int cursor = 0;
        for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
            System.arraycopy(axisMidBlock[layer], 0, out, cursor, axisCounts[layer] * 4);
            cursor += axisCounts[layer] * 4;
        }
        for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
            System.arraycopy(generalMidBlock[layer], 0, out, cursor, generalCounts[layer] * 4);
            cursor += generalCounts[layer] * 4;
        }
        return out;
    }

    /**
     * The mid-texcoord column for the whole section, in the store's layout: every axis
     * quad's two floats in layer order first, then every general quad's two floats in
     * layer order - (axisTotal + generalTotal) * 2 floats. Empty when the mesh ran
     * without a mid-texcoord column.
     */
    public float[] midTexCoordColumn() {
        if (!midEnabled) {
            return EmptyColumns.FLOATS;
        }
        float[] out = new float[(axisTotal() + generalTotal()) * 2];
        int cursor = 0;
        for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
            System.arraycopy(axisMid[layer], 0, out, cursor, axisCounts[layer] * 2);
            cursor += axisCounts[layer] * 2;
        }
        for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
            System.arraycopy(generalMid[layer], 0, out, cursor, generalCounts[layer] * 2);
            cursor += generalCounts[layer] * 2;
        }
        return out;
    }

    /**
     * The per-corner light column for the whole section, in the store's layout: every axis
     * quad's two words in layer order first, then every general quad's two words in layer
     * order - (axisTotal + generalTotal) * 2 ints.
     */
    public int[] cornerLightColumn() {
        int[] out = new int[(axisTotal() + generalTotal()) * 2];
        int cursor = 0;
        for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
            System.arraycopy(axisLight[layer], 0, out, cursor, axisCounts[layer] * 2);
            cursor += axisCounts[layer] * 2;
        }
        for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
            System.arraycopy(generalLight[layer], 0, out, cursor, generalCounts[layer] * 2);
            cursor += generalCounts[layer] * 2;
        }
        return out;
    }
}
