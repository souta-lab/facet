package org.soutalab.facet.forge.terrain;

import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.core.geometry.FaceVariants;
import org.soutalab.facet.core.geometry.PackedAxisQuad;

/**
 * The zero-based section mesher (design V040-FINAL-PLAN section 2.1): turns one
 * {@link WorldSectionSnapshot} into {@link PackedAxisQuad}s (full-cube faces), {@link GeneralQuad}s
 * (baked-model geometry and fluidlogged surfaces) and the pack-only {@code mc_Entity} auxiliary
 * column, bucketed by layer.
 * <p>
 * Exposed-face extraction is word-parallel (the "18&sup3; {@code long} SWAR" of the plan): the
 * snapshot is first reduced to per-direction occlusion bitboards and per-layer cell bitboards,
 * and each direction's exposed-face mask for the whole 5,832-cell snapshot falls out of one
 * shifted AND-NOT over 92 words - no per-cell neighbour walks. Two correction passes then handle
 * what bitboards cannot express: same-state merging (glass/water against themselves) and the
 * D-57 leaf predicates, both iterating only the set bits of their (small) candidate boards.
 * <p>
 * Greedy meshing merges each (direction, layer) face plane into rectangles of equal merge key
 * (texture, atlas cell, face light, tint, and - pack ON - {@code mc_Entity}). While a pack is in
 * use, faces of sway/fluid states skip greedy merging entirely and are emitted as single quads,
 * because the pack animates those vertices per original quad.
 * <p>
 * {@link GeneralQuad} flags as produced here: bit 0 = tint present, bits 8..31 = the tint
 * colour {@code 0xRRGGBB}. General-quad UVs are the 84 B contract's per-corner Q1.15
 * sprite-local UVs (Neon UV ruling NEON-UV-RULING-2026-11-28): baked-model quads carry their
 * real sub-rectangle / rotated UVs from the face table, and the synthetic fluid faces below
 * carry the canonical full-sprite assignment in corner order. The record's shade word is
 * the shade the face table captured from the baked quad's vertex colour (fluid faces,
 * which have no baked quad, write their facing's {@link TerrainDirs#shade(int)} value - the
 * same value the pre-fix shader derived from their axis normals).
 * <p>
 * Per-corner smooth light (ledger R-107): alongside every quad the mesher emits two ints of
 * corner light - corner {@code c} at word {@code c >> 1}, bits {@code (c & 1) * 16}, holding
 * the sky sum (bits 0..5), the block sum (bits 6..11) and the AO step (bits 12..15). The sums
 * are the four vanilla sample values of {@code BlockModelRenderer}'s unweighted (full-cube)
 * branch added without the {@code >> 2}: the shader divides by 60 to recover the averaged
 * lightmap coordinate, and by 15 for the AO multiplier (the average of the four sampled
 * {@code getAmbientOcclusionLightValue}s, quantised to steps of 1/15 - exact for the vanilla
 * value set {0.2, 0.4, 0.6, 0.8, 1.0}). The 16 B / 84 B quad records are untouched: the column
 * rides the slab's auxiliary space (see {@link MeshBuffers#cornerLightColumn()}), and the pack
 * path, which reads the per-quad light out of the records as before, never sees it.
 * <p>
 * One instance is one worker's mesher: it holds scratch bitboards and allocates nothing per
 * section once warm. Not thread-safe; the build scheduler gives each platform thread its own.
 */
public final class SectionMesher {

    /** Kill switch ({@code -Dfacet.debug.probes=facet.terrain.noPackAxisPassPromote=true}). */
    private static final boolean PACK_AXIS_PASS_PROMOTE_DISABLED =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.terrain.noPackAxisPassPromote");
    private static final int WORDS = (WorldSectionSnapshot.VOLUME + 63) / 64;
    /** Direction walk order matching {@code MeshBuffers.prepareFaceBuckets()} ({@code axis * 2 + neg} = 0..5). */
    private static final int[] FACE_BUCKET_DIRS = {
            TerrainDirs.EAST, TerrainDirs.WEST,
            TerrainDirs.UP, TerrainDirs.DOWN,
            TerrainDirs.SOUTH, TerrainDirs.NORTH
    };
    /** Top-surface inset matching vanilla {@code BlockFluidRenderer} (avoids Z-fighting under ceilings). */
    private static final float FLUID_TOP_EPSILON = 0.001f;
    /**
     * The mesher's own full-sprite UV words, copied once from {@link GeneralQuad}'s
     * canonical assignment. Identity is the flat-water greedy-merge eligibility
     * sentinel ({@code writeLiquidFace} returns this exact array for UP/DOWN faces),
     * so it must stay one shared, never-mutated instance; it is private, never
     * handed out, and {@code MeshBuffers} copies the words out of it. Keeping the
     * sentinel here is what lets {@code GeneralQuad}'s table stay private without
     * allocating a copy per liquid face.
     */
    private static final int[] FULL_SPRITE_UVS = GeneralQuad.fullSpriteUvPackedCopy();

    private final long[][] occl = new long[TerrainDirs.COUNT][WORDS];
    private final long[][] layerFull = new long[TerrainLayer.COUNT][WORDS];
    private boolean currentPackInUse;
    private boolean currentGreedyEnabled;
    // Scratch buffer for plane-pure flat-water greedy merging (Meshelium flat-water census):
    // when a section's entire TRANSLUCENT layer lies on one horizontal liquid surface plane
    // (pack-OFF, greedy-ON), draw order among coplanar quads is mathematically irrelevant and
    // identical flat water cells merge into tiled GeneralQuads (up to 16x16).
    private static final int FLAT_WATER_MAX = 256;
    private int flatWaterCount;
    private int flatWaterPlaneY;
    private float flatWaterSurfaceY;
    private boolean flatWaterSinglePlane;
    private final int[] flatWaterX = new int[FLAT_WATER_MAX];
    private final int[] flatWaterZ = new int[FLAT_WATER_MAX];
    private final int[] flatWaterTex = new int[FLAT_WATER_MAX];
    private final int[] flatWaterLightWord = new int[FLAT_WATER_MAX];
    private final int[] flatWaterFlags = new int[FLAT_WATER_MAX];
    private final int[] flatWaterAlpha = new int[FLAT_WATER_MAX];
    private final int[] flatWaterL0 = new int[FLAT_WATER_MAX];
    private final int[] flatWaterL1 = new int[FLAT_WATER_MAX];
    private final int[] flatWaterState = new int[FLAT_WATER_MAX];
    private final int[] flatWaterGrid = new int[FLAT_WATER_MAX];
    private final boolean[] flatWaterUsed = new boolean[FLAT_WATER_MAX];
    private final long[] leaves = new long[WORDS];
    private final long[] mergeable = new long[WORDS];
    private final long[] noGreedy = new long[WORDS];
    /** Cells whose state carries baked-model (general) quads; gates {@link #emitGeneralQuads}. */
    private final long[] generalCells = new long[WORDS];

    private final long[] shifted = new long[WORDS];
    private final long[] mask = new long[WORDS];

    /**
     * Eldritch faces (#2114 ruling parts 2+3) the axis correction took out of
     * the current direction/layer mask: snapshot index, direction and the
     * centre-warp offset pair per entry, in axis-walk order. Only inner cells
     * are recorded - apron faces are never emitted - and an inner cell holds at
     * most six faces, so six entries per snapshot cell cannot overflow. The
     * axis form cannot carry a per-face centre UV, so these faces are re-emitted
     * as subdivided general quads by {@link #emitEldritchFaces}.
     */
    private static final int ELDRITCH_FACE_CAPACITY =
            WorldSectionSnapshot.VOLUME * TerrainDirs.COUNT;
    private final int[] eldritchCellsTaken = new int[ELDRITCH_FACE_CAPACITY];
    private final int[] eldritchDirsTaken = new int[ELDRITCH_FACE_CAPACITY];
    private final float[] eldritchWarpsTaken = new float[ELDRITCH_FACE_CAPACITY * 2];
    private final float[] eldritchWarpScratch = new float[2];
    private int eldritchTaken;
    /** Scratch subdivided-face vertices (4 corners, 4 edge midpoints, centre) and their UVs. */
    private final float[] eldritchVerts = new float[9 * 3];
    private final float[] eldritchUvs = new float[9 * 2];
    private final int[] eldritchUvPacked = new int[4];
    /**
     * Fixed subdivision topology, shared by every face the instance emits: the four
     * corner edges seeded with edge midpoints, and the four sub-quads over the nine
     * vertices. Read-only, so a face run never leaves stale rows behind.
     */
    private final int[][] eldritchEdges = {{0, 1}, {1, 2}, {2, 3}, {3, 0}};
    private final int[][] eldritchSubQuads = {{0, 4, 8, 7}, {4, 1, 5, 8}, {8, 5, 2, 6}, {7, 8, 6, 3}};

    private final boolean[] hasLayerFull = new boolean[TerrainLayer.COUNT];
    private boolean hasLeaves;
    private boolean hasMergeable;
    private boolean hasGeneral;

    private final long[] gridKeyA = new long[256];
    private final long[] gridKeyB = new long[256];
    private final long[] gridKeyC = new long[256];
    private final int[] gridOverlay = new int[256];
    private final int[] gridEmissive = new int[256];
    private final int[] gridBakedOverlay = new int[256];
    private final int[] gridBakedOverlayTint = new int[256];
    private final int[] gridBakedOverlayAlpha = new int[256];
    private final boolean[] gridFilled = new boolean[256];
    private final boolean[] gridUsed = new boolean[256];

    private final BlockFaceData.ModelQuadView quadView = new BlockFaceData.ModelQuadView();
    /**
     * Scratch for the current general quad's pre-orientation UVs: a CTM
     * replacement tile with an orientation turns {@code quadView.uvPacked} in
     * place, while the general-pool overlay still follows the quad's own UV
     * mapping. Filled only when an orientation actually turns the UVs.
     */
    private final int[] generalOriginalUv = new int[4];
    private final float[] generalPositions = new float[12];
    /** The current general cell's position offset, in blocks. */
    private final float[] cellOffset = new float[3];
    /** Scratch per-corner packed UVs for synthesised liquid side faces. */
    private final int[] fluidUvs = new int[4];
    /** Scratch for the quad currently being emitted: its four packed corner-light fields. */
    private final int[] cornerFields = new int[4];
    /** Scratch for the quad currently being emitted: its four packed mid-block values. */
    private final int[] midBlockFields = new int[4];
    /** Scratch per-axis mid-block offsets for the axis emission form. */
    private final int[] midBlockAxisValues = new int[3];
    /** Scratch for the sprite rectangle of the face currently being emitted ({minU, minV, sizeU, sizeV}). */
    private final float[] spriteRect = new float[4];
    private final float[] orientedUv = new float[2];
    /** Scratch cell coordinates for the corner-light sampling of an axis rectangle. */
    /** Scratch cell coordinates of the greedy rectangle currently being emitted. */
    private final int[] greedyCell = new int[3];
    /** Scratch cell coordinates of the merge-key grid cell currently being filled. */
    private final int[] gridCell = new int[3];
    private final SectionVisibilityBaker visibilityBaker = new SectionVisibilityBaker();
    /** Active pack's sanitized {@code ambientOcclusionLevel} in {@code [0, 1]} for this bake. */
    private float currentAmbientOcclusionLevel = 1.0f;

    /**
     * Sanitizes {@code ambientOcclusionLevel} to a finite float in {@code [0, 1]},
     * returning {@code 1.0f} for non-finite inputs and normalizing {@code -0.0f} to {@code +0.0f}.
     */
    static float sanitizeAmbientOcclusionLevel(float level) {
        if (!Float.isFinite(level)) {
            return 1.0f;
        }
        if (level <= 0.0f) {
            return 0.0f;
        }
        if (level >= 1.0f) {
            return 1.0f;
        }
        return level;
    }

    /**
     * Quantizes a four-sample smooth AO sum ({@code aoSum} in {@code [0, 4]}) into the
     * 4-bit corner light field AO step ({@code 0..15}) scaled by {@code aoLevel} in
     * {@code [0, 1]}: {@code effectiveAo = 1 - aoLevel * (1 - rawAo)}.
     * When {@code aoLevel == 1.0f}, evaluates {@code aoSum * 0.25f * 15.0f} directly
     * for bit-for-bit identity with the unscaled path.
     */
    static int quantizeAoStep(float aoSum, float aoLevel) {
        if (aoLevel == 1.0f) {
            return Math.max(0, Math.min(15, Math.round(aoSum * 0.25f * 15.0f)));
        }
        float rawAo = aoSum * 0.25f;
        float effectiveAo = 1.0f - aoLevel * (1.0f - rawAo);
        return Math.max(0, Math.min(15, Math.round(effectiveAo * 15.0f)));
    }

    private TerrainCtm.Tile ctmTile(WorldSectionSnapshot snapshot, BlockFaceData data,
                                   int index, int dir, int original) {
        TerrainCtm ctm = data.terrainCtm();
        return ctm == null ? null : ctm.replacement(snapshot, data, index, dir, original);
    }

    /** One corner's fullbright light field: both channels at their maximum sum, AO step 15. */
    static final int FULLBRIGHT_CORNER_FIELD = 60 | (60 << 6) | (15 << 12);

    /**
     * The emissive tile drawn over a face showing {@code texture} (its final
     * texture, after any CTM replacement), or null (#2158). Under a shader
     * pack the second quad is not emitted: packs run their own emissive/PBR
     * handling over the base quad, and an extra fullbright quad would fight
     * it - the same guard the CTM overlay takes in {@link #ctmOverlay}.
     */
    private TerrainCtm.Tile emissiveTile(BlockFaceData data, MesherOptions options, int texture) {
        TerrainCtm ctm = data.terrainCtm();
        return ctm == null || options.packInUse() ? null : ctm.emissiveFor(texture);
    }

    private TerrainCtm.Tile ctmOverlay(WorldSectionSnapshot snapshot, BlockFaceData data,
                                      MesherOptions options, int index, int dir, int original) {
        TerrainCtm ctm = data.terrainCtm();
        int state = snapshot.stateAt(index);
        int layer = data.layer(state);
        // The overlay quad draws in CUTOUT after SOLID, so the base must be
        // emitted as SOLID. Grass maps to CUTOUT but its opaque sprite is
        // promoted to SOLID at emit time (promoteAxisCutout), so test the
        // emitted layer, not the block's declared layer.
        boolean baseEmitsSolid = layer == TerrainLayer.SOLID.ordinal()
                || (layer == TerrainLayer.CUTOUT.ordinal()
                        && data.isSpriteOpaque(original)
                        && !data.isLeaves(state)
                        && data.faceAlpha(state, dir) == 255);
        if (ctm == null || options.packInUse() || !baseEmitsSolid) {
            return null;
        }
        TerrainCtm.Tile tile = ctm.overlay(snapshot, data, index, dir, original);
        return tile == null || tile.cell() < 0 ? null : tile;
    }

    /** Meshes one snapshot into {@code out} (reset first). */
    public void mesh(WorldSectionSnapshot snapshot, BlockFaceData data, MesherOptions options, MeshBuffers out) {
        this.currentPackInUse = options.packInUse();
        this.currentGreedyEnabled = options.greedyEnabled();
        this.currentAmbientOcclusionLevel = sanitizeAmbientOcclusionLevel(data.ambientOcclusionLevel());
        this.flatWaterCount = 0;
        this.flatWaterSinglePlane = true;
        out.reset(options.requirements().needsAuxiliaryColumn(),
                options.requirements().needsMidTexCoordColumn(),
                options.requirements().needsMidBlockColumn());
        beginPathCensus(snapshot);
        buildBoards(snapshot, data);
        out.setSectionFlags(visibilityBaker.bake(snapshot, occl));
        applySolidify(snapshot, data, options);
        eldritchTaken = 0;
        emitAxisFaces(snapshot, data, options, out);
        emitEldritchFaces(snapshot, data, options, out);
        emitGeneralQuads(snapshot, data, options, out);
        emitBlockEntityQuads(snapshot, data, out);
        emitFluids(snapshot, data, out);
        flushFlatWater(out);
        endPathCensus(snapshot);
    }

    // ---------------------------------------------------------------------------------------------
    // R-125 instrument 5: the per-build path census for watched sections
    // ---------------------------------------------------------------------------------------------

    /** Whether this build's section is watched and at least one state is watched. */
    private boolean pathCensusActive;
    /** The watched state ids for this build (the census' snapshot array, read-only). */
    private int[] pathCensusStates = new int[0];
    /** Axis-path emissions per watched state, parallel to {@link #pathCensusStates}. */
    private long[] pathCensusAxis = new long[0];
    /** General-path emissions per watched state, parallel to {@link #pathCensusStates}. */
    private long[] pathCensusGeneral = new long[0];
    /** R-143 attribution: (state &lt;&lt; 32 | textureIndex) -&gt; {emitted, culled} for this build. */
    private final java.util.Map<Long, int[]> emittedGeneralCounts = new java.util.HashMap<>();

    private void beginPathCensus(WorldSectionSnapshot snapshot) {
        pathCensusStates = org.soutalab.facet.vulkan.SectionQuadCensus.watchedStates();
        pathCensusActive = pathCensusStates.length > 0
                && org.soutalab.facet.vulkan.SectionQuadCensus.isWatched(
                        snapshot.sectionX(), snapshot.sectionY(), snapshot.sectionZ());
        if (pathCensusAxis.length < pathCensusStates.length) {
            pathCensusAxis = new long[pathCensusStates.length];
            pathCensusGeneral = new long[pathCensusStates.length];
        }
        java.util.Arrays.fill(pathCensusAxis, 0L);
        java.util.Arrays.fill(pathCensusGeneral, 0L);
        emittedGeneralCounts.clear();
    }

    /** One general quad's attribution for the R-143 census (emitted or facing-culled). */
    private void noteEmittedGeneral(int state, int textureIndex, boolean emitted) {
        if (!pathCensusActive) {
            return;
        }
        long key = ((long) state << 32) | (textureIndex & 0xFFFF_FFFFL);
        int[] counts = emittedGeneralCounts.computeIfAbsent(key, k -> new int[2]);
        counts[emitted ? 0 : 1]++;
    }

