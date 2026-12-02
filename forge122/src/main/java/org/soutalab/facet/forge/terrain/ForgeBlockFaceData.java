package org.soutalab.facet.forge.terrain;

import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.bytes.ByteList;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.floats.FloatList;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import net.minecraft.block.Block;
import net.minecraft.block.BlockBreakable;
import net.minecraft.block.BlockLeaves;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.color.BlockColors;
import net.minecraft.client.renderer.color.IBlockColor;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.client.renderer.vertex.VertexFormatElement;
import net.minecraft.util.BlockRenderLayer;
import net.minecraft.util.EnumBlockRenderType;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraftforge.registries.IRegistryDelegate;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.forge.mixin.terrain.BlockColorsAccessor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The {@link BlockFaceData} table built from the game's own registries: one row per block state
 * (index = the dense per-state id of {@link #denseStates()}, air at 0), computed once from block
 * properties and baked models. The id space is deliberately not {@code Block.BLOCK_STATE_IDS}:
 * that space is {@code (block id << 4) | meta}, so states that differ only in properties the
 * metadata does not carry - a pane's four connections, a stair's shape, grass's snowy flag -
 * collide onto one id and one row, and every colliding state but one loses its geometry
 * (R-184). Here every valid state owns its row; the scanner resolves the neighbour-dependent
 * states (see {@link #resolvesActualState(Block)}) to their actual state before looking the
 * row up, which is what makes the extra rows reachable.
 * <p>
 * Every per-state query that needs a world runs against a stub access that answers
 * air everywhere - the answers used here (face shape, side solidity, bounding box) are
 * state-derived for the blocks that have them, and any state whose block throws against the
 * stub falls back to the conservative row (occludes nothing, general geometry only).
 * <p>
 * Client-side: the table reads baked models and sprites, so it is built on the client after
 * model bake, lazily at first use.
 */
public final class ForgeBlockFaceData implements BlockFaceData {

    /** A minimal access that answers air / no tile entity / full light everywhere. */
    private static final IBlockAccess STUB_ACCESS = new IBlockAccess() {
        @Override
        public net.minecraft.tileentity.TileEntity getTileEntity(BlockPos pos) {
            return null;
        }

        @Override
        public int getCombinedLight(BlockPos pos, int lightValue) {
            return (15 << 20) | (15 << 4);
        }

        @Override
        public boolean isSideSolid(BlockPos pos, EnumFacing side, boolean _default) {
            return _default;
        }

        @Override
        public IBlockState getBlockState(BlockPos pos) {
            return net.minecraft.init.Blocks.AIR.getDefaultState();
        }

        @Override
        public boolean isAirBlock(BlockPos pos) {
            return true;
        }

        @Override
        public net.minecraft.world.biome.Biome getBiome(BlockPos pos) {
            return net.minecraft.init.Biomes.PLAINS;
        }

        @Override
        public int getStrongPower(BlockPos pos, EnumFacing direction) {
            return 0;
        }

        @Override
        public net.minecraft.world.WorldType getWorldType() {
            return net.minecraft.world.WorldType.DEFAULT;
        }
    };

    private final AtlasSpriteIndex sprites;
    private final List<IBlockState> states;
    private final Map<IBlockState, Integer> stateIds;
    private final boolean[] resolvesActual;
    private final int stateCount;
    private final boolean[] air;
    private final boolean[] fullCube;
    private final boolean[] occludes;      // [state * 6 + dir]
    private final boolean[] sideSolid;     // [state * 6 + dir]
    private final boolean[] cullsSame;
    private final int[] sameBlockGroup;    // per state: 0 = thins only identically, else per-block cull group
    private final byte[] liquidGroup;      // per state: 0 = not a liquid, else material group
    private final byte[] layer;
    private final boolean[] leaves;
    private final boolean[] liquid;
    private final boolean[] noGreedy;
    private final short[] mcEntity;
    private final float[] aoValue;
    private final boolean[] translucent;
    private final byte[] lightEmission;
    private final int[] faceTexture;       // [state * 6 + dir]
    private final int[] faceCell;          // [state * 6 + dir]
    private final int[] faceTintIndices;      // [state * 6 + dir]
    private final byte[] faceAlpha;        // [state * 6 + dir] baked vertex-colour alpha of the axis face
    private final boolean[] faceGeneral;   // [state * 6 + dir] face escapes the axis path
    private final int[][] tintIndices;      // per state, precomputed at build (D11-b P1-2)
    private final boolean[] neighborBrightness; // per state, precomputed at build (D11-b P1-2)
    private final boolean[] columnTintCacheable; // per state, precomputed at build (R-112, ruling Q11)
    private static final AtomicLong BLOCK_COLOR_REGISTRATIONS = new AtomicLong();
    private long blockColorRegistration;
    private int blockColorMapSize; // handler-map size the array above was computed against; -1 = map unread
    private final int[] generalOffset;     // per state, into the quad pool
    private final int[] generalCount;
    private final float[] quadPositions;   // pool: 12 floats per quad
    private final int[] quadMeta;          // pool: texture, normalPacked, tintIndex, shade|(alpha<<8) per quad
    private final int[] quadUvs;           // pool: 4 packed Q1.15 UV words per quad
    private final byte[] quadCullFaces;    // pool: cull facing per quad (TerrainDirs index, -1 = none)

    private ForgeBlockFaceData(AtlasSpriteIndex sprites, Tables tables) {
        this.sprites = sprites;
        this.states = tables.statesList;
        this.stateIds = tables.stateIds;
        this.resolvesActual = tables.resolvesActual;
        this.stateCount = tables.size;
        this.air = tables.air;
        this.fullCube = tables.fullCube;
        this.occludes = tables.occludes;
        this.sideSolid = tables.sideSolid;
        this.cullsSame = tables.cullsSame;
        this.sameBlockGroup = tables.sameBlockGroup;
        this.liquidGroup = tables.liquidGroup;
        this.layer = tables.layer;
        this.leaves = tables.leaves;
        this.liquid = tables.liquid;
        this.noGreedy = tables.noGreedy;
        this.mcEntity = tables.mcEntity;
        this.aoValue = tables.aoValue;
        this.translucent = tables.translucent;
        this.lightEmission = tables.lightEmission;
        this.faceTexture = tables.faceTexture;
        this.faceCell = tables.faceCell;
        this.faceTintIndices = tables.faceTintIndices;
        this.faceAlpha = tables.faceAlpha;
        this.faceGeneral = tables.faceGeneral;
        this.tintIndices = tables.tintIndices;
        this.neighborBrightness = tables.neighborBrightness;
        this.columnTintCacheable = tables.columnTintCacheable;
        this.blockColorMapSize = tables.blockColorMapSize;
        this.blockColorRegistration = tables.blockColorRegistration;
        this.generalOffset = tables.generalOffset;
        this.generalCount = tables.generalCount;
        this.quadPositions = tables.quadPositions;
        this.quadMeta = tables.quadMeta;
        this.quadUvs = tables.quadUvs;
        this.quadCullFaces = tables.quadCullFaces;
    }

    /**
     * Every registered block state in dense id order: air's default state at 0, then every
     * block's valid states in registry order, each exactly once, no gaps. Package-private
     * so the contract test pins the enumeration itself.
     */
    static List<IBlockState> denseStates() {
        List<IBlockState> states = new ArrayList<>();
        IdentityHashMap<IBlockState, Boolean> seen = new IdentityHashMap<>();
        IBlockState air = net.minecraft.init.Blocks.AIR.getDefaultState();
        states.add(air);
        seen.put(air, Boolean.TRUE);
        for (Block block : Block.REGISTRY) {
            for (IBlockState state : block.getBlockState().getValidStates()) {
                if (seen.put(state, Boolean.TRUE) == null) {
                    states.add(state);
                }
            }
        }
        return states;
    }

    /** The dense id of each state of {@link #denseStates()}, by identity. */
    static Map<IBlockState, Integer> denseStateIds(List<IBlockState> states) {
        Map<IBlockState, Integer> ids = new IdentityHashMap<>();
        for (int id = 0; id < states.size(); id++) {
            ids.put(states.get(id), id);
        }
        return ids;
    }

    /**
     * Whether this block's stored state is only a metadata projection of the state that
     * must be meshed - i.e. the block overrides {@code Block.getActualState} to fold
     * neighbour- or position-dependent properties into the state (pane and fence
     * connections, stair shape, wire connections, snowy grass, vine sides, ...). The
     * test is the override itself, found by reflection once per block at table build:
     * the declaring class of the most specific {@code getActualState} differs from
     * {@code Block}'s own. Both names are tried - the MCP name in development, the SRG
     * name ({@code func_176221_a}) in the obfuscated runtime - because a name lookup is
     * the one part of reflection the reobfuscation renames. A block whose hierarchy
     * cannot be inspected answers false: it keeps the stored-state behaviour rather
     * than failing the build.
     */
    static boolean resolvesActualState(Block block) {
        for (String name : new String[]{"getActualState", "func_176221_a"}) {
            try {
                java.lang.reflect.Method method = block.getClass().getMethod(name,
                        IBlockState.class, IBlockAccess.class, BlockPos.class);
                return method.getDeclaringClass() != Block.class;
            } catch (NoSuchMethodException ignored) {
                // The other name may still resolve.
            } catch (Throwable ignored) {
                return false;
            }
        }
        return false;
    }

    /**
     * The dense table id of a registered block state, or -1 when the state is not one
     * of the table's rows - a state assembled outside the registry's valid-state lists
     * (a mod's actual state carrying unlisted properties, say). Callers degrade to the
     * stored state's row for those, never to air.
     */
    public int idOfState(IBlockState state) {
        Integer id = stateIds.get(state);
        return id == null ? -1 : id;
    }

    /**
     * Whether cells of this state must pass through {@code getActualState} at scan time
     * (see {@link #resolvesActualState(Block)}). Only those states pay the per-cell
     * resolution; every other state's stored form is already its mesh form.
     */
    boolean stateResolvesActualState(int state) {
        return state >= 0 && state < stateCount && resolvesActual[state];
    }

    /** Builds the table from the live registries and the client's baked models. */
    public static ForgeBlockFaceData build(AtlasSpriteIndex sprites) {
        return build(sprites, null);
    }

    /**
     * As {@link #build(AtlasSpriteIndex)}, packing the mc_Entity column through the
     * active pack's block rendering settings (diagnosis T1-2f): a state whose block the
     * pack renames resolves to the pack's id space instead of the raw registry id.
     * With no settings (no active pack) the column keeps the raw registry id.
     */
    public static ForgeBlockFaceData build(AtlasSpriteIndex sprites,
            @org.jetbrains.annotations.Nullable
            org.soutalab.facet.shader.block_rendering.BlockRenderingSettings packSettings) {
        Tables tables = new Tables();
        List<IBlockState> states = denseStates();
        tables.size = states.size();
        tables.allocate();
        tables.statesList = states;
        tables.stateIds = denseStateIds(states);
        // The per-state dynamic flag (R-184): one reflection probe per block, shared by
        // its states - the scanner's cell loop reads only this flat array.
        Map<Block, Boolean> dynamicByBlock = new IdentityHashMap<>();
        for (int id = 0; id < tables.size; id++) {
            Block block = states.get(id).getBlock();
            Boolean dynamic = dynamicByBlock.get(block);
            if (dynamic == null) {
                dynamic = resolvesActualState(block);
                dynamicByBlock.put(block, dynamic);
            }
            tables.resolvesActual[id] = dynamic;
        }
        // The pool accumulators are primitive buffers, not boxed lists (R-354): the
        // values are only ever appended in quad order and read back by index, and in
        // a large modpack the boxed form's build-time peak - one Float/Integer object
        // per value on top of the reference array - measured about 1.4G against the
        // finished tables' about 0.21G and OOM-killed the first terrain setup
        // (HPROF-RETENTION-ANALYSIS-2026-12-02). The primitive form holds the same
        // values in the same order at 4 B (1 B for cullFaces) per value.
        FloatArrayList positions = new FloatArrayList();
        IntArrayList meta = new IntArrayList();
        IntArrayList uvs = new IntArrayList();
        FloatArrayList atlasUvs = new FloatArrayList();
        IntArrayList needsCorrection = new IntArrayList();
        ByteArrayList cullFaces = new ByteArrayList();
        // The escape census counts inside fillRow, so its reset precedes the loop
        // (the rescue census below counts after the loop and resets there instead).
        // The shade capture census counts inside appendQuad, on the same side.
        resetAxisCellEscapeCensus();
        resetShadeCaptureCensus();
        for (int id = 0; id < tables.size; id++) {
            IBlockState state = states.get(id);
            if (state == null) {
                tables.air[id] = true;
                continue;
            }
            fillRow(tables, sprites, id, state, positions, meta, uvs, atlasUvs, needsCorrection, cullFaces,
                    packSettings);
        }
        resetRescueCensus();
        correctMisdeclaredSprites(sprites, meta, uvs, atlasUvs, needsCorrection);
        printRescueCensus();
        printAxisCellEscapeCensus();
        printShadeCaptureCensus();
        tables.quadPositions = positions.toFloatArray();
        tables.quadMeta = meta.toIntArray();
        tables.quadUvs = uvs.toIntArray();
        tables.quadCullFaces = cullFaces.toByteArray();
        // Resolve only the distinct model tint indices used by this state; the
        // section scanner reads the finished rows without walking model quads.
        IntArrayList indices = new IntArrayList();
        for (int id = 0; id < tables.size; id++) {
            IBlockState state = states.get(id);
            if (state == null) {
                continue;
            }
            tables.neighborBrightness[id] = state.useNeighborBrightness();
            indices.clear();
            if (tables.fullCube[id]) {
                for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
                    addTintIndex(indices, tables.faceTintIndices[id * 6 + dir]);
                }
            }
            for (int q = 0; q < tables.generalCount[id]; q++) {
                addTintIndex(indices, tables.quadMeta[(tables.generalOffset[id] + q) * 4 + 2]);
            }
            if (!indices.isEmpty()) {
                tables.tintIndices[id] = indices.toIntArray();
            }
        }
        printOccludesCensus(tables);
        // R-112 (Neon ruling Q11): in the same precompute pass, classify each state by
        // whether its tint may be shared down a column. The classification reads the
        // live handler registry once here; the scanner's cell loop then branches on
        // this flat array alone (an O(1) read, no map lookup, no class test).
        tables.blockColorRegistration = BLOCK_COLOR_REGISTRATIONS.get();
        Map<IRegistryDelegate<Block>, IBlockColor> handlers = liveBlockColorMap();
        tables.columnTintCacheable = computeColumnTintCacheable(states, handlers);
        tables.blockColorMapSize = handlers == null ? -1 : handlers.size();
        return new ForgeBlockFaceData(sprites, tables);
    }

    private static void addTintIndex(IntArrayList indices, int tintIndex) {
        if (tintIndex != -1 && !indices.contains(tintIndex)) {
            indices.add(tintIndex);
        }
    }

    /**
     * Regression evidence for the occlusion table, printed once per build: the occludes
     * bits of a fixed probe set read from the finished table, so a leg log shows the real
     * rows - leaves, glass, ice and water hide nothing in any direction, stone hides in
     * all six, and a bottom stone slab hides only on DOWN: the row that proves the table
     * follows the doesSideBlockRendering overrides and not the opaque-cube seed alone.
     * Bits are in TerrainDirs order (DOWN, UP, NORTH, SOUTH, WEST, EAST). The
     * unit tests cannot reach this table (it is built from the live registry and the
     * baked models), so this print is where the real rows are pinned; the decision itself
     * is pinned by the unit test on {@link #occludesFrom}.
     */
    private static void printOccludesCensus(Tables tables) {
        Block[] probes = {net.minecraft.init.Blocks.LEAVES, net.minecraft.init.Blocks.GLASS,
                net.minecraft.init.Blocks.ICE, net.minecraft.init.Blocks.WATER,
                net.minecraft.init.Blocks.STONE, net.minecraft.init.Blocks.STONE_SLAB};
        StringBuilder line = new StringBuilder("[Facet] FACET_OCCLUDES_CENSUS");
        for (Block probe : probes) {
            Integer boxed = tables.stateIds.get(probe.getDefaultState());
            int id = boxed == null ? -1 : boxed;
            line.append(' ').append(Block.REGISTRY.getNameForObject(probe).getPath()).append('=');
            if (id < 0 || id >= tables.size) {
                line.append("absent");
                continue;
            }
            for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
                line.append(tables.occludes[id * 6 + dir] ? '1' : '0');
            }
        }
        System.out.println(line.toString());
    }

    /**
     * The R-112 line (Neon ruling Q11-1), as a pure decision over one block's colour
     * handler: a state's tint may be resolved once per column and shared by the
     * column's other cells only when the handler cannot depend on the cell's own
     * position. That holds when the block is not the flower pot (vanilla's one
     * handler that reads the tile entity at the cell's position) and the handler is
     * either absent (the model keeps its own colour) or one
     * of {@link BlockColors}' own registrations - its inner, anonymous or lambda
     * classes, identified against {@code BlockColors.class.getName()} computed at
     * runtime so the test holds in obfuscated and deobfuscated environments alike.
     * Everything else - a handler class defined outside {@code BlockColors},
     * including a mod's override registration on a vanilla block (Q11-2) - is
     * custom and resolves per cell.
     */
    static boolean columnTintCacheableFor(boolean flowerPot, IBlockColor handler) {
        if (flowerPot) {
            return false;
        }
        if (handler == null) {
            return true;
        }
        Class<?> handlerClass = handler.getClass();
        return handlerClass.getEnclosingClass() == BlockColors.class
                || handlerClass.getName().startsWith(BlockColors.class.getName() + "$");
    }

    /**
     * The per-state classification of ruling Q11 over a handler registry snapshot.
     * A {@code null} registry (it could not be read at all) classifies nothing as
     * cacheable: a custom handler cannot be told apart from a vanilla one, so every
     * state resolves per cell until the registry can be read.
     */
    static boolean[] computeColumnTintCacheable(List<IBlockState> states,
                                                Map<IRegistryDelegate<Block>, IBlockColor> handlers) {
        boolean[] out = new boolean[states.size()];
        if (handlers == null) {
            return out;
        }
        for (int id = 0; id < states.size(); id++) {
            IBlockState state = states.get(id);
            if (state == null) {
                continue;
            }
            Block block = state.getBlock();
            out[id] = columnTintCacheableFor(block == net.minecraft.init.Blocks.FLOWER_POT,
                    handlers.get(block.delegate));
        }
        return out;
    }

    /**
     * The client's live handler registry, through Facet's own accessor (ruling
     * Q11-3). {@code null} when there is no client yet or the accessor is not
     * applied (unit tests); callers treat an unread registry as "nothing is
     * column-cacheable", never as "everything is".
     */
    private static Map<IRegistryDelegate<Block>, IBlockColor> liveBlockColorMap() {
        try {
            BlockColors colors = Minecraft.getMinecraft().getBlockColors();
            if (colors == null) {
                return null;
            }
            return ((BlockColorsAccessor) (Object) colors).getBlockColorMap();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * The defensive correction of ruling section 5.2-4, run once the whole table exists (so the
     * sprite index knows every sprite any quad referenced): a pooled quad whose declared sprite
     * was missing, degenerate or did not contain its own UV centroid is re-based on the sprite
     * that actually contains the centroid - both its texture index and its sprite-local UVs.
     * A centroid no registered sprite contains gets one atlas-wide second chance
     * ({@link #atlasCandidateAt} plus {@link #verifiedAtlasCandidate}); quads with no
     * containing sprite anywhere keep their provisional (clamped) values.
     */
    private static void correctMisdeclaredSprites(AtlasSpriteIndex sprites, IntList meta,
                                                  IntList uvs, FloatList atlasUvs,
                                                  IntList needsCorrection) {
        correctMisdeclaredSprites(sprites, meta, uvs, atlasUvs, needsCorrection,
                ForgeBlockFaceData::atlasCandidateAt);
    }

    /**
     * As {@link #correctMisdeclaredSprites(AtlasSpriteIndex, IntList, IntList, FloatList,
     * IntList)}, with
     * the atlas-wide candidate source injectable so the contract test can drive the whole
     * branch split without a game. Every branch outcome is counted in the rescue census
     * (see {@link #printRescueCensus}).
     */
    static void correctMisdeclaredSprites(AtlasSpriteIndex sprites, IntList meta,
                                          IntList uvs, FloatList atlasUvs,
                                          IntList needsCorrection,
                                          java.util.function.BiFunction<Float, Float,
                                                  TextureAtlasSprite> atlasCandidateSource) {
        for (int poolIndex : needsCorrection) {
            rescueCensusCandidates++;
            float centroidU = 0.0f;
            float centroidV = 0.0f;
            int finite = 0;
            for (int c = 0; c < 4; c++) {
                float u = atlasUvs.getFloat(poolIndex * 8 + c * 2);
                float v = atlasUvs.getFloat(poolIndex * 8 + c * 2 + 1);
                if (Float.isFinite(u) && Float.isFinite(v)) {
                    centroidU += u;
                    centroidV += v;
                    finite++;
                }
            }
            if (finite == 0) {
                rescueCensusNoFiniteUv++;
                continue;
            }
            centroidU /= finite;
            centroidV /= finite;
            TextureAtlasSprite found = sprites.spriteContaining(centroidU, centroidV);
            if (found == null) {
                TextureAtlasSprite candidate = atlasCandidateSource.apply(centroidU, centroidV);
                if (candidate == null) {
                    rescueCensusFallbackUnavailable++;
                    rescueCensusSample("centroid=(" + centroidU + "," + centroidV
                            + ") candidate=null reason=" + lastAtlasCandidateFailure);
                    continue;
                }
                found = verifiedAtlasCandidate(candidate, centroidU, centroidV);
                if (found == null) {
                    rescueCensusFallbackRejected++;
                    rescueCensusSample("centroid=(" + centroidU + "," + centroidV
                            + ") candidate=" + candidate.getIconName()
                            + " rect=[" + candidate.getMinU() + "," + candidate.getMinV()
                            + " -> " + candidate.getMaxU() + "," + candidate.getMaxV()
                            + "] rejected");
                    continue;
                }
                rescueCensusRescued++;
            } else {
                rescueCensusRegistered++;
            }
            meta.set(poolIndex * 4, sprites.indexFor(found));
            float du = found.getMaxU() - found.getMinU();
            float dv = found.getMaxV() - found.getMinV();
            for (int c = 0; c < 4; c++) {
                float u = atlasUvs.getFloat(poolIndex * 8 + c * 2);
                float v = atlasUvs.getFloat(poolIndex * 8 + c * 2 + 1);
                uvs.set(poolIndex * 4 + c, org.soutalab.facet.core.geometry.GeneralQuad.packUv(
                        (u - found.getMinU()) / du, (v - found.getMinV()) / dv));
            }
        }
    }

    // ------------------------------------------------------------------
    // FACET_AXIS_CELL_ESCAPE_CENSUS: the BH14-1 escape count. Before the
    // fix, a sprite whose cell origin lay beyond the packed form's cell
    // grid was unrepresentable in cellFor's cell field - on the 8-bit form
    // of the day it wrapped silently and the axis path sampled a sprite a
    // full grid away - no counter, no log, nothing to find in a leg. The
    // census makes the escape loud: each build prints how many faces the
    // grid bound turned away from the axis path, with the first few sprite
    // names, so an atlas large enough to reach the bound is visible in the
    // log the first time it happens.
    // ------------------------------------------------------------------

    private static int axisCellEscapeFaces;
    private static final List<String> axisCellEscapeSamples = new ArrayList<>();

    static void resetAxisCellEscapeCensus() {
        axisCellEscapeFaces = 0;
        axisCellEscapeSamples.clear();
    }

    /** The escaped-face count, for the contract test. */
    static int axisCellEscapeCensusSnapshot() {
        return axisCellEscapeFaces;
    }

    private static void printAxisCellEscapeCensus() {
        System.out.println("[Facet] FACET_AXIS_CELL_ESCAPE_CENSUS escapedFaces=" + axisCellEscapeFaces
                + " samples=" + axisCellEscapeSamples);
    }

    // ------------------------------------------------------------------
    // FACET_BELT_RESCUE_CENSUS: the branch census of the correction above.
    // The atlas-wide second chance was verified link by link in isolation
    // (the gate's contract test, the quad tree, the stitch-time build), yet
    // the IE belt acceptance leg (2026-12-01) showed it never firing in a
    // real run - the belt quads kept index 0 exactly as before the fallback
    // existed. Which branch eats the candidates is a runtime fact no static
    // reading settled, so each build prints the split once, with the first
    // few fallback consultations spelled out (centroid, candidate, gate
    // outcome). Samples are capped: the census names the branch, the leg
    // log keeps the evidence.
    // ------------------------------------------------------------------

    private static int rescueCensusCandidates;
    private static int rescueCensusNoFiniteUv;
    private static int rescueCensusRegistered;
    private static int rescueCensusFallbackUnavailable;
    private static int rescueCensusFallbackRejected;
    private static int rescueCensusRescued;
    private static final List<String> rescueCensusSamples = new ArrayList<>();
    /** The most recent fallback consultations, ring of four: late-registry states
     * (the conveyor among them) never reach the head samples in a full build. */
    private static final List<String> rescueCensusTailSamples = new ArrayList<>();
    /** Why the last production candidate lookup returned null; "none" before any lookup. */
    private static String lastAtlasCandidateFailure = "none";

    static void resetRescueCensus() {
        rescueCensusCandidates = 0;
        rescueCensusNoFiniteUv = 0;
        rescueCensusRegistered = 0;
        rescueCensusFallbackUnavailable = 0;
        rescueCensusFallbackRejected = 0;
        rescueCensusRescued = 0;
        rescueCensusSamples.clear();
        rescueCensusTailSamples.clear();
        lastAtlasCandidateFailure = "none";
    }

    /** The census counters in print order, for the contract test. */
    static int[] rescueCensusSnapshot() {
        return new int[]{rescueCensusCandidates, rescueCensusNoFiniteUv, rescueCensusRegistered,
                rescueCensusFallbackUnavailable, rescueCensusFallbackRejected, rescueCensusRescued};
    }

    private static void rescueCensusSample(String sample) {
        if (rescueCensusSamples.size() < 4) {
            rescueCensusSamples.add(sample);
        }
        rescueCensusTailSamples.add(sample);
        if (rescueCensusTailSamples.size() > 4) {
            rescueCensusTailSamples.remove(0);
        }
    }

    private static void printRescueCensus() {
        System.out.println("[Facet] FACET_BELT_RESCUE_CENSUS candidates=" + rescueCensusCandidates
                + " noFiniteUv=" + rescueCensusNoFiniteUv
                + " registered=" + rescueCensusRegistered
                + " fallbackUnavailable=" + rescueCensusFallbackUnavailable
                + " fallbackRejected=" + rescueCensusFallbackRejected
                + " rescued=" + rescueCensusRescued
                + " samples=" + rescueCensusSamples
                + " tailSamples=" + rescueCensusTailSamples);
    }

    /**
     * The texture map's UV-index candidate for the point (the atlas-wide second
     * chance of the correction above, IE belt, 2026-11-30): the sprite index only
     * learns the sprites some quad declared, so a sprite no quad ever references
     * is invisible to {@link AtlasSpriteIndex#spriteContaining} - IE's conveyor
     * belt is that shape (its baked quads carry a null sprite and atlas UVs baked
     * from the belt sprite, which therefore stayed unregistered and the quads
     * kept the unknown index 0). The texture map's own UV index - built over
     * every uploaded sprite at stitch time - names the allocation owner of the
     * point; the candidate is then accepted only through
     * {@link #verifiedAtlasCandidate}. Null when no candidate is available: the
     * quad keeps its provisional values, exactly as before this fallback existed.
     * The reason for a null is kept in {@link #lastAtlasCandidateFailure} for the
     * rescue census: the catch-all that keeps a missing game (unit tests) or an
     * unbuilt index from breaking the build must not also hide which of those it
     * was in a real run.
     */
    private static TextureAtlasSprite atlasCandidateAt(float u, float v) {
        try {
            net.minecraft.client.renderer.texture.TextureMap map =
                    Minecraft.getMinecraft().getTextureMapBlocks();
            if (map == null) {
                lastAtlasCandidateFailure = "map-null";
                return null;
            }
            org.soutalab.facet.impl.extensions.TextureMapExtension extension =
                    (org.soutalab.facet.impl.extensions.TextureMapExtension) map;
            if (extension.celeritas$getQuadTree() == null) {
                lastAtlasCandidateFailure = "quad-tree-null";
                return null;
            }
            TextureAtlasSprite found = extension.celeritas$findFromUV(u, v);
            if (found == null) {
                lastAtlasCandidateFailure = "find-null";
            }
            return found;
        } catch (Throwable failure) {
            lastAtlasCandidateFailure = "exception:" + failure.getClass().getSimpleName();
            return null;
        }
    }

    /**
     * Whether an atlas candidate may speak for the point: its own UV rectangle must
     * contain the centroid, under the same rule the index search applies (positive
     * extent, inclusive bounds). The allocation the UV index searched is not enough
     * on its own - an animated sprite's allocation is taller than its first frame's
     * UV rectangle, and a centroid in the frames below must not be re-based onto
     * frame zero. Package-private for the contract test.
     */
    static TextureAtlasSprite verifiedAtlasCandidate(TextureAtlasSprite candidate,
                                                     float centroidU, float centroidV) {
        if (candidate == null) {
            return null;
        }
        float du = candidate.getMaxU() - candidate.getMinU();
        float dv = candidate.getMaxV() - candidate.getMinV();
        if (du <= 0.0f || dv <= 0.0f) {
            return null;
        }
        if (centroidU < candidate.getMinU() || centroidU > candidate.getMaxU()
                || centroidV < candidate.getMinV() || centroidV > candidate.getMaxV()) {
            return null;
        }
        return candidate;
    }

    /**
     * The occlusion decision for one row and direction, as a pure function of the two facts
     * available at the seat: the opaque-cube seed and the answer of Forge's own rendering
     * occlusion predicate ({@code IBlockState.doesSideBlockRendering}, null when the call
     * threw against the stub access). The predicate decides: its default is the opaque-cube
     * test alone, and the blocks that override it - stairs and slabs, whose flat faces
     * occlude though the block is no opaque cube - are exactly the answers the seed cannot
     * express. The face shape must not seed this decision: it is placement/connection
     * geometry whose default answer is SOLID for nearly every block, so letting it in made
     * leaves, glass and ice hide every face that touches them (the mesher reads this one
     * table on the axis path, the general-path cull and the fluid emitter alike). A state
     * whose predicate throws keeps the conservative seed, so an unreadable block falls
     * back to the pre-existing behaviour instead of opening holes.
     */
    static boolean occludesFrom(boolean opaqueCube, Boolean sideBlockRendering) {
        return sideBlockRendering != null ? sideBlockRendering.booleanValue() : opaqueCube;
    }

    /**
     * Whether a state of this render type contributes baked-model geometry to the face
     * table at all. Vanilla draws ENTITYBLOCK_ANIMATED and INVISIBLE states only through
     * their tile-entity renderers - banner, skull, sign, chest, bed, shulker box and end
     * portal have no blockstate or block model in 1.12.2 - yet the model lookup answers
     * the missing baked model for them (not null), so without this gate {@link #fillRow}
     * recorded the missing model's quads as terrain carrying the missing sprite (R-125:
     * the XA exhibit banners and skulls presented as checkerboard). MODEL states keep
     * even a genuinely broken model's faces - the missing model is the vanilla look
     * there - and LIQUID states keep the fluid path, whose pool records are rewritten
     * to the fluid's own sprites further down fillRow.
     */
    static boolean recordsGeometry(EnumBlockRenderType type) {
        return type == EnumBlockRenderType.MODEL || type == EnumBlockRenderType.LIQUID;
    }

    /**
     * The {@link BlockFaceData#liquidMaterialGroup} of a material: water and lava keep the
     * fixed ids 1 and 2; any other liquid material takes the next free id, one per material
     * instance, so distinct modded liquids never thin each other.
     */
    private static int liquidGroupOf(Tables t, Material material) {
        if (material == Material.WATER) {
            return 1;
        }
        if (material == Material.LAVA) {
            return 2;
        }
        if (!material.isLiquid()) {
            return 0;
        }
        Integer group = t.liquidGroups.get(material);
        if (group == null) {
            group = t.nextLiquidGroup++;
            t.liquidGroups.put(material, group);
        }
        return group;
    }

    /**
     * Whether this block's states cull against each other across states (they join a
     * same-block cull group): vanilla {@code BlockBreakable.shouldSideBeRendered} drops
     * the face against the same block whatever the state, except the glass family -
     * {@code Blocks.GLASS} and {@code Blocks.STAINED_GLASS} themselves, by identity -
     * which keeps the face when the state differs. A modded breakable that is not one
     * of those two blocks follows the generic same-block rule, exactly as in vanilla
     * (its own {@code shouldSideBeRendered} override, if any, is outside this table's
     * decomposition, as before). Liquids are not breakables and never join a group:
     * their thinning is the material-group rule.
     */
    static boolean joinsSameBlockCullGroup(Block block) {
        return block instanceof BlockBreakable
                && block != net.minecraft.init.Blocks.GLASS
                && block != net.minecraft.init.Blocks.STAINED_GLASS;
    }

    /** The {@link BlockFaceData#sameBlockCullGroup} of a block: one id per joining block. */
    private static int sameBlockGroupOf(Tables t, Block block) {
        if (!joinsSameBlockCullGroup(block)) {
            return 0;
        }
        Integer group = t.sameBlockGroups.get(block);
        if (group == null) {
            group = t.nextSameBlockGroup++;
            t.sameBlockGroups.put(block, group);
        }
        return group;
    }

    /**
     * The mc_Entity value of one state (diagnosis T1-2f): with an active pack, the
     * value the pack's own id space assigns this block (renames and layer properties
     * resolved by the pack's block.properties), in the same packed form the terrain
     * vertex fetch decodes; without a pack - or for a block with no registry name -
     * the raw registry id, exactly what the column held before the connection existed.
     */
    private static short packMcEntity(Block block, IBlockState state, boolean liquid,
            @org.jetbrains.annotations.Nullable
            org.soutalab.facet.shader.block_rendering.BlockRenderingSettings packSettings) {
        if (packSettings != null) {
            net.minecraft.util.ResourceLocation name = block.getRegistryName();
            if (name != null) {
                return packSettings.packMcEntityShort(
                        new org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId(
                                name.getNamespace(), name.getPath()),
                        block.getMetaFromState(state), liquid);
            }
        }
        return (short) Block.getIdFromBlock(block);
    }

    private static void fillRow(Tables t, AtlasSpriteIndex sprites, int id, IBlockState state,
                                FloatList positions, IntList meta, IntList uvs,
                                FloatList atlasUvs, IntList needsCorrection,
                                ByteList cullFaces,
                                @org.jetbrains.annotations.Nullable
                                org.soutalab.facet.shader.block_rendering.BlockRenderingSettings packSettings) {
        Block block = state.getBlock();
        Material material = state.getMaterial();
        t.air[id] = material == Material.AIR;
        // The smooth-lighting inputs (R-107) are state-derived like the rest of the row and
        // are recorded for air too: corner samples read the states of air cells constantly.
        try {
            t.aoValue[id] = state.getAmbientOcclusionLightValue();
            t.translucent[id] = state.isTranslucent();
            t.lightEmission[id] = (byte) state.getLightValue();
        } catch (Throwable ignored) {
            t.aoValue[id] = 1.0f;
            t.translucent[id] = false;
            t.lightEmission[id] = 0;
        }
        t.liquid[id] = material.isLiquid();
        if (t.air[id]) {
            return;
        }
        t.leaves[id] = block instanceof BlockLeaves;
        t.mcEntity[id] = packMcEntity(block, state, t.liquid[id], packSettings);
        t.layer[id] = (byte) layerOf(state);
        t.cullsSame[id] = block instanceof BlockBreakable || block instanceof BlockLiquid;
        t.sameBlockGroup[id] = sameBlockGroupOf(t, block);
        t.liquidGroup[id] = (byte) liquidGroupOf(t, material);
        t.noGreedy[id] = material == Material.LEAVES || material == Material.PLANTS
                || material == Material.VINE || block instanceof BlockLiquid;

        boolean opaque = false;
        boolean fullBox = false;
        try {
            opaque = state.isOpaqueCube();
            fullBox = state.getBoundingBox(STUB_ACCESS, BlockPos.ORIGIN) == Block.FULL_BLOCK_AABB;
        } catch (Throwable ignored) {
            // State-derived answers only; a block that needs a real world keeps the defaults.
        }
        boolean opaqueCube = opaque && fullBox;
        IBakedModel model = modelFor(state);
        // Axis-path eligibility (NEON-G1-DEPTH-RULING section 3.2 Step 3, honouring the
        // NEON-UV-RULING section 5.3 routing invariant): leaves and glass-like blocks
        // are never opaque cubes, so the opaque test alone routed them to the general
        // pool and D-57 leaf culling, same-state correction, the 16B axis form and
        // greedy merging never fired for them. A full-box leaves/breakable state whose
        // model is exactly one full-face axis-aligned full-sprite quad per facing is
        // axis-expressible and joins the axis path; anything with partial UVs, several
        // quads per face or off-plane geometry stays in the general pool. Side-solidity
        // keeps the opaque-cube seed below, and the occlusion table follows
        // doesSideBlockRendering (see occludesFrom) - leaves occlude only
        // once applySolidify surrounds them (the mesher sets those bits itself).
        boolean fullCube = opaqueCube;
        if (!fullCube && fullBox && model != null
                && (block instanceof BlockLeaves || block instanceof BlockBreakable)
                && modelIsFullCubeFaces(model, state)) {
            fullCube = true;
        }
        t.fullCube[id] = fullCube;
        for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
            EnumFacing facing = EnumFacing.VALUES[dir];
            Boolean sideBlocks = null;
            boolean solid = false;
            try {
                sideBlocks = state.doesSideBlockRendering(STUB_ACCESS, BlockPos.ORIGIN, facing);
                solid = state.isSideSolid(STUB_ACCESS, BlockPos.ORIGIN, facing);
            } catch (Throwable ignored) {
            }
            t.occludes[id * 6 + dir] = occludesFrom(opaqueCube, sideBlocks);
            t.sideSolid[id * 6 + dir] = solid || opaqueCube;
        }

        if (model == null || !recordsGeometry(state.getRenderType())) {
            // No terrain geometry: either no model at all, or a render type vanilla
            // never draws through the block-model path (TESR-only blocks answer the
            // missing model - see recordsGeometry). The scalar rows above stay recorded
            // either way; the row keeps the model == null shape (no faces, no pool).
            return;
        }
        if (t.fullCube[id]) {
            t.generalOffset[id] = meta.size() / 4;
            int written = 0;
            for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
                List<BakedQuad> quads = safeQuads(model, state, EnumFacing.VALUES[dir]);
                if (quads.isEmpty()) {
                    continue;
                }
                if (faceRoutesToAxisInGrid(quads, dir, sprites)) {
                    BakedQuad quad = quads.get(0);
                    TextureAtlasSprite sprite = quad.getSprite();
                    t.faceTexture[id * 6 + dir] = sprites.indexFor(sprite);
                    t.faceCell[id * 6 + dir] = sprites.cellFor(sprite);
                    t.faceTintIndices[id * 6 + dir] = quad.getTintIndex();
                    t.faceAlpha[id * 6 + dir] = (byte) bakedAlphaByte(quad);
                } else {
                    // Routing invariant (ruling section 5.3): a face whose UVs are a partial
                    // rectangle or rotated/flipped - or which has several quads - must not be
                    // absorbed by the packed axis path; it escapes into the general pool. A
                    // canonical face whose sprite origin lies outside the packed cell grid
                    // escapes by the same door (BH14-1, see faceRoutesToAxisInGrid).
                    t.faceGeneral[id * 6 + dir] = true;
                    for (BakedQuad quad : quads) {
                        if (appendQuad(positions, meta, uvs, atlasUvs, needsCorrection, sprites, quad,
                                cullFaces, dir)) {
                            written++;
                        }
                    }
                }
            }
            t.generalCount[id] = written;
            if (written == 0) {
                t.generalOffset[id] = 0;
            }
            return;
        }
        // General geometry: the model's unculled quads plus every facing's quads. The
        // per-quad cull facing rides along in lockstep (D11-a candidate A-2): -1 for the
        // unculled list, the fetching facing's index for the per-facing lists, so the
        // mesher can drop a quad the neighbour in that direction fully hides.
        List<BakedQuad> all = new ArrayList<>();
        List<Integer> allCull = new ArrayList<>();
        for (BakedQuad quad : safeQuads(model, state, null)) {
            all.add(quad);
            allCull.add(-1);
        }
        for (EnumFacing facing : EnumFacing.VALUES) {
            List<BakedQuad> quads = safeQuads(model, state, facing);
            if (!quads.isEmpty()) {
                // Face textures stay recorded for non-cube states too: the fluid emitter
                // (SectionMesher.emitFluids) reads faceTexture for fluid states, which are
                // never full cubes, and an unrecorded entry reads as sprite index 0 (the
                // unknown sprite) - fluid surfaces rendered as the missing-texture pattern
                // (Gate G1 Step 2 run, 2026-11-28). The axis path never sees these states
                // (its boards are fullCube-only), so recording here affects fluids alone.
                BakedQuad quad = quads.get(0);
                TextureAtlasSprite sprite = quad.getSprite();
                int dir = facing.getIndex();
                t.faceTexture[id * 6 + dir] = sprites.indexFor(sprite);
                t.faceCell[id * 6 + dir] = sprites.cellFor(sprite);
            }
            for (BakedQuad quad : quads) {
                all.add(quad);
                allCull.add(facing.getIndex());
            }
        }
        t.generalOffset[id] = meta.size() / 4;
        int written = 0;
        boolean liquid = state.getMaterial().isLiquid();
        TextureAtlasSprite liquidStill = liquid ? fluidSprite(state, true) : null;
        TextureAtlasSprite liquidFlow = liquid ? fluidSprite(state, false) : null;
        for (int qi = 0; qi < all.size(); qi++) {
            BakedQuad quad = all.get(qi);
            if (appendQuad(positions, meta, uvs, atlasUvs, needsCorrection, sprites, quad,
                    cullFaces, allCull.get(qi))) {
                written++;
                if (liquid && quad.getSprite() != null
                        && "missingno".equals(quad.getSprite().getIconName())) {
                    // A liquid state's model quads carry the missing sprite (vanilla
                    // renders fluids from texture-map sprites, never from the model),
                    // so substitute the fluid's own sprite in the pool record: still
                    // for the horizontal faces, flowing for the sides. A model that
                    // offers a real sprite (a modded fluid's own model) keeps it.
                    int normalPacked = meta.getInt(meta.size() - 3);
                    float ny = org.soutalab.facet.core.geometry.GeneralQuad
                            .unpackNormalComponent(normalPacked, 10);
                    TextureAtlasSprite sprite = Math.abs(ny) > 0.5f ? liquidStill : liquidFlow;
                    if (sprite != null) {
                        meta.set(meta.size() - 4, sprites.indexFor(sprite));
                    }
                }
            }
        }
        t.generalCount[id] = written;
        if (written == 0) {
            t.generalOffset[id] = 0;
        }
        if (state.getMaterial().isLiquid()) {
            // Vanilla never renders fluids through baked models (BlockFluidRenderer
            // tessellates them from texture-map sprites fetched by name); a liquid
            // state's model only offers the missing sprite (measured in the Gate G1
            // Step 2 separation run: VanillaModelWrapper quads are all "missingno"),
            // and the model-based recording above faithfully stored that sprite.
            // Resolve the fluid's own sprites the same way vanilla does and let them
            // have the final word as the face textures: still on the horizontal
            // faces, flowing on the sides. (Liquids are never full cubes, so this
            // seat - the end of the general path - is the only one they reach.)
            TextureAtlasSprite still = fluidSprite(state, true);
            TextureAtlasSprite flow = fluidSprite(state, false);
            for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
                TextureAtlasSprite sprite = dir == TerrainDirs.UP || dir == TerrainDirs.DOWN
                        ? still : flow;
                if (sprite != null) {
                    t.faceTexture[id * 6 + dir] = sprites.indexFor(sprite);
                    t.faceCell[id * 6 + dir] = sprites.cellFor(sprite);
                }
            }
        }
    }

    /**
     * The per-face flips of vanilla's standard full-sprite assignment, indexed by
     * {@link TerrainDirs} direction. FaceBakery places a face's four corners through the
     * per-facing vertex tables of {@code EnumFaceDirection} and assigns UVs from the
     * face's UV rectangle in vertex order {@code (u1,v1), (u1,v2), (u2,v2), (u2,v1)}
     * ({@code BlockFaceUV}); combined with the default rectangles of {@code BlockPart}
     * (a full cube's faces all default to the full rect), the assignment expressed
     * against the mesher's U/V axes runs U backwards on the NORTH and EAST faces and V
     * backwards on every face but UP. That standard form is the only one the packed axis
     * path may absorb (ruling section 5.3): a quad whose assignment differs from it (a
     * partial rectangle, or a non-standard rotation / flip such as a sideways log's) is
     * not canonical and stays in the general pool.
     */
    private static final boolean[] CANONICAL_FLIP_U = {false, false, true, false, false, true};
    private static final boolean[] CANONICAL_FLIP_V = {true, false, true, true, true, true};
    /** Corner positions are exact in FaceBakery output; this only absorbs float noise. */
    private static final float CANONICAL_POSITION_EPSILON = 1e-4f;
    /**
     * The UV tolerance fixed by the Neon A-1 orientation ruling (2026-11-29, section
     * 3.2): twice FaceBakery's corner pull-in ({@code FaceBakery.storeVertexData}
     * interpolates each corner's UV 0.1% toward the opposite corner - a deviation of at
     * most 0.001 in sprite-normalised units, which alone already exceeded the pre-D11-a
     * check's flat 1e-4 tolerance on every vanilla face) plus float32 atlas rounding
     * (&lt; 1e-5), and still below a one-texel defect even on a 256px sprite
     * (1/256 &asymp; 0.0039), so partial rectangles keep escaping to the general pool.
     */
    private static final float CANONICAL_EPSILON = 2e-3f;

    /**
     * The fillRow routing gate of the UV ruling's section 5.3 invariant: a face reaches
     * the packed axis path only when it consists of exactly one quad and that quad is a
     * canonical full-sprite face. A face with several quads - even individually canonical
     * ones - always escapes to the general pool. Package-private so the routing contract
     * test pins the gate itself, not just the classifier behind it (D11-a conformance
     * audit, finding low-1: the multi-quad category had no test pin).
     */
    static boolean faceRoutesToAxis(List<BakedQuad> quads, int dir) {
        return quads.size() == 1 && hasCanonicalFullSpriteUv(quads.get(0), dir);
    }

    /**
     * The fillRow axis gate with the BH14-1 grid bound: a face that passes
     * {@link #faceRoutesToAxis} still escapes to the general pool when its sprite's
     * cell origin lies outside the grid the packed axis form addresses -
     * {@link AtlasSpriteIndex#cellFor} cannot represent such an origin in its
     * per-component cell field, so recording it would break the packed form
     * instead of sampling the sprite. The
     * general pool is immune (it restores UVs from the sprite's float rectangle), so
     * the escape costs the packed form, never correctness. Only faces turned away
     * HERE are counted by the escape census: faces the plain gate rejects are the
     * ordinary routing of the section 5.3 invariant, not grid escapes.
     * Package-private so the contract test pins the gate and the census together.
     */
    static boolean faceRoutesToAxisInGrid(List<BakedQuad> quads, int dir, AtlasSpriteIndex sprites) {
        if (!faceRoutesToAxis(quads, dir)) {
            return false;
        }
        TextureAtlasSprite sprite = quads.get(0).getSprite();
        if (!sprites.cellOutOfGrid(sprite)) {
            return true;
        }
        axisCellEscapeFaces++;
        if (sprite != null && axisCellEscapeSamples.size() < 4) {
            axisCellEscapeSamples.add(sprite.getIconName());
        }
        return false;
    }

    /**
     * Whether the quad is its facing's canonical full-sprite face: every corner on the
     * face plane at a unit-cube corner, and the corner's sprite-local UV equal to the
     * standard assignment for that corner (see {@link #CANONICAL_FLIP_U}) within
     * {@link #CANONICAL_EPSILON}. The consumer side applies the matching per-face flip
     * as a pure function of (axis, negativeFacing) - the classification and the shader
     * are the two halves of one contract (Neon A-1 orientation ruling, 2026-11-29). A
     * quad with no usable UV element counts as canonical (there is no partial UV to
     * lose); a quad whose declared sprite is missing or degenerate does not (its UVs
     * cannot be trusted to the cell path), and neither does a quad whose corner
     * positions cannot be read (the correspondence cannot be verified).
     */
    static boolean hasCanonicalFullSpriteUv(BakedQuad quad, int dir) {
        TextureAtlasSprite sprite = quad.getSprite();
        if (sprite == null) {
            return false;
        }
        float du = sprite.getMaxU() - sprite.getMinU();
        float dv = sprite.getMaxV() - sprite.getMinV();
        if (du <= 0.0f || dv <= 0.0f) {
            return false;
        }
        float[] uv = new float[8];
        if (!extractAtlasUvs(quad, uv)) {
            return true;
        }
        float[] pos = new float[12];
        if (!extractPositions(quad, pos)) {
            return false;
        }
        int axis = TerrainDirs.AXIS[dir];
        int uAxis = TerrainDirs.uAxis(dir);
        int vAxis = TerrainDirs.vAxis(dir);
        float plane = TerrainDirs.NEGATIVE[dir] ? 0.0f : 1.0f;
        boolean[][] seen = new boolean[2][2];
        for (int c = 0; c < 4; c++) {
            if (Math.abs(pos[c * 3 + axis] - plane) > CANONICAL_POSITION_EPSILON) {
                return false;
            }
            int a = Math.round(pos[c * 3 + uAxis]);
            int b = Math.round(pos[c * 3 + vAxis]);
            if (a < 0 || a > 1 || b < 0 || b > 1
                    || Math.abs(pos[c * 3 + uAxis] - a) > CANONICAL_POSITION_EPSILON
                    || Math.abs(pos[c * 3 + vAxis] - b) > CANONICAL_POSITION_EPSILON) {
                return false;
            }
            seen[a][b] = true;
            float expectedU = CANONICAL_FLIP_U[dir] ? 1 - a : a;
            float expectedV = CANONICAL_FLIP_V[dir] ? 1 - b : b;
            float localU = (uv[c * 2] - sprite.getMinU()) / du;
            float localV = (uv[c * 2 + 1] - sprite.getMinV()) / dv;
            if (Math.abs(localU - expectedU) > CANONICAL_EPSILON
                    || Math.abs(localV - expectedV) > CANONICAL_EPSILON) {
                return false;
            }
        }
        return seen[0][0] && seen[0][1] && seen[1][0] && seen[1][1];
    }

    /**
     * Reads the quad's four corner positions (12 floats: x, y, z per corner) from its
     * vertex data, using the FLOAT {@code EnumUsage.POSITION} element. False when the
     * format carries no such element or the vertex data is too short.
     */
    private static boolean extractPositions(BakedQuad quad, float[] out) {
        int[] vertexData = quad.getVertexData();
        VertexFormat format = quad.getFormat();
        int positionOffset = -1;
        int strideInts = format.getIntegerSize();
        int elementByteOffset = 0;
        for (VertexFormatElement element : format.getElements()) {
            if (element.getUsage() == VertexFormatElement.EnumUsage.POSITION
                    && element.getType() == VertexFormatElement.EnumType.FLOAT) {
                positionOffset = elementByteOffset / 4;
            }
            elementByteOffset += element.getSize();
        }
        if (positionOffset < 0 || vertexData.length < strideInts * 4) {
            return false;
        }
        for (int corner = 0; corner < 4; corner++) {
            int base = corner * strideInts + positionOffset;
            out[corner * 3] = Float.intBitsToFloat(vertexData[base]);
            out[corner * 3 + 1] = Float.intBitsToFloat(vertexData[base + 1]);
            out[corner * 3 + 2] = Float.intBitsToFloat(vertexData[base + 2]);
        }
        return true;
    }

    /**
     * Reads the quad's four corner atlas UVs (8 floats: u, v per corner) from its vertex data,
     * using the {@code EnumUsage.UV} element with index 0. The element's components are decoded
     * with Forge's own packed-vertex convention (the one {@code LightUtil.unpack} defines and
     * {@code LightUtil.pack} writes): FLOAT components carry raw float bits, unsigned integer
     * components are normalised by the type's full mask and signed ones by half the mask. The
     * previous FLOAT-only reading lost the UVs of any quad whose format encodes UV 0 in an
     * integer element (a SHORT UV element is the shape the IE belt census pointed at), and with
     * the UVs went the quad's only route into the sprite correction. False when the format
     * carries no UV element with index 0, the element has fewer than two components, or the
     * vertex data is too short. Package-private for the contract test.
     */
    static boolean extractAtlasUvs(BakedQuad quad, float[] out) {
        int[] vertexData = quad.getVertexData();
        VertexFormat format = quad.getFormat();
        VertexFormatElement uvElement = null;
        int uvByteOffset = -1;
        int elementByteOffset = 0;
        for (VertexFormatElement element : format.getElements()) {
            if (element.getUsage() == VertexFormatElement.EnumUsage.UV && element.getIndex() == 0) {
                uvElement = element;
                uvByteOffset = elementByteOffset;
            }
            elementByteOffset += element.getSize();
        }
        if (uvElement == null || uvElement.getElementCount() < 2
                || vertexData.length < format.getIntegerSize() * 4) {
            return false;
        }
        int strideBytes = format.getSize();
        int componentSize = uvElement.getType().getSize();
        int mask = (256 << (8 * (componentSize - 1))) - 1;
        for (int corner = 0; corner < 4; corner++) {
            for (int i = 0; i < 2; i++) {
                int pos = corner * strideBytes + uvByteOffset + componentSize * i;
                int index = pos >> 2;
                int offset = pos & 3;
                int bits = vertexData[index] >>> (offset * 8);
                if ((pos + componentSize - 1) / 4 != index) {
                    bits |= vertexData[index + 1] << ((4 - offset) * 8);
                }
                out[corner * 2 + i] = decodePackedComponent(
                        uvElement.getType(), bits & mask, mask);
            }
        }
        return true;
    }

    /** One packed vertex component as a float, in {@code LightUtil.unpack}'s convention. */
    private static float decodePackedComponent(VertexFormatElement.EnumType type,
                                               int bits, int mask) {
        switch (type) {
            case FLOAT:
                return Float.intBitsToFloat(bits);
            case UBYTE:
            case USHORT:
                return (float) bits / mask;
            case UINT:
                return (float) ((double) (bits & 0xFFFFFFFFL) / 0xFFFFFFFFL);
            case BYTE:
                return (float) (byte) bits / (mask >> 1);
            case SHORT:
                return (float) (short) bits / (mask >> 1);
            case INT:
                return (float) ((double) (bits & 0xFFFFFFFFL) / (0xFFFFFFFFL >> 1));
            default:
                return 0.0f;
        }
    }

    private static int layerOf(IBlockState state) {
        Block block = state.getBlock();
        try {
            if (block.canRenderInLayer(state, BlockRenderLayer.TRANSLUCENT)) {
                return TerrainLayer.TRANSLUCENT.ordinal();
            }
            if (block.canRenderInLayer(state, BlockRenderLayer.CUTOUT)
                    || block.canRenderInLayer(state, BlockRenderLayer.CUTOUT_MIPPED)) {
                return TerrainLayer.CUTOUT.ordinal();
            }
        } catch (Throwable ignored) {
        }
        return TerrainLayer.SOLID.ordinal();
    }

    /** Whether the model is exactly one full-face axis-aligned full-sprite quad per facing. */
    private static boolean modelIsFullCubeFaces(IBakedModel model, IBlockState state) {
        for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
            List<BakedQuad> quads = safeQuads(model, state, EnumFacing.VALUES[dir]);
            if (quads.size() != 1 || !quadIsFullFace(quads.get(0), dir)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether one quad is the full face of the unit cube on its facing's plane, sampling
     * its whole sprite with the sprite's U driven by the face's U axis alone and V by the
     * V axis alone (either direction per axis) - the only shape the axis path reproduces
     * exactly. Partial UVs, rotated UVs and off-plane corners all fail.
     */
    private static boolean quadIsFullFace(BakedQuad quad, int dir) {
        final float eps = 1.0e-4f;
        int[] vertexData = quad.getVertexData();
        VertexFormat format = quad.getFormat();
        int positionOffset = -1;
        int uvOffset = -1;
        int strideInts = format.getIntegerSize();
        int elementByteOffset = 0;
        for (VertexFormatElement element : format.getElements()) {
            if (element.getUsage() == VertexFormatElement.EnumUsage.POSITION
                    && element.getType() == VertexFormatElement.EnumType.FLOAT) {
                positionOffset = elementByteOffset / 4;
            }
            if (element.getUsage() == VertexFormatElement.EnumUsage.UV
                    && element.getType() == VertexFormatElement.EnumType.FLOAT) {
                uvOffset = elementByteOffset / 4;
            }
            elementByteOffset += element.getSize();
        }
        if (positionOffset < 0 || uvOffset < 0 || vertexData.length < strideInts * 4) {
            return false;
        }
        TextureAtlasSprite sprite = quad.getSprite();
        if (sprite == null) {
            return false;
        }
        int axis = TerrainDirs.AXIS[dir];
        int uAxis = TerrainDirs.uAxis(dir);
        int vAxis = TerrainDirs.vAxis(dir);
        float plane = TerrainDirs.NEGATIVE[dir] ? 0.0f : 1.0f;
        float[] uByA = {Float.NaN, Float.NaN};
        float[] vByB = {Float.NaN, Float.NaN};
        boolean[][] seen = new boolean[2][2];
        for (int corner = 0; corner < 4; corner++) {
            int base = corner * strideInts;
            float[] pos = {
                    Float.intBitsToFloat(vertexData[base + positionOffset]),
                    Float.intBitsToFloat(vertexData[base + positionOffset + 1]),
                    Float.intBitsToFloat(vertexData[base + positionOffset + 2])};
            if (Math.abs(pos[axis] - plane) > eps) {
                return false;
            }
            int a = Math.round(pos[uAxis]);
            int b = Math.round(pos[vAxis]);
            if (a < 0 || a > 1 || b < 0 || b > 1
                    || Math.abs(pos[uAxis] - a) > eps || Math.abs(pos[vAxis] - b) > eps) {
                return false;
            }
            float u = Float.intBitsToFloat(vertexData[base + uvOffset]);
            float v = Float.intBitsToFloat(vertexData[base + uvOffset + 1]);
            if (!Float.isNaN(uByA[a]) && Math.abs(uByA[a] - u) > eps) {
                return false;
            }
            if (!Float.isNaN(vByB[b]) && Math.abs(vByB[b] - v) > eps) {
                return false;
            }
            uByA[a] = u;
            vByB[b] = v;
            seen[a][b] = true;
        }
        for (int a = 0; a < 2; a++) {
            for (int b = 0; b < 2; b++) {
                if (!seen[a][b]) {
                    return false;
                }
            }
        }
        boolean uEdges = Math.abs(uByA[0] - sprite.getMinU()) <= eps
                && Math.abs(uByA[1] - sprite.getMaxU()) <= eps
                || Math.abs(uByA[0] - sprite.getMaxU()) <= eps
                && Math.abs(uByA[1] - sprite.getMinU()) <= eps;
        boolean vEdges = Math.abs(vByB[0] - sprite.getMinV()) <= eps
                && Math.abs(vByB[1] - sprite.getMaxV()) <= eps
                || Math.abs(vByB[0] - sprite.getMaxV()) <= eps
                && Math.abs(vByB[1] - sprite.getMinV()) <= eps;
        return uEdges && vEdges;
    }

    /** The atlas sprite vanilla's fluid renderer would use for this liquid state. */
    private static TextureAtlasSprite fluidSprite(IBlockState state, boolean still) {
        String name = null;
        Block block = state.getBlock();
        if (block instanceof net.minecraftforge.fluids.IFluidBlock fluidBlock
                && fluidBlock.getFluid() != null) {
            net.minecraft.util.ResourceLocation loc = still
                    ? fluidBlock.getFluid().getStill() : fluidBlock.getFluid().getFlowing();
            if (loc != null) {
                name = loc.toString();
            }
        }
        if (name == null) {
            Material material = state.getMaterial();
            if (material == Material.WATER) {
                name = still ? "minecraft:blocks/water_still" : "minecraft:blocks/water_flow";
            } else if (material == Material.LAVA) {
                name = still ? "minecraft:blocks/lava_still" : "minecraft:blocks/lava_flow";
            }
        }
        if (name == null) {
            return null;
        }
        try {
            return Minecraft.getMinecraft().getTextureMapBlocks().getAtlasSprite(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static IBakedModel modelFor(IBlockState state) {
        try {
            return Minecraft.getMinecraft().getBlockRendererDispatcher().getModelForState(state);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static List<BakedQuad> safeQuads(IBakedModel model, IBlockState state, EnumFacing facing) {
        try {
            List<BakedQuad> quads = model.getQuads(state, facing, 0L);
            return quads == null ? List.of() : quads;
        } catch (Throwable ignored) {
            return List.of();
        }
    }

    /** The centroid tolerance of ruling section 5.2-4, in atlas UV space. */
    private static final float CENTROID_EPSILON = 1e-3f;

    /**
     * Appends one baked quad to the pool; false when the vertex format carries no positions.
     * The quad's corner UVs are extracted, normalised against its sprite and packed Q1.15
     * (ruling section 5.2). A quad whose sprite is missing/degenerate or does not contain its
     * own UV centroid is provisionally packed against what it declared and flagged for the
     * post-build correction ({@link #correctMisdeclaredSprites}); a quad with no usable UV
     * element gets the canonical full-sprite UV - and, when its sprite is unusable too, is
     * still flagged for the correction, which counts it (as a centroid-less candidate)
     * instead of letting it vanish silently. The quad's directional shade is captured
     * alongside ({@link #bakedShadeByte}), packed into the shade meta slot's low byte with
     * the quad's baked vertex-colour alpha in the second byte ({@link #bakedAlphaByte}).
     * Package-private for the contract test.
     */
    static boolean appendQuad(FloatList positions, IntList meta, IntList uvs,
                                      FloatList atlasUvs, IntList needsCorrection,
                                      AtlasSpriteIndex sprites, BakedQuad quad,
                                      ByteList cullFaces, int cullFace) {
        int[] vertexData = quad.getVertexData();
        VertexFormat format = quad.getFormat();
        int positionOffset = -1;
        int normalOffset = -1;
        int strideInts = format.getIntegerSize();
        // VertexFormatElement carries no offset getter in 1.12.2; offsets accumulate in element
        // order (the same walk FacetVertexFormats uses to validate a format).
        int elementByteOffset = 0;
        for (VertexFormatElement element : format.getElements()) {
            if (element.getUsage() == VertexFormatElement.EnumUsage.POSITION
                    && element.getType() == VertexFormatElement.EnumType.FLOAT) {
                positionOffset = elementByteOffset / 4;
            }
            if (element.getUsage() == VertexFormatElement.EnumUsage.NORMAL) {
                normalOffset = elementByteOffset / 4;
            }
            elementByteOffset += element.getSize();
        }
        if (positionOffset < 0 || vertexData.length < strideInts * 4) {
            return false;
        }
        int poolIndex = meta.size() / 4;
        for (int corner = 0; corner < 4; corner++) {
            int base = corner * strideInts + positionOffset;
            positions.add(Float.intBitsToFloat(vertexData[base]));
            positions.add(Float.intBitsToFloat(vertexData[base + 1]));
            positions.add(Float.intBitsToFloat(vertexData[base + 2]));
        }
        int normalPacked;
        if (normalOffset >= 0) {
            int packed = vertexData[normalOffset];
            float nx = (byte) (packed & 0xFF) / 127.0f;
            float ny = (byte) ((packed >>> 8) & 0xFF) / 127.0f;
            float nz = (byte) ((packed >>> 16) & 0xFF) / 127.0f;
            normalPacked = org.soutalab.facet.core.geometry.GeneralQuad.packNormal(nx, ny, nz);
        } else {
            net.minecraft.util.math.Vec3i vec = quad.getFace().getDirectionVec();
            normalPacked = org.soutalab.facet.core.geometry.GeneralQuad.packNormal(
                    vec.getX(), vec.getY(), vec.getZ());
        }
        meta.add(sprites.indexFor(quad.getSprite()));
        meta.add(normalPacked);
        meta.add(quad.getTintIndex());
        int shadeByte = bakedShadeByte(quad);
        meta.add(shadeByte | (bakedAlphaByte(quad) << 8));
        if (SHADE_CAPTURE_CENSUS) {
            recordShadeCapture(quad, shadeByte);
        }

        float[] cornerUv = new float[8];
        boolean hasUv = extractAtlasUvs(quad, cornerUv);
        TextureAtlasSprite sprite = quad.getSprite();
        float du = sprite == null ? 0.0f : sprite.getMaxU() - sprite.getMinU();
        float dv = sprite == null ? 0.0f : sprite.getMaxV() - sprite.getMinV();
        boolean spriteUsable = sprite != null && du > 0.0f && dv > 0.0f;
        if (hasUv) {
            for (int i = 0; i < 8; i++) {
                atlasUvs.add(cornerUv[i]);
            }
            float centroidU = (cornerUv[0] + cornerUv[2] + cornerUv[4] + cornerUv[6]) / 4.0f;
            float centroidV = (cornerUv[1] + cornerUv[3] + cornerUv[5] + cornerUv[7]) / 4.0f;
            boolean centroidInside = spriteUsable
                    && centroidU >= sprite.getMinU() - CENTROID_EPSILON
                    && centroidU <= sprite.getMaxU() + CENTROID_EPSILON
                    && centroidV >= sprite.getMinV() - CENTROID_EPSILON
                    && centroidV <= sprite.getMaxV() + CENTROID_EPSILON;
            if (!spriteUsable || !centroidInside) {
                needsCorrection.add(poolIndex);
            }
            for (int c = 0; c < 4; c++) {
                if (spriteUsable) {
                    uvs.add(org.soutalab.facet.core.geometry.GeneralQuad.packUv(
                            (cornerUv[c * 2] - sprite.getMinU()) / du,
                            (cornerUv[c * 2 + 1] - sprite.getMinV()) / dv));
                } else {
                    uvs.add(org.soutalab.facet.core.geometry.GeneralQuad.FULL_SPRITE_UV_PACKED[c]);
                }
            }
        } else {
            for (int i = 0; i < 8; i++) {
                atlasUvs.add(Float.NaN);
            }
            for (int c = 0; c < 4; c++) {
                uvs.add(org.soutalab.facet.core.geometry.GeneralQuad.FULL_SPRITE_UV_PACKED[c]);
            }
            if (!spriteUsable) {
                // No usable sprite and no readable UVs: the quad still enters the
                // correction, which cannot form a centroid for it and counts it
                // (noFiniteUv) instead of the quad vanishing without a trace - the
                // silent path the belt census measured (candidates=0 while belt
                // quads sat in the pool at index 0). It can never be mis-rescued:
                // the correction skips centroid-less candidates before any sprite
                // lookup, so its provisional values survive untouched.
                needsCorrection.add(poolIndex);
            }
        }
        cullFaces.add((byte) cullFace);
        return true;
    }

    /**
     * The directional shade byte of one baked quad (GRASS-SHADE-ORIGIN-CHECK-2026-11-29
     * section 6): the red channel of corner 0's COLOR element - the grey FaceBakery baked
     * from the model element's {@code shade} flag and its JSON facing (white, 255, for
     * {@code shade: false} elements such as the cross model's, whose 45-degree geometric
     * normals carry no directional shade in vanilla at all). FaceBakery writes one colour
     * per face, so corner 0 speaks for the quad; a mod quad with per-corner colours keeps
     * corner 0's, the same single value the record can carry. A quad whose vertex format
     * has no COLOR element falls back to the vanilla per-facing table
     * ({@link TerrainDirs#SHADE}) of its baked facing - the table FaceBakery itself uses -
     * or to 255 when the quad has no facing either.
     */
    static int bakedShadeByte(BakedQuad quad) {
        int[] vertexData = quad.getVertexData();
        int colorOffset = colorElementOffset(quad.getFormat());
        if (colorOffset >= 0 && vertexData.length > colorOffset) {
            return (vertexData[colorOffset] >>> 16) & 0xFF;
        }
        EnumFacing face = quad.getFace();
        return face == null ? 255 : TerrainDirs.SHADE[face.getIndex()];
    }

    /**
     * The baked vertex-colour alpha byte of one baked quad (WATER-02): bits 24..31 of corner
     * 0's COLOR element - the top byte of the same ARGB int {@link #bakedShadeByte} reads its
     * red channel from. FaceBakery writes 0xFF there ({@code getFaceShadeColor} composes
     * {@code 0xFF000000 | shade}), Forge's BakedFluid writes the fluid colour's alpha, and
     * vanilla's model renderer preserves the byte end to end (its colour multiplier touches
     * RGB only), so this byte is the alpha the terrain vertex colour carries in vanilla. A
     * quad whose vertex format has no COLOR element is opaque (255): vanilla's fluid
     * renderer likewise writes alpha 1.0 for the geometry it tessellates without a baked
     * colour.
     */
    static int bakedAlphaByte(BakedQuad quad) {
        int[] vertexData = quad.getVertexData();
        int colorOffset = colorElementOffset(quad.getFormat());
        if (colorOffset >= 0 && vertexData.length > colorOffset) {
            return (vertexData[colorOffset] >>> 24) & 0xFF;
        }
        return 255;
    }

    /**
     * The int offset of the format's COLOR element, or -1 when the format carries
     * none. VertexFormatElement carries no offset getter in 1.12.2, so the offset
     * accumulates in element order - the walk {@link #bakedShadeByte} and
     * {@link #bakedAlphaByte} both read corner 0's colour through.
     */
    static int colorElementOffset(VertexFormat format) {
        int colorOffset = -1;
        int elementByteOffset = 0;
        for (VertexFormatElement element : format.getElements()) {
            if (element.getUsage() == VertexFormatElement.EnumUsage.COLOR) {
                colorOffset = elementByteOffset / 4;
            }
            elementByteOffset += element.getSize();
        }
        return colorOffset;
    }

    // ------------------------------------------------------------------
    // FACET_SHADE_CAPTURE_CENSUS: the candidate-1 discriminator of
    // DIAG-GRASS-SIDE-BRIGHT-2026-12-02 section 4.2. The measured grass
    // side band renders as the raw base texel times about 0.9-1.0, which
    // the general path's composition (tint, aoFactor and light all at
    // most 1.0) can only reach when the captured shade byte is 255 - yet
    // FaceBakery's original writes the directional grey (153 for a
    // west/east face) into the vertex colour, and the contract test pins
    // only that a synthetic quad's written grey is captured faithfully.
    // Whether the live (Cleanroom) bake writes the grey or white is a
    // runtime fact no static reading settled, so an armed build
    // (-Dfacet.debug.shadeCaptureCensus=1) aggregates, per sprite and
    // facing, the shade byte appendQuad actually captured, split by
    // source - read from the COLOR element, or the facing-table fallback
    // of bakedShadeByte - with the COLOR element's walked int offset.
    // The verdict the print carries: grass_side reading 255 from COLOR
    // convicts the live bake (candidate 1); 153 acquits the capture and
    // moves the seat to the consumer side. Default off; an unarmed build
    // pays one boolean check per quad.
    // ------------------------------------------------------------------

    private static final boolean SHADE_CAPTURE_CENSUS =
            DebugProps.bool("facet.debug.shadeCaptureCensus");

    /** One sprite-and-facing cell of the shade capture census. */
    static final class ShadeCaptureBucket {
        final String spriteName;
        final int facingIndex;
        /** Captured shade byte -> quad count. */
        final Int2IntOpenHashMap bytes = new Int2IntOpenHashMap();
        /** Every COLOR int offset walked for this cell (-1 = no COLOR element). */
        final IntOpenHashSet colorOffsets = new IntOpenHashSet();
        long fromColor;
        long fromFallback;

        ShadeCaptureBucket(String spriteName, int facingIndex) {
            this.spriteName = spriteName;
            this.facingIndex = facingIndex;
        }

        long total() {
            return fromColor + fromFallback;
        }
    }

    private static final Map<String, ShadeCaptureBucket> shadeCaptureCensus = new TreeMap<>();

    static void resetShadeCaptureCensus() {
        shadeCaptureCensus.clear();
    }

    /** The census cells by "sprite|facingIndex" key, for the contract test. */
    static Map<String, ShadeCaptureBucket> shadeCaptureCensusSnapshot() {
        return shadeCaptureCensus;
    }

    static void recordShadeCapture(BakedQuad quad, int shadeByte) {
        TextureAtlasSprite sprite = quad.getSprite();
        String spriteName = sprite == null ? "<null>" : sprite.getIconName();
        EnumFacing face = quad.getFace();
        int colorOffset = colorElementOffset(quad.getFormat());
        // The source split mirrors bakedShadeByte's own read condition, so a
        // COLOR element the vertex data is too short to reach counts as the
        // fallback it actually was, not as a colour read.
        boolean fromColor = colorOffset >= 0 && quad.getVertexData().length > colorOffset;
        recordShadeCapture(spriteName, face == null ? -1 : face.getIndex(),
                shadeByte, colorOffset, fromColor);
    }

    static void recordShadeCapture(String spriteName, int facingIndex, int shadeByte,
                                   int colorOffset, boolean fromColor) {
        ShadeCaptureBucket bucket = shadeCaptureCensus.computeIfAbsent(
                spriteName + '|' + facingIndex,
                key -> new ShadeCaptureBucket(spriteName, facingIndex));
        bucket.bytes.addTo(shadeByte, 1);
        bucket.colorOffsets.add(colorOffset);
        if (fromColor) {
            bucket.fromColor++;
        } else {
            bucket.fromFallback++;
        }
    }

    /** Facing names in TerrainDirs order (the baked facing's index space). */
    private static final String[] SHADE_CAPTURE_FACING_NAMES =
            {"down", "up", "north", "south", "west", "east"};

    private static String shadeCaptureFacingName(int facingIndex) {
        return facingIndex < 0 || facingIndex >= SHADE_CAPTURE_FACING_NAMES.length
                ? "none" : SHADE_CAPTURE_FACING_NAMES[facingIndex];
    }

    private static String shadeCaptureByteHistogram(Int2IntOpenHashMap bytes) {
        int[] keys = bytes.keySet().toIntArray();
        Arrays.sort(keys);
        StringBuilder out = new StringBuilder("{");
        for (int i = 0; i < keys.length; i++) {
            if (i > 0) {
                out.append(", ");
            }
            out.append(keys[i]).append(':').append(bytes.get(keys[i]));
        }
        return out.append('}').toString();
    }

    private static String shadeCaptureOffsets(IntSet offsets) {
        int[] values = offsets.toIntArray();
        Arrays.sort(values);
        StringBuilder out = new StringBuilder("{");
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                out.append(", ");
            }
            out.append(values[i]);
        }
        return out.append('}').toString();
    }

    private static void printShadeCaptureCensus() {
        if (!SHADE_CAPTURE_CENSUS) {
            return;
        }
        long total = 0;
        long fromColor = 0;
        IntOpenHashSet allOffsets = new IntOpenHashSet();
        Map<Integer, Int2IntOpenHashMap> byFacing = new TreeMap<>();
        for (ShadeCaptureBucket bucket : shadeCaptureCensus.values()) {
            total += bucket.total();
            fromColor += bucket.fromColor;
            allOffsets.addAll(bucket.colorOffsets);
            Int2IntOpenHashMap histogram = byFacing.computeIfAbsent(
                    bucket.facingIndex, key -> new Int2IntOpenHashMap());
            for (Int2IntMap.Entry entry : bucket.bytes.int2IntEntrySet()) {
                histogram.addTo(entry.getIntKey(), entry.getIntValue());
            }
        }
        System.out.println("[Facet] FACET_SHADE_CAPTURE_CENSUS quads=" + total
                + " fromColor=" + fromColor + " fromFallback=" + (total - fromColor)
                + " colorOffsets=" + shadeCaptureOffsets(allOffsets));
        for (Map.Entry<Integer, Int2IntOpenHashMap> entry : byFacing.entrySet()) {
            System.out.println("[Facet] FACET_SHADE_CAPTURE_CENSUS facing="
                    + shadeCaptureFacingName(entry.getKey())
                    + " bytes=" + shadeCaptureByteHistogram(entry.getValue()));
        }
        // The decision detail: the grass family and the dirt control, spelled out
        // per sprite and facing. The cap keeps a pathological atlas from turning
        // the print into the log; the aggregates above are never capped.
        int details = 0;
        for (ShadeCaptureBucket bucket : shadeCaptureCensus.values()) {
            if (!bucket.spriteName.contains("grass") && !bucket.spriteName.endsWith("dirt")) {
                continue;
            }
            if (details++ >= 64) {
                break;
            }
            System.out.println("[Facet] FACET_SHADE_CAPTURE_CENSUS sprite=" + bucket.spriteName
                    + " facing=" + shadeCaptureFacingName(bucket.facingIndex)
                    + " fromColor=" + bucket.fromColor + " fromFallback=" + bucket.fromFallback
                    + " colorOffsets=" + shadeCaptureOffsets(bucket.colorOffsets)
                    + " bytes=" + shadeCaptureByteHistogram(bucket.bytes));
        }
    }

    // ---------------------------------------------------------------------------------------------
    // BlockFaceData
    // ---------------------------------------------------------------------------------------------

    @Override
    public boolean isAir(int state) {
        return state < 0 || state >= stateCount || air[state];
    }

    @Override
    public boolean isFullCube(int state) {
        return state >= 0 && state < stateCount && fullCube[state];
    }

    @Override
    public boolean occludes(int state, int dir) {
        return state >= 0 && state < stateCount && occludes[state * 6 + dir];
    }

    @Override
    public boolean cullsSameState(int state) {
        return state >= 0 && state < stateCount && cullsSame[state];
    }

    @Override
    public int sameBlockCullGroup(int state) {
        return state >= 0 && state < stateCount ? sameBlockGroup[state] : 0;
    }

    @Override
    public int liquidMaterialGroup(int state) {
        return state >= 0 && state < stateCount ? liquidGroup[state] : 0;
    }

    @Override
    public int layer(int state) {
        return state >= 0 && state < stateCount ? layer[state] : TerrainLayer.SOLID.ordinal();
    }

    @Override
    public int faceTexture(int state, int dir) {
        return state >= 0 && state < stateCount ? faceTexture[state * 6 + dir] : 0;
    }

    @Override
    public int faceCell(int state, int dir) {
        return state >= 0 && state < stateCount ? faceCell[state * 6 + dir] : 0;
    }

    @Override
    public void spriteRect(int textureIndex, float[] out) {
        // The very table the vertex stage composes atlas UVs from; an index outside it
        // resolves to entry 0, the stage's own fallback rectangle.
        float[] table = sprites.rectTable();
        int index = textureIndex >= 0 && (textureIndex + 1) * 4 <= table.length ? textureIndex : 0;
        System.arraycopy(table, index * 4, out, 0, 4);
    }

    @Override
    public int faceTintIndex(int state, int dir) {
        return state >= 0 && state < stateCount ? faceTintIndices[state * 6 + dir] : -1;
    }

    @Override
    public int faceAlpha(int state, int dir) {
        return state >= 0 && state < stateCount ? faceAlpha[state * 6 + dir] & 0xFF : 255;
    }

    @Override
    public boolean faceEscapesToGeneral(int state, int dir) {
        return state >= 0 && state < stateCount && faceGeneral[state * 6 + dir];
    }

    @Override
    public boolean isLeaves(int state) {
        return state >= 0 && state < stateCount && leaves[state];
    }

    @Override
    public boolean isLiquid(int state) {
        return state >= 0 && state < stateCount && liquid[state];
    }

    @Override
    public boolean isSideSolid(int state, int dir) {
        return state >= 0 && state < stateCount && sideSolid[state * 6 + dir];
    }

    @Override
    public boolean noGreedyWhenPack(int state) {
        return state >= 0 && state < stateCount && noGreedy[state];
    }

    @Override
    public short mcEntityId(int state) {
        return state >= 0 && state < stateCount ? mcEntity[state] : 0;
    }

    @Override
    public int lightValue(int state) {
        return state >= 0 && state < stateCount ? lightEmission[state] & 0xFF : 0;
    }

    @Override
    public float aoLightValue(int state) {
        return state >= 0 && state < stateCount ? aoValue[state] : 1.0f;
    }

    @Override
    public boolean isTranslucent(int state) {
        return state >= 0 && state < stateCount && translucent[state];
    }

    @Override
    public int generalQuadCount(int state) {
        return state >= 0 && state < stateCount ? generalCount[state] : 0;
    }

    @Override
    public void readGeneralQuad(int state, int quadIndex, ModelQuadView out) {
        int poolIndex = generalOffset[state] + quadIndex;
        System.arraycopy(quadPositions, poolIndex * 12, out.positions, 0, 12);
        out.textureIndex = quadMeta[poolIndex * 4];
        out.normalPacked = quadMeta[poolIndex * 4 + 1];
        out.tintIndex = quadMeta[poolIndex * 4 + 2];
        int shadeWord = quadMeta[poolIndex * 4 + 3];
        out.shade = shadeWord & 0xFF;
        out.alpha = (shadeWord >>> 8) & 0xFF;
        out.noGreedyWhenPack = noGreedy[state];
        System.arraycopy(quadUvs, poolIndex * 4, out.uvPacked, 0, 4);
        out.cullFace = quadCullFaces[poolIndex];
    }

    /** Distinct baked tint indices for this state, or null when its model is untinted. */
    int[] stateTintIndices(int state) {
        return state >= 0 && state < stateCount ? tintIndices[state] : null;
    }

    /**
     * Whether the state's tint may be resolved once per column and shared by the
     * column's other cells (R-112, ruling Q11-1). A false answer means the colour
     * handler is custom (or the block is the flower pot) and every cell resolves
     * its own colour.
     */
    public boolean stateUsesColumnTintCache(int state) {
        return state >= 0 && state < stateCount && columnTintCacheable[state];
    }

    /**
     * The safety valve of ruling Q11-3, called once at the head of every scanner
     * fill: a mod that registers a colour handler after this table was built would
     * otherwise be classified by a stale registry. Registration can replace a
     * handler without changing the map size, so also check the registration epoch.
     * Both checks run once per fill, outside the cell loop.
     */
    public void refreshColumnTintCacheable() {
        long registration = BLOCK_COLOR_REGISTRATIONS.get();
        Map<IRegistryDelegate<Block>, IBlockColor> handlers = liveBlockColorMap();
        int size = handlers == null ? -1 : handlers.size();
        if (size == blockColorMapSize && registration == blockColorRegistration) {
            return;
        }
        boolean[] fresh = computeColumnTintCacheable(states, handlers);
        System.arraycopy(fresh, 0, columnTintCacheable, 0,
                Math.min(fresh.length, columnTintCacheable.length));
        blockColorMapSize = size;
        blockColorRegistration = registration;
    }

    /** Called after BlockColors registers handlers, including replacements. */
    public static void blockColorsRegistered() {
        BLOCK_COLOR_REGISTRATIONS.incrementAndGet();
    }

    /** Whether the state samples its render light from its neighbours (precomputed at build, D11-b P1-2). */
    public boolean stateUseNeighborBrightness(int state) {
        return state >= 0 && state < stateCount && neighborBrightness[state];
    }

    public int stateCount() {
        return stateCount;
    }

    private static final class Tables {
        int size;
        List<IBlockState> statesList;
        Map<IBlockState, Integer> stateIds;
        boolean[] resolvesActual;
        boolean[] air;
        boolean[] fullCube;
        boolean[] occludes;
        boolean[] sideSolid;
        boolean[] cullsSame;
        int[] sameBlockGroup;
        final Map<Block, Integer> sameBlockGroups = new IdentityHashMap<>();
        int nextSameBlockGroup = 1;
        byte[] liquidGroup;
        final Map<Material, Integer> liquidGroups = new IdentityHashMap<>();
        int nextLiquidGroup = 3;
        byte[] layer;
        boolean[] leaves;
        boolean[] liquid;
        boolean[] noGreedy;
        short[] mcEntity;
        float[] aoValue;
        boolean[] translucent;
        byte[] lightEmission;
        int[] faceTexture;
        int[] faceCell;
        int[] faceTintIndices;
        byte[] faceAlpha;
        boolean[] faceGeneral;
        int[][] tintIndices;
        boolean[] neighborBrightness;
        boolean[] columnTintCacheable;
        int blockColorMapSize;
        long blockColorRegistration;
        int[] generalOffset;
        int[] generalCount;
        float[] quadPositions;
        int[] quadMeta;
        int[] quadUvs;
        byte[] quadCullFaces;

        void allocate() {
            resolvesActual = new boolean[size];
            air = new boolean[size];
            fullCube = new boolean[size];
            occludes = new boolean[size * 6];
            sideSolid = new boolean[size * 6];
            cullsSame = new boolean[size];
            sameBlockGroup = new int[size];
            liquidGroup = new byte[size];
            layer = new byte[size];
            leaves = new boolean[size];
            liquid = new boolean[size];
            noGreedy = new boolean[size];
            mcEntity = new short[size];
            aoValue = new float[size];
            java.util.Arrays.fill(aoValue, 1.0f);
            translucent = new boolean[size];
            lightEmission = new byte[size];
            faceTexture = new int[size * 6];
            faceCell = new int[size * 6];
            faceTintIndices = new int[size * 6];
            java.util.Arrays.fill(faceTintIndices, -1);
            faceAlpha = new byte[size * 6];
            java.util.Arrays.fill(faceAlpha, (byte) 0xFF);
            faceGeneral = new boolean[size * 6];
            tintIndices = new int[size][];
            neighborBrightness = new boolean[size];
            generalOffset = new int[size];
            generalCount = new int[size];
        }
    }
}
