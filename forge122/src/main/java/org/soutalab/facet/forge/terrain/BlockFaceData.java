package org.soutalab.facet.forge.terrain;

/**
 * Everything the zero-based mesher needs to know about a block state, as flat per-state queries
 * over a state table whose index 0 is air. The mesher reads only this interface, never the game:
 * the Forge binding ({@code ForgeBlockFaceData}) builds the table from the game's block-state
 * registry and baked models, and unit tests build small tables by hand.
 * <p>
 * Two geometry shapes exist. A <b>full-cube</b> state emits its six axis faces through the
 * SWAR/greedy path into {@code PackedAxisQuad}s - except a face whose baked UVs are a partial
 * rectangle or rotated/flipped, which escapes into the general pool per face
 * ({@link #faceEscapesToGeneral}). Any other state emits <b>general quads</b>
 * (its baked model's quads, in block-local coordinates) into {@code GeneralQuad}s; the mesher
 * translates them into section space and bakes light and tint.
 */
public interface BlockFaceData {

    /** The state table index of air. Every table has air at 0. */
    int AIR = 0;

    boolean isAir(int state);

    /** Whether the state is a full 1&times;1&times;1 cube (the axis-face path). */
    boolean isFullCube(int state);

    /**
     * Whether this state's face on side {@code dir} fully hides the neighbouring block's
     * opposite face. A full opaque cube occludes every side; a state whose face shape is not
     * solid occludes nothing.
     */
    boolean occludes(int state, int dir);

    /**
     * Whether faces between two cells of this same state are culled even though the state does
     * not occlude (glass, water and the like merging with themselves).
     */
    boolean cullsSameState(int state);

    /**
     * The same-block cull group of this state: 0 when the state's faces thin only against
     * the identical state (the {@link #cullsSameState} rule), otherwise an id shared by
     * exactly the states of one block whose internal faces vanilla culls across states.
     * Vanilla {@code BlockBreakable.shouldSideBeRendered} drops the face against the same
     * block whatever the state - except the glass family ({@code Blocks.GLASS} and
     * {@code Blocks.STAINED_GLASS} themselves), which keeps the face when the state
     * differs, so glass-family states carry 0 here and thin only identically. Liquids
     * carry 0 too: their thinning is the material-group rule
     * ({@link #liquidMaterialGroup}), not this one. Two cells of a
     * {@link #cullsSameState} state cull their shared face when their states are
     * identical or their non-zero groups here are equal.
     */
    int sameBlockCullGroup(int state);

    /**
     * The liquid material group of this state: 0 when the state is not a liquid, otherwise an
     * id shared by exactly the states whose liquid material is the same material (1 = water,
     * 2 = lava, 3 and above = other materials, one id per material). A face between two cells
     * of the same group never renders - vanilla {@code BlockLiquid.shouldSideBeRendered}
     * compares materials, not states, so still and flowing variants of one liquid (and
     * different levels of it) thin each other. Distinct from {@link #cullsSameState}, which
     * compares state identity and also covers non-liquid breakables.
     */
    int liquidMaterialGroup(int state);

    /** The layer bucket this state's faces belong to ({@link TerrainLayer} ordinal). */
    int layer(int state);

    default TerrainCtm terrainCtm() { return null; }

    /**
     * Whether this state shows a CTM mod pillar texture Facet draws itself, so the
     * scanner records its same-state connection mask into the snapshot (#2006).
     */
    default boolean isPillarState(int state) { return false; }

    /** The bindless texture-table index of this state's face on side {@code dir}. */
    int faceTexture(int state, int dir);

    /**
     * The face texture's atlas cell origin, packed as {@link org.soutalab.facet.core.geometry.PackedAxisQuad#packCell} - the
     * {@code PackedAxisQuad} cell fields. Non-atlas textures return 0.
     */
    int faceCell(int state, int dir);

    /**
     * The atlas rectangle of the sprite at bindless texture index {@code textureIndex}:
     * writes {@code {minU, minV, sizeU, sizeV}} into {@code out} (at least 4 long) - the
     * same rectangle the terrain vertex stage composes atlas UVs from. The mesher needs
     * it to compute each quad's {@code mc_midTexCoord} (the centre of the original quad's
     * UVs, Q8 ruling) at production time. An index outside the table resolves the way the
     * vertex stage's own fallback does (index 0); a table with no sprite there yields the
     * zero rectangle.
     */
    void spriteRect(int textureIndex, float[] out);