    private void countPath(int state, boolean axis) {
        if (!pathCensusActive) {
            return;
        }
        for (int i = 0; i < pathCensusStates.length; i++) {
            if (pathCensusStates[i] == state) {
                if (axis) {
                    pathCensusAxis[i]++;
                } else {
                    pathCensusGeneral[i]++;
                }
                return;
            }
        }
    }

    private void endPathCensus(WorldSectionSnapshot snapshot) {
        if (!pathCensusActive) {
            return;
        }
        java.util.Map<Integer, long[]> counts = new java.util.HashMap<>();
        for (int i = 0; i < pathCensusStates.length; i++) {
            counts.put(pathCensusStates[i], new long[]{pathCensusAxis[i], pathCensusGeneral[i]});
        }
        org.soutalab.facet.vulkan.SectionQuadCensus.notePathCounts(
                snapshot.sectionX(), snapshot.sectionY(), snapshot.sectionZ(), counts);
        org.soutalab.facet.vulkan.SectionQuadCensus.noteEmittedGeneral(
                snapshot.sectionX(), snapshot.sectionY(), snapshot.sectionZ(),
                emittedGeneralCounts);
    }

    // ---------------------------------------------------------------------------------------------
    // Bitboard construction and corrections
    // ---------------------------------------------------------------------------------------------