    /** The baked tint index for this face, or -1 when it is untinted. */
    int faceTintIndex(int state, int dir);

    /**
     * The baked vertex-colour alpha byte (0..255) of this face's representative baked quad -
     * the alpha FaceBakery (255) or a mod baker wrote into the quad's vertex colour, carried
     * into the axis record so a shaderpack sees the terrain vertex colour's real alpha
     * (WATER-02). Tables that do not capture it answer 255 (opaque), which is what vanilla's
     * own canonical faces carry.
     */
    default int faceAlpha(int state, int dir) {
        return 255;
    }

    /**
     * Baked canonical overlay texture index for two-quad full-cube faces (e.g. vanilla grass
     * side = opaque dirt base + tinted grass overlay), or {@code -1} when the face has no baked
     * axis overlay.
     */
    default int faceOverlayTexture(int state, int dir) {
        return -1;
    }

    /** Packed atlas cell of {@link #faceOverlayTexture}, or 0 when absent. */
    default int faceOverlayCell(int state, int dir) {
        return 0;
    }

    /** Baked tint index of {@link #faceOverlayTexture}, or {@code -1} when untinted. */
    default int faceOverlayTintIndex(int state, int dir) {
        return -1;
    }

    /** Baked vertex-colour alpha byte (0..255) of {@link #faceOverlayTexture}. */
    default int faceOverlayAlpha(int state, int dir) {
        return 255;
    }

    /**
     * The {@link org.soutalab.facet.core.geometry.FaceVariants} class of this face: which list of
     * position-picked orientations its sprite follows, or 0 when the face always looks the same.
     */
    default int faceVariantClass(int state, int dir) {
        return 0;
    }

    /**
     * The looks this axis face picks from by position when no variant class describes them (other
     * sprites, uneven weights), or null when it has only one. The array is shared: do not write.
     */
    default FaceLook[] faceLooks(int state, int dir) {
        return null;
    }

    /**
     * One look of an axis face.
     *
     * @param texture     as {@link #faceTexture}
     * @param cell        as {@link #faceCell}
     * @param orientation the {@link org.soutalab.facet.core.geometry.FaceVariants} orientation
     */
    record FaceLook(int texture, int cell, int orientation) {
    }

    /**
     * Whether this full-cube state's face on side {@code dir} escapes the axis path into the
     * general pool: the face's baked quads carry partial-rectangle or rotated/flipped UVs (or
     * the face has more than one quad), which the packed axis form cannot express. The mesher
     * suppresses the axis face for such a (state, dir) and the face's quads are read through
     * {@link #generalQuadCount} / {@link #readGeneralQuad} instead (Neon UV ruling
     * NEON-UV-RULING-2026-11-28 section 5.3). Always false for non-full-cube states.
     */
    boolean faceEscapesToGeneral(int state, int dir);

    /** Whether the state is leaves (the leaf-culling predicates apply). */
    boolean isLeaves(int state);

    default boolean isSpriteOpaque(int textureIndex) {
        return false;
    }

    /**
     * Whether the state is a liquid (its material is liquid). Vanilla tints fluid surfaces
     * through the block colour handlers unconditionally - the fluid renderer applies them
     * by block, never by model tint index - so the scanner resolves a tint for liquid
     * states regardless of their model quads, and the mesher passes that tint to every
     * general quad of a liquid state.
     */
    boolean isLiquid(int state);

    /**
     * Resting surface height in {@code (0, 1]} for fluid blocks whose surface geometry is
     * synthesised dynamically by the mesher (vanilla {@code BlockLiquid} and Forge
     * {@code BlockFluidBase}), or {@code 0.0f} when the state uses its baked-model quads.
     * For vanilla liquids this is {@code 1 - BlockLiquid.getLiquidHeightPercent(level)}:
     * {@code 8/9} for source/falling levels and {@code (8 - level) / 9} for flowing levels
     * {@code 1..7}.
     */
    default float fluidHeight(int state) {
        return 0.0f;
    }

    /**
     * Whether a dynamic-surface fluid state is a full-level (source or falling) cell that
     * carries the 10&times; corner-height weight in vanilla {@code BlockFluidRenderer.getFluidHeight}.
     */
    default boolean isFluidFullLevel(int state) {
        return false;
    }

    /**
     * Whether the state's material is solid ({@code Material.isSolid()}): used by the fluid
     * corner-height average, where non-solid non-matching neighbours pull the fluid surface
     * corner downward while solid-material neighbours do not.
     */
    default boolean isSolidMaterial(int state) {
        return isFullCube(state);
    }

    /**
     * The colour ({@code 0xRRGGBB}) baked into a liquid's own model, which the block colour handlers know nothing
     * of: Forge's fluid model writes {@code Fluid.getColor} there, and a mod that draws its liquids from one grey
     * texture has no other place for it. White for vanilla's liquids.
     */
    default int fluidColor(int state) {
        return 0xFFFFFF;
    }

    /**
     * The baked vertex-colour alpha byte (0..255) for a dynamic-surface fluid state: 255 for
     * vanilla liquids, or the fluid colour's alpha captured from Forge's {@code BakedFluid}.
     */
    default int fluidAlpha(int state) {
        return 255;
    }

    /** Whether this state's face on side {@code dir} counts as solid for the leaf predicates. */
    boolean isSideSolid(int state, int dir);

    /**
     * Whether greedy merging must be disabled for this state while a shader pack is in use
     * (wind-swayed foliage and fluids, whose vertices the pack animates per original quad).
     * Pack OFF, the state meshes greedily like everything else.
     */
    boolean noGreedyWhenPack(int state);

    /** The {@code mc_Entity} id the pack auxiliary column carries for this state. */
    short mcEntityId(int state);

    /**
     * The state's own light emission (0..15), vanilla's {@code IBlockState.getLightValue()}:
     * every light sample the smooth-lighting corner computation takes is floored at the face
     * block's emission, exactly as {@code World.getCombinedLight(pos, lightValue)} does.
     */
    int lightValue(int state);

    /**
     * Vanilla's {@code IBlockState.getAmbientOcclusionLightValue()}: 0.2 for a normal cube,
     * 1.0 for everything else (air included), unless a block overrides it. The per-corner AO
     * multiplier of the smooth-lighting model averages this value over the corner's sample
     * cells.
     */
    float aoLightValue(int state);

    /**
     * The active shader pack's {@code ambientOcclusionLevel} directive in {@code [0, 1]}
     * ({@code 1.0f} when no pack is active or the directive is unset). Scales smooth corner
     * ambient occlusion strength toward unoccluded {@code 1.0f}:
     * {@code effectiveAo = 1.0f - level * (1.0f - ao)}.
     */
    default float ambientOcclusionLevel() {
        return 1.0f;
    }

    /**
     * Whether the state's baked model opts into ambient occlusion - vanilla's
     * {@code IBakedModel.isAmbientOcclusion(state)}, the {@code "ambientocclusion"} flag of
     * the model JSON. Vanilla's {@code BlockModelRenderer} sends a model that answers
     * {@code false} (the door and trapdoor templates, cactus, cauldron, hopper, and kin)
     * through the flat lighter instead: each facing quad takes its face cell's light
     * ({@code getPackedLightmapCoords} at {@code pos.offset(face)}) with no corner AO
     * multiplier at all. A mesher that lays its smooth corner AO over such a model
     * darkens it wherever opaque neighbours (aoLightValue 0.2) enter the corner samples -
     * a door in a doorway most visibly. Tables that do not record the flag answer
     * {@code true}, the model default.
     */
    default boolean modelAmbientOcclusion(int state) {
        return true;
    }

    /**
     * Vanilla's {@code IBlockState.isTranslucent()}: the smooth-lighting diagonal sample of a
     * corner quadrant is taken only when at least one of the two cells just beyond the
     * quadrant's edge cells (one more step along the face direction) is translucent.
     */
    boolean isTranslucent(int state);

    /**
     * The number of general (baked-model) quads this state emits; 0 for air and for full cubes
     * whose faces all stay on the axis path (escaped faces contribute their quads here). With
     * {@link #generalVariants} this counts the quads of every variant.
     */
    int generalQuadCount(int state);

    /**
     * The quad ranges this state's general geometry picks from by position, as pairs of first quad
     * and quad count, or null when every quad belongs to the one look. The array is shared: do not
     * write.
     */
    default int[] generalVariants(int state) {
        return null;
    }