    private void buildBoards(WorldSectionSnapshot snapshot, BlockFaceData data) {
        for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
            java.util.Arrays.fill(occl[dir], 0L);
        }
        for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
            java.util.Arrays.fill(layerFull[layer], 0L);
        }
        java.util.Arrays.fill(leaves, 0L);
        java.util.Arrays.fill(mergeable, 0L);
        java.util.Arrays.fill(noGreedy, 0L);
        java.util.Arrays.fill(generalCells, 0L);
        java.util.Arrays.fill(hasLayerFull, false);
        hasLeaves = false;
        hasMergeable = false;
        hasGeneral = false;

        int[] states = snapshot.states();
        long[] occl0 = occl[0];
        long[] occl1 = occl[1];
        long[] occl2 = occl[2];
        long[] occl3 = occl[3];
        long[] occl4 = occl[4];
        long[] occl5 = occl[5];
        int prevState = BlockFaceData.AIR;
        int prevFlags = BlockFaceData.BOARD_IS_AIR;
        for (int i = 0; i < WorldSectionSnapshot.VOLUME; i++) {
            int state = states[i];
            if (state == BlockFaceData.AIR) {
                continue;
            }
            int flags;
            if (state == prevState) {
                flags = prevFlags;
            } else {
                prevState = state;
                flags = data.cellBoardFlags(state);
                prevFlags = flags;
            }
            if ((flags & BlockFaceData.BOARD_IS_AIR) != 0) {
                continue;
            }
            long bit = 1L << (i & 63);
            int word = i >>> 6;
            int occlBits = flags & BlockFaceData.BOARD_OCCL_MASK;
            if (occlBits == BlockFaceData.BOARD_OCCL_MASK) {
                occl0[word] |= bit;
                occl1[word] |= bit;
                occl2[word] |= bit;
                occl3[word] |= bit;
                occl4[word] |= bit;
                occl5[word] |= bit;
            } else if (occlBits != 0) {
                if ((occlBits & 1) != 0) occl0[word] |= bit;
                if ((occlBits & 2) != 0) occl1[word] |= bit;
                if ((occlBits & 4) != 0) occl2[word] |= bit;
                if ((occlBits & 8) != 0) occl3[word] |= bit;
                if ((occlBits & 16) != 0) occl4[word] |= bit;
                if ((occlBits & 32) != 0) occl5[word] |= bit;
            }
            if ((flags & BlockFaceData.BOARD_FULL_CUBE) != 0) {
                int layer = (flags >>> BlockFaceData.BOARD_LAYER_SHIFT) & BlockFaceData.BOARD_LAYER_MASK;
                layerFull[layer][word] |= bit;
                hasLayerFull[layer] = true;
            }
            if ((flags & BlockFaceData.BOARD_LEAVES) != 0) {
                leaves[word] |= bit;
                hasLeaves = true;
            }
            if ((flags & BlockFaceData.BOARD_CULLS_SAME) != 0) {
                mergeable[word] |= bit;
                hasMergeable = true;
            }
            if ((flags & BlockFaceData.BOARD_NO_GREEDY) != 0) {
                noGreedy[word] |= bit;
            }
            if ((flags & BlockFaceData.BOARD_HAS_GENERAL) != 0) {
                generalCells[word] |= bit;
                hasGeneral = true;
            }
        }
    }

    /**
     * The D-57 material swap, as board surgery: a surrounded leaf cell (SOLID modes, pack OFF)
     * leaves its natural layer board and joins the SOLID board, so its faces emit as solid.
     */
    private void applySolidify(WorldSectionSnapshot snapshot, BlockFaceData data, MesherOptions options) {
        if (!hasLeaves) {
            return;
        }
        if (options.leafMode() != NativeLeafCulling.Mode.SOLID
                && options.leafMode() != NativeLeafCulling.Mode.SOLID_AGGRESSIVE) {
            return;
        }
        if (options.packInUse()) {
            return;
        }
        for (int y = 1; y <= WorldSectionSnapshot.INNER; y++) {
            for (int z = 1; z <= WorldSectionSnapshot.INNER; z++) {
                for (int x = 1; x <= WorldSectionSnapshot.INNER; x++) {
                    int i = WorldSectionSnapshot.index(x, y, z);
                    if ((leaves[i >>> 6] & (1L << (i & 63))) == 0L) {
                        continue;
                    }
                    int state = snapshot.stateAt(i);
                    if (!data.isFullCube(state)) {
                        continue;
                    }
                    if (!NativeLeafCulling.isSurrounded(snapshot, data, x, y, z, options.leafMode())) {
                        continue;
                    }
                    int word = i >>> 6;
                    long bit = 1L << (i & 63);
                    layerFull[data.layer(state)][word] &= ~bit;
                    layerFull[TerrainLayer.SOLID.ordinal()][word] |= bit;
                    hasLayerFull[TerrainLayer.SOLID.ordinal()] = true;
                    // The swap is a material change, not a layer relabel: the cell stops being
                    // leaves for suppression (its faces must emit - that is the swap's point) and
                    // starts occluding like the solid cube it now is.
                    leaves[word] &= ~bit;
                    for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
                        occl[dir][word] |= bit;
                    }
                }
            }
        }
    }

    /** dst bit i := src bit (i + shift). Bits past the snapshot read as 0. */
    private static void shiftBoard(long[] src, int shift, long[] dst) {
        int wordShift = Math.floorDiv(shift, 64);
        int bitShift = Math.floorMod(shift, 64);
        for (int w = 0; w < WORDS; w++) {
            int s = w + wordShift;
            long value = 0L;
            if (s >= 0 && s < WORDS) {
                value = src[s] >>> bitShift;
            }
            // The carry word is guarded independently: at the low end of a negative
            // shift the primary source word is one past the board (s == -1) while the
            // carry source src[0] is in range. Nesting this term inside the primary
            // guard dropped it, which read the bottom layer's DOWN neighbours as
            // unoccluded and leaked its faces (caught by the D11-a A-4 buried-section
            // contract; the bitShift != 0 condition stays - a long shift by 64 would
            // alias to a shift by 0, not to zero).
            if (bitShift != 0 && s + 1 >= 0 && s + 1 < WORDS) {
                value |= src[s + 1] << (64 - bitShift);
            }
            dst[w] = value;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Axis faces: exposure masks, corrections, greedy meshing
    // ---------------------------------------------------------------------------------------------

    private void emitAxisFaces(WorldSectionSnapshot snapshot, BlockFaceData data,
                               MesherOptions options, MeshBuffers out) {
        boolean anyLayer = false;
        for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
            if (hasLayerFull[layer]) {
                anyLayer = true;
                break;
            }
        }
        if (!anyLayer) {
            return;
        }
        int[] states = snapshot.states();
        // Walk directions in MeshBuffers.prepareFaceBuckets() order (axis*2 + neg = 0..5:
        // EAST, WEST, UP, DOWN, SOUTH, NORTH) so SOLID/CUTOUT axis arrays arrive already
        // bucket-sorted and prepareFaceBuckets() skips the 5-array scatter copy.
        for (int faceBucket = 0; faceBucket < TerrainDirs.COUNT; faceBucket++) {
            int dir = FACE_BUCKET_DIRS[faceBucket];
            int opp = TerrainDirs.opposite(dir);
            shiftBoard(occl[opp], WorldSectionSnapshot.offset(dir), shifted);
            for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
                if (!hasLayerFull[layer]) {
                    continue;
                }
                long anyMask = 0L;
                for (int w = 0; w < WORDS; w++) {
                    long m = layerFull[layer][w] & ~shifted[w];
                    mask[w] = m;
                    anyMask |= m;
                }
                if (anyMask == 0L) {
                    continue;
                }
                correctEscapedFaces(data, states, dir);
                correctEldritchFaces(snapshot, data, states, dir);
                if (hasMergeable) {
                    correctSameState(snapshot, data, states, dir);
                }
                if (hasLeaves) {
                    correctLeafSuppression(snapshot, data, options, dir);
                }
                if (options.packInUse() || !options.greedyEnabled()) {
                    // Shader packs (packInUse) sample gl_MultiTexCoord0 directly in
                    // gbuffers_terrain without Lane 1's per-cell fract() tiling and
                    // derive sprite bounds from (texCoord - mc_midTexCoord), so any
                    // merged quad (extentU > 1 || extentV > 1) walks across adjacent
                    // sprites in the block atlas. Emit every surviving face as a 1x1
                    // unit quad under a pack, matching the pack-OFF greedyEnabled=false
                    // arm (K2 diagnostic arm, Gate G2-31).
                    emitSingles(snapshot, data, options, out, dir, layer);
                } else if (hasExposedFaces(mask)) {
                    greedyLayer(snapshot, data, options, out, dir, layer);
                }
            }
        }
    }

    static boolean hasExposedFaces(long[] mask) {
        for (long word : mask) {
            if (word != 0L) {
                return true;
            }
        }
        return false;
    }

    /**
     * UV-escape suppression (ruling section 5.3): a full-cube cell whose face on this direction
     * escaped into the general pool (partial-rectangle or rotated/flipped UVs) loses its axis
     * face here; the general path emits the face's real quads instead.
     */
    private void correctEscapedFaces(BlockFaceData data, int[] states, int dir) {
        for (int w = 0; w < WORDS; w++) {
            long bits = mask[w];
            while (bits != 0L) {
                int bit = Long.numberOfTrailingZeros(bits);
                bits &= bits - 1;
                int i = (w << 6) + bit;
                if (i < WorldSectionSnapshot.VOLUME && data.faceEscapesToGeneral(states[i], dir)) {
                    mask[w] &= ~(1L << bit);
                }
            }
        }
    }

    /**
     * Eldritch exclusion (#2114 ruling part 2): a full-cube face whose sprite
     * carries an eldritch mod texture loses its axis face here, on the
     * {@link #correctEscapedFaces} precedent, and is recorded for the
     * subdivision seat in {@link #emitEldritchFaces}. The predicate is the
     * part-1 warp query, not {@code faceEscapesToGeneral}: eldritch-ness lives
     * in {@link TerrainCtm}'s mod-texture map, not in the baked UV shape. The
     * exclusion and the subdivision seat land together - clearing the mask
     * bit alone would delete the face outright.
     *
     * <p>Same-cull guard (#5134): this correction runs before
     * {@link #correctSameState}, and the subdivision seat re-emits taken
     * faces unconditionally, so a face the same-state correction would have
     * culled must not be taken here. Such a face is simply left in the mask:
     * {@code correctSameState} then clears it exactly as it would have
     * without the eldritch seat, and nothing is emitted for it on either
     * path. The check mirrors {@code correctSameState}'s own candidate set
     * (the mergeable board, an in-range neighbour, {@link #sameCullThins}),
     * so faces outside that set are taken exactly as before. Apron cells are
     * never taken: emission is inner-only, and an apron face's light index
     * ({@code i + offset(dir)}) can leave the snapshot arrays - the bottom or
     * top apron facing outward, for one. Skipping them is output-neutral and
     * keeps the subdivision seat's indices in range.
     */
    private void correctEldritchFaces(WorldSectionSnapshot snapshot, BlockFaceData data,
                                      int[] states, int dir) {
        TerrainCtm ctm = data.terrainCtm();
        if (ctm == null) {
            return;
        }
        int size = WorldSectionSnapshot.SIZE;
        for (int w = 0; w < WORDS; w++) {
            long bits = mask[w];
            while (bits != 0L) {
                int bit = Long.numberOfTrailingZeros(bits);
                bits &= bits - 1;
                int i = (w << 6) + bit;
                if (i >= WorldSectionSnapshot.VOLUME) {
                    continue;
                }
                // Apron cells never emit faces (emission is inner-only), and an
                // apron face's light index (i + offset(dir)) can leave the
                // snapshot arrays - the bottom apron facing DOWN, for one - so
                // skip non-inner cells here: taking one out of the mask and
                // recording it for the subdivision seat crashed the build in
                // emitEldritchFaces. Skipping is output-neutral.
                int x = i % size;
                int y = i / (size * size);
                int z = i / size % size;
                if (!WorldSectionSnapshot.isInner(x, y, z)) {
                    continue;
                }
                int state = states[i];
                if ((mergeable[w] & (1L << bit)) != 0L) {
                    int neighbor = i + WorldSectionSnapshot.offset(dir);
                    if (neighbor >= 0 && neighbor < WorldSectionSnapshot.VOLUME
                            && sameCullThins(data, state, states[neighbor])) {
                        continue;
                    }
                }
                BlockFaceData.FaceLook look = faceLook(snapshot, data, state, dir,
                        x - 1, y - 1, z - 1);
                int original = look == null ? data.faceTexture(state, dir) : look.texture();
                if (ctm.eldritchWarp(snapshot, data, i, dir, original, eldritchWarpScratch)
                        && eldritchTaken < eldritchCellsTaken.length) {
                    mask[w] &= ~(1L << bit);
                    eldritchCellsTaken[eldritchTaken] = i;
                    eldritchDirsTaken[eldritchTaken] = dir;
                    eldritchWarpsTaken[eldritchTaken * 2] = eldritchWarpScratch[0];
                    eldritchWarpsTaken[eldritchTaken * 2 + 1] = eldritchWarpScratch[1];
                    eldritchTaken++;
                }
            }
        }
    }

    /**
     * Same-culling correction: a mergeable cell's face dies when the neighbour thins
     * against it under {@link #sameCullThins} (the identical state, or another state of
     * the same block for a non-glass breakable).
     */
    private void correctSameState(WorldSectionSnapshot snapshot, BlockFaceData data,
                                  int[] states, int dir) {
        int offset = WorldSectionSnapshot.offset(dir);
        for (int w = 0; w < WORDS; w++) {
            long candidates = mask[w] & mergeable[w];
            while (candidates != 0L) {
                int bit = Long.numberOfTrailingZeros(candidates);
                candidates &= candidates - 1;
                int i = (w << 6) + bit;
                // The candidate boards span the whole 18^3 snapshot, apron included,
                // but an apron cell's outward neighbour is outside the snapshot: the
                // unguarded read threw ArrayIndexOutOfBoundsException for any
                // same-state-culling full cube (glass and its kin) sitting in the
                // apron layer a direction points out of - the top and bottom layers
                // above all - and the whole build completed exceptionally (R-124
                // path 3: in a built world with glass spanning section borders,
                // most sections carry such a cell, so most builds died here).
                // Skipping the out-of-range neighbour is output-neutral: apron
                // faces are never emitted (emission is inner-only), and every
                // inner cell's neighbour is in range by construction.
                int neighbor = i + offset;
                if (i < WorldSectionSnapshot.VOLUME && neighbor >= 0
                        && neighbor < WorldSectionSnapshot.VOLUME
                        && sameCullThins(data, states[i], states[neighbor])) {
                    mask[w] &= ~(1L << bit);
                }
            }
        }
    }

    /**
     * Whether the shared face between a cell of {@code state} and a cell of
     * {@code neighbor} thins under the same-culling rules: identical states always thin
     * each other, and states of one same-block cull group (the variants of a non-glass
     * breakable) thin each other across states - vanilla
     * {@code BlockBreakable.shouldSideBeRendered} drops the face against the same block
     * whatever the state, while the glass family keeps it when the state differs
     * (glass-family states carry no group, so they thin only identically).
     */
    private static boolean sameCullThins(BlockFaceData data, int state, int neighbor) {
        if (neighbor == state) {
            return true;
        }
        int group = data.sameBlockCullGroup(state);
        return group != 0 && data.sameBlockCullGroup(neighbor) == group;
    }

    /** D-57 face suppression over the leaf cells present in the current mask. */
    private void correctLeafSuppression(WorldSectionSnapshot snapshot, BlockFaceData data,
                                        MesherOptions options, int dir) {
        if (options.leafMode() == NativeLeafCulling.Mode.NONE) {
            return;
        }
        for (int w = 0; w < WORDS; w++) {
            long candidates = mask[w] & leaves[w];
            while (candidates != 0L) {
                int bit = Long.numberOfTrailingZeros(candidates);
                candidates &= candidates - 1;
                int i = (w << 6) + bit;
                if (i >= WorldSectionSnapshot.VOLUME) {
                    continue;
                }
                int x = i % WorldSectionSnapshot.SIZE;
                int z = (i / WorldSectionSnapshot.SIZE) % WorldSectionSnapshot.SIZE;
                int y = i / (WorldSectionSnapshot.SIZE * WorldSectionSnapshot.SIZE);
                if (NativeLeafCulling.shouldSuppressFace(snapshot, data, x, y, z, dir, options.leafMode())) {
                    mask[w] &= ~(1L << bit);
                }
            }
        }
    }

    private void emitSingles(WorldSectionSnapshot snapshot, BlockFaceData data,
                             MesherOptions options, MeshBuffers out, int dir, int layer) {
        for (int w = 0; w < WORDS; w++) {
            long bits = mask[w];
            while (bits != 0L) {
                int bit = Long.numberOfTrailingZeros(bits);
                bits &= bits - 1;
                int i = (w << 6) + bit;
                if (i >= WorldSectionSnapshot.VOLUME) {
                    continue;
                }
                int x = i % WorldSectionSnapshot.SIZE;
                int z = (i / WorldSectionSnapshot.SIZE) % WorldSectionSnapshot.SIZE;
                int y = i / (WorldSectionSnapshot.SIZE * WorldSectionSnapshot.SIZE);
                if (!WorldSectionSnapshot.isInner(x, y, z)) {
                    continue;
                }
                long light = axisCornerFields(snapshot, data, dir, x - 1, y - 1, z - 1);
                emitQuad(snapshot, data, options, out, dir, layer,
                        x - 1, y - 1, z - 1, 1, 1, light);
            }
        }
    }

    private void greedyLayer(WorldSectionSnapshot snapshot, BlockFaceData data,
                             MesherOptions options, MeshBuffers out, int dir, int layer) {
        int axis = TerrainDirs.axis(dir);
        int uAxis = TerrainDirs.uAxis(dir);
        int vAxis = TerrainDirs.vAxis(dir);
        for (int a = 0; a < WorldSectionSnapshot.INNER; a++) {
            if (!buildGrid(snapshot, data, options, dir, axis, uAxis, vAxis, a)) {
                continue;
            }
            for (int v = 0; v < WorldSectionSnapshot.INNER; v++) {
                for (int u = 0; u < WorldSectionSnapshot.INNER; u++) {
                    int g = v * 16 + u;
                    if (!gridFilled[g] || gridUsed[g]) {
                        continue;
                    }
                    long keyA = gridKeyA[g];
                    long keyB = gridKeyB[g];
                    long keyC = gridKeyC[g];
                    int overlay = gridOverlay[g];
                    int emissive = gridEmissive[g];
                    int bakedOverlay = gridBakedOverlay[g];
                    int bakedOverlayTint = gridBakedOverlayTint[g];
                    int bakedOverlayAlpha = gridBakedOverlayAlpha[g];
                    int f00 = (int) (keyC & 0xFFFFL);
                    int f10 = (int) ((keyC >>> 16) & 0xFFFFL);
                    int f01 = (int) ((keyC >>> 32) & 0xFFFFL);
                    int f11 = (int) ((keyC >>> 48) & 0xFFFFL);
                    int width = 1;
                    int height = 1;
                    long mergedLight = keyC;
                    if (f00 == f10 && f00 == f01 && f00 == f11) {
                        // Fast path: uniform corner light/AO (constant affine field).
                        while (u + width < WorldSectionSnapshot.INNER) {
                            int n = v * 16 + u + width;
                            if (!gridFilled[n] || gridUsed[n] || gridKeyA[n] != keyA || gridKeyB[n] != keyB
                                    || gridKeyC[n] != keyC || gridOverlay[n] != overlay || gridEmissive[n] != emissive
                                    || gridBakedOverlay[n] != bakedOverlay
                                    || gridBakedOverlayTint[n] != bakedOverlayTint
                                    || gridBakedOverlayAlpha[n] != bakedOverlayAlpha) {
                                break;
                            }
                            width++;
                        }
                        growFlat:
                        while (v + height < WorldSectionSnapshot.INNER) {
                            for (int du = 0; du < width; du++) {
                                int n = (v + height) * 16 + u + du;
                                if (!gridFilled[n] || gridUsed[n] || gridKeyA[n] != keyA || gridKeyB[n] != keyB
                                        || gridKeyC[n] != keyC || gridOverlay[n] != overlay || gridEmissive[n] != emissive
                                        || gridBakedOverlay[n] != bakedOverlay
                                        || gridBakedOverlayTint[n] != bakedOverlayTint
                                        || gridBakedOverlayAlpha[n] != bakedOverlayAlpha) {
                                    break growFlat;
                                }
                            }
                            height++;
                        }
                    } else {
                        // Exact integer affine merge (Meshelium): GPU linear interpolation across
                        // a 4-vertex quad reproduces every original interior corner bit-identically
                        // iff all three channels (blockLight*4, skyLight*4, aoStep) satisfy
                        // v(i, j) == v00 + i * du + j * dv over the merged lattice.
                        int b00 = f00 & 0x3F;
                        int s00 = (f00 >>> 6) & 0x3F;
                        int a00 = (f00 >>> 12) & 0xF;
                        int duB = (f10 & 0x3F) - b00;
                        int duS = ((f10 >>> 6) & 0x3F) - s00;
                        int duA = ((f10 >>> 12) & 0xF) - a00;
                        int dvB = (f01 & 0x3F) - b00;
                        int dvS = ((f01 >>> 6) & 0x3F) - s00;
                        int dvA = ((f01 >>> 12) & 0xF) - a00;
                        boolean planar = (f11 & 0x3F) == b00 + duB + dvB
                                && ((f11 >>> 6) & 0x3F) == s00 + duS + dvS
                                && ((f11 >>> 12) & 0xF) == a00 + duA + dvA;
                        if (planar) {
                            while (u + width < WorldSectionSnapshot.INNER) {
                                int n = v * 16 + u + width;
                                if (!gridFilled[n] || gridUsed[n] || gridKeyA[n] != keyA || gridKeyB[n] != keyB
                                        || gridOverlay[n] != overlay || gridEmissive[n] != emissive
                                        || gridBakedOverlay[n] != bakedOverlay
                                        || gridBakedOverlayTint[n] != bakedOverlayTint
                                        || gridBakedOverlayAlpha[n] != bakedOverlayAlpha
                                        || !matchesAffineCell(gridKeyC[n], b00, s00, a00,
                                                duB, duS, duA, dvB, dvS, dvA, width, 0)) {
                                    break;
                                }
                                width++;
                            }
                            growAffine:
                            while (v + height < WorldSectionSnapshot.INNER) {
                                for (int du = 0; du < width; du++) {
                                    int n = (v + height) * 16 + u + du;
                                    if (!gridFilled[n] || gridUsed[n] || gridKeyA[n] != keyA || gridKeyB[n] != keyB
                                            || gridOverlay[n] != overlay || gridEmissive[n] != emissive
                                            || gridBakedOverlay[n] != bakedOverlay
                                            || gridBakedOverlayTint[n] != bakedOverlayTint
                                            || gridBakedOverlayAlpha[n] != bakedOverlayAlpha
                                            || !matchesAffineCell(gridKeyC[n], b00, s00, a00,
                                                    duB, duS, duA, dvB, dvS, dvA, du, height)) {
                                        break growAffine;
                                    }
                                }
                                height++;
                            }
                            if (width > 1 || height > 1) {
                                long out00 = keyC & 0xFFFFL;
                                long out10 = (gridKeyC[v * 16 + u + width - 1] >>> 16) & 0xFFFFL;
                                long out01 = (gridKeyC[(v + height - 1) * 16 + u] >>> 32) & 0xFFFFL;
                                long out11 = (gridKeyC[(v + height - 1) * 16 + u + width - 1] >>> 48) & 0xFFFFL;
                                mergedLight = out00 | (out10 << 16) | (out01 << 32) | (out11 << 48);
                            }
                        }
                    }
                    for (int dv = 0; dv < height; dv++) {
                        for (int du = 0; du < width; du++) {
                            gridUsed[(v + dv) * 16 + u + du] = true;
                        }
                    }
                    greedyCell[axis] = a;
                    greedyCell[uAxis] = u;
                    greedyCell[vAxis] = v;
                    emitQuad(snapshot, data, options, out, dir, layer,
                            greedyCell[0], greedyCell[1], greedyCell[2], width, height, mergedLight);
                }
            }
        }
    }


    /**
     * Returns whether the unit face packed in {@code cellKeyC} matches the exact integer affine
     * light/AO lattice {@code v(i, j) = v00 + i*du + j*dv} at cell offset {@code (du, dv)}.
     */
    private static boolean matchesAffineCell(long cellKeyC,
                                             int b00, int s00, int a00,
                                             int duB, int duS, int duA,
                                             int dvB, int dvS, int dvA,
                                             int du, int dv) {
        int cb = b00 + du * duB + dv * dvB;
        int cs = s00 + du * duS + dv * dvS;
        int ca = a00 + du * duA + dv * dvA;
        int f00 = (int) (cellKeyC & 0xFFFFL);
        if ((f00 & 0x3F) != cb || ((f00 >>> 6) & 0x3F) != cs || ((f00 >>> 12) & 0xF) != ca) {
            return false;
        }
        int f10 = (int) ((cellKeyC >>> 16) & 0xFFFFL);
        if ((f10 & 0x3F) != cb + duB || ((f10 >>> 6) & 0x3F) != cs + duS || ((f10 >>> 12) & 0xF) != ca + duA) {
            return false;
        }
        int f01 = (int) ((cellKeyC >>> 32) & 0xFFFFL);
        if ((f01 & 0x3F) != cb + dvB || ((f01 >>> 6) & 0x3F) != cs + dvS || ((f01 >>> 12) & 0xF) != ca + dvA) {
            return false;
        }
        int f11 = (int) ((cellKeyC >>> 48) & 0xFFFFL);
        return (f11 & 0x3F) == cb + duB + dvB
                && ((f11 >>> 6) & 0x3F) == cs + duS + dvS
                && ((f11 >>> 12) & 0xF) == ca + duA + dvA;
    }

    /** Fills the 16&times;16 merge-key grid of one (dir, slice) from the current face mask. */
    private boolean buildGrid(WorldSectionSnapshot snapshot, BlockFaceData data, MesherOptions options,
                              int dir, int axis, int uAxis, int vAxis, int slice) {
        java.util.Arrays.fill(gridFilled, false);
        java.util.Arrays.fill(gridUsed, false);
        boolean anyFilled = false;
        int[] cell = gridCell;
        cell[axis] = slice + 1;
        for (int v = 0; v < WorldSectionSnapshot.INNER; v++) {
            for (int u = 0; u < WorldSectionSnapshot.INNER; u++) {
                cell[uAxis] = u + 1;
                cell[vAxis] = v + 1;
                int i = WorldSectionSnapshot.index(cell[0], cell[1], cell[2]);
                if ((mask[i >>> 6] & (1L << (i & 63))) == 0L) {
                    continue;
                }
                int g = v * 16 + u;
                gridFilled[g] = true;
                anyFilled = true;
                int state = snapshot.stateAt(i);
                BlockFaceData.FaceLook look = faceLook(snapshot, data, state, dir,
                        cell[0] - 1, cell[1] - 1, cell[2] - 1);
                int texture = look == null ? data.faceTexture(state, dir) : look.texture();
                TerrainCtm.Tile overlay = ctmOverlay(snapshot, data, options, i, dir, texture);
                gridOverlay[g] = overlay == null ? -1 : overlay.texture();
                // The emissive merge key follows the face's final texture (the CTM
                // tile below may replace it), so it is filled after the replacement.
                int cellKey = look == null ? data.faceCell(state, dir) : look.cell();
                int orientation = look == null ? 0 : look.orientation();
                TerrainCtm.Tile tile = ctmTile(snapshot, data, i, dir, texture);
                if (tile != null && tile.cell() >= 0) {
                    texture = tile.texture();
                    cellKey = tile.cell();
                    // A pillar tile carries the CTM mod's quad rotation as orientation
                    // bits (#2006), composed over the look's own orientation; every
                    // other tile is drawn upright, as before.
                    orientation = tile.orientation() == 0 ? 0
                            : FaceVariants.compose(tile.orientation(), orientation);
                }
                TerrainCtm.Tile emissiveTile = emissiveTile(data, options, texture);
                gridEmissive[g] = emissiveTile == null || emissiveTile.cell() < 0
                        ? -1 : emissiveTile.texture();
                int bakedOverlayTex = (tile == null || tile.cell() < 0)
                        ? data.faceOverlayTexture(state, dir) : -1;
                gridBakedOverlay[g] = bakedOverlayTex;
                gridBakedOverlayTint[g] = bakedOverlayTex >= 0
                        ? snapshot.tintAt(i, data.faceOverlayTintIndex(state, dir))
                        : WorldSectionSnapshot.NO_TINT;
                // The overlay's baked alpha is part of the merge key for the same
                // reason the base face's alpha rides in gridKeyB (WATER-02): the
                // merged overlay quad carries one alpha byte, so faces that differ
                // in overlay alpha must not merge.
                gridBakedOverlayAlpha[g] = bakedOverlayTex >= 0
                        ? data.faceOverlayAlpha(state, dir) : 255;
                int variantClass = cellKey == data.faceCell(state, dir) ? data.faceVariantClass(state, dir) : 0;
                int tint = snapshot.tintAt(i, data.faceTintIndex(state, dir));
                // Per-corner smooth light/AO is checked via exact integer affine continuity in
                // gridKeyC; both built-in and pack terrain shaders sample d.lightBase rather than
                // PackedAxisQuad's per-face sky/block nibble, so omitting sky/block from keyA
                // lets exact linear light ramps merge across multiple blocks bit-identically.
                long keyA = (texture & 0xFFFFFL)
                        | ((tint != WorldSectionSnapshot.NO_TINT ? 1L : 0L) << 44);
                if (options.requirements().mcEntity()) {
                    keyA |= (long) (data.mcEntityId(state) & 0xFFFF) << 45;
                }
                // Faces of one sprite merge only when they follow the same variant class; the
                // orientation itself is per cell in the shader and does not split the merge.
                keyA |= (long) variantClass << 61;
                if (orientation != 0 || (tile != null && tile.orientation() != 0)) {
                    // Only a single-block face can carry an orientation of its own. A
                    // rotated pillar face splits even when its composed orientation
                    // cancels out, so the variant pick at emit time cannot lose it.
                    keyA |= (long) (g + 1) << 20;
                }
                gridKeyA[g] = keyA;
                // The cell key rides in keyB above the tint RGB and the baked alpha
                // above the cell key: faces that merge must agree on all three exactly
                // (the alpha counts whether or not the face is tinted - WATER-02).
                long keyB = ((long) cellKey << 24)
                        | (tint == WorldSectionSnapshot.NO_TINT ? 0L : (tint & 0xFFFFFFL))
                        | ((long) data.faceAlpha(state, dir) << 48);
                if (options.requirements().midBlock()) {
                    // at_midBlock.w is the block's own light emission, one value per
                    // logical quad: while the column is being built, merged rectangles
                    // must be emission-homogeneous or that one value could not be the
                    // corner blocks' own - the same discipline the mc_Entity key fold
                    // in keyA applies to the entity id. The emission nibble rides at
                    // bit 56: bits 24..47 carry the cell key and 48..55 the alpha.
                    keyB |= (long) (data.lightValue(state) & 0xF) << 56;
                }
                gridKeyB[g] = keyB;
                // The unit face's own four corner fields (the values axisCornerFields
                // would emit for this face alone), packed 16 bits per corner in the
                // cu + 2 * cv slot order. A merged rectangle carries only its four
                // outer corners and the GPU interpolates the corner light / AO across
                // the whole rectangle, where vanilla interpolates per unit face - so
                // faces may merge only when their unit corner fields agree exactly.
                // Neighbouring faces share the corner values at their common edge, so
                // exact agreement forces the field to be constant across the merged
                // rectangle and the interpolation reproduces vanilla's; a step edge's
                // darkening then stays within the faces whose corners actually change
                // instead of stretching into a band across a whole terrace (the
                // banding seat, DIAG-BANDING-SEAT-2026-12-03).
                gridKeyC[g] = axisCornerFields(snapshot, data, dir,
                        cell[0] - 1, cell[1] - 1, cell[2] - 1);
            }
        }
        return anyFilled;
    }

    /** Vanilla's position pick for a cell in section-local coordinates. */
    private static int positionPick(WorldSectionSnapshot snapshot, int cellX, int cellY, int cellZ) {
        return FaceVariants.positionPick(snapshot.sectionX() * 16 + cellX,
                snapshot.sectionY() * 16 + cellY, snapshot.sectionZ() * 16 + cellZ);
    }

    /** The look vanilla picks for an axis face at this cell, or null when it has only one. */
    static BlockFaceData.FaceLook faceLook(WorldSectionSnapshot snapshot, BlockFaceData data,
                                                   int state, int dir, int cellX, int cellY, int cellZ) {
        BlockFaceData.FaceLook[] looks = data.faceLooks(state, dir);
        return looks == null ? null : looks[positionPick(snapshot, cellX, cellY, cellZ) % looks.length];
    }

    /**
     * Emits one axis quad. {@code cellX/cellY/cellZ} are the rectangle's minimum cell in
     * section-local coordinates; {@code extentU/extentV} its size along the face's U/V axes.
     */
    private void emitQuad(WorldSectionSnapshot snapshot, BlockFaceData data, MesherOptions options,
                          MeshBuffers out, int dir, int layer,
                          int cellX, int cellY, int cellZ, int extentU, int extentV, long light) {
        int axis = TerrainDirs.axis(dir);
        int uAxis = TerrainDirs.uAxis(dir);
        int vAxis = TerrainDirs.vAxis(dir);
        int snapIndex = WorldSectionSnapshot.index(cellX + 1, cellY + 1, cellZ + 1);
        int state = snapshot.stateAt(snapIndex);
        countPath(state, true);

        // The corner sits on the face plane along the face axis (the cell's min side
        // for a negative-facing face, its max side otherwise) and on the rectangle's
        // min corner along U/V. Plain locals: this used to allocate two int[3] per
        // emitted quad (earlyS7 rank 6).
        int cornerX = cellX;
        int cornerY = cellY;
        int cornerZ = cellZ;
        if (axis == 0) {
            cornerX = TerrainDirs.negative(dir) ? cellX : cellX + 1;
        } else if (axis == 1) {
            cornerY = TerrainDirs.negative(dir) ? cellY : cellY + 1;
        } else {
            cornerZ = TerrainDirs.negative(dir) ? cellZ : cellZ + 1;
        }

        int tint = snapshot.tintAt(snapIndex, data.faceTintIndex(state, dir));
        int flags = tint != WorldSectionSnapshot.NO_TINT ? PackedAxisQuad.FLAG_TINT_PRESENT : 0;
        BlockFaceData.FaceLook look = faceLook(snapshot, data, state, dir, cellX, cellY, cellZ);
        int texture = look == null ? data.faceTexture(state, dir) : look.texture();
        TerrainCtm.Tile overlay = ctmOverlay(snapshot, data, options, snapIndex, dir, texture);
        int cellKey = look == null ? data.faceCell(state, dir) : look.cell();
        int orientation = look == null ? 0 : look.orientation();
        TerrainCtm.Tile tile = ctmTile(snapshot, data, snapIndex, dir, texture);
        if (tile != null && tile.cell() >= 0) {
            texture = tile.texture();
            cellKey = tile.cell();
            orientation = tile.orientation() == 0 ? 0
                    : FaceVariants.compose(tile.orientation(), orientation);
        }
        boolean negativeFacing = TerrainDirs.negative(dir);
        int cellU = PackedAxisQuad.cellU(cellKey);
        int cellV = PackedAxisQuad.cellV(cellKey);
        int skyLight = snapshot.faceSkyLight(snapIndex, dir);
        int blockLight = snapshot.faceBlockLight(snapIndex, dir);
        int shade = TerrainDirs.shade(dir);
        int tintR = tint != WorldSectionSnapshot.NO_TINT ? (tint >>> 16) & 0xFF : 0;
        int tintG = tint != WorldSectionSnapshot.NO_TINT ? (tint >>> 8) & 0xFF : 0;
        int tintB = tint != WorldSectionSnapshot.NO_TINT ? tint & 0xFF : 0;
        int faceAlpha = data.faceAlpha(state, dir);
        // A connected-texture tile replaces the sprite and is drawn upright, except a
        // pillar tile, whose rotation rides in the orientation bits above.
        int variantClass = cellKey == data.faceCell(state, dir) ? data.faceVariantClass(state, dir) : 0;
        int w0 = PackedAxisQuad.packWord0(cornerX, cornerY, cornerZ, axis,
                negativeFacing, cellU, cellV, faceAlpha);
        int w1 = PackedAxisQuad.packWord1(extentU, extentV, texture);
        if (variantClass != FaceVariants.NONE) {
            if (extentU == 1 && extentV == 1) {
                // One block: pick here, so no vertex has to repeat the position hash. A
                // pillar rotation composes over the variant pick instead of replacing it.
                int variantOrientation = FaceVariants.orientation(variantClass, dir,
                        positionPick(snapshot, cellX, cellY, cellZ) % FaceVariants.variants(variantClass));
                orientation = tile != null && tile.orientation() != 0
                        ? FaceVariants.compose(orientation, variantOrientation)
                        : variantOrientation;
            } else {
                w1 = PackedAxisQuad.withVariantClass(w1, variantClass);
            }
        }
        w0 = PackedAxisQuad.withOrientationFlips(w0, orientation);
        w1 = PackedAxisQuad.withOrientationSwap(w1, orientation);
        int w2 = PackedAxisQuad.packWord2(cellU, cellV, skyLight, blockLight, shade);
        int w3 = PackedAxisQuad.packWord3(tintR, tintG, tintB, flags, faceAlpha);
        short aux = options.requirements().mcEntity() ? data.mcEntityId(state) : 0;
        // mc_midTexCoord (Q8): an axis face is a canonical full-sprite face (anything else
        // escapes to the general pool), so the centre of the original face's UVs is the
        // centre of its sprite's atlas rectangle - computed here from the face's own
        // sprite, never from the merged quad's rectified/repeated coordinates. Every face
        // in the merge shares the sprite (the merge key carries the texture), so one
        // value serves the whole logical quad.
        float midU = 0.0f;
        float midV = 0.0f;
        if (options.requirements().midTexCoord()) {
            data.spriteRect(texture, spriteRect);
            midU = spriteRect[0] + spriteRect[2] * 0.5f;
            midV = spriteRect[1] + spriteRect[3] * 0.5f;
        }
        if (out.midBlockEnabled()) {
            axisMidBlockFields(dir, data.lightValue(state));
        }
        boolean promoteAxisCutout = layer == TerrainLayer.CUTOUT.ordinal()
                && data.isSpriteOpaque(texture)
                && (!options.packInUse()
                        || (!PACK_AXIS_PASS_PROMOTE_DISABLED
                                && tile == null
                                && !data.isLeaves(state)
                                && faceAlpha == 255));
        int emitLayer = promoteAxisCutout ? TerrainLayer.SOLID.ordinal() : layer;
        int lightLo = (int) light;
        int lightHi = (int) (light >>> 32);
        out.addAxisQuadWords(emitLayer, w0, w1, w2, w3, texture, aux,
                lightLo, lightHi, midU, midV, midBlockFields);
        // Wave 24: baked 2nd-quad canonical axis overlay (e.g. grass_side_overlay).
        int bakedOverlayTex = (tile == null || tile.cell() < 0)
                ? data.faceOverlayTexture(state, dir) : -1;
        if (bakedOverlayTex >= 0) {
            int ovCell = data.faceOverlayCell(state, dir);
            int ovCellU = PackedAxisQuad.cellU(ovCell);
            int ovCellV = PackedAxisQuad.cellV(ovCell);
            int ovAlpha = data.faceOverlayAlpha(state, dir);
            int ovTint = snapshot.tintAt(snapIndex, data.faceOverlayTintIndex(state, dir));
            int ovFlags = ovTint != WorldSectionSnapshot.NO_TINT ? PackedAxisQuad.FLAG_TINT_PRESENT : 0;
            int ovTintR = ovTint != WorldSectionSnapshot.NO_TINT ? (ovTint >>> 16) & 0xFF : 0;
            int ovTintG = ovTint != WorldSectionSnapshot.NO_TINT ? (ovTint >>> 8) & 0xFF : 0;
            int ovTintB = ovTint != WorldSectionSnapshot.NO_TINT ? ovTint & 0xFF : 0;
            int bw0 = PackedAxisQuad.packWord0(cornerX, cornerY, cornerZ, axis, negativeFacing,
                    ovCellU, ovCellV, ovAlpha);
            int bw1 = PackedAxisQuad.packWord1(extentU, extentV, bakedOverlayTex);
            int bw2 = PackedAxisQuad.packWord2(ovCellU, ovCellV, skyLight, blockLight, shade);
            int bw3 = PackedAxisQuad.packWord3(ovTintR, ovTintG, ovTintB, ovFlags, ovAlpha);
            float ovMidU = 0.0f;
            float ovMidV = 0.0f;
            if (options.requirements().midTexCoord()) {
                data.spriteRect(bakedOverlayTex, spriteRect);
                ovMidU = spriteRect[0] + spriteRect[2] * 0.5f;
                ovMidV = spriteRect[1] + spriteRect[3] * 0.5f;
            }
            out.addAxisQuadWords(TerrainLayer.CUTOUT.ordinal(), bw0, bw1, bw2, bw3, bakedOverlayTex, aux,
                    lightLo, lightHi, ovMidU, ovMidV, midBlockFields);
        }
        // Built-in terrain draws CUTOUT after SOLID with an equal-depth test.
        if (overlay != null) {
            int overlayCell = overlay.cell();
            int overlayCellU = PackedAxisQuad.cellU(overlayCell);
            int overlayCellV = PackedAxisQuad.cellV(overlayCell);
            int overlayTex = overlay.texture();
            int dw0 = PackedAxisQuad.packWord0(cornerX, cornerY, cornerZ, axis, negativeFacing,
                    overlayCellU, overlayCellV, 255);
            int dw1 = PackedAxisQuad.packWord1(extentU, extentV, overlayTex);
            int dw2 = PackedAxisQuad.packWord2(overlayCellU, overlayCellV, skyLight, blockLight, shade);
            int dw3 = PackedAxisQuad.packWord3(0, 0, 0, 0, 255);
            if (options.requirements().midTexCoord()) {
                data.spriteRect(overlayTex, spriteRect);
                midU = spriteRect[0] + spriteRect[2] * 0.5f;
                midV = spriteRect[1] + spriteRect[3] * 0.5f;
            }
            out.addAxisQuadWords(TerrainLayer.CUTOUT.ordinal(), dw0, dw1, dw2, dw3, overlayTex, aux,
                    lightLo, lightHi, midU, midV, midBlockFields);
        }
        // Emissive sheet (#2158): a second quad over the base face, but
        // fullbright - word 2 carries sky/block 15/15 and every corner field
        // is the fullbright field, so the sheet glows at full brightness in
        // darkness. The sheet's layer and alpha follow the base face exactly
        // as on the general path (#5133): CUTOUT only when the base emitted
        // as SOLID (so it draws after it, like the CTM overlay), otherwise
        // the base's own emit layer, and the face's alpha instead of a
        // hardcoded 255 - a TRANSLUCENT base keeps its sheet in the
        // translucent pass with its own blending. The axis form needs
        // the sheet on the cell grid; a sheet that does not fit it (cell -1)
        // is left to the general path.
        TerrainCtm.Tile emissive = emissiveTile(data, options, texture);
        if (emissive != null && emissive.cell() >= 0) {
            int emissiveLayer = emitLayer == TerrainLayer.SOLID.ordinal()
                    ? TerrainLayer.CUTOUT.ordinal() : emitLayer;
            int emissiveCellU = PackedAxisQuad.cellU(emissive.cell());
            int emissiveCellV = PackedAxisQuad.cellV(emissive.cell());
            int ew0 = PackedAxisQuad.packWord0(cornerX, cornerY, cornerZ, axis, negativeFacing,
                    emissiveCellU, emissiveCellV, faceAlpha);
            int ew1 = PackedAxisQuad.packWord1(extentU, extentV, emissive.texture());
            int ew2 = PackedAxisQuad.packWord2(emissiveCellU, emissiveCellV, 15, 15, shade);
            int ew3 = PackedAxisQuad.packWord3(0, 0, 0, 0, faceAlpha);
            float emissiveMidU = 0.0f;
            float emissiveMidV = 0.0f;
            if (options.requirements().midTexCoord()) {
                data.spriteRect(emissive.texture(), spriteRect);
                emissiveMidU = spriteRect[0] + spriteRect[2] * 0.5f;
                emissiveMidV = spriteRect[1] + spriteRect[3] * 0.5f;
            }
            int fullbright = FULLBRIGHT_CORNER_FIELD | (FULLBRIGHT_CORNER_FIELD << 16);
            out.addAxisQuadWords(emissiveLayer, ew0, ew1, ew2, ew3,
                    emissive.texture(), aux, fullbright, fullbright,
                    emissiveMidU, emissiveMidV, midBlockFields);
        }
    }

    /**
     * Packs one corner's {@code at_midBlock} value: the block-centre offsets in
     * 1/64-block units as signed bytes (x, y, z at bits 0/8/16) and the block's light
     * emission at bits 24..31 - the layout the terrain fetch header's
     * {@code facet_unpackMidBlock} decodes.
     */
    static int packMidBlock(int x, int y, int z, int emission) {
        return (x & 0xFF) | ((y & 0xFF) << 8) | ((z & 0xFF) << 16) | ((emission & 0xFF) << 24);
    }

    /** {@link #packMidBlock} from a corner's block-local position (0..1 per axis). */
    static int packMidBlockLocal(float localX, float localY, float localZ, int emission) {
        return packMidBlock(
                midBlockOffset((0.5f - localX) * 64.0f),
                midBlockOffset((0.5f - localY) * 64.0f),
                midBlockOffset((0.5f - localZ) * 64.0f),
                emission);
    }

    private static int midBlockOffset(float value) {
        int rounded = Math.round(value);
        return rounded < -128 ? -128 : Math.min(rounded, 127);
    }

    /**
     * The mid-block values of an axis rectangle, in the corner-light slot order
     * {@code cu + 2 * cv}. An axis face is a whole-cell rectangle, so every corner sits
     * exactly on a block corner: along the face axis the corner is on the face plane
     * (the block's min side for a negative-facing face, its max side otherwise), and
     * along U/V it is on the rectangle's min or max edge - which is the min or max edge
     * of that corner's own block, because merged rectangles span whole cells. Every
     * offset is therefore exactly +32 (block-local 0) or -32 (block-local 1); only the
     * emission comes from the block, and the merge key keeps a rectangle
     * emission-homogeneous while the column is built (see {@link #buildGrid}).
     */
    private void axisMidBlockFields(int dir, int emission) {
        int axis = TerrainDirs.axis(dir);
        int uAxis = TerrainDirs.uAxis(dir);
        int vAxis = TerrainDirs.vAxis(dir);
        midBlockAxisValues[axis] = TerrainDirs.negative(dir) ? 32 : -32;
        for (int cv = 0; cv <= 1; cv++) {
            for (int cu = 0; cu <= 1; cu++) {
                midBlockAxisValues[uAxis] = cu == 0 ? 32 : -32;
                midBlockAxisValues[vAxis] = cv == 0 ? 32 : -32;
                midBlockFields[cu + 2 * cv] = packMidBlock(
                        midBlockAxisValues[0], midBlockAxisValues[1], midBlockAxisValues[2],
                        emission);
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Per-corner smooth light (R-107): vanilla BlockModelRenderer's unweighted branch
    // ---------------------------------------------------------------------------------------------

    /**
     * Vanilla {@code EnumNeighborInfo.corners[0]} per face direction, as {@link TerrainDirs}
     * indices: the "A" tangent reference. DOWN {WEST, ...}, UP {EAST, ...}, NORTH {UP, ...},
     * SOUTH {WEST, ...}, WEST {UP, ...}, EAST {DOWN, ...} (decompiled 1.12.2
     * {@code BlockModelRenderer.EnumNeighborInfo}, read from the MCP sources jar).
     */
    private static final int[] VANILLA_CORNER_A = {
            TerrainDirs.WEST, TerrainDirs.EAST, TerrainDirs.UP,
            TerrainDirs.WEST, TerrainDirs.UP, TerrainDirs.DOWN};

    /** Vanilla {@code EnumNeighborInfo.corners[2]} per face direction: the "B" tangent reference. */
    private static final int[] VANILLA_CORNER_B = {
            TerrainDirs.NORTH, TerrainDirs.NORTH, TerrainDirs.EAST,
            TerrainDirs.DOWN, TerrainDirs.NORTH, TerrainDirs.NORTH};

    private static int dirComponent(int dir, int axis) {
        return axis == 0 ? TerrainDirs.dx(dir) : axis == 1 ? TerrainDirs.dy(dir) : TerrainDirs.dz(dir);
    }

    /**
     * One light sample, packed as {@code sky | block << 8}: the snapshot's stored light at the
     * cell (the scanner's arrays already carry vanilla's neighbour-brightness rule), with the
     * block channel floored at the face block's own emission - {@code World.getCombinedLight}
     * semantics.
     */
    private static int sampleLight(WorldSectionSnapshot snapshot, int index, int emission) {
        int sky = snapshot.skyLightAt(index);
        int block = Math.max(snapshot.blockLightAt(index), emission);
        return sky | (block << 8);
    }

    /**
     * Translucency of the cell at snapshot coordinates {@code (x, y, z)} for the diagonal
     * sample's gate. Coordinates outside the captured 18&sup3; read as translucent: the gate
     * cells one step beyond the apron are the only out-of-range reads the corner computation
     * makes, and vanilla (which reads the real world there) takes the diagonal sample unless
     * both beyond cells are opaque - the translucent reading keeps a section-edge corner from
     * darkening on missing evidence.
     */
    private static boolean isTranslucentAt(WorldSectionSnapshot snapshot, BlockFaceData data,
                                           int x, int y, int z) {
        if (x < 0 || y < 0 || z < 0 || x >= WorldSectionSnapshot.SIZE
                || y >= WorldSectionSnapshot.SIZE || z >= WorldSectionSnapshot.SIZE) {
            return true;
        }
        return data.isTranslucent(snapshot.stateAt(WorldSectionSnapshot.index(x, y, z)));
    }

    /**
     * The packed corner-light field of one face corner, vanilla's unweighted branch
     * ({@code BlockModelRenderer.updateVertexBrightness} with shape bits 0 set / 1 clear - the
     * shape every full-cube face takes): the corner averages the face cell F (the cell the
     * face points into), the two edge cells F + A-side and F + B-side, and the quadrant
     * diagonal, with a sample whose packed light is 0 replaced by F's sample
     * ({@code getAoBrightness}). The diagonal is taken only when the cell just beyond at
     * least one edge cell (one more step along the face direction) is translucent; otherwise
     * the A-side edge sample stands in for it - for both the light and the AO value, as in
     * vanilla. {@code (fx, fy, fz)} are F's snapshot coordinates; {@code signA}/{@code signB}
     * say which side of F the corner sits on along vanilla's A/B tangent axes (+1 toward
     * {@code corners[0]}/{@code corners[2]}, -1 toward their opposites, 0 centred).
     */
    private int cornerLightField(WorldSectionSnapshot snapshot, BlockFaceData data,
                                 int fx, int fy, int fz, int dir, int signA, int signB,
                                 int emission) {
        int a0 = VANILLA_CORNER_A[dir];
        int b0 = VANILLA_CORNER_B[dir];
        int sax = signA > 0 ? TerrainDirs.dx(a0) : signA < 0 ? -TerrainDirs.dx(a0) : 0;
        int say = signA > 0 ? TerrainDirs.dy(a0) : signA < 0 ? -TerrainDirs.dy(a0) : 0;
        int saz = signA > 0 ? TerrainDirs.dz(a0) : signA < 0 ? -TerrainDirs.dz(a0) : 0;
        int sbx = signB > 0 ? TerrainDirs.dx(b0) : signB < 0 ? -TerrainDirs.dx(b0) : 0;
        int sby = signB > 0 ? TerrainDirs.dy(b0) : signB < 0 ? -TerrainDirs.dy(b0) : 0;
        int sbz = signB > 0 ? TerrainDirs.dz(b0) : signB < 0 ? -TerrainDirs.dz(b0) : 0;
        int fIndex = WorldSectionSnapshot.index(fx, fy, fz);
        int eaIndex = WorldSectionSnapshot.index(fx + sax, fy + say, fz + saz);
        int ebIndex = WorldSectionSnapshot.index(fx + sbx, fy + sby, fz + sbz);
        int diagIndex = WorldSectionSnapshot.index(fx + sax + sbx, fy + say + sby, fz + saz + sbz);
        // Gate the diagonal sample on the translucency of the two tangent edge cells
        // themselves (Forge VertexLighterSmoothAo / MC 1.14+ fix for MC-138211). Sampling
        // one cell further out along dir (ea+dir, eb+dir) caused ceilings/overhangs two
        // blocks above a floor to force diagUsed=false even when one edge cell was open air,
        // double-counting the opaque edge's AO and darkening unoccluded corners asymmetrically.
        boolean diagUsed = data.isTranslucent(snapshot.stateAt(eaIndex))
                || data.isTranslucent(snapshot.stateAt(ebIndex));
        int center = sampleLight(snapshot, fIndex, emission);
        int ea = sampleLight(snapshot, eaIndex, emission);
        int eb = sampleLight(snapshot, ebIndex, emission);
        int dg = diagUsed ? sampleLight(snapshot, diagIndex, emission) : ea;
        if (ea == 0) {
            ea = center;
        }
        if (eb == 0) {
            eb = center;
        }
        if (dg == 0) {
            dg = center;
        }
        int skySum = (center & 0xFF) + (ea & 0xFF) + (eb & 0xFF) + (dg & 0xFF);
        int blockSum = (center >> 8) + (ea >> 8) + (eb >> 8) + (dg >> 8);
        float aoEa = data.aoLightValue(snapshot.stateAt(eaIndex));
        float aoSum = data.aoLightValue(snapshot.stateAt(fIndex)) + aoEa
                + data.aoLightValue(snapshot.stateAt(ebIndex))
                + (diagUsed ? data.aoLightValue(snapshot.stateAt(diagIndex)) : aoEa);
        int ao = quantizeAoStep(aoSum, currentAmbientOcclusionLevel);
        return skySum | (blockSum << 6) | (ao << 12);
    }

    /**
     * Packs a unit axis face's corner fields, 16 bits per slot in {@code cu + 2 * cv}
     * order, from the face's minimum U/V corner.
     */
    private long axisCornerFields(WorldSectionSnapshot snapshot, BlockFaceData data, int dir,
                                  int cellX, int cellY, int cellZ) {
        int uAxis = TerrainDirs.uAxis(dir);
        int a0 = VANILLA_CORNER_A[dir];
        int b0 = VANILLA_CORNER_B[dir];
        int axisA = TerrainDirs.axis(a0);
        int axisB = TerrainDirs.axis(b0);
        int compA = dirComponent(a0, axisA);
        int compB = dirComponent(b0, axisB);
        int x = cellX + 1;
        int y = cellY + 1;
        int z = cellZ + 1;
        int state = snapshot.stateAt(WorldSectionSnapshot.index(x, y, z));
        int emission = data.lightValue(state);
        if (!data.modelAmbientOcclusion(state)) {
            // The flat-lighter form, as in generalCornerFields: a model that opts
            // out of AO takes the face cell's own sample at every corner with the
            // unoccluded AO step, never the smooth corner average. (No vanilla
            // full cube opts out; a modded one would darken exactly as the door
            // did, and the merge key's exact-agreement rule keeps these flat
            // fields from ever merging with a smooth neighbour's.)
            int center = sampleLight(snapshot, WorldSectionSnapshot.index(
                    x + TerrainDirs.dx(dir), y + TerrainDirs.dy(dir),
                    z + TerrainDirs.dz(dir)), emission);
            int flat = ((center & 0xFF) * 4) | (((center >> 8) * 4) << 6) | (15 << 12);
            long fields = 0L;
            for (int slot = 0; slot < 4; slot++) {
                fields |= (flat & 0xFFFFL) << (16 * slot);
            }
            return fields;
        }
        int fIndex = WorldSectionSnapshot.index(
                x + TerrainDirs.dx(dir), y + TerrainDirs.dy(dir), z + TerrainDirs.dz(dir));
        int stepA = WorldSectionSnapshot.offset(a0);
        int stepB = WorldSectionSnapshot.offset(b0);

        // Sample center F once and the 4 tangent edge cells once each (instead of 4x center
        // and 2x per edge across 4 cornerLightField calls), preserving exact float addition order.
        int center = sampleLight(snapshot, fIndex, emission);
        int centerSky = center & 0xFF;
        int centerBlock = center >> 8;
        float aoF = data.aoLightValue(snapshot.stateAt(fIndex));

        int eaPosIdx = fIndex + stepA;
        int eaPosState = snapshot.stateAt(eaPosIdx);
        boolean transAPos = data.isTranslucent(eaPosState);
        int eaPos = sampleLight(snapshot, eaPosIdx, emission);
        if (eaPos == 0) eaPos = center;
        float aoAPos = data.aoLightValue(eaPosState);

        int eaNegIdx = fIndex - stepA;
        int eaNegState = snapshot.stateAt(eaNegIdx);
        boolean transANeg = data.isTranslucent(eaNegState);
        int eaNeg = sampleLight(snapshot, eaNegIdx, emission);
        if (eaNeg == 0) eaNeg = center;
        float aoANeg = data.aoLightValue(eaNegState);

        int ebPosIdx = fIndex + stepB;
        int ebPosState = snapshot.stateAt(ebPosIdx);
        boolean transBPos = data.isTranslucent(ebPosState);
        int ebPos = sampleLight(snapshot, ebPosIdx, emission);
        if (ebPos == 0) ebPos = center;
        float aoBPos = data.aoLightValue(ebPosState);

        int ebNegIdx = fIndex - stepB;
        int ebNegState = snapshot.stateAt(ebNegIdx);
        boolean transBNeg = data.isTranslucent(ebNegState);
        int ebNeg = sampleLight(snapshot, ebNegIdx, emission);
        if (ebNeg == 0) ebNeg = center;
        float aoBNeg = data.aoLightValue(ebNegState);

        boolean aIsU = (axisA == uAxis);
        boolean bIsU = (axisB == uAxis);
        float aoLevel = currentAmbientOcclusionLevel;
        long fields = 0L;
        for (int cv = 0; cv <= 1; cv++) {
            int signV = cv == 1 ? 1 : -1;
            for (int cu = 0; cu <= 1; cu++) {
                int signU = cu == 1 ? 1 : -1;
                int signA = (aIsU ? signU : signV) * compA;
                int signB = (bIsU ? signU : signV) * compB;
                int ea;
                float aoEa;
                boolean transA;
                int offA;
                if (signA > 0) {
                    ea = eaPos;
                    aoEa = aoAPos;
                    transA = transAPos;
                    offA = stepA;
                } else {
                    ea = eaNeg;
                    aoEa = aoANeg;
                    transA = transANeg;
                    offA = -stepA;
                }
                int eb;
                float aoEb;
                boolean transB;
                int offB;
                if (signB > 0) {
                    eb = ebPos;
                    aoEb = aoBPos;
                    transB = transBPos;
                    offB = stepB;
                } else {
                    eb = ebNeg;
                    aoEb = aoBNeg;
                    transB = transBNeg;
                    offB = -stepB;
                }
                int dg;
                float aoDg;
                if (transA || transB) {
                    int diagIdx = fIndex + offA + offB;
                    dg = sampleLight(snapshot, diagIdx, emission);
                    if (dg == 0) dg = center;
                    aoDg = data.aoLightValue(snapshot.stateAt(diagIdx));
                } else {
                    dg = ea;
                    aoDg = aoEa;
                }
                int skySum = centerSky + (ea & 0xFF) + (eb & 0xFF) + (dg & 0xFF);
                int blockSum = centerBlock + (ea >> 8) + (eb >> 8) + (dg >> 8);
                float aoSum = aoF + aoEa + aoEb + aoDg;
                int ao = quantizeAoStep(aoSum, aoLevel);
                int field = skySum | (blockSum << 6) | (ao << 12);
                fields |= (field & 0xFFFFL) << (16 * (cu + 2 * cv));
            }
        }
        return fields;
    }

    /**
     * The corner fields of a general quad, in the quad's own corner order (the order the
     * general vertex shader's {@code CORNER_INDEX} walks). {@code faceIndex} is the snapshot
     * index of the face cell F (the same cell the quad's flat light is read from);
     * {@code positions} are the quad's section-local corner positions and
     * {@code (originX, originY, originZ)} its block's section-local minimum corner, so a
     * corner's quadrant signs fall out of its position relative to the block centre. A corner
     * centred on a tangent axis (a mid-face vertex of a partial quad) takes that axis' edge
     * sample at F itself. Vanilla computes partial quads through its weighted branch; the
     * geometric corner form here is the same four-sample average evaluated at the corner's
     * actual quadrant, which is exact for the flush full-face quads models overwhelmingly
     * emit and a strict improvement over one flat value for the rest.
     *
     * <p>{@code flatLight} forces the flat form (four times F's sample, AO step 15)
     * regardless of {@code dir}: the form a state whose model opts out of ambient
     * occlusion takes, because vanilla renders such a model through the flat lighter
     * ({@link BlockFaceData#modelAmbientOcclusion}) - the door in a doorway, whose
     * smooth corner AO averaged the flanking wall blocks' 0.2 occlusion weight into
     * every corner and rendered the whole door dark.
     */
    private void generalCornerFields(WorldSectionSnapshot snapshot, BlockFaceData data,
                                     int faceIndex, int dir, int emission, float[] positions,
                                     int originX, int originY, int originZ, boolean flatLight) {
        if (dir < 0 || flatLight) {
            int center = sampleLight(snapshot, faceIndex, emission);
            // The flat form's AO step is 15 (unoccluded 1.0), fixed - not the cell's
            // aoLightValue: that value is the occlusion weight this block casts on its
            // neighbours, and on an opaque full cube it reads 0.2f, which multiplied
            // the quad's own colour down (the self-darkening the R-116 synthesis
            // ruling corrected; vanilla's flat renderer applies no self AO factor).
            int flat = ((center & 0xFF) * 4) | (((center >> 8) * 4) << 6) | (15 << 12);
            cornerFields[0] = cornerFields[1] = cornerFields[2] = cornerFields[3] = flat;
            return;
        }
        int fx = faceIndex % WorldSectionSnapshot.SIZE;
        int fz = (faceIndex / WorldSectionSnapshot.SIZE) % WorldSectionSnapshot.SIZE;
        int fy = faceIndex / (WorldSectionSnapshot.SIZE * WorldSectionSnapshot.SIZE);
        int a0 = VANILLA_CORNER_A[dir];
        int b0 = VANILLA_CORNER_B[dir];
        int axisA = TerrainDirs.axis(a0);
        int axisB = TerrainDirs.axis(b0);
        int compA = dirComponent(a0, axisA);
        int compB = dirComponent(b0, axisB);
        for (int c = 0; c < 4; c++) {
            float da = (positions[c * 3 + axisA] - originAlong(axisA, originX, originY, originZ)
                    - 0.5f) * compA;
            float db = (positions[c * 3 + axisB] - originAlong(axisB, originX, originY, originZ)
                    - 0.5f) * compB;
            int signA = da > 1.0e-4f ? 1 : da < -1.0e-4f ? -1 : 0;
            int signB = db > 1.0e-4f ? 1 : db < -1.0e-4f ? -1 : 0;
            cornerFields[c] = cornerLightField(snapshot, data, fx, fy, fz, dir,
                    signA, signB, emission);
        }
    }

    private static int originAlong(int axis, int originX, int originY, int originZ) {
        return axis == 0 ? originX : axis == 1 ? originY : originZ;
    }

    // ---------------------------------------------------------------------------------------------
    // General quads: baked-model geometry and fluidlogged surfaces
    // ---------------------------------------------------------------------------------------------

    /**
     * The general quad's flags word for a resolved tint: bit 0 marks the tint
     * present, then the R / G / B bytes at bits 8..15 / 16..23 / 24..31 - the
     * order the general vertex shader decodes them in, and the same component
     * order the axis path's {@code PackedAxisQuad} word 3 uses. The snapshot
     * tint is {@code 0xRRGGBB}, so the components are re-placed byte by byte:
     * shifting the whole word left by 8 (the pre-fix form) puts the blue byte
     * where the shader reads red, and every general-path tint rendered with
     * its red and blue channels exchanged.
     */
    static int tintFlags(int tint) {
        return 1 | (((tint >>> 16) & 0xFF) << 8)
                | (((tint >>> 8) & 0xFF) << 16)
                | ((tint & 0xFF) << 24);
    }

    /** A resolved tint times a model's own colour, both {@code 0xRRGGBB}, as vanilla multiplies the two. */
    static int multiplyTint(int tint, int color) {
        if (color == 0xFFFFFF) {
            return tint;
        }
        if (tint == WorldSectionSnapshot.NO_TINT) {
            return color;
        }
        int r = (tint >>> 16 & 0xFF) * (color >>> 16 & 0xFF) / 255;
        int g = (tint >>> 8 & 0xFF) * (color >>> 8 & 0xFF) / 255;
        int b = (tint & 0xFF) * (color & 0xFF) / 255;
        return r << 16 | g << 8 | b;
    }

    private void emitGeneralQuads(WorldSectionSnapshot snapshot, BlockFaceData data,
                                  MesherOptions options, MeshBuffers out) {
        if (!hasGeneral) {
            return;
        }
        // Gated on the generalCells board buildBoards raises (earlyS7 rank 6): the
        // ungated form walked all 4,096 inner cells of every section to find the
        // handful whose state carries baked-model quads. The bits are walked in
        // ascending index order, which is exactly the old (y, z, x) loop's visit
        // order - the index layout is x + 18 * (z + 18 * y) - so the emission
        // order, and with it the translucent layer's insertion order, is unchanged.
        for (int w = 0; w < WORDS; w++) {
            long bits = generalCells[w];
            while (bits != 0L) {
                int bit = Long.numberOfTrailingZeros(bits);
                bits &= bits - 1;
                int i = (w << 6) + bit;
                if (i >= WorldSectionSnapshot.VOLUME) {
                    continue;
                }
                int x = i % WorldSectionSnapshot.SIZE;
                int z = (i / WorldSectionSnapshot.SIZE) % WorldSectionSnapshot.SIZE;
                int y = i / (WorldSectionSnapshot.SIZE * WorldSectionSnapshot.SIZE);
                if (!WorldSectionSnapshot.isInner(x, y, z)) {
                    continue;
                }
                emitGeneralCell(snapshot, data, options, out, x, y, z, i);
            }
        }
    }

    /**
     * Whether a baked quad's plane reaches the boundary of its own cell in
     * the direction {@code dir} points: the extreme of the quad's block-local
     * positions along the direction's axis touches the far cell face, within
     * the 1e-2 threshold Forge's {@code VertexLighterFlat} uses (a vertex
     * shifted half a cell along its normal takes the neighbour cell's light
     * only when the shifted coordinate crosses &plusmn;0.99, which for a planar
     * quad is exactly this test; vanilla's {@code AmbientOcclusionFace}
     * shape bit 0 draws the same line). Only then does the quad open into
     * the facing cell and take that cell's light.
     */
    private static boolean quadReachesFacingBoundary(float[] positions, int dir) {
        int axis = TerrainDirs.axis(dir);
        if (TerrainDirs.negative(dir)) {
            float min = Float.POSITIVE_INFINITY;
            for (int c = 0; c < 4; c++) {
                min = Math.min(min, positions[c * 3 + axis]);
            }
            return min <= 0.01f;
        }
        float max = Float.NEGATIVE_INFINITY;
        for (int c = 0; c < 4; c++) {
            max = Math.max(max, positions[c * 3 + axis]);
        }
        return max >= 0.99f;
    }

    /** Emits every baked-model quad (or synthesised fluid surface) of one inner cell. */
    private void emitGeneralCell(WorldSectionSnapshot snapshot, BlockFaceData data,
                                 MesherOptions options, MeshBuffers out,
                                 int x, int y, int z, int i) {
        int state = snapshot.stateAt(i);
        if (state == BlockFaceData.AIR || data.isAir(state)) {
            return;
        }
        if (data.fluidHeight(state) > 0.0f) {
            emitLiquidBlock(snapshot, data, out, x, y, z, i, state, snapshot.tintAt(i, 0));
            return;
        }
        // Pin one state row / quad slice reference for the whole cell: eviction or
        // repopulation elsewhere cannot clear or replace it while this cell emits.
        boolean pinnedForgeRow = data instanceof ForgeBlockFaceData;
        ForgeBlockFaceData.StateQuads pinnedQuads = pinnedForgeRow
                ? ((ForgeBlockFaceData) data).pinGeneralQuads(state) : null;
        int count = pinnedForgeRow
                ? (pinnedQuads == null ? 0 : pinnedQuads.count)
                : data.generalQuadCount(state);
        // A dynamic-model state (R-143) pools no quads: its geometry is the
        // per-cell records the scanner captured from the extended state into the
        // snapshot. The records carry the pool layout, so everything below -
        // culling, light, corner fields, the quad write - is shared verbatim.
        boolean dynamic = count == 0 && data.isDynamicModel(state);
        if (dynamic) {
            count = snapshot.dynamicQuadCount(i);
        }
        if (count == 0) {
            return;
        }
        int stateLayer = data.layer(state);
        boolean liquid = data.isLiquid(state);
        int firstQuad = 0;
        int[] variants = dynamic ? null
                : pinnedForgeRow
                ? (pinnedQuads == null ? null : pinnedQuads.variants)
                : data.generalVariants(state);
        if (variants != null) {
            int variant = positionPick(snapshot, x - 1, y - 1, z - 1) % (variants.length / 2);
            firstQuad = variants[variant * 2];
            count = variants[variant * 2 + 1];
        }
        boolean shifted = data.hasPositionOffset(state);
        if (shifted) {
            data.positionOffset(state, snapshot.sectionX() * 16 + x - 1,
                    snapshot.sectionY() * 16 + y - 1, snapshot.sectionZ() * 16 + z - 1, cellOffset);
        }
        for (int q = firstQuad; q < firstQuad + count; q++) {
            int layer = dynamic ? snapshot.dynamicRenderLayer(i, q, stateLayer) : stateLayer;
            quadView.layerFace = -1;
            if (dynamic) {
                snapshot.readDynamicQuad(i, q, quadView);
                // The snapshot record carries no no-greedy flag; the state's own
                // row answers it, as readGeneralQuad answers it for pooled quads.
                quadView.noGreedyWhenPack = data.noGreedyWhenPack(state);
            } else if (pinnedForgeRow) {
                if (pinnedQuads != null) {
                    pinnedQuads.readInto(q, quadView);
                }
                quadView.noGreedyWhenPack = data.noGreedyWhenPack(state);
            } else {
                data.readGeneralQuad(state, q, quadView);
            }
            // Facing culling (D11-a candidate A-2): a quad baked for one facing
            // is dropped when the neighbouring cell in that direction occludes
            // the opposite side - the buried faces of full cubes that escaped
            // the axis path and of ordinary models, which the pre-D11-a emitter
            // wrote out unconditionally (six 84 B quads per buried cell).
            // Same-material thinning (C-3) rides in the same test: liquid
            // interiors and same-state breakables, which occludes() never sees.
            //
            // #429 section 10 (SpecialFaceCullRules): the state's signed duplicate
            // quads draw identical geometry twice in the same cell, so every
            // occurrence after the first is dropped. Opaque records only -
            // blending the same translucent quad twice is not the same as once -
            // and the mask is never consulted for the per-cell dynamic records
            // (their geometry is not a function of the state).
            boolean duplicate = !dynamic && (pinnedForgeRow
                    ? pinnedQuads != null && pinnedQuads.isDuplicate(q)
                    : data.generalQuadDuplicate(state, q));
            if (duplicate
                    && SpecialFaceCullRules.duplicateDroppable(
                            data.isTranslucent(state), quadView.alpha)) {
                noteEmittedGeneral(state, quadView.textureIndex, false);
                continue;
            }
            int cullFace = quadView.cullFace;
            if (cullFace >= 0 && cullFace < TerrainDirs.COUNT
                    && generalQuadCulled(data, state,
                            snapshot.stateAt(i + WorldSectionSnapshot.offset(cullFace)),
                            cullFace)) {
                noteEmittedGeneral(state, quadView.textureIndex, false);
                continue;
            }
            // Light sampling (L-1a; synthesis ruling 2026-11-29, form (b)):
            // a quad baked for a facing takes the light of the cell that
            // facing points into - the vanilla BlockModelRenderer rule -
            // and its corner fields sample around that same cell, while an
            // internal quad (cullFace -1: cross plants, flowers, the
            // null-facing pool) takes its own cell's light with flat corner
            // fields (dir -1; the directional difference is the record's
            // baked shade word). The pre-fix form derived the cell from the
            // quad normal's dominant axis instead, so a cross quad on a
            // slope read the (sky=0, block=0) interior of the hill its
            // diagonal normal pointed into and rendered pitch black.
            // Belt correction (FIX-AO-BELT-LAYER-STATIC-2026-12-03, premise
            // corrected by DIAG-AO-BELT-2026-12-04): an internal quad whose
            // record carries a layer facing - a planar quad with a declared
            // face (the IE conveyor belt's top quad, declared UP at y=0.13) -
            // takes that facing's cell exactly as a facing quad does, because
            // the GL reference's Forge lighter shifts every vertex half a
            // cell along its normal before sampling, regardless of which
            // list the quad came from or the state's shape flags. Internal
            // quads without a declared face (cross plants) record -1 and
            // keep the flat own-cell form above.
            //
            // Item 27 correction (play report 2026-12-07): the facing-cell
            // sample of a cull-facing quad applies only when the quad's plane
            // reaches the cell boundary its facing points at. The Forge
            // lighter's half-cell shift takes the neighbour cell's light
            // only when the shifted vertex coordinate crosses +/-0.99 (and
            // vanilla's AO face makes the same distinction with shape
            // bit 0); an inset quad - the door panel's broad face, 3/16
            // inside its cell - is lit from its own cell. The unconditional
            // form read the facing cell even for inset quads, so an opaque
            // cube placed against a door (stored light 0 in its cell)
            // rendered the whole facing side pitch black. Layer-facing
            // quads keep the unconditional form above (the belt pin) - with
            // one exception (items 8/27 re-report, q-facet-v040-0847): a
            // model that opts out of AO is rendered by vanilla through the
            // FLAT lighter, whose half-cell shift is exactly the inset test
            // above, whatever list the quad came from. The door panel's
            // broad faces carry no cullface (they sit in the null list with
            // only a layer facing), so the cull-derived-only form let them
            // read the facing cell unconditionally - the stone placed
            // against the door (stored light 0) blackened the whole broad
            // face again. AO-on layer quads keep the belt form: the smooth
            // lighter interpolates its 3x3x3 matrix at the shifted position,
            // so their light does lean into the facing cell.
            boolean cullDerived = cullFace >= 0 && cullFace < TerrainDirs.COUNT;
            // A dynamic cell's answer is its capture's (#2026): its state row keeps the default.
            boolean flatModel = !data.modelAmbientOcclusion(state)
                    || (dynamic && !snapshot.dynamicModelAmbientOcclusion(i));
            int faceDir = cullDerived ? cullFace
                    : (quadView.layerFace >= 0 && quadView.layerFace < TerrainDirs.COUNT)
                            ? quadView.layerFace : -1;
            int texture = quadView.textureIndex;
            int originalTexture = texture;
            // The quad's own UVs, before a replacement tile's orientation turns
            // them: a general-pool overlay (below) follows the quad's geometry
            // and UV mapping, not the replacement's rotation. Copied into a
            // scratch field only when the orientation actually turns the UVs;
            // otherwise the quad's own array still holds the original mapping.
            int[] originalUv = quadView.uvPacked;
            TerrainCtm.Tile tile = liquid ? null : ctmTile(snapshot, data, i, faceDir, texture);
            if (tile != null) {
                texture = tile.texture();
                if (tile.orientation() != 0) {
                    // A pillar quad off the axis path: rotate its corner UVs here, the
                    // general-pool counterpart of the axis orientation bits, before
                    // mc_midTexCoord averages them.
                    System.arraycopy(quadView.uvPacked, 0, generalOriginalUv, 0, 4);
                    originalUv = generalOriginalUv;
                    for (int c = 0; c < 4; c++) {
                        FaceVariants.orient(tile.orientation(),
                                GeneralQuad.unpackUvU(quadView.uvPacked[c]),
                                GeneralQuad.unpackUvV(quadView.uvPacked[c]), orientedUv);
                        quadView.uvPacked[c] = GeneralQuad.packUv(orientedUv[0], orientedUv[1]);
                    }
                }
            }
            int lightIndex = i;
            if (faceDir >= 0 && ((!cullDerived && !flatModel)
                    || quadReachesFacingBoundary(quadView.positions, faceDir))) {
                lightIndex = i + WorldSectionSnapshot.offset(faceDir);
            }
            int sky = Math.max(snapshot.skyLightAt(lightIndex),
                    BlockFaceData.bakedSkyLight(quadView.bakedLight));
            int block = Math.max(snapshot.blockLightAt(lightIndex),
                    BlockFaceData.bakedBlockLight(quadView.bakedLight));
            int lightWord = (sky * 17) | ((block * 17) << 8);
            // A liquid's quads take the resolved tint even without a model
            // tint index: vanilla's fluid renderer applies the block colour
            // handlers to fluids unconditionally, and a liquid's model quads
            // never carry a tint index for the model path to see.
            int tint = liquid ? multiplyTint(snapshot.tintAt(i, 0), data.fluidColor(state))
                    : snapshot.tintAt(i, quadView.tintIndex);
            int flags = tint == WorldSectionSnapshot.NO_TINT ? 0 : tintFlags(tint);
            for (int c = 0; c < 4; c++) {
                generalPositions[c * 3] = quadView.positions[c * 3] + (x - 1);
                generalPositions[c * 3 + 1] = quadView.positions[c * 3 + 1] + (y - 1);
                generalPositions[c * 3 + 2] = quadView.positions[c * 3 + 2] + (z - 1);
            }
            generalCornerFields(snapshot, data, lightIndex, faceDir,
                    data.lightValue(state), generalPositions, x - 1, y - 1, z - 1,
                    flatModel);
            applyBakedLight(cornerFields, quadView.bakedLight);
            if (shifted) {
                // After culling and light: both belong to the cell, not to the shifted model.
                shiftQuad(quadView.positions, cellOffset);
                shiftQuad(generalPositions, cellOffset);
            }
            // mc_midTexCoord (Q8): the average of the quad's four corner atlas
            // UVs - the corners' sprite-local UVs composed with the sprite's
            // atlas rectangle, the same composition the vertex stage applies.
            float midU = 0.0f;
            float midV = 0.0f;
            if (out.midEnabled()) {
                data.spriteRect(texture, spriteRect);
                float localU = 0.0f;
                float localV = 0.0f;
                for (int c = 0; c < 4; c++) {
                    localU += GeneralQuad.unpackUvU(quadView.uvPacked[c]);
                    localV += GeneralQuad.unpackUvV(quadView.uvPacked[c]);
                }
                midU = spriteRect[0] + spriteRect[2] * (localU * 0.25f);
                midV = spriteRect[1] + spriteRect[3] * (localV * 0.25f);
            }
            // mc_Entity rides the general path too: the column covers both
            // quad kinds in the corner-light numbering, so a general quad's
            // id is its own block's - the value a pack's Integrated PBR /
            // block-id branch reads for non-cube geometry.
            short aux = out.auxEnabled() ? data.mcEntityId(state) : 0;
            if (out.midBlockEnabled()) {
                // at_midBlock from the quad's own block-local corners
                // (quadView positions are block-local; the section-local
                // copies in generalPositions differ by the cell origin).
                int emission = data.lightValue(state);
                for (int c = 0; c < 4; c++) {
                    midBlockFields[c] = packMidBlockLocal(
                            quadView.positions[c * 3],
                            quadView.positions[c * 3 + 1],
                            quadView.positions[c * 3 + 2], emission);
                }
            }
            // The texture changes independently of the four sprite-local words (carryLocal).
            int emitLayer = (layer == TerrainLayer.CUTOUT.ordinal() && !this.currentPackInUse
                    && data.isSpriteOpaque(texture))
                    ? TerrainLayer.SOLID.ordinal() : layer;
            out.addGeneralQuad(emitLayer, generalPositions, texture,
                    lightWord, quadView.normalPacked, flags, quadView.uvPacked,
                    quadView.shade, quadView.alpha,
                    cornerFields[0] | (cornerFields[1] << 16),
                    cornerFields[2] | (cornerFields[3] << 16), midU, midV,
                    aux, midBlockFields);
            noteEmittedGeneral(state, texture, true);
            countPath(state, false);
            // Emissive sheet (#2158): the same quad again with the *_e sprite,
            // fullbright (light word and corner fields at maximum), on CUTOUT
            // when the base was solid so it draws after it. Skipped under a
            // shader pack, whose own emissive handling owns the base quad.
            TerrainCtm.Tile emissive = liquid || this.currentPackInUse || data.terrainCtm() == null
                    ? null : data.terrainCtm().emissiveFor(texture);
            if (emissive != null) {
                float emissiveMidU = 0.0f;
                float emissiveMidV = 0.0f;
                if (out.midEnabled()) {
                    data.spriteRect(emissive.texture(), spriteRect);
                    float localU = 0.0f;
                    float localV = 0.0f;
                    for (int c = 0; c < 4; c++) {
                        localU += GeneralQuad.unpackUvU(quadView.uvPacked[c]);
                        localV += GeneralQuad.unpackUvV(quadView.uvPacked[c]);
                    }
                    emissiveMidU = spriteRect[0] + spriteRect[2] * (localU * 0.25f);
                    emissiveMidV = spriteRect[1] + spriteRect[3] * (localV * 0.25f);
                }
                int fullbright = FULLBRIGHT_CORNER_FIELD | (FULLBRIGHT_CORNER_FIELD << 16);
                int emissiveLayer = emitLayer == TerrainLayer.SOLID.ordinal()
                        ? TerrainLayer.CUTOUT.ordinal() : emitLayer;
                out.addGeneralQuad(emissiveLayer, generalPositions, emissive.texture(),
                        (15 * 17) | ((15 * 17) << 8), quadView.normalPacked, 0,
                        quadView.uvPacked, quadView.shade, quadView.alpha,
                        fullbright, fullbright, emissiveMidU, emissiveMidV,
                        aux, midBlockFields);
                noteEmittedGeneral(state, emissive.texture(), true);
            }
            // Non-axis second quad (#2113 completion): the overlay trio's
            // emission seat is geometry-generic at the resolver level - it
            // takes only a facing, a position and the base sprite - so a
            // general-pool quad with a defined facing gets its overlay as a
            // duplicate of its own geometry in CUTOUT, following its real
            // positions, normal and UV mapping (sloped, rotated and partial
            // faces included). Quads with no facing (internal / cross quads,
            // faceDir -1) have no face for a rule's faces= or neighbourhood
            // to resolve against and are refused here, as are liquids; both
            // keep the dynamic route. The gates are the axis route's own
            // (ctmOverlay: SOLID base or promoted opaque CUTOUT base, no
            // shader pack), so a general quad pays only when an overlay rule
            // actually matches it.
            if (!liquid && faceDir >= 0) {
                TerrainCtm.Tile overlayTile = ctmOverlay(snapshot, data, options, i, faceDir,
                        originalTexture);
                if (overlayTile != null) {
                    int overlayTex = overlayTile.texture();
                    float overlayMidU = 0.0f;
                    float overlayMidV = 0.0f;
                    if (out.midEnabled()) {
                        data.spriteRect(overlayTex, spriteRect);
                        float localU = 0.0f;
                        float localV = 0.0f;
                        for (int c = 0; c < 4; c++) {
                            localU += GeneralQuad.unpackUvU(originalUv[c]);
                            localV += GeneralQuad.unpackUvV(originalUv[c]);
                        }
                        overlayMidU = spriteRect[0] + spriteRect[2] * (localU * 0.25f);
                        overlayMidV = spriteRect[1] + spriteRect[3] * (localV * 0.25f);
                    }
                    out.addGeneralQuad(TerrainLayer.CUTOUT.ordinal(), generalPositions, overlayTex,
                            lightWord, quadView.normalPacked, 0, originalUv,
                            quadView.shade, 255,
                            cornerFields[0] | (cornerFields[1] << 16),
                            cornerFields[2] | (cornerFields[3] << 16), overlayMidU, overlayMidV,
                            aux, midBlockFields);
                    noteEmittedGeneral(state, overlayTex, true);
                }
            }
        }
    }

    /**
     * The eldritch subdivision seat (#2114 ruling part 3): every face
     * {@link #correctEldritchFaces} took out of the axis mask is re-emitted
     * here as four general quads. The face's own geometry is the unit face of
     * its cell (an eldritch face is a full-cube face by construction - it
     * reached the seat through the full-cube axis mask), synthesised in the
     * {@link #writeLiquidFace} corner order with the full-sprite UVs; corners
     * keep their positions/UVs, edge midpoints interpolate both, and the
     * shared centre vertex takes the face centre with sprite-local UV
     * {@code (0.5 + offsetU, 0.5 + offsetV)}. Per-sub-quad corner light/AO is
     * recomputed with {@link #generalCornerFields}, which samples by vertex
     * position, so midpoints and the centre get their own fields.
     * {@code mc_midTexCoord} keeps the original face's centre (it names the
     * face, not the warp), the emissive second quad follows the base quad's
     * subdivision with its own sprite, and the CTM overlay quad does not
     * subdivide - it rides the undivided face geometry once.
     */
    private void emitEldritchFaces(WorldSectionSnapshot snapshot, BlockFaceData data,
                                   MesherOptions options, MeshBuffers out) {
        if (eldritchTaken == 0) {
            return;
        }
        int size = WorldSectionSnapshot.SIZE;
        for (int e = 0; e < eldritchTaken; e++) {
            int i = eldritchCellsTaken[e];
            int dir = eldritchDirsTaken[e];
            int state = snapshot.stateAt(i);
            int bx = i % size - 1;
            int by = i / (size * size) - 1;
            int bz = i / size % size - 1;
            BlockFaceData.FaceLook look = faceLook(snapshot, data, state, dir, bx, by, bz);
            int original = look == null ? data.faceTexture(state, dir) : look.texture();
            TerrainCtm.Tile tile = ctmTile(snapshot, data, i, dir, original);
            int texture = original;
            if (tile != null && tile.cell() >= 0) {
                texture = tile.texture();
            }
            int layer = data.layer(state);
            int emitLayer = (layer == TerrainLayer.CUTOUT.ordinal() && !this.currentPackInUse
                    && data.isSpriteOpaque(texture))
                    ? TerrainLayer.SOLID.ordinal() : layer;
            int lightIndex = i + WorldSectionSnapshot.offset(dir);
            int sky = snapshot.faceSkyLight(i, dir);
            int block = snapshot.faceBlockLight(i, dir);
            int lightWord = (sky * 17) | ((block * 17) << 8);
            int tint = snapshot.tintAt(i, data.faceTintIndex(state, dir));
            int flags = tint == WorldSectionSnapshot.NO_TINT ? 0 : tintFlags(tint);
            int alpha = data.faceAlpha(state, dir);
            int shade = TerrainDirs.shade(dir);
            int normal = GeneralQuad.packNormal(TerrainDirs.dx(dir), TerrainDirs.dy(dir),
                    TerrainDirs.dz(dir));
            boolean flatModel = !data.modelAmbientOcclusion(state);
            int emission = data.lightValue(state);
            short aux = out.auxEnabled() ? data.mcEntityId(state) : 0;

            // The undivided face: corners in writeLiquidFace order, full-sprite UVs.
            writeUnitFace(dir, bx, by, bz, eldritchVerts);
            eldritchUvs[0] = 0.0f; eldritchUvs[1] = 0.0f;
            eldritchUvs[2] = 0.0f; eldritchUvs[3] = 1.0f;
            eldritchUvs[4] = 1.0f; eldritchUvs[5] = 1.0f;
            eldritchUvs[6] = 1.0f; eldritchUvs[7] = 0.0f;
            // Edge midpoints (vertices 4..7) interpolate position and UV alike.
            for (int m = 0; m < 4; m++) {
                int a = eldritchEdges[m][0];
                int b = eldritchEdges[m][1];
                int v = 4 + m;
                for (int axis = 0; axis < 3; axis++) {
                    eldritchVerts[v * 3 + axis] =
                            (eldritchVerts[a * 3 + axis] + eldritchVerts[b * 3 + axis]) * 0.5f;
                }
                eldritchUvs[v * 2] = (eldritchUvs[a * 2] + eldritchUvs[b * 2]) * 0.5f;
                eldritchUvs[v * 2 + 1] = (eldritchUvs[a * 2 + 1] + eldritchUvs[b * 2 + 1]) * 0.5f;
            }
            // Centre vertex 8: face centre, warped sprite-local UV.
            for (int axis = 0; axis < 3; axis++) {
                float sum = 0.0f;
                for (int c = 0; c < 4; c++) {
                    sum += eldritchVerts[c * 3 + axis];
                }
                eldritchVerts[8 * 3 + axis] = sum * 0.25f;
            }
            eldritchUvs[16] = 0.5f + eldritchWarpsTaken[e * 2];
            eldritchUvs[17] = 0.5f + eldritchWarpsTaken[e * 2 + 1];

            emitEldritchQuadSet(snapshot, data, out, i, dir, lightIndex, bx, by, bz,
                    emitLayer, texture, lightWord, flags, shade, alpha, normal,
                    flatModel, emission, aux, false);
            countPath(state, false);
            noteEmittedGeneral(state, texture, true);

            // Emissive sheet (#2158 form): the same subdivision, its own
            // sprite, fullbright - the general path's emissive seat rules.
            TerrainCtm.Tile emissive = emissiveTile(data, options, texture);
            if (emissive != null) {
                int emissiveLayer = emitLayer == TerrainLayer.SOLID.ordinal()
                        ? TerrainLayer.CUTOUT.ordinal() : emitLayer;
                emitEldritchQuadSet(snapshot, data, out, i, dir, lightIndex, bx, by, bz,
                        emissiveLayer, emissive.texture(),
                        (15 * 17) | ((15 * 17) << 8), 0, shade, 255, normal,
                        flatModel, emission, aux, true);
                noteEmittedGeneral(state, emissive.texture(), true);
            }
            // CTM overlay: no subdivision - one quad on the undivided face.
            TerrainCtm.Tile overlayTile = ctmOverlay(snapshot, data, options, i, dir, original);
            if (overlayTile != null) {
                for (int c = 0; c < 4; c++) {
                    generalPositions[c * 3] = eldritchVerts[c * 3];
                    generalPositions[c * 3 + 1] = eldritchVerts[c * 3 + 1];
                    generalPositions[c * 3 + 2] = eldritchVerts[c * 3 + 2];
                    eldritchUvPacked[c] = GeneralQuad.packUv(
                            eldritchUvs[c * 2], eldritchUvs[c * 2 + 1]);
                }
                generalCornerFields(snapshot, data, lightIndex, dir, emission,
                        generalPositions, bx, by, bz, flatModel);
                float midU = 0.0f;
                float midV = 0.0f;
                if (out.midEnabled()) {
                    data.spriteRect(overlayTile.texture(), spriteRect);
                    midU = spriteRect[0] + spriteRect[2] * 0.5f;
                    midV = spriteRect[1] + spriteRect[3] * 0.5f;
                }
                if (out.midBlockEnabled()) {
                    for (int c = 0; c < 4; c++) {
                        midBlockFields[c] = packMidBlockLocal(
                                generalPositions[c * 3] - bx,
                                generalPositions[c * 3 + 1] - by,
                                generalPositions[c * 3 + 2] - bz, emission);
                    }
                }
                out.addGeneralQuad(TerrainLayer.CUTOUT.ordinal(), generalPositions,
                        overlayTile.texture(), lightWord, normal, 0, eldritchUvPacked,
                        shade, 255,
                        cornerFields[0] | (cornerFields[1] << 16),
                        cornerFields[2] | (cornerFields[3] << 16), midU, midV,
                        aux, midBlockFields);
                noteEmittedGeneral(state, overlayTile.texture(), true);
            }
        }
    }

    /** The four sub-quads of one subdivided eldritch face, base or emissive form. */
    private void emitEldritchQuadSet(WorldSectionSnapshot snapshot, BlockFaceData data,
                                     MeshBuffers out, int i, int dir, int lightIndex,
                                     int bx, int by, int bz, int emitLayer, int texture,
                                     int lightWord, int flags, int shade, int alpha,
                                     int normal, boolean flatModel, int emission, short aux,
                                     boolean fullbright) {
        // Sub-quad corner sets over the 9 subdivision vertices (corners 0..3,
        // edge midpoints 4..7, centre 8), in the base quad's winding.
        float midU = 0.0f;
        float midV = 0.0f;
        if (out.midEnabled()) {
            // The original face's centre, not the sub-quad's (ruling part 3).
            data.spriteRect(texture, spriteRect);
            midU = spriteRect[0] + spriteRect[2] * 0.5f;
            midV = spriteRect[1] + spriteRect[3] * 0.5f;
        }
        int fullbrightField = FULLBRIGHT_CORNER_FIELD | (FULLBRIGHT_CORNER_FIELD << 16);
        for (int[] sub : eldritchSubQuads) {
            for (int c = 0; c < 4; c++) {
                int v = sub[c];
                generalPositions[c * 3] = eldritchVerts[v * 3];
                generalPositions[c * 3 + 1] = eldritchVerts[v * 3 + 1];
                generalPositions[c * 3 + 2] = eldritchVerts[v * 3 + 2];
                eldritchUvPacked[c] = GeneralQuad.packUv(
                        eldritchUvs[v * 2], eldritchUvs[v * 2 + 1]);
            }
            int lightLo;
            int lightHi;
            if (fullbright) {
                lightLo = fullbrightField;
                lightHi = fullbrightField;
            } else {
                generalCornerFields(snapshot, data, lightIndex, dir, emission,
                        generalPositions, bx, by, bz, flatModel);
                lightLo = cornerFields[0] | (cornerFields[1] << 16);
                lightHi = cornerFields[2] | (cornerFields[3] << 16);
            }
            if (out.midBlockEnabled()) {
                for (int c = 0; c < 4; c++) {
                    midBlockFields[c] = packMidBlockLocal(
                            generalPositions[c * 3] - bx,
                            generalPositions[c * 3 + 1] - by,
                            generalPositions[c * 3 + 2] - bz, emission);
                }
            }
            out.addGeneralQuad(emitLayer, generalPositions, texture, lightWord, normal,
                    flags, eldritchUvPacked, shade, alpha, lightLo, lightHi,
                    midU, midV, aux, midBlockFields);
        }
    }

    /** The unit face of the cell at ({@code x}, {@code y}, {@code z}) facing {@code dir}, corners in {@link #writeLiquidFace} order. */
    private static void writeUnitFace(int dir, int x, int y, int z, float[] p) {
        float x0 = x;
        float x1 = x + 1.0f;
        float y0 = y;
        float y1 = y + 1.0f;
        float z0 = z;
        float z1 = z + 1.0f;
        switch (dir) {
            case TerrainDirs.UP -> {
                setCorner(p, 0, x0, y1, z0);
                setCorner(p, 1, x0, y1, z1);
                setCorner(p, 2, x1, y1, z1);
                setCorner(p, 3, x1, y1, z0);
            }
            case TerrainDirs.DOWN -> {
                setCorner(p, 0, x0, y0, z0);
                setCorner(p, 1, x1, y0, z0);
                setCorner(p, 2, x1, y0, z1);
                setCorner(p, 3, x0, y0, z1);
            }
            case TerrainDirs.NORTH -> {
                setCorner(p, 0, x1, y0, z0);
                setCorner(p, 1, x0, y0, z0);
                setCorner(p, 2, x0, y1, z0);
                setCorner(p, 3, x1, y1, z0);
            }
            case TerrainDirs.SOUTH -> {
                setCorner(p, 0, x0, y0, z1);
                setCorner(p, 1, x1, y0, z1);
                setCorner(p, 2, x1, y1, z1);
                setCorner(p, 3, x0, y1, z1);
            }
            case TerrainDirs.WEST -> {
                setCorner(p, 0, x0, y0, z0);
                setCorner(p, 1, x0, y0, z1);
                setCorner(p, 2, x0, y1, z1);
                setCorner(p, 3, x0, y1, z0);
            }
            case TerrainDirs.EAST -> {
                setCorner(p, 0, x1, y0, z1);
                setCorner(p, 1, x1, y0, z0);
                setCorner(p, 2, x1, y1, z0);
                setCorner(p, 3, x1, y1, z1);
            }
            default -> throw new IllegalArgumentException("dir " + dir);
        }
    }

    /**
     * Raises each corner field's light to the quad's baked light, per channel: Forge's
     * lighter keeps the brighter of the model's baked lightmap and the world light at every
     * vertex ({@code VertexLighterFlat.processQuad}, for the flat and smooth lighters alike).
     * A field holds each channel as the sum of four samples (0..60, see
     * {@link #cornerLightField}), so the baked level enters as four times itself; the AO step
     * is left alone, as Forge's lighter leaves the colour's occlusion alone. Package-private
     * for the contract test.
     */
    static void applyBakedLight(int[] fields, int bakedLight) {
        if (bakedLight == 0) {
            return;
        }
        int bakedSky = BlockFaceData.bakedSkyLight(bakedLight) * 4;
        int bakedBlock = BlockFaceData.bakedBlockLight(bakedLight) * 4;
        for (int c = 0; c < 4; c++) {
            int field = fields[c];
            int sky = Math.max(field & 0x3F, bakedSky);
            int block = Math.max((field >> 6) & 0x3F, bakedBlock);
            fields[c] = (field & ~0xFFF) | sky | (block << 6);
        }
    }

    private static void shiftQuad(float[] positions, float[] offset) {
        for (int i = 0; i < 12; i++) {
            positions[i] += offset[i % 3];
        }
    }

    /**
     * Emits the static block-entity quads the scanner's producer captured into the
     * snapshot (#429 section 2, PERF-BUG-HUNT C-3), through the general path's own
     * write: the records carry the pool layout, take their own cell's light with the
     * flat corner form (their records declare no facing, like an internal model
     * quad), and ride the block state's own layer unless the entity texture requires
     * an alpha test. The mc_Entity id always comes from the block state. Positions are
     * block-local in the record and may leave the cell (a large chest spans two
     * cells) - the cell origin offset below is the only translation, exactly as a
     * general cell's quads are placed.
     */
    private void emitBlockEntityQuads(WorldSectionSnapshot snapshot, BlockFaceData data,
                                      MeshBuffers out) {
        if (!snapshot.hasBeQuads()) {
            return;
        }
        for (int t = 0; t < snapshot.beTouchedCount(); t++) {
            int i = snapshot.beTouchedCell(t);
            int x = i % WorldSectionSnapshot.SIZE;
            int z = (i / WorldSectionSnapshot.SIZE) % WorldSectionSnapshot.SIZE;
            int y = i / (WorldSectionSnapshot.SIZE * WorldSectionSnapshot.SIZE);
            int state = snapshot.stateAt(i);
            int count = snapshot.beQuadCount(i);
            if (count == 0) {
                continue;
            }
            int layer = snapshot.beTouchedCutout(t) ? TerrainLayer.CUTOUT.ordinal() : data.layer(state);
            int sky = snapshot.skyLightAt(i);
            int block = snapshot.blockLightAt(i);
            int lightWord = (sky * 17) | ((block * 17) << 8);
            for (int q = 0; q < count; q++) {
                snapshot.readBeQuad(i, q, quadView);
                int texture = quadView.textureIndex;
                for (int c = 0; c < 4; c++) {
                    generalPositions[c * 3] = quadView.positions[c * 3] + (x - 1);
                    generalPositions[c * 3 + 1] = quadView.positions[c * 3 + 1] + (y - 1);
                    generalPositions[c * 3 + 2] = quadView.positions[c * 3 + 2] + (z - 1);
                }
                generalCornerFields(snapshot, data, i, -1,
                        data.lightValue(state), generalPositions, x - 1, y - 1, z - 1, false);
                float midU = 0.0f;
                float midV = 0.0f;
                if (out.midEnabled()) {
                    data.spriteRect(texture, spriteRect);
                    float localU = 0.0f;
                    float localV = 0.0f;
                    for (int c = 0; c < 4; c++) {
                        localU += GeneralQuad.unpackUvU(quadView.uvPacked[c]);
                        localV += GeneralQuad.unpackUvV(quadView.uvPacked[c]);
                    }
                    midU = spriteRect[0] + spriteRect[2] * (localU * 0.25f);
                    midV = spriteRect[1] + spriteRect[3] * (localV * 0.25f);
                }
                short aux = out.auxEnabled() ? data.mcEntityId(state) : 0;
                if (out.midBlockEnabled()) {
                    int emission = data.lightValue(state);
                    for (int c = 0; c < 4; c++) {
                        midBlockFields[c] = packMidBlockLocal(
                                quadView.positions[c * 3],
                                quadView.positions[c * 3 + 1],
                                quadView.positions[c * 3 + 2], emission);
                    }
                }
                out.addGeneralQuad(layer, generalPositions, texture,
                        lightWord, quadView.normalPacked, 0, quadView.uvPacked,
                        quadView.shade, quadView.alpha,
                        cornerFields[0] | (cornerFields[1] << 16),
                        cornerFields[2] | (cornerFields[3] << 16), midU, midV,
                        aux, midBlockFields);
                noteEmittedGeneral(state, texture, true);
                countPath(state, false);
            }
        }
    }

    /**
     * Whether a general quad baked for {@code cullFace} is dropped against the neighbouring
     * cell in that direction, following vanilla's {@code shouldSideBeRendered} split:
     * <ul>
     *   <li>a liquid's face against the same liquid material never renders (still/flowing
     *       and level variants share one material group), at any facing including up;</li>
     *   <li>a liquid's up face otherwise always renders - the surface sits below the cell
     *       top, so it stays visible even under an opaque block;</li>
     *   <li>a non-liquid face between two cells that thin each other under
     *       {@link #sameCullThins} (identical states, or variants of one non-glass
     *       breakable that escaped the axis path) is dropped;</li>
     *   <li>everything else falls to the A-2 occlusion test.</li>
     * </ul>
     */
    private static boolean generalQuadCulled(BlockFaceData data, int state, int neighbor, int cullFace) {
        int group = data.liquidMaterialGroup(state);
        if (group != 0) {
            if (data.liquidMaterialGroup(neighbor) == group) {
                return true;
            }
            if (cullFace == TerrainDirs.UP) {
                return false;
            }
        } else if (data.cullsSameState(state) && sameCullThins(data, state, neighbor)) {
            return true;
        }
        return data.occludes(neighbor, TerrainDirs.opposite(cullFace));
    }

    /**
     * Synthesises the visible faces of one liquid block cell ({@code BlockLiquid} or Forge
     * {@code BlockFluidBase}), computing the four top-corner heights from the surrounding
     * 3&times;3 neighbourhood (and the cells directly above them) exactly as vanilla
     * {@code BlockFluidRenderer.renderFluid} does. Vanilla liquids carry no real baked model
     * (their lookup answers the 1&times;1&times;1 missing model) and Forge's {@code ModelFluid}
     * falls back to a 1&times;1&times;1 cube without an {@code IExtendedBlockState}, so emitting
     * baked quads rendered every water/lava block at full block height.
     */
    private void emitLiquidBlock(WorldSectionSnapshot snapshot, BlockFaceData data, MeshBuffers out,
                                 int x, int y, int z, int i, int state, int tint) {
        int group = data.liquidMaterialGroup(state);
        int host = snapshot.stateAt(i);
        int visibleMask = 0;
        for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
            int neighborIndex = i + WorldSectionSnapshot.offset(dir);
            int neighbor = snapshot.stateAt(neighborIndex);
            if (generalQuadCulled(data, state, neighbor, dir)
                    || sameLiquid(data, state, group, liquidAt(snapshot, data, neighborIndex))) {
                continue;
            }
            // A logged fluid's host block covers the faces it fills (a slab's underside).
            if (host != state && data.occludes(host, dir)) {
                continue;
            }
            if (dir == TerrainDirs.UP
                    && data.occludes(neighbor, TerrainDirs.DOWN)
                    && !shouldRenderLiquidUnderside(snapshot, data, x, y + 1, z, group)) {
                continue;
            }
            visibleMask |= 1 << dir;
        }
        if (visibleMask == 0) {
            return;
        }
        if (x == 1 || x == WorldSectionSnapshot.INNER || z == 1 || z == WorldSectionSnapshot.INNER) {
            out.noteLiquidAtEdge();
        }
        float h00 = 1.0f;
        float h01 = 1.0f;
        float h11 = 1.0f;
        float h10 = 1.0f;
        if ((visibleMask & ~(1 << TerrainDirs.DOWN)) != 0) {
            h00 = fluidCornerHeight(snapshot, data, x, y, z, group, state);
            h01 = fluidCornerHeight(snapshot, data, x, y, z + 1, group, state);
            h11 = fluidCornerHeight(snapshot, data, x + 1, y, z + 1, group, state);
            h10 = fluidCornerHeight(snapshot, data, x + 1, y, z, group, state);
        }
        int bx = x - 1;
        int by = y - 1;
        int bz = z - 1;
        int layer = data.layer(state);
        tint = multiplyTint(tint, data.fluidColor(state));
        int flags = tint == WorldSectionSnapshot.NO_TINT ? 0 : tintFlags(tint);
        int alpha = data.fluidAlpha(state);
        int emission = data.lightValue(state);
        short aux = out.auxEnabled() ? data.mcEntityId(state) : 0;

        for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
            if ((visibleMask & (1 << dir)) == 0) {
                continue;
            }
            // The UP surface takes the light of the cell above it (ni), falling back to
            // the liquid's own cell only under an occluding ceiling; DOWN and the four
            // sides sample their facing neighbour. Flat per-face lightmap, no smooth
            // corner AO on the UP face. Sampling the own cell (raw sky=12 under open
            // air, attenuated by the liquid's light opacity) rendered the surface at
            // ~0.55x vanilla uniformly in every channel (q-facet-v040-1351, measured
            // above-water against a vanilla control): vanilla's effective surface
            // light is the unattenuated sky above the surface. The earlier own-cell
            // form (aa86889b1) rested on item 28's underwater brightening, whose seat
            // proved to be the missing back-face cull on the TRANSLUCENT general
            // draw, not the light sample.
            boolean upFace = dir == TerrainDirs.UP;
            int ni = i + WorldSectionSnapshot.offset(dir);
            int lightIndex = upFace && data.occludes(snapshot.stateAt(ni), TerrainDirs.DOWN)
                    ? i : ni;
            int sky = snapshot.skyLightAt(lightIndex);
            int block = snapshot.blockLightAt(lightIndex);
            int lightWord = (sky * 17) | ((block * 17) << 8);
            int[] uvs = writeLiquidFace(bx, by, bz, dir, h00, h01, h11, h10);
            generalCornerFields(snapshot, data, lightIndex, dir, emission,
                    generalPositions, bx, by, bz, upFace);
            int tex = data.faceTexture(state, dir);
            float midU = 0.0f;
            float midV = 0.0f;
            if (out.midEnabled()) {
                data.spriteRect(tex, spriteRect);
                float localU = 0.0f;
                float localV = 0.0f;
                for (int c = 0; c < 4; c++) {
                    localU += GeneralQuad.unpackUvU(uvs[c]);
                    localV += GeneralQuad.unpackUvV(uvs[c]);
                }
                midU = spriteRect[0] + spriteRect[2] * (localU * 0.25f);
                midV = spriteRect[1] + spriteRect[3] * (localV * 0.25f);
            }
            if (out.midBlockEnabled()) {
                for (int c = 0; c < 4; c++) {
                    midBlockFields[c] = packMidBlockLocal(
                            generalPositions[c * 3] - bx,
                            generalPositions[c * 3 + 1] - by,
                            generalPositions[c * 3 + 2] - bz, emission);
                }
            }
            int l0 = cornerFields[0] | (cornerFields[1] << 16);
            int l1 = cornerFields[2] | (cornerFields[3] << 16);
            if (upFace && !currentPackInUse && currentGreedyEnabled
                    && layer == TerrainLayer.TRANSLUCENT.ordinal()
                    && !out.midEnabled() && !out.auxEnabled() && !out.midBlockEnabled()
                    && h00 == h01 && h01 == h11 && h11 == h10
                    && uvs == FULL_SPRITE_UVS
                    && flatWaterSinglePlane) {
                float surfaceY = by + Math.max(0.0f, h00 - FLUID_TOP_EPSILON);
                if (flatWaterCount == 0) {
                    flatWaterPlaneY = by;
                    flatWaterSurfaceY = surfaceY;
                } else if (by != flatWaterPlaneY || surfaceY != flatWaterSurfaceY
                        || flatWaterCount >= FLAT_WATER_MAX) {
                    flatWaterSinglePlane = false;
                    flushFlatWaterUnmerged(out);
                }
                if (flatWaterSinglePlane) {
                    int idx = flatWaterCount++;
                    flatWaterX[idx] = bx;
                    flatWaterZ[idx] = bz;
                    flatWaterTex[idx] = tex;
                    flatWaterLightWord[idx] = lightWord;
                    flatWaterFlags[idx] = flags;
                    flatWaterAlpha[idx] = alpha;
                    flatWaterL0[idx] = l0;
                    flatWaterL1[idx] = l1;
                    flatWaterState[idx] = state;
                    continue;
                }
            }
            out.addGeneralQuad(layer, generalPositions, tex, lightWord,
                    GeneralQuad.packNormal(
                            TerrainDirs.dx(dir), TerrainDirs.dy(dir), TerrainDirs.dz(dir)),
                    flags, uvs, TerrainDirs.shade(dir), alpha,
                    l0, l1, midU, midV, aux, midBlockFields);
            countPath(state, false);
        }
    }


    private void flushFlatWaterUnmerged(MeshBuffers out) {
        if (flatWaterCount == 0) {
            return;
        }
        int layer = TerrainLayer.TRANSLUCENT.ordinal();
        int normal = GeneralQuad.packNormal(0, 1, 0);
        int shade = TerrainDirs.shade(TerrainDirs.UP);
        float h = flatWaterSurfaceY;
        float[] p = generalPositions;
        for (int k = 0; k < flatWaterCount; k++) {
            float x0 = flatWaterX[k];
            float x1 = x0 + 1.0f;
            float z0 = flatWaterZ[k];
            float z1 = z0 + 1.0f;
            setCorner(p, 0, x0, h, z0);
            setCorner(p, 1, x0, h, z1);
            setCorner(p, 2, x1, h, z1);
            setCorner(p, 3, x1, h, z0);
            out.addGeneralQuad(layer, p, flatWaterTex[k], flatWaterLightWord[k], normal,
                    flatWaterFlags[k], FULL_SPRITE_UVS, shade, flatWaterAlpha[k],
                    flatWaterL0[k], flatWaterL1[k], 0.0f, 0.0f, (short) 0, midBlockFields);
            countPath(flatWaterState[k], false);
        }
        flatWaterCount = 0;
    }

    private void flushFlatWater(MeshBuffers out) {
        if (flatWaterCount == 0) {
            return;
        }
        int layer = TerrainLayer.TRANSLUCENT.ordinal();
        if (!flatWaterSinglePlane || flatWaterCount < 2
                || out.axisCount(layer) != 0 || out.generalCount(layer) != 0) {
            flushFlatWaterUnmerged(out);
            return;
        }
        java.util.Arrays.fill(flatWaterGrid, -1);
        java.util.Arrays.fill(flatWaterUsed, false);
        for (int k = 0; k < flatWaterCount; k++) {
            flatWaterGrid[flatWaterZ[k] * 16 + flatWaterX[k]] = k;
        }
        int normal = GeneralQuad.packNormal(0, 1, 0);
        int shade = TerrainDirs.shade(TerrainDirs.UP);
        float h = flatWaterSurfaceY;
        float[] p = generalPositions;
        for (int z = 0; z < WorldSectionSnapshot.INNER; z++) {
            for (int x = 0; x < WorldSectionSnapshot.INNER; x++) {
                int g = z * 16 + x;
                int k = flatWaterGrid[g];
                if (k < 0 || flatWaterUsed[g]) {
                    continue;
                }
                int tex = flatWaterTex[k];
                int lw = flatWaterLightWord[k];
                int fl = flatWaterFlags[k];
                int al = flatWaterAlpha[k];
                int l0 = flatWaterL0[k];
                int l1 = flatWaterL1[k];
                int extentX = 1;
                while (x + extentX < WorldSectionSnapshot.INNER) {
                    int ng = z * 16 + x + extentX;
                    int nk = flatWaterGrid[ng];
                    if (nk < 0 || flatWaterUsed[ng]
                            || flatWaterTex[nk] != tex || flatWaterLightWord[nk] != lw
                            || flatWaterFlags[nk] != fl || flatWaterAlpha[nk] != al
                            || flatWaterL0[nk] != l0 || flatWaterL1[nk] != l1) {
                        break;
                    }
                    extentX++;
                }
                int extentZ = 1;
                growWater:
                while (z + extentZ < WorldSectionSnapshot.INNER) {
                    for (int dx = 0; dx < extentX; dx++) {
                        int ng = (z + extentZ) * 16 + x + dx;
                        int nk = flatWaterGrid[ng];
                        if (nk < 0 || flatWaterUsed[ng]
                                || flatWaterTex[nk] != tex || flatWaterLightWord[nk] != lw
                                || flatWaterFlags[nk] != fl || flatWaterAlpha[nk] != al
                                || flatWaterL0[nk] != l0 || flatWaterL1[nk] != l1) {
                            break growWater;
                        }
                    }
                    extentZ++;
                }
                for (int dz = 0; dz < extentZ; dz++) {
                    for (int dx = 0; dx < extentX; dx++) {
                        flatWaterUsed[(z + dz) * 16 + x + dx] = true;
                    }
                }
                float x0 = x;
                float x1 = x + extentX;
                float z0 = z;
                float z1 = z + extentZ;
                setCorner(p, 0, x0, h, z0);
                setCorner(p, 1, x0, h, z1);
                setCorner(p, 2, x1, h, z1);
                setCorner(p, 3, x1, h, z0);
                out.addTiledGeneralQuad(layer, p, tex, lw, normal, fl,
                        FULL_SPRITE_UVS, shade, al,
                        extentX, extentZ, l0, l1, 0.0f, 0.0f, (short) 0, midBlockFields);
                countPath(flatWaterState[k], false);
            }
        }
        flatWaterCount = 0;
    }

    /**
     * Vanilla {@code BlockLiquid.shouldRenderSides(blockAccess, pos.up())}: returns {@code true}
     * iff any cell in the 3&times;3 horizontal neighbourhood at {@code (x + dx, aboveY, z + dz)}
     * has a different liquid material group and is not an opaque full cube. When {@code false} and
     * the block directly above occludes its {@code DOWN} face, the liquid's {@code UP} surface is
     * hidden from above by the ceiling and vanilla suppresses the underside quad; because the
     * general terrain pipeline draws with {@code VK_CULL_MODE_NONE}, omitting the {@code UP}
     * quad prevents drawing a phantom water underside in front of an opaque ceiling (item 28).
     */
    private static boolean shouldRenderLiquidUnderside(WorldSectionSnapshot snapshot, BlockFaceData data,
                                                       int x, int aboveY, int z, int group) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                int s = liquidAt(snapshot, data, WorldSectionSnapshot.index(x + dx, aboveY, z + dz));
                if (data.liquidMaterialGroup(s) != group
                        && !(data.isFullCube(s) && data.occludes(s, TerrainDirs.DOWN))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Vanilla {@code BlockFluidRenderer.getFluidHeight} over the 18&sup3; snapshot: averages
     * the four horizontal cells sharing corner {@code (cx, cy, cz)} (at {@code cx - {0,1}},
     * {@code cz - {0,1}}). Any matching liquid directly above one of those four cells pins the
     * corner to 1.0; non-solid non-matching neighbours pull the corner down (air = 1.0, weight 1),
     * while solid-material neighbours are ignored. Full-level (source/falling) cells carry
     * weight 11 (10 + 1) and flowing levels carry weight 1.
     */
    private static float fluidCornerHeight(WorldSectionSnapshot snapshot, BlockFaceData data,
                                           int cx, int cy, int cz, int group, int selfState) {
        int weightSum = 0;
        float airSum = 0.0f;
        for (int j = 0; j < 4; j++) {
            int bx = cx - (j & 1);
            int bz = cz - ((j >> 1) & 1);
            int above = liquidAt(snapshot, data, WorldSectionSnapshot.index(bx, cy + 1, bz));
            if (sameLiquid(data, selfState, group, above)) {
                return 1.0f;
            }
            int cell = liquidAt(snapshot, data, WorldSectionSnapshot.index(bx, cy, bz));
            if (!sameLiquid(data, selfState, group, cell)) {
                if (!data.isSolidMaterial(cell)) {
                    airSum += 1.0f;
                    weightSum += 1;
                }
            } else {
                float h = data.fluidHeight(cell);
                float air = h > 0.0f ? (1.0f - h) : (1.0f / 9.0f);
                if (data.isFluidFullLevel(cell)) {
                    airSum += air * 10.0f;
                    weightSum += 10;
                }
                airSum += air;
                weightSum += 1;
            }
        }
        return weightSum == 0 ? 1.0f : Math.max(0.0f, Math.min(1.0f, 1.0f - airSum / (float) weightSum));
    }

    /** The liquid in a cell: its own block, else the fluid logged in it, else its block as is. */
    private static int liquidAt(WorldSectionSnapshot snapshot, BlockFaceData data, int index) {
        int state = snapshot.stateAt(index);
        if (!snapshot.hasFluids() || data.liquidMaterialGroup(state) != 0) {
            return state;
        }
        int fluid = snapshot.fluidAt(index);
        return fluid == 0 ? state : fluid;
    }

    private static boolean sameLiquid(BlockFaceData data, int selfState, int group, int other) {
        if (other == BlockFaceData.AIR || data.isAir(other)) {
            return false;
        }
        return group != 0 ? data.liquidMaterialGroup(other) == group : other == selfState;
    }

    /**
     * Writes one liquid-block face's corners into {@link #generalPositions} using the four
     * top-corner heights and returns the per-corner packed UVs to emit.
     */
    private int[] writeLiquidFace(int x, int y, int z, int dir,
                                  float h00, float h01, float h11, float h10) {
        float x0 = x;
        float x1 = x + 1.0f;
        float y0 = y;
        float z0 = z;
        float z1 = z + 1.0f;
        float[] p = generalPositions;
        switch (dir) {
            case TerrainDirs.UP -> {
                setCorner(p, 0, x0, y + Math.max(0.0f, h00 - FLUID_TOP_EPSILON), z0);
                setCorner(p, 1, x0, y + Math.max(0.0f, h01 - FLUID_TOP_EPSILON), z1);
                setCorner(p, 2, x1, y + Math.max(0.0f, h11 - FLUID_TOP_EPSILON), z1);
                setCorner(p, 3, x1, y + Math.max(0.0f, h10 - FLUID_TOP_EPSILON), z0);
                return FULL_SPRITE_UVS;
            }
            case TerrainDirs.DOWN -> {
                setCorner(p, 0, x0, y0, z0);
                setCorner(p, 1, x1, y0, z0);
                setCorner(p, 2, x1, y0, z1);
                setCorner(p, 3, x0, y0, z1);
                return FULL_SPRITE_UVS;
            }
            case TerrainDirs.NORTH -> {
                setCorner(p, 0, x1, y0, z0);
                setCorner(p, 1, x0, y0, z0);
                setCorner(p, 2, x0, y + h00, z0);
                setCorner(p, 3, x1, y + h10, z0);
                return packFluidSideUvs(h10, h00);
            }
            case TerrainDirs.SOUTH -> {
                setCorner(p, 0, x0, y0, z1);
                setCorner(p, 1, x1, y0, z1);
                setCorner(p, 2, x1, y + h11, z1);
                setCorner(p, 3, x0, y + h01, z1);
                return packFluidSideUvs(h01, h11);
            }
            case TerrainDirs.WEST -> {
                setCorner(p, 0, x0, y0, z0);
                setCorner(p, 1, x0, y0, z1);
                setCorner(p, 2, x0, y + h01, z1);
                setCorner(p, 3, x0, y + h00, z0);
                return packFluidSideUvs(h00, h01);
            }
            case TerrainDirs.EAST -> {
                setCorner(p, 0, x1, y0, z1);
                setCorner(p, 1, x1, y0, z0);
                setCorner(p, 2, x1, y + h10, z0);
                setCorner(p, 3, x1, y + h11, z1);
                return packFluidSideUvs(h11, h10);
            }
            default -> throw new IllegalArgumentException("dir " + dir);
        }
    }

    /** Packs vanilla's 0..0.5 flowing-sprite UV crop for a side face whose top corners sit at hLeft / hRight. */
    private int[] packFluidSideUvs(float hLeft, float hRight) {
        fluidUvs[0] = GeneralQuad.packUv(0.0f, 0.5f);
        fluidUvs[1] = GeneralQuad.packUv(0.5f, 0.5f);
        fluidUvs[2] = GeneralQuad.packUv(0.5f, (1.0f - hRight) * 0.5f);
        fluidUvs[3] = GeneralQuad.packUv(0.0f, (1.0f - hLeft) * 0.5f);
        return fluidUvs;
    }

    /** Draws the fluids logged in the section's blocks, by the same rules as a liquid block. */
    private void emitFluids(WorldSectionSnapshot snapshot, BlockFaceData data, MeshBuffers out) {
        // The snapshot's flag is exact (setFluid is the array's only writer), so the
        // no-fluid fast path no longer scans all 5,832 entries for a first non-zero.
        if (!snapshot.hasFluids()) {
            return;
        }
        for (int y = 1; y <= WorldSectionSnapshot.INNER; y++) {
            for (int z = 1; z <= WorldSectionSnapshot.INNER; z++) {
                for (int x = 1; x <= WorldSectionSnapshot.INNER; x++) {
                    int i = WorldSectionSnapshot.index(x, y, z);
                    int fluid = snapshot.fluidAt(i);
                    if (fluid != 0 && data.liquidMaterialGroup(snapshot.stateAt(i)) == 0) {
                        emitLiquidBlock(snapshot, data, out, x, y, z, i, fluid, snapshot.fluidTintAt(i));
                    }
                }
            }
        }
    }

    private static void setCorner(float[] p, int corner, float x, float y, float z) {
        p[corner * 3] = x;
        p[corner * 3 + 1] = y;
        p[corner * 3 + 2] = z;
    }
}