    /**
     * Reads general quad {@code quadIndex} of {@code state} into {@code out} (reused across
     * calls). Positions are block-local (0..1 space, may exceed it for overhanging models).
     */
    void readGeneralQuad(int state, int quadIndex, ModelQuadView out);

    /**
     * Whether general quad {@code quadIndex} of {@code state} is a signed duplicate of an
     * earlier quad of the same state - the same four corners (unordered), the same packed
     * normal, sprite index and tint (see {@link SpecialFaceCullRules#markDuplicateQuads}).
     * Such a quad re-submits identical geometry into the same cell, so the mesher drops it;
     * tables that do not compute the mask answer {@code false} and keep every quad.
     */
    default boolean generalQuadDuplicate(int state, int quadIndex) {
        return false;
    }

    /**
     * Whether this state's baked model can depend on the extended state - the block's
     * state container declares unlisted properties, whose values (a tile entity's
     * contents, above all) only exist per cell in a world. Such a state's quads are
     * not a function of the state alone, so the per-state pool holds none for it:
     * the scanner captures each cell's quads from {@code Block.getExtendedState}
     * into the snapshot, and the mesher emits the captured records through the same
     * general path as pooled quads (R-143: the IE conveyor belt, whose model reads
     * the belt entity out of the extended state and bakes the missing sprite when
     * called with the plain registry state the pool build uses).
     */
    default boolean isDynamicModel(int state) {
        return false;
    }

    /**
     * Whether vanilla draws this state's model shifted by position ({@code Block.getOffset}): tall
     * grass, flowers and the like. Only then does the mesher ask {@link #positionOffset}.
     */
    default boolean hasPositionOffset(int state) {
        return false;
    }

    /**
     * Writes the shift of this state's model at a world position into {@code out} (x, y, z in
     * blocks). Called from the mesher's threads.
     */
    default void positionOffset(int state, int worldX, int worldY, int worldZ, float[] out) {
        out[0] = 0.0f;
        out[1] = 0.0f;
        out[2] = 0.0f;
    }

    /** Bit layout for {@link #cellBoardFlags(int)} used by {@link SectionMesher} board construction. */
    int BOARD_OCCL_MASK = 0x3F;           // bits 0..5: occludes(dir 0..5)
    int BOARD_FULL_CUBE = 1 << 6;         // bit 6: isFullCube
    int BOARD_LAYER_SHIFT = 7;            // bits 7..8: layer (0..3)
    int BOARD_LAYER_MASK = 0x3;
    int BOARD_LEAVES = 1 << 9;            // bit 9: isLeaves
    int BOARD_CULLS_SAME = 1 << 10;       // bit 10: cullsSameState
    int BOARD_NO_GREEDY = 1 << 11;        // bit 11: noGreedyWhenPack
    int BOARD_HAS_GENERAL = 1 << 12;      // bit 12: generalQuadCount > 0 || fluidHeight > 0 || isDynamicModel
    int BOARD_IS_AIR = 1 << 13;           // bit 13: isAir

    /**
     * Packed bitmask of all per-cell attributes read by {@link SectionMesher#buildBoards},
     * replacing 12+ virtual interface calls per non-air cell with one table lookup.
     */
    default int cellBoardFlags(int state) {
        if (state == AIR || isAir(state)) {
            return BOARD_IS_AIR;
        }
        int flags = 0;
        for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
            if (occludes(state, dir)) {
                flags |= 1 << dir;
            }
        }
        if (isFullCube(state)) {
            flags |= BOARD_FULL_CUBE | ((layer(state) & BOARD_LAYER_MASK) << BOARD_LAYER_SHIFT);
        }
        if (isLeaves(state)) {
            flags |= BOARD_LEAVES;
        }
        if (cullsSameState(state)) {
            flags |= BOARD_CULLS_SAME;
        }
        if (noGreedyWhenPack(state)) {
            flags |= BOARD_NO_GREEDY;
        }
        if (generalQuadCount(state) > 0 || fluidHeight(state) > 0.0f || isDynamicModel(state)) {
            flags |= BOARD_HAS_GENERAL;
        }
        return flags;
    }

    /** A reusable view of one baked-model quad, in block-local coordinates. */
    final class ModelQuadView {
        /** 12 floats: corner 0..3, each (x, y, z), block-local. */
        public final float[] positions = new float[12];
        /** {@code GeneralQuad.packNormal} form of the quad's face normal. */
        public int normalPacked;
        /** The bindless texture-table index of the quad's sprite. */
        public int textureIndex;
        /** The baked tint index, or -1 when the quad is untinted. */
        public int tintIndex = -1;
        /** Whether greedy-style merging is off for this quad under a pack (sway). */
        public boolean noGreedyWhenPack;
        /** 4 packed Q1.15 sprite-local UV words, one per corner ({@code GeneralQuad.packUv}). */
        public final int[] uvPacked = new int[4];
        /**
         * The directional shade byte (0..255) FaceBakery baked into the quad's vertex
         * colour - white (255) for {@code shade: false} model elements such as vanilla's
         * cross plants, the per-facing grey for shaded faces. Defaults to 255 (no shade)
         * for tables that do not capture it; the mesher writes it into the general
         * record's shade word verbatim (GRASS-SHADE-ORIGIN-CHECK-2026-11-29 section 6).
         */
        public int shade = 255;
        /**
         * The baked vertex-colour alpha byte (0..255) of the same baked vertex colour
         * {@link #shade} came from - 255 for FaceBakery output, the fluid colour's alpha for
         * Forge's BakedFluid, any value for a mod baker. Defaults to 255 (opaque) for tables
         * that do not capture it; the mesher writes it into the general record's shade word
         * alongside the shade (WATER-02).
         */
        public int alpha = 255;
        /**
         * The {@link TerrainDirs} index of the facing this quad was baked for, or -1 when
         * the quad carries no culling facing (unculled model geometry). The mesher drops
         * the quad when the neighbouring cell in this direction occludes the opposite
         * side (D11-a candidate A-2: a full cube's escaped faces and a non-cube model's
         * per-facing quads otherwise emit all six sides of every buried cell).
         */
        public int cullFace = -1;
        /**
         * The {@link TerrainDirs} index of the cell this quad's light and corner
         * fields are sampled around when it carries no culling facing, or -1
         * when it takes its own cell's flat form. Recorded at bake time from
         * the quad's declared face ({@code BakedQuad.getFace()}) and vanilla's
         * shape bit0 ({@code BlockModelRenderer.AmbientOcclusionFace}: the
         * centre cell offsets to the declared-face neighbour exactly when the
         * quad is planar on its facing axis and either flush with the cell
         * boundary the facing points at or the state is a full cube). A quad
         * WITH a culling facing ignores this field: its layer follows the
         * cull facing (synthesis ruling 2026-11-29 section 4-3). A quad with
         * no declared face (the cross/plant form) records -1 and keeps the
         * flat own-cell form (section 4-1). The IE conveyor belt's top quad
         * is the standing example of the offset form: a null-list quad with
         * declared face UP, planar at y=0.13 in a full-cube state, which
         * vanilla lights from the cell above (FIX-AO-BELT-LAYER-STATIC-2026-12-03).
         */
        public int layerFace = -1;
        /**
         * The light the model baked into the quad's lightmap element (UV index 1), as the
         * {@link #packBakedLight} pair, 0 when it carries none. Forge's light pipeline keeps,
         * per vertex and per channel, the brighter of this and the world light
         * ({@code VertexLighterFlat.processQuad}); CTM bakes its emissive texture layers this
         * way ({@code Quad.setLight}), the same value at every corner.
         */
        public int bakedLight;
    }

    /**
     * Packs a baked block/sky light pair as {@code block | sky << 4}, each
     * level clamped to vanilla's 0..15 scale: the CTM seat feeds raw mod
     * ints in, and masking wrapped 16 to dark and -1 to full bright.
     */
    static int packBakedLight(int block, int sky) {
        return Math.max(0, Math.min(15, block))
                | (Math.max(0, Math.min(15, sky)) << 4);
    }

    /** The block-light level of a {@link #packBakedLight} pair. */
    static int bakedBlockLight(int packed) {
        return packed & 0xF;
    }

    /** The sky-light level of a {@link #packBakedLight} pair. */
    static int bakedSkyLight(int packed) {
        return (packed >>> 4) & 0xF;
    }
}
