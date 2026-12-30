package org.soutalab.facet.forge.terrain;

import com.google.common.math.IntMath;
import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.bytes.ByteList;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.floats.FloatList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import net.minecraft.block.Block;
import net.minecraft.block.BlockBreakable;
import net.minecraft.block.BlockLeaves;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.block.model.MultipartBakedModel;
import net.minecraft.client.renderer.block.model.WeightedBakedModel;
import net.minecraft.client.renderer.color.BlockColors;
import net.minecraft.client.renderer.color.IBlockColor;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.client.renderer.vertex.VertexFormatElement;
import net.minecraft.util.BlockRenderLayer;
import net.minecraft.util.EnumBlockRenderType;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.IBlockAccess;
import net.minecraftforge.common.property.ExtendedBlockState;
import net.minecraftforge.common.property.IExtendedBlockState;
import net.minecraftforge.registries.IRegistryDelegate;
import org.soutalab.facet.core.geometry.FaceVariants;
import org.soutalab.facet.forge.mixin.terrain.BlockColorsAccessor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private final TerrainCtm terrainCtm;
    private final List<IBlockState> states;
    // Identity-keyed with primitive values (#1822 seat 107): the scanner asks idOfState per
    // palette/actual state on the meshing path, and the IdentityHashMap form answered with a
    // boxed Integer to dereference per lookup. Reference2Int keeps identity semantics
    // (an equals-keyed map would merge distinct-but-equal states onto one row); absent
    // reads as the -1 default, exactly the old null answer. LodPalette is the precedent.
    private final Reference2IntOpenHashMap<IBlockState> stateIds;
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
    private final float[] fluidHeight;
    private final boolean[] fluidFullLevel;
    private final boolean[] solidMaterial;
    private final byte[] fluidAlpha;
    private final int[] fluidColor;
    private final boolean[] noGreedy;
    private final short[] mcEntity;
    private final float[] aoValue;
    private final boolean[] modelAo;
    private final boolean[] translucent;
    private final byte[] lightEmission;
    private final int[] faceTexture;       // [state * 6 + dir]
    private final int[] faceCell;          // [state * 6 + dir]
    private final int[] faceTintIndices;      // [state * 6 + dir]
    private final byte[] faceAlpha;        // [state * 6 + dir] baked vertex-colour alpha of the axis face
    private final int[] faceOverlayTexture;     // [state * 6 + dir] baked 2nd-quad overlay texture, or -1
    private final int[] faceOverlayCell;        // [state * 6 + dir] packed atlas cell of overlay
    private final int[] faceOverlayTintIndices; // [state * 6 + dir] tint index of overlay, or -1
    private final byte[] faceOverlayAlpha;      // [state * 6 + dir] baked alpha of overlay
    private final byte[] faceVariantClass; // [state * 6 + dir] FaceVariants class of the axis face
    private final FaceLook[][] faceLooks;  // [state * 6 + dir] other position-picked looks, or null
    private final boolean[] faceGeneral;   // [state * 6 + dir] face escapes the axis path
    private final int[][] tintIndices;      // per state, precomputed at build (D11-b P1-2)
    private final boolean[] neighborBrightness; // per state, precomputed at build (D11-b P1-2)
    private volatile boolean[] columnTintCacheable; // per state, precomputed at build (R-112, ruling Q11)
    private static final AtomicLong BLOCK_COLOR_REGISTRATIONS = new AtomicLong();
    private long blockColorRegistration;
    private int blockColorMapSize; // handler-map size the array above was computed against; -1 = map unread
    private final boolean[] dynamicModel;  // per state: model reads the extended state (R-143)
    private final boolean[] pillarState;   // per state: shows a CTM mod pillar texture (#2006)
    private final boolean[] positionOffset; // per state: the block shifts its model by position
    private final int[] boardFlags;        // precomputed packed SectionMesher.buildBoards flags per state
    // Per-state block registry name ("namespace:path", or "" when the block has none),
    // resolved once at table build through one canonical string per block identity. The
    // CTM face and neighbour probes read this immutable array on mesh workers; resolving
    // per call allocated a fresh String from ResourceLocation.toString() every time (#6817).
    private final String[] ctmBlockNames;
    private final Tables tables;
    private final org.soutalab.facet.shader.block_rendering.BlockRenderingSettings packSettings;
    private final float ambientOcclusionLevel;
    // 0 = unbuilt, 1 = built on demand. Atomic so the background row warmer's
    // release-store publishes the row's table writes to the render thread's
    // acquire-load in isRowPopulated (q-facet-v040-1362).
    private final java.util.concurrent.atomic.AtomicIntegerArray rowPopulated;
    private final java.util.concurrent.atomic.AtomicIntegerArray populateQueued;
    private final java.util.concurrent.atomic.AtomicReferenceArray<StateQuads> stateQuads;
    /**
     * Published immutable row per state. A reader reads this slot once into a local and
     * then reads only that immutable row, so concurrent eviction/repopulation can never
     * expose a reset or half-written row to a mesh/scanner worker.
     */
    private final java.util.concurrent.atomic.AtomicReferenceArray<StateRow> stateRows;
    private final it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet quadLru =
            new it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet();
    private long residentQuadBytes;
    private final java.util.concurrent.atomic.AtomicLong currentEpoch;
    /** Test seam for the baked-model lookup (production resolves the client's baked model). */
    private java.util.function.Function<IBlockState, IBakedModel> rowModelLookup = ForgeBlockFaceData::modelFor;
    private long populatedRowsCount;
    private long evictedQuadRowsCount;
    // FACET_BAKE_CENSUS accumulation (q-facet-shadow-0042): the lazy build has no
    // eager pool to total at build() time, so populateStateRow adds each state's
    // quad count and its markDuplicateQuads result into these counters the first
    // time the state is populated. bakeCensusCounted is deliberately separate
    // from rowPopulated: eviction clears rowPopulated and the state is later
    // re-populated, but its quads must count toward the census only once.
    private long bakeCensusTotalQuads;
    private long bakeCensusDuplicateQuads;
    private long bakeCensusEncounteredStates;
    private final boolean[] bakeCensusCounted;
    private long bakeCensusLastPrintedPopulatedRows;
    /** Whether the end-of-run final census has printed for this table's current world lifecycle. */
    private boolean bakeCensusFinalPrinted;
    private long rescueCensusLastPrintedPopulatedRows;
    private int rescueCensusLastPrintedCandidates = -1;

    /** Populated-row cadence at which populateStateRow re-prints the bake census line. */
    static final long BAKE_CENSUS_REPRINT_ROWS = 1000L;

    /**
     * Structural upper bound on resident general-quad arrays across all lazily populated states.
     * When exceeded, cold states not touched within {@link #EVICT_EPOCH_GRACE} lookups are evicted
     * oldest-first and transparently re-populated on demand if seen again.
     */
    static final long MAX_RESIDENT_QUAD_BYTES = 64L * 1024L * 1024L;
    static final long EVICT_EPOCH_GRACE = 256L;

    /** Reusable client-thread scratch buffers for on-demand single-state {@link #populateStateRow}. */
    private final FloatArrayList rowPositions = new FloatArrayList();
    private final IntArrayList rowMeta = new IntArrayList();
    private final IntArrayList rowUvs = new IntArrayList();
    private final FloatArrayList rowAtlasUvs = new FloatArrayList();
    private final IntArrayList rowNeedsCorrection = new IntArrayList();
    private final ByteArrayList rowCullFaces = new ByteArrayList();
    private final ByteArrayList rowLayerFaces = new ByteArrayList();
    private final IntArrayList rowTintScratch = new IntArrayList();

    /** Immutable per-state general quad slice, published lock-free to mesher workers. */
    static final class StateQuads {
        final float[] positions;
        final int[] meta;
        final int[] uvs;
        final byte[] cullFaces;
        final byte[] layerFaces;
        final byte[] duplicates;
        final int count;
        /** {@link BlockFaceData#generalVariants}. */
        final int[] variants;
        final int approxBytes;
        volatile long lastUsedEpoch;

        StateQuads(float[] positions, int[] meta, int[] uvs, byte[] cullFaces, byte[] layerFaces,
                   byte[] duplicates, int count, int[] variants, long epoch) {
            this.positions = positions;
            this.meta = meta;
            this.uvs = uvs;
            this.cullFaces = cullFaces;
            this.layerFaces = layerFaces;
            this.duplicates = duplicates;
            this.count = count;
            this.variants = variants;
            this.approxBytes = positions.length * 4 + meta.length * 4 + uvs.length * 4
                    + cullFaces.length + layerFaces.length + duplicates.length
                    + (variants == null ? 0 : variants.length * 4) + 128;
            this.lastUsedEpoch = epoch;
        }

        /** Copies quad {@code quadIndex} into {@code out}; callers pin this slice for the cell. */
        void readInto(int quadIndex, BlockFaceData.ModelQuadView out) {
            if (quadIndex < 0 || quadIndex >= count) {
                return;
            }
            System.arraycopy(positions, quadIndex * 12, out.positions, 0, 12);
            out.textureIndex = meta[quadIndex * 4];
            out.normalPacked = meta[quadIndex * 4 + 1];
            out.tintIndex = meta[quadIndex * 4 + 2];
            int shadeWord = meta[quadIndex * 4 + 3];
            out.shade = shadeWord & 0xFF;
            out.alpha = (shadeWord >>> 8) & 0xFF;
            out.bakedLight = (shadeWord >>> 16) & 0xFF;
            System.arraycopy(uvs, quadIndex * 4, out.uvPacked, 0, 4);
            out.cullFace = cullFaces[quadIndex];
            out.layerFace = layerFaces[quadIndex];
        }

        boolean isDuplicate(int quadIndex) {
            return quadIndex >= 0 && quadIndex < duplicates.length && duplicates[quadIndex] != 0;
        }
    }

    /**
     * Immutable snapshot of one state's lazily populated face and scalar row. A
     * published row is never reset or mutated in place: repopulation builds a fresh
     * row from the staging {@link Tables} and swaps the slot atomically, and eviction
     * only drops the separate {@link StateQuads} reference. A mesh worker that reads
     * this row once into a local therefore observes one complete, stable row for the
     * whole build, whatever the caches do concurrently.
     */
    static final class StateRow {
        static final int FACE_STRIDE = 6;
        static final int FACE_TEXTURE = 0;
        static final int FACE_CELL = 1;
        static final int FACE_TINT = 2;
        static final int FACE_OVERLAY_TEXTURE = 3;
        static final int FACE_OVERLAY_CELL = 4;
        static final int FACE_OVERLAY_TINT = 5;
        static final int BYTE_STRIDE = 3;
        static final int BYTE_ALPHA = 0;
        static final int BYTE_OVERLAY_ALPHA = 1;
        static final int BYTE_VARIANT = 2;

        final boolean air;
        final boolean fullCube;
        final int occludesMask;
        final int sideSolidMask;
        final boolean cullsSame;
        final int sameBlockGroup;
        final int liquidGroup;
        final int layer;
        final boolean leaves;
        final boolean liquid;
        final float fluidHeight;
        final boolean fluidFullLevel;
        final boolean solidMaterial;
        final int fluidAlpha;
        final int fluidColor;
        final boolean noGreedy;
        final short mcEntity;
        final float aoValue;
        final boolean modelAo;
        final boolean translucent;
        final int lightEmission;
        final boolean dynamicModel;
        final boolean pillarState;
        final boolean positionOffset;
        final boolean neighborBrightness;
        final boolean hasQuads;
        final int boardFlags;
        final int[] faceInts;
        final byte[] faceBytes;
        final FaceLook[][] faceLooks;
        final int faceGeneralMask;

        StateRow(Tables t, int id, boolean hasQuads, int boardFlags) {
            this.air = t.air != null && t.air[id];
            this.fullCube = t.fullCube != null && t.fullCube[id];
            int occludesMask = 0;
            int sideSolidMask = 0;
            int generalMask = 0;
            int[] faceInts = new int[TerrainDirs.COUNT * FACE_STRIDE];
            byte[] faceBytes = new byte[TerrainDirs.COUNT * BYTE_STRIDE];
            FaceLook[][] looks = new FaceLook[TerrainDirs.COUNT][];
            int faceBase = id * TerrainDirs.COUNT;
            for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
                int slot = faceBase + dir;
                if (t.occludes != null && t.occludes[slot]) {
                    occludesMask |= 1 << dir;
                }
                if (t.sideSolid != null && t.sideSolid[slot]) {
                    sideSolidMask |= 1 << dir;
                }
                int i = dir * FACE_STRIDE;
                faceInts[i + FACE_TEXTURE] = t.faceTexture != null ? t.faceTexture[slot] : 0;
                faceInts[i + FACE_CELL] = t.faceCell != null ? t.faceCell[slot] : 0;
                faceInts[i + FACE_TINT] = t.faceTintIndices != null ? t.faceTintIndices[slot] : -1;
                faceInts[i + FACE_OVERLAY_TEXTURE] =
                        t.faceOverlayTexture != null ? t.faceOverlayTexture[slot] : -1;
                faceInts[i + FACE_OVERLAY_CELL] =
                        t.faceOverlayCell != null ? t.faceOverlayCell[slot] : 0;
                faceInts[i + FACE_OVERLAY_TINT] =
                        t.faceOverlayTintIndices != null ? t.faceOverlayTintIndices[slot] : -1;
                int b = dir * BYTE_STRIDE;
                faceBytes[b + BYTE_ALPHA] =
                        t.faceAlpha != null ? t.faceAlpha[slot] : (byte) 0xFF;
                faceBytes[b + BYTE_OVERLAY_ALPHA] =
                        t.faceOverlayAlpha != null ? t.faceOverlayAlpha[slot] : (byte) 0xFF;
                faceBytes[b + BYTE_VARIANT] =
                        t.faceVariantClass != null ? t.faceVariantClass[slot] : 0;
                looks[dir] = t.faceLooks != null ? t.faceLooks[slot] : null;
                if (t.faceGeneral != null && t.faceGeneral[slot]) {
                    generalMask |= 1 << dir;
                }
            }
            this.occludesMask = occludesMask;
            this.sideSolidMask = sideSolidMask;
            this.cullsSame = t.cullsSame != null && t.cullsSame[id];
            this.sameBlockGroup = t.sameBlockGroup != null ? t.sameBlockGroup[id] : 0;
            this.liquidGroup = t.liquidGroup != null ? t.liquidGroup[id] & 0xFF : 0;
            this.layer = t.layer != null ? t.layer[id] & 0xFF : TerrainLayer.SOLID.ordinal();
            this.leaves = t.leaves != null && t.leaves[id];
            this.liquid = t.liquid != null && t.liquid[id];
            this.fluidHeight = t.fluidHeight != null ? t.fluidHeight[id] : 0.0f;
            this.fluidFullLevel = t.fluidFullLevel != null && t.fluidFullLevel[id];
            this.solidMaterial = t.solidMaterial != null && t.solidMaterial[id];
            this.fluidAlpha = t.fluidAlpha != null ? t.fluidAlpha[id] & 0xFF : 255;
            this.fluidColor = t.fluidColor != null ? t.fluidColor[id] : 0xFFFFFF;
            this.noGreedy = t.noGreedy != null && t.noGreedy[id];
            this.mcEntity = t.mcEntity != null ? t.mcEntity[id] : 0;
            this.aoValue = t.aoValue != null ? t.aoValue[id] : 1.0f;
            this.modelAo = t.modelAo == null || t.modelAo[id];
            this.translucent = t.translucent != null && t.translucent[id];
            this.lightEmission = t.lightEmission != null ? t.lightEmission[id] & 0xFF : 0;
            this.dynamicModel = t.dynamicModel != null && t.dynamicModel[id];
            this.pillarState = t.pillarState != null && t.pillarState[id];
            this.positionOffset = t.positionOffset != null && t.positionOffset[id];
            this.neighborBrightness = t.neighborBrightness != null && t.neighborBrightness[id];
            this.hasQuads = hasQuads;
            this.boardFlags = boardFlags;
            this.faceInts = faceInts;
            this.faceBytes = faceBytes;
            this.faceLooks = looks;
            this.faceGeneralMask = generalMask;
        }

        boolean occludes(int dir) {
            return dir >= 0 && dir < TerrainDirs.COUNT && (occludesMask & (1 << dir)) != 0;
        }

        boolean sideSolid(int dir) {
            return dir >= 0 && dir < TerrainDirs.COUNT && (sideSolidMask & (1 << dir)) != 0;
        }

        boolean faceEscapes(int dir) {
            return dir >= 0 && dir < TerrainDirs.COUNT && (faceGeneralMask & (1 << dir)) != 0;
        }

        int faceInt(int dir, int field) {
            return faceInts[dir * FACE_STRIDE + field];
        }

        int faceByte(int dir, int field) {
            return faceBytes[dir * BYTE_STRIDE + field] & 0xFF;
        }
    }

    private ForgeBlockFaceData(AtlasSpriteIndex sprites, Tables tables,
                               @org.jetbrains.annotations.Nullable
                               org.soutalab.facet.shader.block_rendering.BlockRenderingSettings packSettings) {
        this.sprites = sprites;
        this.tables = tables;
        this.packSettings = packSettings;
        this.ambientOcclusionLevel = resolveAmbientOcclusionLevel(packSettings);
        this.states = tables.statesList;
        this.stateIds = tables.stateIds;
        this.resolvesActual = tables.resolvesActual;
        this.stateCount = tables.size;
        this.rowPopulated = new java.util.concurrent.atomic.AtomicIntegerArray(tables.size);
        this.populateQueued = new java.util.concurrent.atomic.AtomicIntegerArray(tables.size);
        this.bakeCensusCounted = new boolean[tables.size];
        this.stateQuads = new java.util.concurrent.atomic.AtomicReferenceArray<>(tables.size);
        this.stateRows = new java.util.concurrent.atomic.AtomicReferenceArray<>(tables.size);
        this.currentEpoch = new java.util.concurrent.atomic.AtomicLong();
        this.rowModelLookup = ForgeBlockFaceData::modelFor;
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
        this.fluidHeight = tables.fluidHeight;
        this.fluidFullLevel = tables.fluidFullLevel;
        this.solidMaterial = tables.solidMaterial;
        this.fluidAlpha = tables.fluidAlpha;
        this.fluidColor = tables.fluidColor;
        this.noGreedy = tables.noGreedy;
        this.mcEntity = tables.mcEntity;
        this.aoValue = tables.aoValue;
        this.modelAo = tables.modelAo;
        this.translucent = tables.translucent;
        this.lightEmission = tables.lightEmission;
        this.faceTexture = tables.faceTexture;
        this.faceCell = tables.faceCell;
        this.faceTintIndices = tables.faceTintIndices;
        this.faceAlpha = tables.faceAlpha;
        this.faceOverlayTexture = tables.faceOverlayTexture;
        this.faceOverlayCell = tables.faceOverlayCell;
        this.faceOverlayTintIndices = tables.faceOverlayTintIndices;
        this.faceOverlayAlpha = tables.faceOverlayAlpha;
        this.faceVariantClass = tables.faceVariantClass;
        this.faceLooks = tables.faceLooks;
        this.faceGeneral = tables.faceGeneral;
        this.tintIndices = tables.tintIndices;
        this.dynamicTintSets = new java.util.concurrent.atomic.AtomicReferenceArray<>(tables.size);
        this.neighborBrightness = tables.neighborBrightness;
        this.columnTintCacheable = tables.columnTintCacheable;
        this.blockColorMapSize = tables.blockColorMapSize;
        this.blockColorRegistration = tables.blockColorRegistration;
        this.dynamicModel = tables.dynamicModel;
        this.pillarState = tables.pillarState;
        this.positionOffset = tables.positionOffset;
        this.boardFlags = precomputeBoardFlags(tables);
        this.ctmBlockNames = precomputeCtmBlockNames(tables);
        this.terrainCtm = CtmAtlas.bind(sprites, this);
    }

    private static int[] precomputeBoardFlags(Tables t) {
        int n = t.size;
        int[] out = new int[n];
        for (int s = 0; s < n; s++) {
            out[s] = computeBoardFlags(t, s);
        }
        return out;
    }

    /**
     * Resolves each dense state's block registry name once at table build: one immutable
     * {@code "namespace:path"} string per distinct block identity, shared by every state
     * of the block, or {@code ""} when the block has no registry name. A table rebuilt on
     * a pack or registry change computes its own array, so nothing stale is carried across
     * table generations, and the published array is read-only on mesh workers.
     */
    private static String[] precomputeCtmBlockNames(Tables tables) {
        if (tables.size <= 0) {
            return new String[0];
        }
        String[] names = new String[tables.size];
        List<IBlockState> states = tables.statesList;
        if (states == null) {
            Arrays.fill(names, "");
            return names;
        }
        IdentityHashMap<Block, String> byBlock = new IdentityHashMap<>();
        int count = Math.min(tables.size, states.size());
        for (int id = 0; id < count; id++) {
            IBlockState state = states.get(id);
            Block block = state == null ? null : state.getBlock();
            if (block == null) {
                names[id] = "";
                continue;
            }
            String name = byBlock.get(block);
            if (name == null) {
                var location = block.getRegistryName();
                name = location == null ? "" : location.toString();
                byBlock.put(block, name);
            }
            names[id] = name;
        }
        Arrays.fill(names, count, tables.size, "");
        return names;
    }

    /**
     * Packs the per-state board flags consumed by {@link SectionMesher#buildBoards} for state {@code s}.
     * Called both at construction time and inside {@link #populateStateRow} (before the release-store on
     * {@link #rowPopulated}) so lazily populated rows publish non-zero flags instead of staying at 0.
     */
    static int computeBoardFlags(Tables t, int s) {
        if (s == BlockFaceData.AIR || (t.air != null && t.air[s])) {
            return BlockFaceData.BOARD_IS_AIR;
        }
        int flags = 0;
        if (t.occludes != null) {
            int base = s * TerrainDirs.COUNT;
            for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
                if (t.occludes[base + dir]) {
                    flags |= 1 << dir;
                }
            }
        }
        if (t.fullCube != null && t.fullCube[s]) {
            int lay = t.layer != null ? (t.layer[s] & BlockFaceData.BOARD_LAYER_MASK) : 0;
            flags |= BlockFaceData.BOARD_FULL_CUBE | (lay << BlockFaceData.BOARD_LAYER_SHIFT);
        }
        if (t.leaves != null && t.leaves[s]) {
            flags |= BlockFaceData.BOARD_LEAVES;
        }
        if (t.cullsSame != null && t.cullsSame[s]) {
            flags |= BlockFaceData.BOARD_CULLS_SAME;
        }
        if (t.noGreedy != null && t.noGreedy[s]) {
            flags |= BlockFaceData.BOARD_NO_GREEDY;
        }
        if ((t.generalCount != null && t.generalCount[s] > 0)
                || (t.fluidHeight != null && t.fluidHeight[s] > 0.0f)
                || (t.dynamicModel != null && t.dynamicModel[s])) {
            flags |= BlockFaceData.BOARD_HAS_GENERAL;
        }
        return flags;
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
    static Reference2IntOpenHashMap<IBlockState> denseStateIds(List<IBlockState> states) {
        Reference2IntOpenHashMap<IBlockState> ids = new Reference2IntOpenHashMap<>(states.size());
        ids.defaultReturnValue(-1);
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
        for (String name : new String[]{"func_176221_a", "getActualState"}) {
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
     * Whether the state's baked model can read a per-cell extended state: the state
     * renders through the block-model path AND either:
     * <ul>
     *   <li>the block's state container is an {@link ExtendedBlockState} declaring at
     *   least one unlisted property (the structural Forge signal), or</li>
     *   <li>defensively probing {@code Block.getExtendedState(state, STUB_ACCESS, BlockPos.ORIGIN)}
     *   returns a distinct {@link IExtendedBlockState} instance (a block that assembles
     *   its own extended state over a plain {@link BlockStateContainer}) other than
     *   CTM's empty wrapper, or</li>
     *   <li>the baked model (including any weighted variant) belongs to CTM and
     *   needs the extended state from the live world.</li>
     * </ul>
     * The render-type gate keeps TESR-only and invisible states on their own paths -
     * their models are never consulted by the game either - and fluid states on the
     * fluid path, whose surfaces Facet synthesises rather than bakes. The probe is
     * the fallback for models without a known need for live context.
     */
    static boolean isDynamicModelState(IBlockState state, IBakedModel model) {
        // CodeChickenLib custom render types (item 31, q-1149): FMP's multipart
        // block answers a registry-created EnumBlockRenderType, neither MODEL
        // nor LIQUID, so recordsGeometry kept it out of the pool and nothing
        // ever drew its parts - wire and microblock presented invisible while
        // the ordinary block and lamp beside them drew. Vanilla draws such a
        // state by calling the CCL registry's handler into the chunk buffer
        // per render layer; the geometry is a function of the cell's tile
        // entity, so the state belongs on the per-cell dynamic capture path,
        // whose CCL branch replays that handler (see captureCclCell).
        if (cclHandles(state.getRenderType())) {
            return true;
        }
        if (state.getRenderType() != EnumBlockRenderType.MODEL) {
            return false;
        }
        BlockStateContainer container = state.getBlock().getBlockState();
        if (container instanceof ExtendedBlockState
                && !((ExtendedBlockState) container).getUnlistedProperties().isEmpty()) {
            return true;
        }
        return isCtmContextModel(model) || returnsDistinctExtendedState(state);
    }

    /**
     * Whether the baked model is, or wraps, CTM's context model
     * (ConnectedTexturesMod, the {@code team.chisel.ctm} baked-model family).
     * CTM does not declare its per-cell inputs through the block-state
     * container: its coremod transformer rewrites
     * {@code Block.getExtendedState} so every state arrives at the model
     * wrapped in CTM's own extended state carrying the world and position, and
     * the model answers quads for THAT context (the connected-tile remapping).
     * The container test above therefore cannot see a CTM state's per-cell
     * nature - Chisel's blocks use a plain container - and a pooled bake calls
     * the model with the bare registry state, which it answers with its
     * context-less fallback quads (declared sprite missingno, faces split 2x2,
     * default-tile UVs; measured on the Neeyo subset leg, q-facet-v040-0126:
     * 768 such quads, all from Chisel temple states, rendered for every cell).
     * The GL reference re-asks per chunk with the extended state, so a CTM
     * state belongs on the dynamic capture path, whose
     * {@link #captureDynamicCell} resolves {@code getExtendedState} against the
     * live world exactly as the reference does. Detection is by class-hierarchy
     * name: Facet carries no compile dependency on CTM, and the family root is
     * the load-bearing name (every CTM context model extends it, directly or
     * through CTM's own subclasses).
     * <p>
     * The hierarchy test alone is not enough: a blockstate whose variant is a
     * LIST of models is wrapped by Forge's variant machinery in a composite
     * model (WeightedBakedModel, MultipartBakedModel, Forge's MultiModel)
     * whose own hierarchy carries no CTM name, so the CTM models inside stayed
     * pooled (bdisc6 leg residual, q-facet-v040-0134: candidates=96, all from
     * Chisel temple/templemossy cobble-0 and plate-cracked-0 - the only two
     * temple variants declared as multi-model lists). The predicate therefore
     * also unwraps composite models: it walks the model's reachable submodels
     * (fields holding models, collections and maps of models, and the entry
     * objects of weighted lists) by structure, never by field name, so SRG
     * field renaming cannot break it. Quads and sprites are leaves - they
     * never contain a submodel - and are not descended into.
     */
    static boolean isCtmContextModel(IBakedModel model) {
        return model != null && containsCtmContextModel(model,
                Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>()), 0);
    }

    /** Deepest wrapper nesting the unwrap follows; real variant composites nest at most twice. */
    private static final int MAX_MODEL_WRAPPER_DEPTH = 8;

    private static boolean containsCtmContextModel(Object node, Set<Object> seen, int depth) {
        if (node == null || depth > MAX_MODEL_WRAPPER_DEPTH || !seen.add(node)) {
            return false;
        }
        if (isCtmType(node.getClass())) {
            return true;
        }
        // An unbaked model or the model loader is never a submodel the baked model draws. Without
        // VintageFix, Forge's plain baked model (VanillaModelWrapper$1) links to its unbaked model,
        // and that to the ModelLoader holding every model of the game, CTM mod models included.
        if (node instanceof net.minecraftforge.client.model.IModel
                || node instanceof net.minecraft.client.renderer.block.model.ModelBakery) {
            return false;
        }
        if (node instanceof Map) {
            for (Object value : ((Map<?, ?>) node).values()) {
                if (containsCtmContextModel(value, seen, depth + 1)) {
                    return true;
                }
            }
            return false;
        }
        if (node instanceof Iterable) {
            for (Object value : (Iterable<?>) node) {
                if (containsCtmContextModel(value, seen, depth + 1)) {
                    return true;
                }
            }
            return false;
        }
        if (node instanceof Object[]) {
            for (Object value : (Object[]) node) {
                if (containsCtmContextModel(value, seen, depth + 1)) {
                    return true;
                }
            }
            return false;
        }
        if (node instanceof IBakedModel || isModelHolder(node.getClass())) {
            return unwrapModelFields(node, seen, depth);
        }
        return false;
    }

    private static boolean isCtmType(Class<?> type) {
        for (; type != null; type = type.getSuperclass()) {
            if (type.getName().startsWith("team.chisel.ctm.")) {
                return true;
            }
        }
        return false;
    }

    /**
     * A non-model object that can carry submodels in its fields: the entry
     * objects of composite models (WeightedBakedModel's weighted entries and
     * their kin). Identified by package, the same structural style as the CTM
     * family test - vanilla and Forge model classes live in these two trees.
     */
    private static boolean isModelHolder(Class<?> type) {
        String name = type.getName();
        return name.startsWith("net.minecraft.client.renderer.block.model.")
                || name.startsWith("net.minecraftforge.client.model.");
    }

    private static boolean unwrapModelFields(Object node, Set<Object> seen, int depth) {
        for (Class<?> type = node.getClass(); type != null && type != Object.class;
             type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())
                        || field.getType().isPrimitive()) {
                    continue;
                }
                Object value;
                try {
                    field.setAccessible(true);
                    value = field.get(node);
                } catch (RuntimeException | IllegalAccessException e) {
                    continue;
                }
                if (value == null || value instanceof BakedQuad
                        || value instanceof TextureAtlasSprite) {
                    continue;
                }
                if (containsCtmContextModel(value, seen, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether the block answers the probe with an extended state of its own.
     * CTM's transformer wraps the answer of every {@code Block.getExtendedState}
     * in {@code CTMExtendedState}, so with CTM installed a distinct answer alone
     * holds for stone and bedrock too. That wrapper forwards the wrapped state's
     * unlisted properties and declares none when there are none; what it adds
     * beyond them (the world and position) is read only by CTM's own models,
     * which {@link #isCtmContextModel} detects. An empty one is therefore no
     * signal, and one that forwards properties still is.
     */
    private static boolean returnsDistinctExtendedState(IBlockState state) {
        try {
            IBlockState extended = state.getBlock().getExtendedState(
                    state, STUB_ACCESS, BlockPos.ORIGIN);
            return extended != state && extended instanceof IExtendedBlockState answer
                    && !(isCtmType(answer.getClass()) && answer.getUnlistedNames().isEmpty());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * The dense table id of a registered block state, or -1 when the state is not one
     * of the table's rows - a state assembled outside the registry's valid-state lists
     * (a mod's actual state carrying unlisted properties, say). Callers degrade to the
     * stored state's row for those, never to air.
     */
    public int idOfState(IBlockState state) {
        int id = stateIds.getInt(state);
        if (id < 0) {
            return -1;
        }
        ensurePopulated(id);
        return id;
    }

    /**
     * The dense table id of a registered block state, or -1, WITHOUT populating
     * its lazy row. The cold-fill warm split (item 21, q-facet-v040-1321) scans a
     * neighbourhood's palettes with this so it can price the unpopulated rows
     * before the capture pays for them all inside one frame's stAsync span;
     * every other caller wants {@link #idOfState}, whose population guarantee
     * the mesher relies on.
     */
    int denseIdOfState(IBlockState state) {
        return stateIds.getInt(state);
    }

    /** Whether state {@code id}'s lazy row is already populated. */
    boolean isRowPopulated(int id) {
        return id >= 0 && id < stateCount && rowPopulated.get(id) != 0;
    }

    /**
     * The background row warmer (q-facet-v040-1362): one daemon thread that
     * populates lazy rows off the render thread. Measured on the agera join
     * leg, a single cold row's populate burned ~90 ms of render-thread CPU
     * (stWarmRow p95 93.9 ms, worst 107.8 ms, frames=200 window), so no
     * per-frame budget on the render thread can bound it - the deadline
     * check runs before the row, and the row itself is the spike. Vanilla
     * chunk meshing already calls model getQuads on worker threads, so row
     * population has the same thread precedent. populateStateRow stays
     * synchronized, so rows still populate one at a time; only the seat
     * moves. Sections whose rows are cold defer until the warmer lands
     * them, trading load-in wall time for frame smoothness.
     */
    private static final java.util.concurrent.ExecutorService ROW_WARMER =
            java.util.concurrent.Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "facet-row-warmer");
                thread.setDaemon(true);
                thread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
                return thread;
            });

    /**
     * Queues state {@code id}'s row for background population if it is cold
     * and not already queued. Returns immediately; {@link #isRowPopulated}
     * answers when the row has landed.
     */
    void requestPopulate(int id) {
        if (id < 0 || id >= stateCount || rowPopulated.get(id) != 0) {
            return;
        }
        if (!populateQueued.compareAndSet(id, 0, 1)) {
            return;
        }
        ROW_WARMER.execute(() -> {
            try {
                populateRow(id);
            } catch (Throwable ignored) {
                // A throwing row stays cold; the next warm scan re-queues it
                // and the capture path surfaces the failure as before.
            } finally {
                populateQueued.set(id, 0);
            }
        });
    }

    /** Populates state {@code id}'s lazy row now (the warmer's one-row unit). */
    void populateRow(int id) {
        long start = System.nanoTime();
        ensurePopulated(id);
        long ms = (System.nanoTime() - start) / 1_000_000L;
        if (ms >= 2) {
            System.out.println("[Facet] FACET_SLOW_ROW id=" + id + " ms=" + ms
                    + " state=" + (id >= 0 && id < states.size() ? states.get(id) : null));
        }
    }

    /**
     * Ensures state {@code id}'s face table row and general quads are populated on demand.
     * Called on the client thread from {@link #idOfState(IBlockState)} before any snapshot
     * referencing {@code id} is handed to background mesher workers.
     */
    private void ensurePopulated(int id) {
        if (id < 0 || id >= stateCount) {
            return;
        }
        long epoch = nextEpoch();
        java.util.concurrent.atomic.AtomicReferenceArray<StateQuads> quadsRef = this.stateQuads;
        StateQuads existing = quadsRef != null ? quadsRef.get(id) : null;
        // Read the published quad slot before the populated marker: eviction clears the
        // marker before clearing the slot, so a stale marker cannot pair with a cleared
        // slot here. A published row that expects quads is not ready with an empty slot.
        boolean populated = rowPopulated == null || rowPopulated.get(id) != 0;
        if (populated && rowReadyForRead(id, existing)) {
            if (existing != null) {
                existing.lastUsedEpoch = epoch;
                if (quadLru != null) {
                    synchronized (quadLru) {
                        quadsRef = this.stateQuads;
                        StateQuads current = quadsRef != null ? quadsRef.get(id) : null;
                        if (current == existing) {
                            quadLru.addAndMoveToLast(id);
                        }
                    }
                }
            }
            return;
        }
        populateStateRow(id, epoch);
    }

    /**
     * Whether a populated row's published state is consistent with its quad slot.
     * Under the eviction order (cold marker first, then slot cleared), reading the
     * slot before the marker makes the pair a valid snapshot; a row with
     * {@code hasQuads} but no slice must still be rebuilt.
     */
    private boolean rowReadyForRead(int id, StateQuads quads) {
        if (quads != null) {
            return true;
        }
        java.util.concurrent.atomic.AtomicReferenceArray<StateRow> rows = this.stateRows;
        if (rows == null) {
            // Relaxed hand-wired fixtures without the published-row store keep the
            // historical marker-only contract.
            return true;
        }
        StateRow row = rows.get(id);
        return row == null || !row.hasQuads;
    }

    /** Monotonic eviction epoch; hand-wired fixtures without the constructor get zero. */
    private long nextEpoch() {
        java.util.concurrent.atomic.AtomicLong epoch = currentEpoch;
        return epoch != null ? epoch.incrementAndGet() : 0L;
    }

    /**
     * Whether a row marked populated actually lost its expected general-quad slice
     * (a stale read racing eviction, or a repaired half-published state). Such a row
     * must be rebuilt instead of being treated as a quadless row.
     */
    private boolean quadsMissingForPopulatedRow(int id) {
        java.util.concurrent.atomic.AtomicReferenceArray<StateRow> rows = this.stateRows;
        java.util.concurrent.atomic.AtomicReferenceArray<StateQuads> quads = this.stateQuads;
        if (rows == null || quads == null) {
            return false;
        }
        StateRow row = rows.get(id);
        return row != null && row.hasQuads && quads.get(id) == null;
    }

    /**
     * Reads state {@code state}'s published immutable row once into a local. A
     * published row is never mutated after publication, so concurrent eviction or
     * repopulation can only swap the slot, never tear the row. States not yet
     * published (cold, or relaxed test fixtures without the row store) answer null
     * and fall back to the directly constructed staging arrays, preserving the
     * historical read-only accessor contract.
     */
    private StateRow row(int state) {
        if (state < 0 || state >= stateCount) {
            return null;
        }
        java.util.concurrent.atomic.AtomicReferenceArray<StateRow> rows = this.stateRows;
        return rows != null ? rows.get(state) : null;
    }

    /**
     * Reads the published immutable general-quad slice for {@code state}, rebuilding
     * it off the immutable row when the byte cap evicted it. A worker pinning the
     * returned reference keeps that complete slice alive through its whole cell/state
     * loop even if eviction clears the cache slot concurrently.
     */
    private StateQuads quadsForRead(int state) {
        if (state < 0 || state >= stateCount) {
            return null;
        }
        java.util.concurrent.atomic.AtomicReferenceArray<StateQuads> quadsRef = this.stateQuads;
        if (quadsRef == null) {
            return null;
        }
        StateQuads quads = quadsRef.get(state);
        if (quads != null) {
            return quads;
        }
        java.util.concurrent.atomic.AtomicReferenceArray<StateRow> rows = this.stateRows;
        if (rows == null) {
            return null;
        }
        StateRow row = rows.get(state);
        if (row == null) {
            // Cold or relaxed fixture: preserve the historical accessor answer
            // instead of populating/blocking inside a read path.
            return null;
        }
        if (!row.hasQuads) {
            return null;
        }
        // The immutable row expects quads (published before rowPopulated was set),
        // so an empty slot means eviction or a concurrent repopulation: rebuild and
        // capture the slice under the same monitor that publishes and evicts rows.
        return rebuildPinnedQuads(state);
    }

    /**
     * Rebuilds a missing general-quad slice under the population/eviction monitor and
     * returns the slice captured while still holding it. Re-reading the cache slot
     * after releasing the monitor would let a concurrent eviction clear it in between
     * and hand a row whose immutable row has {@code hasQuads} a null pin.
     */
    private synchronized StateQuads rebuildPinnedQuads(int state) {
        java.util.concurrent.atomic.AtomicReferenceArray<StateQuads> quadsRef = this.stateQuads;
        if (quadsRef == null) {
            return null;
        }
        StateQuads quads = quadsRef.get(state);
        if (quads != null) {
            return quads;
        }
        java.util.concurrent.atomic.AtomicReferenceArray<StateRow> rows = this.stateRows;
        StateRow row = rows != null ? rows.get(state) : null;
        if (row == null || !row.hasQuads) {
            return null;
        }
        populateStateRow(state, nextEpoch());
        return quadsRef.get(state);
    }

    /** Worker-side pin of one state's immutable general-quad slice. */
    StateQuads pinGeneralQuads(int state) {
        return quadsForRead(state);
    }

    /**
     * Publishes row {@code id}'s recomputed board flags into the derived cache,
     * before the caller's release-store on {@code rowPopulated} so a reader that
     * observes the row as populated also observes its flags. The cache is
     * constructor-built in production; a hand-wired table (the cold/warm
     * contract fixtures allocate this class without its constructor) carries
     * no cache array, and that absence must not block row publication - the
     * flags are derived data, while {@code rowPopulated} is the contract.
     */
    private void publishBoardFlags(int id, int flags) {
        int[] cache = this.boardFlags;
        if (cache != null) {
            cache[id] = flags;
        }
    }

    private synchronized void populateStateRow(int id, long epoch) {
        if (rowPopulated != null && rowPopulated.get(id) != 0
                && !quadsMissingForPopulatedRow(id)) {
            return;
        }
        IBlockState state = states.get(id);
        if (state == null) {
            tables.air[id] = true;
            publishBoardFlags(id, BlockFaceData.BOARD_IS_AIR);
            if (stateRows != null) {
                stateRows.set(id, new StateRow(tables, id, false, BlockFaceData.BOARD_IS_AIR));
            }
            rowPopulated.set(id, 1);
            return;
        }
        // The staging tables are write buffers, never a published object: the previous
        // row remains readable while a fresh StateRow is built and swapped in at the end.
        // A repopulated row clears its staging face slice so paths that now write fewer
        // fields do not retain stale ones; the published StateRow is untouched. First
        // population keeps the Tables.allocate() defaults (and any pre-filled fixture
        // row); tintIndices is published by reference at the end, never cleared up front.
        int faceBase = id * 6;
        if (stateRows != null && stateRows.get(id) != null) {
            for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
                tables.faceTexture[faceBase + dir] = 0;
                tables.faceCell[faceBase + dir] = 0;
                tables.faceTintIndices[faceBase + dir] = -1;
                tables.faceAlpha[faceBase + dir] = (byte) 0xFF;
                tables.faceOverlayTexture[faceBase + dir] = -1;
                tables.faceOverlayCell[faceBase + dir] = 0;
                tables.faceOverlayTintIndices[faceBase + dir] = -1;
                tables.faceOverlayAlpha[faceBase + dir] = (byte) 0xFF;
                tables.faceVariantClass[faceBase + dir] = 0;
                tables.faceLooks[faceBase + dir] = null;
                tables.faceGeneral[faceBase + dir] = false;
            }
        }
        tables.generalOffset[id] = 0;
        tables.generalCount[id] = 0;
        tables.generalVariants[id] = null;

        rowPositions.clear();
        rowMeta.clear();
        rowUvs.clear();
        rowAtlasUvs.clear();
        rowNeedsCorrection.clear();
        rowCullFaces.clear();
        rowLayerFaces.clear();

        java.util.function.Function<IBlockState, IBakedModel> models = rowModelLookup;
        if (models == null) {
            models = ForgeBlockFaceData::modelFor;
        }
        fillRow(tables, sprites, id, state, rowPositions, rowMeta, rowUvs, rowAtlasUvs,
                rowNeedsCorrection, rowCullFaces, rowLayerFaces, packSettings, models);
        if (terrainCtm != null && tables.faceTexture != null) {
            for (int dir = 0; dir < 6; dir++) {
                terrainCtm.prepareModTiles(tables.faceTexture[id * 6 + dir]);
            }
            // Joined textures a CTM model sets for this state's quads (CtmAtlas.staticCtmParent).
            Map<String, String> pairs = CtmAtlas.statePairs(state);
            if (pairs != null) {
                for (int dir = 0; dir < 6; dir++) {
                    terrainCtm.bindStatePairs(id, tables.faceTexture[id * 6 + dir], pairs);
                }
            }
        }
        if (!rowNeedsCorrection.isEmpty()) {
            correctMisdeclaredSprites(sprites, rowMeta, rowUvs, rowAtlasUvs, rowNeedsCorrection);
        }
        // A state showing a pillar texture on any face, variant look or general quad
        // needs its connection mask recorded by the scanner; its tiles are numbered
        // here, on the population thread, like a face texture's.
        tables.pillarState[id] = false;
        if (terrainCtm != null && terrainCtm.hasPillars) {
            for (int dir = 0; dir < 6 && !tables.pillarState[id]; dir++) {
                tables.pillarState[id] = terrainCtm.isPillarSprite(tables.faceTexture[id * 6 + dir]);
                FaceLook[] looks = tables.faceLooks[id * 6 + dir];
                for (int look = 0; looks != null && look < looks.length && !tables.pillarState[id]; look++) {
                    tables.pillarState[id] = terrainCtm.isPillarSprite(looks[look].texture());
                    if (tables.pillarState[id]) {
                        terrainCtm.prepareModTiles(looks[look].texture());
                    }
                }
            }
            for (int q = 0; q < rowMeta.size() / 4; q++) {
                int texture = rowMeta.getInt(q * 4);
                if (terrainCtm.isPillarSprite(texture)) {
                    tables.pillarState[id] = true;
                    terrainCtm.prepareModTiles(texture);
                }
            }
        }

        int quadCount = tables.generalCount[id];
        int duplicateCount = 0;
        StateQuads builtQuads = null;
        if (quadCount > 0) {
            float[] pos = rowPositions.toFloatArray();
            int[] meta = rowMeta.toIntArray();
            int[] uvs = rowUvs.toIntArray();
            byte[] cull = rowCullFaces.toByteArray();
            byte[] layer = rowLayerFaces.toByteArray();
            byte[] dup = new byte[quadCount];
            int[] variants = tables.generalVariants[id];
            if (variants == null) {
                variants = new int[]{0, quadCount};
            }
            // Variants never meet in one cell, so a quad repeats only within its own variant.
            int marked = 0;
            for (int v = 0; v < variants.length; v += 2) {
                if (variants[v] >= marked) {
                    marked = variants[v] + variants[v + 1];
                    if (variants[v + 1] >= 2) {
                        SpecialFaceCullRules.markDuplicateQuads(pos, meta, uvs, cull, layer,
                                variants[v], variants[v + 1], dup);
                    }
                }
            }
            duplicateCount = countMarked(dup);
            builtQuads = new StateQuads(pos, meta, uvs, cull, layer, dup, quadCount,
                    tables.generalVariants[id], epoch);
        }
        // The bake census counts this state once, on its first population only:
        // a state evicted under the resident byte cap and later re-populated
        // rebuilds the same quads, and counting them again would inflate the
        // total past the number of distinct quads that exist.
        if (!bakeCensusCounted[id]) {
            bakeCensusCounted[id] = true;
            bakeCensusEncounteredStates++;
            bakeCensusTotalQuads += quadCount;
            bakeCensusDuplicateQuads += duplicateCount;
        }

        tables.neighborBrightness[id] = state.useNeighborBrightness();
        rowTintScratch.clear();
        if (tables.fullCube[id]) {
            for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
                addTintIndex(rowTintScratch, tables.faceTintIndices[faceBase + dir]);
                addTintIndex(rowTintScratch, tables.faceOverlayTintIndices[faceBase + dir]);
            }
        }
        if (builtQuads != null) {
            for (int q = 0; q < builtQuads.count; q++) {
                addTintIndex(rowTintScratch, builtQuads.meta[q * 4 + 2]);
            }
        }
        tables.tintIndices[id] = rowTintScratch.isEmpty() ? null : rowTintScratch.toIntArray();
        int flags = computeBoardFlags(tables, id);
        publishBoardFlags(id, flags);
        // Publish the complete row and its quad slice atomically; never reset or write
        // into an object a worker may already hold.
        if (stateRows != null) {
            stateRows.set(id, new StateRow(tables, id, builtQuads != null, flags));
        }
        if (stateQuads != null) {
            stateQuads.set(id, builtQuads);
        }
        rowPopulated.set(id, 1);
        populatedRowsCount++;
        // Population is lazy, so the build-time census line only ever carries
        // the eagerly populated probe states. Re-print the accumulated line on
        // a coarse cadence as rows populate, so a leg log's later lines carry
        // the real totals (the last line is within one cadence of the final
        // count, and the exact totals stay readable via the accessors below).
        if (!bakeCensusFinalPrinted
                && populatedRowsCount - bakeCensusLastPrintedPopulatedRows >= BAKE_CENSUS_REPRINT_ROWS) {
            boolean firstReprint = bakeCensusLastPrintedPopulatedRows == 0L;
            bakeCensusLastPrintedPopulatedRows = populatedRowsCount;
            // First reprint stays; periodic repeats are opt-in (PeriodicLog, default off).
            if (firstReprint || org.soutalab.facet.vulkan.PeriodicLog.enabled()) {
                System.out.println(bakeCensusLine());
            }
        }
        // The belt-rescue branch census: its counters accumulate in appendQuad
        // as rows populate, and without a print seat the instrument never
        // reaches a leg log (found unwired 2026-12-11, N2 acceptance leg
        // q-facet-v040-1075). Print when the candidate count moves, throttled
        // to one line per ten populated rows so a subset scene still leaves a
        // late line and a modpack build does not spam.
        if (rescueCensusCandidates != rescueCensusLastPrintedCandidates
                && populatedRowsCount - rescueCensusLastPrintedPopulatedRows >= 10L) {
            rescueCensusLastPrintedPopulatedRows = populatedRowsCount;
            rescueCensusLastPrintedCandidates = rescueCensusCandidates;
            printRescueCensus();
        }

        if (builtQuads != null) {
            residentQuadBytes += builtQuads.approxBytes;
            if (quadLru != null) {
                synchronized (quadLru) {
                    quadLru.addAndMoveToLast(id);
                    evictColdQuadRowsLocked(id, epoch);
                }
            }
        }
    }

    private void evictColdQuadRowsLocked(int protectId, long epoch) {
        java.util.concurrent.atomic.AtomicReferenceArray<StateQuads> quadsRef = this.stateQuads;
        if (quadsRef == null || quadLru == null) {
            return;
        }
        while (residentQuadBytes > MAX_RESIDENT_QUAD_BYTES && !quadLru.isEmpty()) {
            int oldestId = quadLru.firstInt();
            if (oldestId == protectId) {
                break;
            }
            StateQuads oldest = quadsRef.get(oldestId);
            if (oldest == null) {
                quadLru.removeFirstInt();
                continue;
            }
            if (epoch - oldest.lastUsedEpoch < EVICT_EPOCH_GRACE) {
                break;
            }
            quadLru.removeFirstInt();
            // Cold the row before dropping the published quad slice: a reader that sees
            // the cold marker goes through ensurePopulated, and the published StateRow
            // stays immutable (only its quad slot is cleared). This order lets a
            // lock-free readiness check read the slot before the marker without ever
            // accepting a cleared slot paired with a stale populated bit.
            if (rowPopulated != null) {
                rowPopulated.set(oldestId, 0);
            }
            quadsRef.set(oldestId, null);
            residentQuadBytes -= oldest.approxBytes;
            evictedQuadRowsCount++;
        }
    }

    /** {@return current resident bytes held in lazily populated per-state general quad arrays}. */
    public long residentQuadBytes() {
        return residentQuadBytes;
    }

    /** {@return number of states populated on demand since this table was built}. */
    public long populatedRowsCount() {
        return populatedRowsCount;
    }

    /** {@return number of cold state quad rows evicted under the resident quad byte cap}. */
    public long evictedQuadRowsCount() {
        return evictedQuadRowsCount;
    }

    /**
     * {@return total general quads across every state populated so far, each state
     * counted once on its first population (the FACET_BAKE_CENSUS total)}. Written
     * under the {@code populateStateRow} lock; read on the client thread.
     */
    public long bakeCensusTotalQuads() {
        return bakeCensusTotalQuads;
    }

    /** {@return signed-duplicate quads across every state populated so far, counted as above}. */
    public long bakeCensusDuplicateQuads() {
        return bakeCensusDuplicateQuads;
    }

    /** The FACET_BAKE_CENSUS line over the totals accumulated so far. */
    public String bakeCensusLine() {
        return org.soutalab.facet.impl.model.ModelBakePolicy.censusLine(
                bakeCensusTotalQuads, bakeCensusDuplicateQuads,
                org.soutalab.facet.impl.model.ModelPhaseTrace.lastBakeNanos(),
                org.soutalab.facet.impl.model.ModelPhaseTrace.lastModelTotalNanos());
    }

    /**
     * The end-of-run FACET_BAKE_CENSUS line: the existing {@link #bakeCensusLine()} plus
     * the populated-row count and its population basis. The lazy census totals cover only
     * states actually encountered in this run, not the eager all-registered-states set, so
     * the basis is stated explicitly beside the totals. The build-time probe and periodic
     * reprint lines stay byte-identical.
     */
    public String bakeCensusFinalLine() {
        return bakeCensusLine() + " populatedRowsCount=" + bakeCensusEncounteredStates
                + " populationBasis=encounteredStates";
    }

    /**
     * Prints {@link #bakeCensusFinalLine()} once per world lifecycle, unconditionally:
     * not gated by {@link org.soutalab.facet.vulkan.PeriodicLog} and not gated by
     * {@link #BAKE_CENSUS_REPRINT_ROWS}. Repeated calls are no-ops until
     * {@link #resetFinalBakeCensusLatch()} re-arms the seat for a new world or a fresh
     * table starts with its latch unarmed.
     */
    public synchronized void printFinalBakeCensus() {
        if (bakeCensusFinalPrinted) {
            return;
        }
        bakeCensusFinalPrinted = true;
        System.out.println(bakeCensusFinalLine());
    }

    /** Re-arms the end-of-run census seat when the driver enters a new world lifecycle. */
    synchronized void resetFinalBakeCensusLatch() {
        bakeCensusFinalPrinted = false;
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
     * pack renames resolves to the pack's id space instead of the raw registry id, and
     * a block the pack does not map resolves to UNMAPPED_ID (-1) by specification
     * (form B - no raw-registry-id fallback while a pack is active).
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
        tables.ctmGeneralRules = CtmAtlas.rulesRequiringGeneral(sprites);
        tables.ctmGeneralPairRules = CtmAtlas.pairRulesRequiringGeneral(sprites);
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
        // Lazy on-demand table build: instead of eagerly calling getModelForState/getQuads on
        // all 100k-500k+ block states across a 250-mod pack (which defeats VintageFix's dynamic
        // model baking and retains hundreds of MB of unused quads permanently), build only the
        // lightweight state index and block-level flags here. Each state's baked row and quads
        // are populated on demand on the client thread the first time a chunk references that
        // state, under a bounded LRU resident byte cap (MAX_RESIDENT_QUAD_BYTES).
        resetAxisCellEscapeCensus();
        resetPoolQuadCensus();
        resetRescueCensus();
        tables.blockColorRegistration = BLOCK_COLOR_REGISTRATIONS.get();
        Map<IRegistryDelegate<Block>, IBlockColor> handlers = liveBlockColorMap();
        tables.columnTintCacheable = computeColumnTintCacheable(states, handlers);
        tables.blockColorMapSize = handlers == null ? -1 : handlers.size();
        ForgeBlockFaceData data = new ForgeBlockFaceData(sprites, tables, packSettings);
        // Eagerly populate AIR (id 0) and the six fixed occludes-census probe blocks so
        // FACET_OCCLUDES_CENSUS prints the exact live rows immediately at table build.
        data.ensurePopulated(AIR);
        Block[] probes = {net.minecraft.init.Blocks.LEAVES, net.minecraft.init.Blocks.GLASS,
                net.minecraft.init.Blocks.ICE, net.minecraft.init.Blocks.WATER,
                net.minecraft.init.Blocks.STONE, net.minecraft.init.Blocks.STONE_SLAB};
        for (Block probe : probes) {
            int probeId = tables.stateIds.getInt(probe.getDefaultState());
            if (probeId >= 0) {
                data.ensurePopulated(probeId);
            }
        }
        printOccludesCensus(tables);
        // At this point only AIR and the occludes probes are populated, so this
        // line carries their totals; populateStateRow re-prints the line with
        // the accumulated real totals as lazy population grows.
        System.out.println(data.bakeCensusLine());
        printRescueCensus();
        return data;
    }

    private static void addTintIndex(IntArrayList indices, int tintIndex) {
        if (tintIndex != -1 && !indices.contains(tintIndex)) {
            indices.add(tintIndex);
        }
    }

    /**
     * The number of set bytes in a mask (the census's duplicate count). A plain loop: the mask is
     * read once per state population, and {@code Long.bitCount} on a byte array would need the
     * same walk.
     */
    private static int countMarked(byte[] mask) {
        int count = 0;
        for (byte value : mask) {
            if (value != 0) {
                count++;
            }
        }
        return count;
    }

    /**
     * The #429 section 10 signed-duplicate mask over the quad pool (one byte per pool quad),
     * computed once at table build from the finished pool: every state's quad range is walked
     * by {@link SpecialFaceCullRules#markDuplicateQuads}. A state whose range is unset (no
     * pooled quads) contributes nothing, and the mask is empty when the pool is.
     */
    private static byte[] computeDuplicateQuads(Tables tables) {
        byte[] duplicate = new byte[tables.quadMeta.length / 4];
        for (int id = 0; id < tables.size; id++) {
            int count = tables.generalCount[id];
            if (count < 2) {
                continue;
            }
            SpecialFaceCullRules.markDuplicateQuads(tables.quadPositions, tables.quadMeta,
                    tables.quadUvs, tables.quadCullFaces, tables.quadLayerFaces,
                    tables.generalOffset[id], count, duplicate);
        }
        return duplicate;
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
            int id = tables.stateIds.getInt(probe.getDefaultState());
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
            float minU = Float.POSITIVE_INFINITY;
            float minV = Float.POSITIVE_INFINITY;
            float maxU = Float.NEGATIVE_INFINITY;
            float maxV = Float.NEGATIVE_INFINITY;
            int finite = 0;
            for (int c = 0; c < 4; c++) {
                float u = atlasUvs.getFloat(poolIndex * 8 + c * 2);
                float v = atlasUvs.getFloat(poolIndex * 8 + c * 2 + 1);
                if (Float.isFinite(u) && Float.isFinite(v)) {
                    centroidU += u;
                    centroidV += v;
                    minU = Math.min(minU, u);
                    minV = Math.min(minV, v);
                    maxU = Math.max(maxU, u);
                    maxV = Math.max(maxV, v);
                    finite++;
                }
            }
            if (finite == 0) {
                rescueCensusNoFiniteUv++;
                continue;
            }
            centroidU /= finite;
            centroidV /= finite;
            // Neeyo N2 (q-facet-v040-1075): prefer a sprite containing every corner -
            // re-basing on a centroid-only sprite clamps the outlying corners to its
            // edge in the Q1.15 packing. When no sprite contains the whole quad but
            // the declared sprite contains the centroid, keep the declared sprite:
            // the quad was only flagged for a corner straying outside it, and a
            // centroid search could steal it onto a smaller unrelated sprite.
            TextureAtlasSprite found = sprites.spriteContainingRect(minU, minV, maxU, maxV);
            if (found == null) {
                TextureAtlasSprite declared = sprites.spriteAt(meta.getInt(poolIndex * 4));
                if (declared != null
                        && declared.getMaxU() > declared.getMinU()
                        && declared.getMaxV() > declared.getMinV()
                        && centroidU >= declared.getMinU() - CENTROID_EPSILON
                        && centroidU <= declared.getMaxU() + CENTROID_EPSILON
                        && centroidV >= declared.getMinV() - CENTROID_EPSILON
                        && centroidV <= declared.getMaxV() + CENTROID_EPSILON) {
                    rescueCensusKeptDeclared++;
                    continue;
                }
                found = sprites.spriteContaining(centroidU, centroidV);
            }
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
    private static int rescueCensusKeptDeclared;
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
        rescueCensusKeptDeclared = 0;
        rescueCensusSamples.clear();
        rescueCensusTailSamples.clear();
        lastAtlasCandidateFailure = "none";
    }

    /** The census counters in print order, for the contract test. */
    static int[] rescueCensusSnapshot() {
        return new int[]{rescueCensusCandidates, rescueCensusNoFiniteUv, rescueCensusRegistered,
                rescueCensusFallbackUnavailable, rescueCensusFallbackRejected, rescueCensusRescued,
                rescueCensusKeptDeclared};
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
                + " keptDeclared=" + rescueCensusKeptDeclared
                + " samples=" + rescueCensusSamples
                + " tailSamples=" + rescueCensusTailSamples);
    }

    // ------------------------------------------------------------------
    // FACET_POOL_QUAD_CENSUS: every quad offered to the general pool, read at
    // the pool's own door (appendQuad) in the quad's own terms - its vertex
    // format's element list, its declared sprite (or null), whether its atlas
    // UVs could be read, and whether the sprite correction took it as a
    // candidate. The belt census above kept reading candidates=0 while the
    // belt rendered as the missing-texture checker, and three diagnosis lanes
    // could only infer the belt quads' shape from downstream readings that
    // contradicted each other (pool index 0 in one leg, a missingno face
    // texture in another). This census removes the inference: the signature
    // under which the belt quads arrive - above all a usable declared sprite
    // whose rectangle the UVs satisfy, the one shape the correction's gates
    // pass in silence - is printed with its count, and a null, missingno or
    // conveyor-named sprite's entry is always printed however small its
    // count, so the belt's own line can never fall off the print bound.
    // ------------------------------------------------------------------

    /** Counts by signature key: {@code outcome sprite=<name> fmt=<elements>}. */
    private static final java.util.Map<String, Integer> poolQuadCensusCounts =
            new java.util.LinkedHashMap<>();
    /** First-seen detail (sprite rectangle, UV read, centroid) per signature key. */
    private static final java.util.Map<String, String> poolQuadCensusSamples =
            new java.util.LinkedHashMap<>();
    /** Vertex-format element signatures, cached per format instance. */
    private static final java.util.Map<VertexFormat, String> poolQuadFormatSignatures =
            new java.util.IdentityHashMap<>();
    /** Signature keys cached per format instance and sprite identity (null sprite allowed). */
    private static final java.util.Map<VertexFormat,
            java.util.IdentityHashMap<TextureAtlasSprite, String[]>> poolQuadKeyCache =
            new java.util.IdentityHashMap<>();

    static void resetPoolQuadCensus() {
        poolQuadCensusCounts.clear();
        poolQuadCensusSamples.clear();
        poolQuadFormatSignatures.clear();
        poolQuadKeyCache.clear();
    }

    /** The pool quad census counts by signature key, for the contract test. */
    static java.util.Map<String, Integer> poolQuadCensusSnapshot() {
        return new java.util.LinkedHashMap<>(poolQuadCensusCounts);
    }

    private static String poolQuadFormatSignature(VertexFormat format) {
        String cached = poolQuadFormatSignatures.get(format);
        if (cached != null) {
            return cached;
        }
        StringBuilder sb = new StringBuilder();
        for (VertexFormatElement element : format.getElements()) {
            if (sb.length() > 0) {
                sb.append('|');
            }
            sb.append(element.getUsage()).append('[').append(element.getIndex()).append("]:")
                    .append(element.getType()).append('x').append(element.getElementCount());
        }
        String signature = sb.toString();
        poolQuadFormatSignatures.put(format, signature);
        return signature;
    }

    /**
     * Records one quad at the pool door. {@code outcome} is {@code rejected}
     * (appendQuad refused it), {@code flagged} (the correction took it as a
     * candidate) or {@code plain} (appended, not a candidate - the silent
     * shape this census exists to name).
     */
    private static void recordPoolQuad(BakedQuad quad, String outcome, boolean hasUv,
                                       float centroidU, float centroidV) {
        TextureAtlasSprite sprite = quad.getSprite();
        String key = poolQuadCensusKey(quad, sprite, outcome);
        poolQuadCensusCounts.merge(key, 1, Integer::sum);
        if (!poolQuadCensusSamples.containsKey(key)) {
            String rect = sprite == null ? "[]"
                    : "[" + sprite.getMinU() + "," + sprite.getMinV()
                    + " -> " + sprite.getMaxU() + "," + sprite.getMaxV() + "]";
            poolQuadCensusSamples.put(key, "rect=" + rect + " hasUv=" + hasUv
                    + " centroid=(" + centroidU + "," + centroidV + ")");
        }
    }

    private static String poolQuadCensusKey(BakedQuad quad, TextureAtlasSprite sprite, String outcome) {
        int outcomeIndex;
        if ("rejected".equals(outcome)) {
            outcomeIndex = 0;
        } else if ("flagged".equals(outcome)) {
            outcomeIndex = 1;
        } else if ("plain".equals(outcome)) {
            outcomeIndex = 2;
        } else {
            String spriteName = sprite == null ? "<null>" : sprite.getIconName();
            return outcome + " sprite=" + spriteName + " fmt=" + poolQuadFormatSignature(quad.getFormat());
        }
        VertexFormat format = quad.getFormat();
        java.util.IdentityHashMap<TextureAtlasSprite, String[]> bySprite = poolQuadKeyCache.get(format);
        if (bySprite == null) {
            bySprite = new java.util.IdentityHashMap<>();
            poolQuadKeyCache.put(format, bySprite);
        }
        String[] keys = bySprite.get(sprite);
        if (keys == null) {
            keys = new String[3];
            bySprite.put(sprite, keys);
        }
        String key = keys[outcomeIndex];
        if (key == null) {
            String spriteName = sprite == null ? "<null>" : sprite.getIconName();
            key = outcome + " sprite=" + spriteName + " fmt=" + poolQuadFormatSignature(format);
            keys[outcomeIndex] = key;
        }
        return key;
    }

    private static void printPoolQuadCensus() {
        int offered = 0;
        int flagged = 0;
        for (java.util.Map.Entry<String, Integer> entry : poolQuadCensusCounts.entrySet()) {
            offered += entry.getValue();
            if (entry.getKey().startsWith("flagged")) {
                flagged += entry.getValue();
            }
        }
        System.out.println("[Facet] FACET_POOL_QUAD_CENSUS offered=" + offered
                + " flagged=" + flagged
                + " signatures=" + poolQuadCensusCounts.size());
        java.util.List<java.util.Map.Entry<String, Integer>> entries =
                new java.util.ArrayList<>(poolQuadCensusCounts.entrySet());
        entries.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        int printed = 0;
        int restSignatures = 0;
        int restQuads = 0;
        for (java.util.Map.Entry<String, Integer> entry : entries) {
            String key = entry.getKey();
            // The belt-relevant signatures print however small their count is:
            // a null, missingno or conveyor-named sprite is the population the
            // R-143 diagnosis turns on, and a top-N bound alone could hide it.
            boolean beltRelevant = key.contains("sprite=<null>")
                    || key.contains("sprite=missingno")
                    || key.contains("conveyor");
            if (beltRelevant || printed < 12) {
                System.out.println("[Facet] FACET_POOL_QUAD_CENSUS count=" + entry.getValue()
                        + " " + key + " sample=" + poolQuadCensusSamples.get(key));
                printed++;
            } else {
                restSignatures++;
                restQuads += entry.getValue();
            }
        }
        if (restSignatures > 0) {
            System.out.println("[Facet] FACET_POOL_QUAD_CENSUS rest signatures=" + restSignatures
                    + " quads=" + restQuads);
        }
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
     * of those two blocks follows the generic same-block rule, exactly as in vanilla.
     * A block of any other class is asked through {@link SameBlockSides}. Liquids never
     * join a group: their thinning is the material-group rule.
     */
    static boolean joinsSameBlockCullGroup(Block block) {
        return block instanceof BlockBreakable
                && block != net.minecraft.init.Blocks.GLASS
                && block != net.minecraft.init.Blocks.STAINED_GLASS;
    }

    /** The {@link BlockFaceData#sameBlockCullGroup} of a block: one id per joining block. */
    private static int sameBlockGroupOf(Tables t, Block block) {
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
     * vertex fetch decodes. A block the pack does not map resolves to
     * {@code BlockRenderingSettings.UNMAPPED_ID} (-1) by specification - it does NOT
     * fall back to the raw registry id while a pack is active (design ruling:
     * NEON-MCENTITY-RULING-2026-12-02, form B; the pack's logical id space and the
     * Forge registry id space must never share one scalar). The raw registry id is
     * used only when there are no pack settings at all - exactly what the column
     * held before the connection existed. A block with no registry name under a
     * pack cannot be looked up, so it resolves to the packed unmapped id like any
     * other unmapped block; the raw registry id there is not in packed form and
     * the shader would decode it as an arbitrary material.
     */
    private static short packMcEntity(Block block, IBlockState state, boolean liquid,
            @org.jetbrains.annotations.Nullable
            org.soutalab.facet.shader.block_rendering.BlockRenderingSettings packSettings) {
        if (packSettings != null) {
            net.minecraft.util.ResourceLocation name = block.getRegistryName();
            if (name == null) {
                // Packed UNMAPPED_ID (-1): ((id + 1) << 1) | fluid, so only
                // the fluid bit survives.
                return (short) (liquid ? 1 : 0);
            }
            return packSettings.packMcEntityShort(
                    new org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId(
                            name.getNamespace(), name.getPath()),
                    block.getMetaFromState(state), liquid);
        }
        return (short) Block.getIdFromBlock(block);
    }

    /**
     * The emission a state contributes to the table, clamped to vanilla's 0..15
     * scale - the {@link BlockFaceData#lightValue(int)} contract (issue #3071). A
     * modded block reporting more (or a negative value, which the byte store
     * would wrap to a large positive) otherwise floors every corner-light sample
     * at the raw value, and a corner's block sum past 60 carries into the AO bits
     * of the packed corner-light field.
     */
    static int clampedEmission(int emission) {
        return Math.max(0, Math.min(15, emission));
    }

    /**
     * The ambient-occlusion light value a state contributes to the table,
     * sanitised to vanilla's 0..1 scale at the same capture seat as
     * {@link #clampedEmission}: a modded block reporting NaN otherwise
     * poisons every corner-light AO sum it enters (the sum's
     * {@code Math.round} collapses to step 0 and the corner renders
     * black), and an out-of-range value rides into the sum unclamped.
     * NaN falls back to 1.0, the unoccluded value the capture's
     * exception path already records.
     */
    static float clampedAoValue(float aoValue) {
        if (Float.isNaN(aoValue)) {
            return 1.0f;
        }
        return Math.max(0.0f, Math.min(1.0f, aoValue));
    }

    private static void fillRow(Tables t, AtlasSpriteIndex sprites, int id, IBlockState state,
                                FloatList positions, IntList meta, IntList uvs,
                                FloatList atlasUvs, IntList needsCorrection,
                                ByteList cullFaces, ByteList layerFaces,
                                @org.jetbrains.annotations.Nullable
                                org.soutalab.facet.shader.block_rendering.BlockRenderingSettings packSettings) {
        fillRow(t, sprites, id, state, positions, meta, uvs, atlasUvs, needsCorrection, cullFaces, layerFaces,
                packSettings, ForgeBlockFaceData::modelFor);
    }

    /** The row recording with its model lookup named, so a test can record a model without a running game. */
    static void fillRow(Tables t, AtlasSpriteIndex sprites, int id, IBlockState state,
                        FloatList positions, IntList meta, IntList uvs,
                        FloatList atlasUvs, IntList needsCorrection,
                        ByteList cullFaces, ByteList layerFaces,
                        @org.jetbrains.annotations.Nullable
                        org.soutalab.facet.shader.block_rendering.BlockRenderingSettings packSettings,
                        java.util.function.Function<IBlockState, IBakedModel> models) {
        Block block = state.getBlock();
        Material material = state.getMaterial();
        t.air[id] = material == Material.AIR;
        // The smooth-lighting inputs (R-107) are state-derived like the rest of the row and
        // are recorded for air too: corner samples read the states of air cells constantly.
        try {
            t.aoValue[id] = clampedAoValue(state.getAmbientOcclusionLightValue());
            t.translucent[id] = state.isTranslucent();
            t.lightEmission[id] = (byte) clampedEmission(state.getLightValue());
        } catch (Throwable ignored) {
            t.aoValue[id] = 1.0f;
            t.translucent[id] = false;
            t.lightEmission[id] = 0;
        }
        t.liquid[id] = material.isLiquid();
        t.solidMaterial[id] = material.isSolid();
        if (t.air[id]) {
            return;
        }
        t.leaves[id] = block instanceof BlockLeaves;
        t.mcEntity[id] = packMcEntity(block, state, t.liquid[id], packSettings);
        // A pack's layer.* directive is a hard override (OptiFine/Iris semantics):
        // it beats the CCL cutout fallback and the canRenderInLayer probe alike.
        int packLayer = packLayerOverrideOrdinal(packSettings, block.getRegistryName());
        // A CCL-handled state answers canRenderInLayer true for every layer
        // (FMP's multipart block does), which layerOf reads as TRANSLUCENT;
        // its captured records carry no per-quad layer, so the cell rides
        // the cutout bucket - alpha-tested, unsorted - which is where the
        // static parts (wire, microblock covers) belong in vanilla too.
        t.layer[id] = (byte) (packLayer >= 0 ? packLayer
                : cclHandles(state.getRenderType())
                ? TerrainLayer.CUTOUT.ordinal() : layerOf(state));
        t.cullsSame[id] = block instanceof BlockBreakable || block instanceof BlockLiquid
                || block instanceof net.minecraftforge.fluids.BlockFluidBase;
        boolean joinsGroup = joinsSameBlockCullGroup(block);
        if (!t.cullsSame[id] && !t.leaves[id] && !state.isOpaqueCube()
                && SameBlockSides.hiddenBetweenIdentical(state)) {
            // Leaves follow the leaf-culling option instead, and an opaque cube already hides
            // every face that touches it.
            t.cullsSame[id] = true;
            joinsGroup = SameBlockSides.hiddenBetweenAll(state);
        }
        t.sameBlockGroup[id] = joinsGroup ? sameBlockGroupOf(t, block) : 0;
        t.liquidGroup[id] = (byte) liquidGroupOf(t, material);
        t.noGreedy[id] = material == Material.LEAVES || material == Material.PLANTS
                || material == Material.VINE || block instanceof BlockLiquid
                || block instanceof net.minecraftforge.fluids.BlockFluidBase;
        recordFluidHeight(t, id, block, state);

        boolean opaque = false;
        boolean fullBox = false;
        try {
            opaque = state.isOpaqueCube();
            fullBox = state.getBoundingBox(STUB_ACCESS, BlockPos.ORIGIN) == Block.FULL_BLOCK_AABB;
        } catch (Throwable ignored) {
            // State-derived answers only; a block that needs a real world keeps the defaults.
        }
        boolean opaqueCube = opaque && fullBox;
        IBakedModel model = models.apply(state);
        // A CTM mod model whose textures Facet's CTM engine draws itself bakes from its plain
        // model instead: the mesher picks the joined, pattern and random tiles per face, so the
        // state needs no per-cell capture on the main thread (see CtmAtlas.staticCtmParent).
        IBakedModel plainCtm = CtmAtlas.staticCtmParent(model, state);
        if (plainCtm != null) {
            model = plainCtm;
        }
        // The mesher draws a state with a fluid height itself and never reads its model, so
        // the state needs no per-cell capture even when its container has unlisted properties
        // (every Forge fluid; vanilla water and lava under the Fluidlogged API). Marked dynamic,
        // it returned below before its fluid sprites were recorded and drew sprite 0.
        t.dynamicModel[id] = t.fluidHeight[id] <= 0.0f && isDynamicModelState(state, model);
        // Vanilla's formula is never zero for a block with an offset type. The block is asked, not
        // its type: some override getOffset (per state, or without declaring a type at all).
        t.positionOffset[id] = !Vec3d.ZERO.equals(offsetAt(state, BlockPos.ORIGIN));
        if (model != null && block instanceof net.minecraftforge.fluids.BlockFluidBase) {
            t.fluidColor[id] = bakedFluidColor(model, state);
        }
        // The model's AO opt-out ("ambientocclusion": false - the door and trapdoor
        // templates and kin): vanilla renders such a model through the flat lighter,
        // so the mesher's corner fields must take the flat form for this state (see
        // BlockFaceData.modelAmbientOcclusion). A dynamic model's flag is a function
        // of its per-cell inputs and is never queried here (the R-143 discipline);
        // those states keep the AO-on default the array was filled with, and the
        // capture records the model's per-cell answer instead (captureDynamicCell).
        if (model != null && !t.dynamicModel[id]) {
            try {
                t.modelAo[id] = model.isAmbientOcclusion(state);
            } catch (Throwable ignored) {
                t.modelAo[id] = true;
            }
        }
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
        if (!fullCube && fullBox && model != null && !t.dynamicModel[id]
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
        if (t.dynamicModel[id]) {
            // R-143: this state's quads are a function of the extended state, which
            // the plain registry state used here does not carry - pooling them would
            // bake whatever the model answers without its per-cell inputs (the IE
            // conveyor bakes the missing sprite for want of the belt entity). The
            // pool range stays empty and the axis path must not see the state
            // either (its face textures were never recorded and would read sprite
            // 0); the scanner captures each cell's quads from the extended state
            // into the snapshot instead (see captureDynamicCell).
            //
            // The model must not be queried AT ALL here, not even for the tint
            // indices: a dynamic model may cache the first list it builds under a
            // key that does not capture its per-cell inputs, and a build-time call
            // - made with no world and no tile entity - then poisons every later
            // call, the capture included. Measured on the compat-ie acceptance
            // leg: IE's ModelConveyor.modelCache held exactly one entry, the
            // variant built by this table's first plain-state call (a degenerate
            // belt of vertical loop sheets), while the same model asked with a
            // cell's extended state after a cache clear bakes the true flat belt.
            // The tint-index set is therefore discovered at capture time, from
            // the captured records themselves (see noteDynamicTintIndices).
            t.fullCube[id] = false;
            return;
        }
        if (t.fullCube[id]) {
            t.generalOffset[id] = meta.size() / 4;
            int written = 0;
            // Faces that escape into the general pool follow the same
            // 1 quad = 1 record invariant (QuadDedup): a side-ignoring
            // model's quad would otherwise be recorded once per facing it
            // escapes under. The first escaping facing keeps the record; the
            // later facings still mark faceGeneral, which only states the
            // face is not on the axis board. Axis and overlay quads are
            // registered too, so an unculled copy of one is not drawn twice.
            QuadDedup dedup = new QuadDedup();
            int variants = variantCount(model);
            int generalDirs = 0;
            for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
                List<BakedQuad> quads = safeQuads(model, state, EnumFacing.VALUES[dir]);
                if (quads.isEmpty() && variants == 1) {
                    // Nothing to draw on this side: a 3D model that names no cullface lists every
                    // surface as unculled. Left on the axis board, the side was drawn as a full
                    // face of the unknown sprite in the same plane as the model.
                    t.faceGeneral[id * 6 + dir] = true;
                    continue;
                }
                int variantClass = t.layer[id] == TerrainLayer.SOLID.ordinal() ? variantClassOf(model, state, dir) : FaceVariants.NONE;
                FaceLook[] looks = variants == 1 || variantClass != FaceVariants.NONE ? null
                        : faceLooksOf(t, sprites, model, state, dir, variants);
                // A face whose quads carry baked light leaves the axis board: an axis cell has
                // no per-face light, so only the general record can keep the brighter of it and
                // the world light (CTM's emissive layers).
                boolean bakedLit = anyBakedLight(quads);
                if (!bakedLit && (looks != null || ((variants == 1 || variantClass != FaceVariants.NONE)
                        && faceRoutesToAxisInGrid(quads, dir, sprites)
                        && !ctmNeedsGeneral(t, state, block, quads.get(0), dir)))) {
                    BakedQuad quad = quads.get(0);
                    dedup.firstOccurrence(quad);
                    TextureAtlasSprite sprite = quad.getSprite();
                    t.faceTexture[id * 6 + dir] = sprites.indexFor(sprite);
                    t.faceCell[id * 6 + dir] = sprites.cellFor(sprite);
                    t.faceTintIndices[id * 6 + dir] = quad.getTintIndex();
                    t.faceAlpha[id * 6 + dir] = (byte) bakedAlphaByte(quad);
                    t.faceVariantClass[id * 6 + dir] = (byte) variantClass;
                    t.faceLooks[id * 6 + dir] = looks == ONE_LOOK ? null : looks;
                } else if (!bakedLit && faceRoutesToAxisWithOverlayInGrid(quads, dir, sprites)
                        && !ctmNeedsGeneral(t, state, block, quads.get(0), dir)
                        && !ctmNeedsGeneral(t, state, block, quads.get(1), dir)
                        && allVariantsMatchAxisOverlay(t, sprites, model, state, block, dir, variants, quads)) {
                    BakedQuad base = quads.get(0);
                    BakedQuad ov = quads.get(1);
                    dedup.firstOccurrence(base);
                    dedup.firstOccurrence(ov);
                    TextureAtlasSprite baseSprite = base.getSprite();
                    TextureAtlasSprite ovSprite = ov.getSprite();
                    t.faceTexture[id * 6 + dir] = sprites.indexFor(baseSprite);
                    t.faceCell[id * 6 + dir] = sprites.cellFor(baseSprite);
                    t.faceTintIndices[id * 6 + dir] = base.getTintIndex();
                    t.faceAlpha[id * 6 + dir] = (byte) bakedAlphaByte(base);
                    t.faceVariantClass[id * 6 + dir] = (byte) FaceVariants.NONE;
                    t.faceLooks[id * 6 + dir] = null;
                    t.faceOverlayTexture[id * 6 + dir] = sprites.indexFor(ovSprite);
                    t.faceOverlayCell[id * 6 + dir] = sprites.cellFor(ovSprite);
                    t.faceOverlayTintIndices[id * 6 + dir] = ov.getTintIndex();
                    t.faceOverlayAlpha[id * 6 + dir] = (byte) bakedAlphaByte(ov);
                } else {
                    // Routing invariant (ruling section 5.3): a face whose UVs are a partial
                    // rectangle or rotated/flipped - or which has several quads - must not be
                    // absorbed by the packed axis path; it escapes into the general pool. A
                    // canonical face whose sprite origin lies outside the packed cell grid
                    // escapes by the same door (BH14-1, see faceRoutesToAxisInGrid).
                    t.faceGeneral[id * 6 + dir] = true;
                    generalDirs |= 1 << dir;
                    // The general emitter resolves this state's joined pair through the face's
                    // original sprite (populateStateRow binds statePairs from these tables).
                    if (!quads.isEmpty()) {
                        TextureAtlasSprite sprite = quads.get(0).getSprite();
                        t.faceTexture[id * 6 + dir] = sprites.indexFor(sprite);
                        t.faceCell[id * 6 + dir] = sprites.cellFor(sprite);
                    }
                    for (BakedQuad quad : quads) {
                        if (dedup.firstOccurrence(quad)
                                && appendQuad(positions, meta, uvs, atlasUvs, needsCorrection, sprites, quad,
                                cullFaces, dir, layerFaces)) {
                            written++;
                        }
                    }
                }
            }
            // The unculled list is geometry too: Twilight Forest's castle door puts its
            // teal cube there (no cullface) and only the glowing rune overlay in the
            // facing lists, so fetching facings alone drew the rune over nothing.
            // Vanilla draws the unculled list as it is; record it in the general pool
            // under the same dedup, cull face -1.
            int unculled = appendUnculledQuads(model, state, dedup, sprites, positions, meta, uvs,
                    atlasUvs, needsCorrection, cullFaces, layerFaces);
            written += unculled;
            if (variants > 1) {
                written = appendOtherVariants(t, id, model, state, variants, true, generalDirs, written,
                        sprites, positions, meta, uvs, atlasUvs, needsCorrection, cullFaces, layerFaces);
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
        // The same 1 quad = 1 record invariant as the dynamic capture
        // (QuadDedup): a non-dynamic model may ignore the getQuads side
        // argument just as the conveyor does, and pooled copies would race
        // in depth exactly like the captured ones did. The per-facing face
        // textures below are recorded from each list regardless - they are
        // per-facing table entries, not quad records.
        QuadDedup dedup = new QuadDedup();
        for (BakedQuad quad : safeQuads(model, state, null)) {
            if (dedup.firstOccurrence(quad)) {
                all.add(quad);
                allCull.add(-1);
            }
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
                if (dedup.firstOccurrence(quad)) {
                    all.add(quad);
                    allCull.add(facing.getIndex());
                }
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
                    cullFaces, allCull.get(qi), layerFaces)) {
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
        int variants = liquid ? 1 : variantCount(model);
        if (variants > 1) {
            written = appendOtherVariants(t, id, model, state, variants, true, (1 << TerrainDirs.COUNT) - 1,
                    written, sprites, positions, meta, uvs, atlasUvs, needsCorrection, cullFaces, layerFaces);
        }
        t.generalCount[id] = written;
        if (written == 0) {
            t.generalOffset[id] = 0;
        }
        if (state.getMaterial().isLiquid() || t.fluidHeight[id] > 0.0f) {
            // Vanilla never renders fluids through baked models (BlockFluidRenderer
            // tessellates them from texture-map sprites fetched by name); a liquid
            // state's model only offers the missing sprite (measured in the Gate G1
            // Step 2 separation run: VanillaModelWrapper quads are all "missingno"),
            // and the model-based recording above faithfully stored that sprite.
            // Resolve the fluid's own sprites the same way vanilla does and let them
            // have the final word as the face textures: still on the horizontal
            // faces, flowing on the sides. (Liquids are never full cubes, so this
            // seat - the end of the general path - is the only one they reach.)
            if (t.fluidHeight[id] > 0.0f) {
                for (BakedQuad quad : all) {
                    if (quad.getSprite() != null && !"missingno".equals(quad.getSprite().getIconName())) {
                        t.fluidAlpha[id] = (byte) bakedAlphaByte(quad);
                        break;
                    }
                }
            }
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
        if (sprites.fitsAxisCell(sprite)) {
            return true;
        }
        axisCellEscapeFaces++;
        if (sprite != null && axisCellEscapeSamples.size() < 4) {
            axisCellEscapeSamples.add(sprite.getIconName());
        }
        return false;
    }

    /**
     * Two-quad canonical overlay gate (Wave 24): promotes full-cube faces baked as a canonical
     * base quad plus a canonical overlay quad (e.g. vanilla {@code grass_side} +
     * {@code grass_side_overlay}) onto the packed axis path instead of escaping both quads to
     * the 84-byte/quad unculled general pool. Requires both quads to be canonical full-sprite
     * faces with standard diffuse lighting whose sprites fit the packed axis cell grid.
     */
    static boolean faceRoutesToAxisWithOverlayInGrid(List<BakedQuad> quads, int dir, AtlasSpriteIndex sprites) {
        if (quads.size() != 2) {
            return false;
        }
        BakedQuad base = quads.get(0);
        BakedQuad overlay = quads.get(1);
        if (!base.shouldApplyDiffuseLighting() || !overlay.shouldApplyDiffuseLighting()) {
            return false;
        }
        if (!hasCanonicalFullSpriteUv(base, dir) || !hasCanonicalFullSpriteUv(overlay, dir)) {
            return false;
        }
        return sprites.fitsAxisCell(base.getSprite()) && sprites.fitsAxisCell(overlay.getSprite());
    }

    /**
     * When a full-cube block has multiple random-position variants (e.g. {@code Blocks.GRASS}
     * with 4 Y-rotated variants), verifies that every variant produces the exact same canonical
     * base + overlay sprites, tint indices, and alpha on {@code dir} so the face can still be
     * promoted to the packed axis path.
     */
    static boolean allVariantsMatchAxisOverlay(Tables t, AtlasSpriteIndex sprites, IBakedModel model,
                                               IBlockState state, Block block, int dir, int variants,
                                               List<BakedQuad> firstQuads) {
        if (variants <= 1) {
            return true;
        }
        BakedQuad base0 = firstQuads.get(0);
        BakedQuad ov0 = firstQuads.get(1);
        TextureAtlasSprite baseSprite = base0.getSprite();
        TextureAtlasSprite ovSprite = ov0.getSprite();
        int baseTint = base0.getTintIndex();
        int ovTint = ov0.getTintIndex();
        int baseAlpha = bakedAlphaByte(base0);
        int ovAlpha = bakedAlphaByte(ov0);
        for (int k = 0; k < variants; k++) {
            List<BakedQuad> vq = safeQuads(model, state, EnumFacing.VALUES[dir], (long) k << 16);
            if (vq.size() != 2) {
                return false;
            }
            BakedQuad b = vq.get(0);
            BakedQuad o = vq.get(1);
            if (b.getSprite() != baseSprite || o.getSprite() != ovSprite
                    || b.getTintIndex() != baseTint || o.getTintIndex() != ovTint
                    || bakedAlphaByte(b) != baseAlpha || bakedAlphaByte(o) != ovAlpha
                    || !b.shouldApplyDiffuseLighting() || !o.shouldApplyDiffuseLighting()
                    || !hasCanonicalFullSpriteUv(b, dir) || !hasCanonicalFullSpriteUv(o, dir)
                    || ctmNeedsGeneral(t, state, block, b, dir)
                    || ctmNeedsGeneral(t, state, block, o, dir)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether the quad is its facing's canonical full-sprite face: every corner on the
     * face plane at a unit-cube corner, and the corner's sprite-local UV equal to the
     * standard assignment for that corner (see {@link #CANONICAL_FLIP_U}) within
     * {@link #CANONICAL_EPSILON}. The consumer side applies the matching per-face flip
     * as a pure function of (axis, negativeFacing) - the classification and the shader
     * are the two halves of one contract (Neon A-1 orientation ruling, 2026-11-29). A
     * quad whose UV element cannot be read, whose declared sprite is missing or
     * degenerate, or whose corner positions cannot be read does not qualify and escapes
     * to the general pool (the correspondence cannot be verified).
     */
    static boolean hasCanonicalFullSpriteUv(BakedQuad quad, int dir) {
        return hasFullSpriteUv(quad, dir, 0);
    }

    /**
     * The {@link FaceVariants} class of one axis face. Vanilla picks a weighted variant as
     * {@code abs((int) seed >> 16) % totalWeight}, so the seeds {@code k << 16} walk through the
     * variants in order. A class applies only when the variants differ in nothing but the
     * orientation of the same full sprite. Any other face keeps its first variant.
     */
    static int variantClassOf(IBakedModel model, IBlockState state, int dir) {
        if (!(model instanceof WeightedBakedModel weighted)
                || weighted.totalWeight > FaceVariants.MAX_VARIANTS) {
            return FaceVariants.NONE;
        }
        EnumFacing facing = EnumFacing.VALUES[dir];
        int[] orientations = new int[weighted.totalWeight];
        BakedQuad first = null;
        for (int k = 0; k < orientations.length; k++) {
            List<BakedQuad> quads = safeQuads(model, state, facing, (long) k << 16);
            if (quads.size() != 1) {
                return FaceVariants.NONE;
            }
            BakedQuad quad = quads.get(0);
            if (first == null) {
                first = quad;
            } else if (quad.getSprite() != first.getSprite() || quad.getTintIndex() != first.getTintIndex()
                    || bakedAlphaByte(quad) != bakedAlphaByte(first)) {
                return FaceVariants.NONE;
            }
            orientations[k] = fullSpriteOrientation(quad, dir);
            if (orientations[k] < 0) {
                return FaceVariants.NONE;
            }
        }
        return FaceVariants.classify(dir, orientations);
    }

    /** The most position picks a table row tells apart; a model with more keeps its first variant. */
    private static final int MAX_PICKS = 256;

    static final FaceLook[] ONE_LOOK = new FaceLook[0];

    /**
     * How many position picks a model tells apart: its total weight, or for a multipart model the
     * picks after which every weighted part repeats. 1 when it has no random variants.
     */
    static int variantCount(IBakedModel model) {
        if (model instanceof WeightedBakedModel weighted) {
            return weighted.totalWeight >= 1 && weighted.totalWeight <= MAX_PICKS ? weighted.totalWeight : 1;
        }
        if (!(model instanceof MultipartBakedModel multipart)) {
            return 1;
        }
        int picks = 1;
        for (IBakedModel part : multipart.selectors.values()) {
            int own = variantCount(part);
            picks = picks / IntMath.gcd(picks, own) * own;
            if (picks > MAX_PICKS) {
                return 1;
            }
        }
        return picks;
    }

    private static boolean ctmNeedsGeneral(Tables t, IBlockState state, Block block,
                                           BakedQuad quad, int dir) {
        if (t.ctmGeneralRules.isEmpty() && t.ctmGeneralPairRules.isEmpty()) {
            return false;
        }
        return CtmAtlas.requiresGeneralForState(t.ctmGeneralRules, t.ctmGeneralPairRules, state,
                String.valueOf(block.getRegistryName()), quad.getSprite().getIconName(), dir);
    }

    /**
     * The look of one axis face for each position pick, or null when the axis path cannot draw all
     * of them: every pick must give one full-sprite quad, and the tint and alpha must not differ.
     * {@link #ONE_LOOK} when every pick gives the same upright face.
     */
    static FaceLook[] faceLooksOf(Tables t, AtlasSpriteIndex sprites, IBakedModel model,
                                          IBlockState state, int dir, int variants) {
        FaceLook[] looks = new FaceLook[variants];
        BakedQuad first = null;
        for (int k = 0; k < variants; k++) {
            List<BakedQuad> quads = safeQuads(model, state, EnumFacing.VALUES[dir], (long) k << 16);
            if (quads.size() != 1) {
                return null;
            }
            BakedQuad quad = quads.get(0);
            int orientation = fullSpriteOrientation(quad, dir);
            if (orientation < 0 || !sprites.fitsAxisCell(quad.getSprite())
                    || ctmNeedsGeneral(t, state, state.getBlock(), quad, dir)) {
                return null;
            }
            if (first == null) {
                first = quad;
            } else if (quad.getTintIndex() != first.getTintIndex()
                    || bakedAlphaByte(quad) != bakedAlphaByte(first)) {
                return null;
            }
            looks[k] = new FaceLook(sprites.indexFor(quad.getSprite()), sprites.cellFor(quad.getSprite()),
                    orientation);
        }
        for (FaceLook look : looks) {
            if (!look.equals(looks[0])) {
                return looks;
            }
        }
        return looks[0].orientation() == 0 ? ONE_LOOK : new FaceLook[]{looks[0]};
    }

    /**
     * Appends a full-cube model's unculled quads to the general pool, skipping any the
     * caller already recorded or put on the axis board ({@code dedup}); returns how many
     * records were written. Package-private for the contract test.
     */
    static int appendUnculledQuads(IBakedModel model, IBlockState state, QuadDedup dedup,
                                   AtlasSpriteIndex sprites, FloatList positions, IntList meta,
                                   IntList uvs, FloatList atlasUvs, IntList needsCorrection,
                                   ByteList cullFaces, ByteList layerFaces) {
        int written = 0;
        for (BakedQuad quad : safeQuads(model, state, null)) {
            if (dedup.firstOccurrence(quad)
                    && appendQuad(positions, meta, uvs, atlasUvs, needsCorrection, sprites, quad,
                    cullFaces, -1, layerFaces)) {
                written++;
            }
        }
        return written;
    }

    /**
     * Appends the general quads of every position pick after the first, whose quads are already
     * recorded, and stores the range each pick reads. Picks that answer the same quads share one
     * range. Returns the state's new quad count.
     */
    static int appendOtherVariants(Tables t, int id, IBakedModel model, IBlockState state,
                                           int variants, boolean unculled, int dirs, int written,
                                           AtlasSpriteIndex sprites, FloatList positions, IntList meta,
                                           IntList uvs, FloatList atlasUvs, IntList needsCorrection,
                                           ByteList cullFaces, ByteList layerFaces) {
        int[] ranges = new int[variants * 2];
        // Baked quads compare by identity, so equal lists are the same variant.
        Map<List<BakedQuad>, Integer> firstPick = new HashMap<>();
        int total = written;
        for (int k = 0; k < variants; k++) {
            long seed = (long) k << 16;
            List<BakedQuad> quads = new ArrayList<>();
            List<Integer> cull = new ArrayList<>();
            QuadDedup dedup = new QuadDedup();
            for (int dir = unculled ? -1 : 0; dir < TerrainDirs.COUNT; dir++) {
                if (dir >= 0 && (dirs & (1 << dir)) == 0) {
                    continue;
                }
                for (BakedQuad quad : safeQuads(model, state, dir < 0 ? null : EnumFacing.VALUES[dir], seed)) {
                    if (dedup.firstOccurrence(quad)) {
                        quads.add(quad);
                        cull.add(dir);
                    }
                }
            }
            Integer same = firstPick.putIfAbsent(quads, k);
            if (same != null) {
                ranges[k * 2] = ranges[same * 2];
                ranges[k * 2 + 1] = ranges[same * 2 + 1];
                continue;
            }
            if (k == 0) {
                ranges[1] = written;
                continue;
            }
            ranges[k * 2] = total;
            for (int q = 0; q < quads.size(); q++) {
                if (appendQuad(positions, meta, uvs, atlasUvs, needsCorrection, sprites, quads.get(q),
                        cullFaces, cull.get(q), layerFaces)) {
                    total++;
                }
            }
            ranges[k * 2 + 1] = total - ranges[k * 2];
        }
        if (firstPick.size() > 1) {
            t.generalVariants[id] = ranges;
        }
        return total;
    }

    /** How a full-sprite face is turned or mirrored against its canonical form, or -1. */
    private static int fullSpriteOrientation(BakedQuad quad, int dir) {
        for (int orientation = 0; orientation < 8; orientation++) {
            if (hasFullSpriteUv(quad, dir, orientation)) {
                return orientation;
            }
        }
        return -1;
    }

    /** {@link #hasCanonicalFullSpriteUv} for the canonical assignment under an orientation. */
    private static boolean hasFullSpriteUv(BakedQuad quad, int dir, int orientation) {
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
            return false;
        }
        float[] pos = new float[12];
        if (!extractPositions(quad, pos)) {
            return false;
        }
        int axis = TerrainDirs.axis(dir);
        int uAxis = TerrainDirs.uAxis(dir);
        int vAxis = TerrainDirs.vAxis(dir);
        float plane = TerrainDirs.negative(dir) ? 0.0f : 1.0f;
        boolean[][] seen = new boolean[2][2];
        float[] expected = new float[2];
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
            FaceVariants.orient(orientation, CANONICAL_FLIP_U[dir] ? 1 - a : a,
                    CANONICAL_FLIP_V[dir] ? 1 - b : b, expected);
            float localU = (uv[c * 2] - sprite.getMinU()) / du;
            float localV = (uv[c * 2 + 1] - sprite.getMinV()) / dv;
            if (Math.abs(localU - expected[0]) > CANONICAL_EPSILON
                    || Math.abs(localV - expected[1]) > CANONICAL_EPSILON) {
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

    /**
     * The light a quad's model baked into its lightmap element (UV index 1, the element
     * Forge's {@code VertexLighterFlat} reads), as a {@link BlockFaceData#packBakedLight}
     * pair, or 0 when the format has no such element or it holds no light. Each channel is
     * the brightest corner's level: the record keeps one pair per quad, and the baker this
     * exists for (CTM's {@code Quad.rebake}) writes the same value at all four corners.
     * Forge's float unit is {@code level * 0x20 / 0xFFFF}, the unit its lighter compares
     * the world light in. Package-private for the contract test.
     */
    static int bakedLight(BakedQuad quad) {
        int[] vertexData = quad.getVertexData();
        VertexFormat format = quad.getFormat();
        VertexFormatElement lightElement = null;
        int lightByteOffset = -1;
        int elementByteOffset = 0;
        for (VertexFormatElement element : format.getElements()) {
            if (element.getUsage() == VertexFormatElement.EnumUsage.UV && element.getIndex() == 1) {
                lightElement = element;
                lightByteOffset = elementByteOffset;
            }
            elementByteOffset += element.getSize();
        }
        if (lightElement == null || lightElement.getElementCount() < 2
                || vertexData.length < format.getIntegerSize() * 4) {
            return 0;
        }
        int strideBytes = format.getSize();
        int componentSize = lightElement.getType().getSize();
        int mask = (256 << (8 * (componentSize - 1))) - 1;
        int[] levels = new int[2];
        for (int corner = 0; corner < 4; corner++) {
            for (int i = 0; i < 2; i++) {
                int pos = corner * strideBytes + lightByteOffset + componentSize * i;
                int index = pos >> 2;
                int offset = pos & 3;
                int bits = vertexData[index] >>> (offset * 8);
                if ((pos + componentSize - 1) / 4 != index) {
                    bits |= vertexData[index + 1] << ((4 - offset) * 8);
                }
                float value = decodePackedComponent(lightElement.getType(), bits & mask, mask);
                int level = Math.round(value * (0xFFFF / (float) 0x20));
                levels[i] = Math.max(levels[i], Math.max(0, Math.min(15, level)));
            }
        }
        return BlockFaceData.packBakedLight(levels[0], levels[1]);
    }

    /** Whether any quad of a face carries a baked light (see {@link #bakedLight}). */
    static boolean anyBakedLight(List<BakedQuad> quads) {
        for (BakedQuad quad : quads) {
            if (bakedLight(quad) != 0) {
                return true;
            }
        }
        return false;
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

    /**
     * The pack's {@code layer.<type>=<blocks>} override for one block's registry name, as a
     * {@link TerrainLayer} ordinal; -1 when the pack assigns no layer to it. Pure seat split
     * out of fillRow so the unit tests can drive it without a live world.
     */
    static int packLayerOverrideOrdinal(
            @org.jetbrains.annotations.Nullable
            org.soutalab.facet.shader.block_rendering.BlockRenderingSettings packSettings,
            @org.jetbrains.annotations.Nullable
            net.minecraft.util.ResourceLocation name) {
        if (packSettings == null || name == null) {
            return -1;
        }
        return terrainLayerOrdinal(packSettings.resolvePassOverride(
                new org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId(
                        name.getNamespace(), name.getPath())));
    }

    /** Maps the pack-declared pass kind onto the face-table layer buckets; -1 when absent. */
    static int terrainLayerOrdinal(
            @org.jetbrains.annotations.Nullable
            org.soutalab.facet.core.shader.TerrainPassKind kind) {
        if (kind == null) {
            return -1;
        }
        return switch (kind) {
            case MAIN_SOLID -> TerrainLayer.SOLID.ordinal();
            case MAIN_CUTOUT -> TerrainLayer.CUTOUT.ordinal();
            case MAIN_TRANSLUCENT -> TerrainLayer.TRANSLUCENT.ordinal();
            default -> -1;
        };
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
        int axis = TerrainDirs.axis(dir);
        int uAxis = TerrainDirs.uAxis(dir);
        int vAxis = TerrainDirs.vAxis(dir);
        float plane = TerrainDirs.negative(dir) ? 0.0f : 1.0f;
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

    /**
     * Resting surface height of a vanilla {@code BlockLiquid} or Forge
     * {@code BlockFluidClassic} level (0..15): {@code 1 - BlockLiquid.getLiquidHeightPercent(level)}.
     * Level 0 (source) and 8..15 (falling) rest at {@code 8/9}; flowing levels 1..7 step down
     * from {@code 7/9} to {@code 1/9}. Package-private for unit tests.
     */
    static float fluidHeightForClassicLevel(int level) {
        int effective = (level < 0 || level >= 8) ? 0 : level;
        return (8 - effective) / 9.0f;
    }

    /** Whether a classic fluid level (0 or 8..15) takes the 10&times; corner-height weight. */
    static boolean isClassicFullLevel(int level) {
        return level == 0 || level >= 8;
    }

    /**
     * Resting surface height of a Forge {@code BlockFluidFinite} state: quanta {@code level + 1}
     * out of {@code maxRenderHeightMeta + 1}, scaled to vanilla's {@code 8/9} surface ceiling.
     * Package-private for unit tests.
     */
    static float fluidHeightForFiniteLevel(int level, int maxRenderHeightMeta) {
        int quantaPerBlock = Math.max(1, maxRenderHeightMeta + 1);
        int quanta = Math.max(1, Math.min(quantaPerBlock, level + 1));
        return (quanta / (float) quantaPerBlock) * (8.0f / 9.0f);
    }

    private static void recordFluidHeight(Tables t, int id, Block block, IBlockState state) {
        try {
            if (block instanceof BlockLiquid) {
                int level = state.getValue(BlockLiquid.LEVEL);
                t.fluidHeight[id] = fluidHeightForClassicLevel(level);
                t.fluidFullLevel[id] = isClassicFullLevel(level);
            } else if (block instanceof net.minecraftforge.fluids.BlockFluidBase fluidBase) {
                net.minecraftforge.fluids.Fluid fluid = fluidBase.getFluid();
                if (fluid != null && fluid.isLighterThanAir()) {
                    return;
                }
                int level = state.getValue(net.minecraftforge.fluids.BlockFluidBase.LEVEL);
                if (fluidBase instanceof net.minecraftforge.fluids.BlockFluidFinite) {
                    int maxMeta = Math.max(0, fluidBase.getMaxRenderHeightMeta());
                    t.fluidHeight[id] = fluidHeightForFiniteLevel(level, maxMeta);
                    t.fluidFullLevel[id] = level >= maxMeta;
                } else {
                    t.fluidHeight[id] = fluidHeightForClassicLevel(level);
                    t.fluidFullLevel[id] = isClassicFullLevel(level);
                }
            }
        } catch (Throwable ignored) {
            // A modded liquid that omits LEVEL falls back to its baked model quads.
        }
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
        return safeQuads(model, state, facing, 0L);
    }

    private static List<BakedQuad> safeQuads(IBakedModel model, IBlockState state, EnumFacing facing, long seed) {
        try {
            List<BakedQuad> quads = model.getQuads(state, facing, seed);
            return quads == null ? List.of() : quads;
        } catch (Throwable ignored) {
            return List.of();
        }
    }

    /**
     * Tracks the quads one model scan (the unculled list plus the six facing
     * lists of one state) has already taken, so each quad is recorded exactly
     * once - the "1 quad = 1 record" invariant of DIAG-AO-BELT3-2026-12-04
     * section 6. A well-behaved model files each quad under exactly one list,
     * but a model that ignores the {@code getQuads} side argument (the IE
     * {@code ModelConveyor} is the measured case) answers the same quad in
     * every list, and the scan used to record it seven times, once per list,
     * each copy tagged with its fetching list's cull face. The copies are the
     * same geometry at the same depth, so the terrain depth test
     * (LESS_OR_EQUAL, later copies win) let the last surviving copy decide
     * the pixel, while the copy carrying the quad's true layer - the unculled
     * one, whose layerFace the lighter form computes - sat first in record
     * order and could never survive: PR #492 corrected its record and no
     * pixel moved. The first occurrence wins (the null-priority form, 案A of
     * the diagnosis): the unculled copy is also the one vanilla never culls,
     * so keeping it preserves vanilla's guarantee that the quad is drawn,
     * where keeping the declared-face list's copy instead would subject the
     * quad to this table's per-face culling, which vanilla applies only to
     * the facing lists' own draws, never to the unculled draw.
     * <p>
     * Two quads are the same quad when they are the same instance, or when
     * every field {@link #appendQuad} reads agrees: vertex data, format,
     * sprite, declared face, tint index and the diffuse-lighting flag. The
     * scan of one state holds few quads, so the distinct list is scanned
     * linearly; the tracker lives for one scan only.
     */
    static final class QuadDedup {
        private final IdentityHashMap<BakedQuad, Boolean> instances = new IdentityHashMap<>();
        private final ArrayList<BakedQuad> distinct = new ArrayList<>();

        /** True the first time a quad is seen in this scan, false for every repeat. */
        boolean firstOccurrence(BakedQuad quad) {
            if (instances.put(quad, Boolean.TRUE) != null) {
                return false;
            }
            for (BakedQuad seen : distinct) {
                if (sameQuadData(seen, quad)) {
                    return false;
                }
            }
            distinct.add(quad);
            return true;
        }

        private static boolean sameQuadData(BakedQuad a, BakedQuad b) {
            return a.getFace() == b.getFace()
                    && a.getSprite() == b.getSprite()
                    && a.getTintIndex() == b.getTintIndex()
                    && a.shouldApplyDiffuseLighting() == b.shouldApplyDiffuseLighting()
                    && a.getFormat() == b.getFormat()
                    && Arrays.equals(a.getVertexData(), b.getVertexData());
        }
    }

    /** The centroid tolerance of ruling section 5.2-4, in atlas UV space. */
    private static final float CENTROID_EPSILON = 1e-3f;

    /**
     * Per-thread scratch for the eight corner atlas UVs {@link #appendQuad} reads
     * through {@link #extractAtlasUvs} and copies into the pool lists synchronously.
     * Never retained past the append; each thread owns its array.
     */
    private static final ThreadLocal<float[]> APPEND_CORNER_UV_SCRATCH =
            ThreadLocal.withInitial(() -> new float[8]);

    /**
     * Appends one baked quad to the pool; false when the vertex format carries no positions.
     * The quad's corner UVs are extracted, normalised against its sprite and packed Q1.15
     * (ruling section 5.2). A quad whose sprite is missing/degenerate or does not contain its
     * own UV centroid is provisionally packed against what it declared and flagged for the
     * post-build correction ({@link #correctMisdeclaredSprites}); a quad with no usable UV
     * element gets the canonical full-sprite UV - and, when its sprite is unusable too, is
     * still flagged for the correction, which counts it (as a centroid-less candidate)
     * instead of letting it vanish silently. The quad's directional shade is supplied
     * alongside ({@link #diffuseShadeByte}), packed into the shade meta slot's low byte with
     * the quad's baked vertex-colour alpha in the second byte ({@link #bakedAlphaByte}).
     * Package-private for the contract test.
     */
    static boolean appendQuad(FloatList positions, IntList meta, IntList uvs,
                                      FloatList atlasUvs, IntList needsCorrection,
                                      AtlasSpriteIndex sprites, BakedQuad quad,
                                      ByteList cullFaces, int cullFace,
                                      ByteList layerFaces) {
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
            recordPoolQuad(quad, "rejected", false, Float.NaN, Float.NaN);
            return false;
        }
        int poolIndex = meta.size() / 4;
        int correctionMark = needsCorrection.size();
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
        } else if (quad.getFace() != null) {
            net.minecraft.util.math.Vec3i vec = quad.getFace().getDirectionVec();
            normalPacked = org.soutalab.facet.core.geometry.GeneralQuad.packNormal(
                    vec.getX(), vec.getY(), vec.getZ());
        } else {
            normalPacked = org.soutalab.facet.core.geometry.GeneralQuad.packNormal(0.0f, 1.0f, 0.0f);
        }
        meta.add(sprites.indexFor(quad.getSprite()));
        meta.add(normalPacked);
        meta.add(quad.getTintIndex());
        meta.add(diffuseShadeByte(quad) | (bakedAlphaByte(quad) << 8) | (bakedLight(quad) << 16));

        float[] cornerUv = APPEND_CORNER_UV_SCRATCH.get();
        boolean hasUv = extractAtlasUvs(quad, cornerUv);
        TextureAtlasSprite sprite = quad.getSprite();
        float du = sprite == null ? 0.0f : sprite.getMaxU() - sprite.getMinU();
        float dv = sprite == null ? 0.0f : sprite.getMaxV() - sprite.getMinV();
        boolean spriteUsable = sprite != null && du > 0.0f && dv > 0.0f;
        float censusCentroidU = Float.NaN;
        float censusCentroidV = Float.NaN;
        if (hasUv) {
            for (int i = 0; i < 8; i++) {
                atlasUvs.add(cornerUv[i]);
            }
            float centroidU = (cornerUv[0] + cornerUv[2] + cornerUv[4] + cornerUv[6]) / 4.0f;
            float centroidV = (cornerUv[1] + cornerUv[3] + cornerUv[5] + cornerUv[7]) / 4.0f;
            censusCentroidU = centroidU;
            censusCentroidV = centroidV;
            boolean centroidInside = spriteUsable
                    && centroidU >= sprite.getMinU() - CENTROID_EPSILON
                    && centroidU <= sprite.getMaxU() + CENTROID_EPSILON
                    && centroidV >= sprite.getMinV() - CENTROID_EPSILON
                    && centroidV <= sprite.getMaxV() + CENTROID_EPSILON;
            // Neeyo N2 (q-facet-v040-1075): a corner outside the declared rectangle
            // clamps to its edge in the Q1.15 packing even when the centroid is
            // inside, so such quads enter the correction too - it re-bases them
            // losslessly when a sprite contains every corner, and keeps the
            // declared sprite otherwise.
            boolean cornersInside = spriteUsable;
            if (spriteUsable) {
                for (int c = 0; c < 4 && cornersInside; c++) {
                    float u = cornerUv[c * 2];
                    float v = cornerUv[c * 2 + 1];
                    cornersInside = Float.isFinite(u) && Float.isFinite(v)
                            && u >= sprite.getMinU() - CENTROID_EPSILON
                            && u <= sprite.getMaxU() + CENTROID_EPSILON
                            && v >= sprite.getMinV() - CENTROID_EPSILON
                            && v <= sprite.getMaxV() + CENTROID_EPSILON;
                }
            }
            if (!spriteUsable || !centroidInside || !cornersInside) {
                needsCorrection.add(poolIndex);
            }
            for (int c = 0; c < 4; c++) {
                if (spriteUsable) {
                    uvs.add(org.soutalab.facet.core.geometry.GeneralQuad.packUv(
                            (cornerUv[c * 2] - sprite.getMinU()) / du,
                            (cornerUv[c * 2 + 1] - sprite.getMinV()) / dv));
                } else {
                    uvs.add(org.soutalab.facet.core.geometry.GeneralQuad.fullSpriteUvPacked(c));
                }
            }
        } else {
            for (int i = 0; i < 8; i++) {
                atlasUvs.add(Float.NaN);
            }
            for (int c = 0; c < 4; c++) {
                uvs.add(org.soutalab.facet.core.geometry.GeneralQuad.fullSpriteUvPacked(c));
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
        recordPoolQuad(quad, needsCorrection.size() > correctionMark ? "flagged" : "plain",
                hasUv, censusCentroidU, censusCentroidV);
        cullFaces.add((byte) cullFace);
        layerFaces.add((byte) vanillaLayerFace(quad, positions, poolIndex));
        return true;
    }

    /**
     * The AO layer choice for one quad, following the GL reference's actual
     * lighter - Forge's {@code VertexLighterFlat}/{@code VertexLighterSmoothAo}
     * (the light pipeline is enabled by default and is what renders modded
     * models in the reference). The lighter shifts every vertex by half a cell
     * along its normal before sampling - the {@code isFullCube} guard on that
     * shift is commented out in the Forge source - and the smooth lighter
     * interpolates the 3x3x3 light matrix at the shifted position, so a planar
     * quad's light leans into the cell its declared face points at, whatever
     * the quad's height inside its own cell and whatever the state's shape
     * flags say. Facet's discrete form takes that face's cell outright, the
     * same approximation the facing-quad rule (L-1a form (b)) already makes.
     * Returns the declared face's {@link TerrainDirs} index for a planar quad
     * (the axis' min equals its max over the four corners), -1 otherwise -
     * including a quad with no declared face at all (the cross/plant form,
     * whose flat own-cell layer is the 2026-11-29 synthesis ruling's
     * section 4-1 shape).
     * <p>
     * The earlier form reproduced vanilla {@code AmbientOcclusionFace} shape
     * bit0 instead (planar AND flush-or-full-cube) and never fired for the IE
     * conveyor belt top quad: the belt is planar at y=0.13 (not flush) and
     * {@code BlockConveyor} marks every meta not-normal-block, so its
     * {@code isFullCube()} is false - while the GL reference lit the same quad
     * from the cell above through the lighter shift above (diagnosis
     * DIAG-AO-BELT-2026-12-04). {@code positions} is the record list the quad
     * was just appended to, at record index {@code poolIndex}.
     * Package-private for the contract test.
     */
    static int vanillaLayerFace(BakedQuad quad, FloatList positions, int poolIndex) {
        EnumFacing face = quad.getFace();
        if (face == null) {
            return -1;
        }
        int dir = face.getIndex();
        int axis = TerrainDirs.axis(dir);
        float min = Float.POSITIVE_INFINITY;
        float max = Float.NEGATIVE_INFINITY;
        for (int c = 0; c < 4; c++) {
            float v = positions.getFloat(poolIndex * 12 + c * 3 + axis);
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        return min == max ? dir : -1;
    }

    /**
     * The directional shade byte of one baked quad: the diffuse factor the game's own
     * terrain lighter (Forge's {@code VertexLighterFlat}, whose smooth/AO subclass only
     * adds the occlusion term) would multiply into this quad's vertex colours, computed
     * at table build because the record carries one byte per quad where the lighter
     * shades per vertex. Two facts of the lighter are reproduced exactly:
     * <ul>
     *   <li>a quad whose model element is {@code shade: false} applies no diffuse at
     *   all - {@link BakedQuad#shouldApplyDiffuseLighting()} is false and the factor
     *   is 1.0 (255). The cross models' diagonal elements are the standing example;
     *   their 45-degree normals carry no directional shade in the game either.</li>
     *   <li>otherwise the factor is {@code LightUtil.diffuseLight} of the vertex
     *   normal, {@code min(x*x*0.6 + y*y*((3+y)/4) + z*z*0.8, 1)} - corner 0's normal
     *   speaks for the quad, the same corner the record's other captures read. On
     *   axis normals the formula returns the vanilla facing table
     *   ({@link TerrainDirs#shade(int)}: down 0.5, up 1.0, north/south 0.8, west/east 0.6)
     *   exactly, so a general-path face agrees with the axis path's directly written
     *   table value for the same facing. The normal source mirrors
     *   {@link #appendQuad}'s own packing: the NORMAL element when the format carries
     *   one, else the baked facing's direction vector; a quad with neither keeps
     *   255.</li>
     * </ul>
     * The baked vertex colour is NOT a shade source: it used to be read here on the
     * premise that FaceBakery's grey survives into the runtime's quads, but the
     * shade-capture census (LEG-GRASS-SHADE-CENSUS-2026-12-02) measured all 61,115
     * quads of a real face-table build reading 255 from their COLOR element - the
     * runtime's bake writes white whatever the element's shade flag - so every
     * general quad rendered at factor 1.0 and the directional shade was lost whole
     * (ledger R-363: grass sides at the raw texel brightness). The flag and the
     * normal are the carriers that do survive the bake, and they are what the
     * lighter itself consumes.
     */
    static int diffuseShadeByte(BakedQuad quad) {
        if (!quad.shouldApplyDiffuseLighting()) {
            return 255;
        }
        int[] vertexData = quad.getVertexData();
        VertexFormat format = quad.getFormat();
        int normalOffset = -1;
        int elementByteOffset = 0;
        for (VertexFormatElement element : format.getElements()) {
            if (element.getUsage() == VertexFormatElement.EnumUsage.NORMAL) {
                normalOffset = elementByteOffset / 4;
            }
            elementByteOffset += element.getSize();
        }
        float nx;
        float ny;
        float nz;
        if (normalOffset >= 0 && vertexData.length > normalOffset) {
            int packed = vertexData[normalOffset];
            nx = (byte) (packed & 0xFF) / 127.0f;
            ny = (byte) ((packed >>> 8) & 0xFF) / 127.0f;
            nz = (byte) ((packed >>> 16) & 0xFF) / 127.0f;
        } else if (quad.getFace() != null) {
            net.minecraft.util.math.Vec3i vec = quad.getFace().getDirectionVec();
            nx = vec.getX();
            ny = vec.getY();
            nz = vec.getZ();
        } else {
            return 255;
        }
        float diffuse = Math.min(nx * nx * 0.6f + ny * ny * ((3.0f + ny) / 4.0f)
                + nz * nz * 0.8f, 1.0f);
        return Math.round(diffuse * 255.0f);
    }

    /**
     * The baked vertex-colour alpha byte of one baked quad (WATER-02): bits 24..31 of corner
     * 0's COLOR element. Unlike the shade byte ({@link #diffuseShadeByte}, which the bake's
     * white does not carry and which is therefore computed from the quad's diffuse flag and
     * normal), the alpha IS baker data: FaceBakery writes 0xFF there ({@code getFaceShadeColor}
     * composes {@code 0xFF000000 | shade}), Forge's BakedFluid writes the fluid colour's alpha, and
     * vanilla's model renderer preserves the byte end to end (its colour multiplier touches
     * RGB only), so this byte is the alpha the terrain vertex colour carries in vanilla. A
     * quad whose vertex format has no COLOR element is opaque (255): vanilla's fluid
     * renderer likewise writes alpha 1.0 for the geometry it tessellates without a baked
     * colour.
     */
    static int bakedAlphaByte(BakedQuad quad) {
        return bakedColor(quad) >>> 24;
    }

    /** Corner 0's COLOR element as the buffer holds it, {@code 0xAABBGGRR}; opaque white without one. */
    private static int bakedColor(BakedQuad quad) {
        int[] vertexData = quad.getVertexData();
        VertexFormat format = quad.getFormat();
        int colorOffset = -1;
        int elementByteOffset = 0;
        for (VertexFormatElement element : format.getElements()) {
            if (element.getUsage() == VertexFormatElement.EnumUsage.COLOR) {
                colorOffset = elementByteOffset / 4;
            }
            elementByteOffset += element.getSize();
        }
        if (colorOffset >= 0 && vertexData.length > colorOffset) {
            return vertexData[colorOffset];
        }
        return 0xFFFFFFFF;
    }

    /**
     * The colour ({@code 0xRRGGBB}) a liquid's model bakes into its quads; see {@link BlockFaceData#fluidColor}.
     * Read here for rising gases as well, whose quads are captured per cell: the colour belongs to the fluid and
     * not to the cell. A missing sprite marks a model that has nothing to say.
     */
    static int bakedFluidColor(IBakedModel model, IBlockState state) {
        try {
            for (EnumFacing facing : EnumFacing.VALUES) {
                for (BakedQuad quad : model.getQuads(state, facing, 0L)) {
                    if (quad.getSprite() != null && !"missingno".equals(quad.getSprite().getIconName())) {
                        int abgr = bakedColor(quad);
                        return (abgr & 0xFF) << 16 | abgr & 0xFF00 | (abgr >>> 16) & 0xFF;
                    }
                }
            }
        } catch (Throwable ignored) {
            // A model that needs a real cell keeps white, its colour before this was read.
        }
        return 0xFFFFFF;
    }

    // ---------------------------------------------------------------------------------------------
    // BlockFaceData
    // ---------------------------------------------------------------------------------------------

    @Override
    public boolean isAir(int state) {
        if (state < 0 || state >= stateCount) {
            return true;
        }
        StateRow row = row(state);
        return row != null ? row.air : air[state];
    }

    @Override
    public int cellBoardFlags(int state) {
        if (state < 0 || state >= stateCount) {
            return BlockFaceData.BOARD_IS_AIR;
        }
        StateRow row = row(state);
        if (row != null) {
            return row.boardFlags;
        }
        if (boardFlags != null) {
            return boardFlags[state];
        }
        return state == BlockFaceData.AIR ? BlockFaceData.BOARD_IS_AIR : 0;
    }

    @Override
    public boolean isFullCube(int state) {
        if (state < 0 || state >= stateCount) {
            return false;
        }
        StateRow row = row(state);
        return row != null ? row.fullCube : fullCube[state];
    }

    @Override
    public boolean occludes(int state, int dir) {
        if (state < 0 || state >= stateCount) {
            return false;
        }
        StateRow row = row(state);
        return row != null ? row.occludes(dir) : occludes[state * 6 + dir];
    }

    @Override
    public boolean cullsSameState(int state) {
        if (state < 0 || state >= stateCount) {
            return false;
        }
        StateRow row = row(state);
        return row != null ? row.cullsSame : cullsSame[state];
    }

    @Override
    public int sameBlockCullGroup(int state) {
        if (state < 0 || state >= stateCount) {
            return 0;
        }
        StateRow row = row(state);
        return row != null ? row.sameBlockGroup : sameBlockGroup[state];
    }

    @Override
    public int liquidMaterialGroup(int state) {
        if (state < 0 || state >= stateCount) {
            return 0;
        }
        StateRow row = row(state);
        return row != null ? row.liquidGroup : liquidGroup[state];
    }

    @Override
    public int layer(int state) {
        if (state < 0 || state >= stateCount) {
            return TerrainLayer.SOLID.ordinal();
        }
        StateRow row = row(state);
        return row != null ? row.layer : layer[state];
    }

    @Override
    public TerrainCtm terrainCtm() {
        return terrainCtm;
    }

    @Override
    public boolean isPillarState(int state) {
        if (state < 0 || state >= stateCount) {
            return false;
        }
        StateRow row = row(state);
        if (row != null) {
            return row.pillarState;
        }
        return pillarState != null && pillarState[state];
    }

    String ctmBlockName(int id) {
        if (id < 0 || id >= ctmBlockNames.length) {
            return "";
        }
        return ctmBlockNames[id];
    }

    int ctmMetadata(int id) {
        IBlockState state = states.get(id);
        return state.getBlock().getMetaFromState(state);
    }

    /** The named property's value of a state, as its property names it; null when the block has none. */
    String ctmProperty(int id, String property) {
        IBlockState state = states.get(id);
        for (var entry : state.getProperties().entrySet()) {
            if (entry.getKey().getName().equals(property)) {
                return propertyValueName(entry.getKey(), entry.getValue());
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Comparable<T>> String propertyValueName(
            net.minecraft.block.properties.IProperty<T> property, Comparable<?> value) {
        return property.getName((T) value);
    }

    Material ctmMaterial(int id) {
        return states.get(id).getMaterial();
    }

    @Override
    public int faceTexture(int state, int dir) {
        if (state < 0 || state >= stateCount) {
            return 0;
        }
        StateRow row = row(state);
        return row != null ? row.faceInt(dir, StateRow.FACE_TEXTURE) : faceTexture[state * 6 + dir];
    }

    @Override
    public int faceCell(int state, int dir) {
        if (state < 0 || state >= stateCount) {
            return 0;
        }
        StateRow row = row(state);
        return row != null ? row.faceInt(dir, StateRow.FACE_CELL) : faceCell[state * 6 + dir];
    }

    @Override
    public void spriteRect(int textureIndex, float[] out) {
        // The very entries the vertex stage composes atlas UVs from; an index outside the
        // table resolves to entry 0, the stage's own fallback rectangle.
        sprites.rectInto(textureIndex, out);
    }

    @Override
    public int faceTintIndex(int state, int dir) {
        if (state < 0 || state >= stateCount) {
            return -1;
        }
        StateRow row = row(state);
        return row != null ? row.faceInt(dir, StateRow.FACE_TINT) : faceTintIndices[state * 6 + dir];
    }

    @Override
    public int faceAlpha(int state, int dir) {
        if (state < 0 || state >= stateCount) {
            return 255;
        }
        StateRow row = row(state);
        return row != null ? row.faceByte(dir, StateRow.BYTE_ALPHA)
                : faceAlpha[state * 6 + dir] & 0xFF;
    }

    @Override
    public int faceOverlayTexture(int state, int dir) {
        if (state < 0 || state >= stateCount) {
            return -1;
        }
        StateRow row = row(state);
        return row != null ? row.faceInt(dir, StateRow.FACE_OVERLAY_TEXTURE)
                : faceOverlayTexture[state * 6 + dir];
    }

    @Override
    public int faceOverlayCell(int state, int dir) {
        if (state < 0 || state >= stateCount) {
            return 0;
        }
        StateRow row = row(state);
        return row != null ? row.faceInt(dir, StateRow.FACE_OVERLAY_CELL)
                : faceOverlayCell[state * 6 + dir];
    }

    @Override
    public int faceOverlayTintIndex(int state, int dir) {
        if (state < 0 || state >= stateCount) {
            return -1;
        }
        StateRow row = row(state);
        return row != null ? row.faceInt(dir, StateRow.FACE_OVERLAY_TINT)
                : faceOverlayTintIndices[state * 6 + dir];
    }

    @Override
    public int faceOverlayAlpha(int state, int dir) {
        if (state < 0 || state >= stateCount) {
            return 255;
        }
        StateRow row = row(state);
        return row != null ? row.faceByte(dir, StateRow.BYTE_OVERLAY_ALPHA)
                : faceOverlayAlpha[state * 6 + dir] & 0xFF;
    }

    @Override
    public int faceVariantClass(int state, int dir) {
        if (state < 0 || state >= stateCount) {
            return 0;
        }
        StateRow row = row(state);
        return row != null ? row.faceByte(dir, StateRow.BYTE_VARIANT)
                : faceVariantClass[state * 6 + dir] & 0xFF;
    }

    @Override
    public FaceLook[] faceLooks(int state, int dir) {
        if (state < 0 || state >= stateCount) {
            return null;
        }
        StateRow row = row(state);
        return row != null ? row.faceLooks[dir] : faceLooks[state * 6 + dir];
    }

    @Override
    public boolean faceEscapesToGeneral(int state, int dir) {
        if (state < 0 || state >= stateCount) {
            return false;
        }
        StateRow row = row(state);
        return row != null ? row.faceEscapes(dir) : faceGeneral[state * 6 + dir];
    }

    @Override
    public boolean isLeaves(int state) {
        if (state < 0 || state >= stateCount) {
            return false;
        }
        StateRow row = row(state);
        return row != null ? row.leaves : leaves[state];
    }

    @Override
    public boolean isSpriteOpaque(int textureIndex) {
        return sprites.isOpaque(textureIndex);
    }

    @Override
    public boolean isLiquid(int state) {
        if (state < 0 || state >= stateCount) {
            return false;
        }
        StateRow row = row(state);
        return row != null ? row.liquid : liquid[state];
    }

    @Override
    public float fluidHeight(int state) {
        if (state < 0 || state >= stateCount) {
            return 0.0f;
        }
        StateRow row = row(state);
        return row != null ? row.fluidHeight : fluidHeight[state];
    }

    @Override
    public boolean isFluidFullLevel(int state) {
        if (state < 0 || state >= stateCount) {
            return false;
        }
        StateRow row = row(state);
        return row != null ? row.fluidFullLevel : fluidFullLevel[state];
    }

    @Override
    public boolean isSolidMaterial(int state) {
        if (state < 0 || state >= stateCount) {
            return false;
        }
        StateRow row = row(state);
        return row != null ? row.solidMaterial : solidMaterial[state];
    }

    @Override
    public int fluidColor(int state) {
        if (state < 0 || state >= stateCount) {
            return 0xFFFFFF;
        }
        StateRow row = row(state);
        return row != null ? row.fluidColor : fluidColor[state];
    }

    @Override
    public int fluidAlpha(int state) {
        if (state < 0 || state >= stateCount) {
            return 255;
        }
        StateRow row = row(state);
        return row != null ? row.fluidAlpha : fluidAlpha[state] & 0xFF;
    }

    @Override
    public boolean isSideSolid(int state, int dir) {
        if (state < 0 || state >= stateCount) {
            return false;
        }
        StateRow row = row(state);
        return row != null ? row.sideSolid(dir) : sideSolid[state * 6 + dir];
    }

    @Override
    public boolean noGreedyWhenPack(int state) {
        if (state < 0 || state >= stateCount) {
            return false;
        }
        StateRow row = row(state);
        return row != null ? row.noGreedy : noGreedy[state];
    }

    @Override
    public short mcEntityId(int state) {
        if (state < 0 || state >= stateCount) {
            return 0;
        }
        StateRow row = row(state);
        return row != null ? row.mcEntity : mcEntity[state];
    }

    @Override
    public int lightValue(int state) {
        if (state < 0 || state >= stateCount) {
            return 0;
        }
        StateRow row = row(state);
        return row != null ? row.lightEmission : lightEmission[state] & 0xFF;
    }

    /**
     * Resolves the pack's {@code ambientOcclusionLevel} into a finite {@code [0, 1]} scale
     * ({@code 1.0f} when no pack is active or the value is non-finite).
     */
    static float resolveAmbientOcclusionLevel(
            @org.jetbrains.annotations.Nullable
            org.soutalab.facet.shader.block_rendering.BlockRenderingSettings packSettings) {
        if (packSettings == null) {
            return 1.0f;
        }
        return SectionMesher.sanitizeAmbientOcclusionLevel(packSettings.ambientOcclusionLevel());
    }

    @Override
    public float ambientOcclusionLevel() {
        return ambientOcclusionLevel;
    }

    @Override
    public float aoLightValue(int state) {
        if (state < 0 || state >= stateCount) {
            return 1.0f;
        }
        StateRow row = row(state);
        return row != null ? row.aoValue : aoValue[state];
    }

    @Override
    public boolean modelAmbientOcclusion(int state) {
        if (state < 0 || state >= stateCount) {
            return true;
        }
        StateRow row = row(state);
        return row != null ? row.modelAo : modelAo[state];
    }

    @Override
    public boolean isTranslucent(int state) {
        if (state < 0 || state >= stateCount) {
            return false;
        }
        StateRow row = row(state);
        return row != null ? row.translucent : translucent[state];
    }

    @Override
    public int generalQuadCount(int state) {
        StateQuads quads = quadsForRead(state);
        return quads == null ? 0 : quads.count;
    }

    @Override
    public int[] generalVariants(int state) {
        StateQuads quads = quadsForRead(state);
        return quads == null ? null : quads.variants;
    }

    @Override
    public boolean generalQuadDuplicate(int state, int quadIndex) {
        if (state < 0 || state >= stateCount || quadIndex < 0) {
            return false;
        }
        StateQuads quads = quadsForRead(state);
        return quads != null && quads.isDuplicate(quadIndex);
    }

    @Override
    public boolean isDynamicModel(int state) {
        if (state < 0 || state >= stateCount) {
            return false;
        }
        StateRow row = row(state);
        return row != null ? row.dynamicModel : dynamicModel[state];
    }

    @Override
    public boolean hasPositionOffset(int state) {
        if (state < 0 || state >= stateCount) {
            return false;
        }
        StateRow row = row(state);
        return row != null ? row.positionOffset : positionOffset[state];
    }

    @Override
    public void positionOffset(int state, int worldX, int worldY, int worldZ, float[] out) {
        Vec3d offset = offsetAt(states.get(state), new BlockPos(worldX, worldY, worldZ));
        out[0] = (float) offset.x;
        out[1] = (float) offset.y;
        out[2] = (float) offset.z;
    }

    /** The block's own answer; a block that needs a real world for it stays unshifted. */
    private static Vec3d offsetAt(IBlockState state, BlockPos pos) {
        try {
            return state.getOffset(STUB_ACCESS, pos);
        } catch (Throwable ignored) {
            return Vec3d.ZERO;
        }
    }

    @Override
    public void readGeneralQuad(int state, int quadIndex, ModelQuadView out) {
        StateQuads quads = quadsForRead(state);
        if (quads == null || quadIndex < 0 || quadIndex >= quads.count) {
            return;
        }
        quads.readInto(quadIndex, out);
        out.noGreedyWhenPack = noGreedyWhenPack(state);
    }

    // ---------------------------------------------------------------------------------------------
    // The dynamic-model capture (R-143): per-cell quads for extended-state models
    // ---------------------------------------------------------------------------------------------

    // One cell's converted records, reused across captures. Capture runs inside the
    // scanner's fill, which is render-thread only, so the scratch is single-owner
    // exactly like the scanner's own working set.
    private final FloatArrayList dynPositions = new FloatArrayList();
    private final IntArrayList dynMeta = new IntArrayList();
    private final IntArrayList dynUvs = new IntArrayList();
    private final FloatArrayList dynAtlasUvs = new FloatArrayList();
    private final IntArrayList dynNeedsCorrection = new IntArrayList();
    private final ByteArrayList dynCullFaces = new ByteArrayList();
    private static final BlockRenderLayer[] MODEL_LAYERS = BlockRenderLayer.values();
    private final ByteArrayList dynRenderLayers = new ByteArrayList();
    private final ByteArrayList dynLayerFaces = new ByteArrayList();

    // The capture's cost share, published for the driver's setup-statistics line:
    // fills accumulate into the statics and the driver drains them beside the tint
    // totals, so a leg log prices the per-cell getQuads calls directly.
    private static long dynCaptureCellsTotal;
    private static long dynCaptureQuadsTotal;
    private static long dynCaptureNanosTotal;

    /**
     * The setup-statistics segment for the dynamic-model capture since the last
     * drain ({@code dynCells} / {@code dynQuads} / {@code dynMs}), or the empty
     * string when no dynamic cell was captured in the window; resets the totals.
     */
    static String drainDynamicCaptureStats() {
        if (dynCaptureCellsTotal == 0L) {
            return "";
        }
        String segment = "dynCells=" + dynCaptureCellsTotal
                + " dynQuads=" + dynCaptureQuadsTotal
                + " dynMs=" + String.format(java.util.Locale.ROOT, "%.3f",
                        dynCaptureNanosTotal / 1_000_000.0);
        dynCaptureCellsTotal = 0L;
        dynCaptureQuadsTotal = 0L;
        dynCaptureNanosTotal = 0L;
        return segment;
    }

    /**
     * Appends a model's quads for one state to local record lists, in the pool's
     * general-path order and cull tagging: the unculled (null-facing) list first
     * with cull face -1, then each facing's list tagged with that facing's index.
     * The per-quad conversion is {@link #appendQuad} itself - the same conversion
     * the pool build runs - so a captured record is indistinguishable from a
     * pooled one. A quad a side-ignoring model answers in several lists is
     * recorded once, at its first (unculled) occurrence - see {@link QuadDedup}.
     * Package-private for the contract test.
     */
    static int appendModelQuads(IBakedModel model, IBlockState state, long seed, AtlasSpriteIndex sprites,
                                FloatList positions, IntList meta, IntList uvs,
                                FloatList atlasUvs, IntList needsCorrection,
                                ByteList cullFaces, ByteList layerFaces) {
        return appendModelQuads(model, state, seed, sprites, positions, meta, uvs, atlasUvs,
                needsCorrection, cullFaces, layerFaces, new QuadDedup());
    }

    private static int appendModelQuads(IBakedModel model, IBlockState state, long seed, AtlasSpriteIndex sprites,
                                FloatList positions, IntList meta, IntList uvs,
                                FloatList atlasUvs, IntList needsCorrection,
                                ByteList cullFaces, ByteList layerFaces, QuadDedup dedup) {
        int written = 0;
        for (BakedQuad quad : safeQuads(model, state, null, seed)) {
            if (dedup.firstOccurrence(quad)
                    && appendQuad(positions, meta, uvs, atlasUvs, needsCorrection, sprites, quad,
                    cullFaces, -1, layerFaces)) {
                written++;
            }
        }
        for (EnumFacing facing : EnumFacing.VALUES) {
            for (BakedQuad quad : safeQuads(model, state, facing, seed)) {
                if (dedup.firstOccurrence(quad)
                        && appendQuad(positions, meta, uvs, atlasUvs, needsCorrection, sprites, quad,
                        cullFaces, facing.getIndex(), layerFaces)) {
                    written++;
                }
            }
        }
        return written;
    }

    /**
     * Captures one dynamic-model cell's quads into the snapshot: resolves the
     * extended state against the live world (the step the per-state pool build
     * cannot take), asks the model for its quads with that state, converts them
     * with the pool's own conversion and stores the records on the snapshot.
     * Called from the scanner's fill for inner cells of dynamic states only.
     * A block whose extended-state assembly throws keeps the stored state - the
     * capture then bakes what the pool would have baked - and a missing model
     * captures nothing, the same degradation the pool build applies.
     */
    public void captureDynamicCell(WorldSectionSnapshot snapshot, int cellIndex, int stateId,
                                   IBlockState state, IBlockAccess world, BlockPos pos) {
        // The model resolves from the STORED state, never the extended one -
        // the vanilla contract in BlockRendererDispatcher.renderBlock: the
        // model comes from getModelForState(actualState), whose baked-model
        // store is keyed by registry state instances, and the extended state
        // is passed only as the getQuads argument. Resolving from the extended
        // state misses that store and lands on the missing model (measured on
        // the R-143 acceptance leg: every capture returned the missing model's
        // 6 quads).
        captureDynamicCell(snapshot, cellIndex, stateId, state, modelFor(state), world, pos);
    }

    void captureDynamicCell(WorldSectionSnapshot snapshot, int cellIndex, int stateId, IBlockState state,
                            IBakedModel model, IBlockAccess world, BlockPos pos) {
        long started = System.nanoTime();
        if (cclHandles(state.getRenderType())) {
            int written = captureCclCell(snapshot, cellIndex, state, world, pos);
            dynCaptureCellsTotal++;
            dynCaptureQuadsTotal += written;
            dynCaptureNanosTotal += System.nanoTime() - started;
            return;
        }
        IBlockState extended = state;
        try {
            IBlockState resolved = state.getBlock().getExtendedState(state, world, pos);
            if (resolved != null) {
                extended = resolved;
            }
        } catch (Throwable ignored) {
            // The stored state stands (see the javadoc).
        }
        int written = 0;
        if (model != null) {
            dynPositions.clear();
            dynMeta.clear();
            dynUvs.clear();
            dynAtlasUvs.clear();
            dynNeedsCorrection.clear();
            dynCullFaces.clear();
            dynLayerFaces.clear();
            // BlockModelRenderer passes every model the cell's position seed, not only weighted
            // ones: a custom model may shape itself by it (Thaumcraft's crystals do).
            long seed = MathHelper.getPositionRandom(pos);
            dynRenderLayers.clear();
            // Multipart models may emit the cable only in CUTOUT and a facade
            // in another layer. Query each supported layer with the same seed.
            BlockRenderLayer previous = net.minecraftforge.client.MinecraftForgeClient.getRenderLayer();
            QuadDedup dedup = new QuadDedup();
            try {
                for (BlockRenderLayer layer : MODEL_LAYERS) {
                    if (!state.getBlock().canRenderInLayer(state, layer)) {
                        continue;
                    }
                    net.minecraftforge.client.ForgeHooksClient.setRenderLayer(layer);
                    written += appendModelQuads(model, extended, seed, sprites, dynPositions, dynMeta,
                            dynUvs, dynAtlasUvs, dynNeedsCorrection, dynCullFaces, dynLayerFaces, dedup);
                    int bucket = layer == BlockRenderLayer.SOLID ? TerrainLayer.SOLID.ordinal()
                            : layer == BlockRenderLayer.TRANSLUCENT ? TerrainLayer.TRANSLUCENT.ordinal()
                            : TerrainLayer.CUTOUT.ordinal();
                    while (dynRenderLayers.size() < written) {
                        dynRenderLayers.add((byte) bucket);
                    }
                }
            } finally {
                net.minecraftforge.client.ForgeHooksClient.setRenderLayer(previous);
            }
            if (written > 0) {
                // The same post-pass the pool build runs, over the cell's local
                // lists (its indices are list-relative by construction). Its
                // census counters are the build's - a capture-time increment is
                // folded into the totals the next build's reset discards, which
                // is acceptable: the census speaks for the pool, not the capture.
                correctMisdeclaredSprites(sprites, dynMeta, dynUvs, dynAtlasUvs,
                        dynNeedsCorrection);
                // The AO opt-out the table build leaves at its default for this state
                // (#2026): asked here, per cell, with the extended state, exactly as
                // BlockModelRenderer.renderModel asks it.
                boolean modelAo = true;
                try {
                    modelAo = model.isAmbientOcclusion(extended);
                } catch (Throwable ignored) {
                    // The AO-on default stands, as at table build.
                }
                snapshot.setDynamicCellQuads(cellIndex, dynPositions, dynMeta, dynUvs,
                        dynCullFaces, dynLayerFaces, modelAo, dynRenderLayers);
                // The state's tint-index set is discovered here, from the
                // captured records - the table build must not query the model
                // for it (see the fillRow bypass), and each record carries its
                // quad's own tint index, so the set is exact for this variant.
                noteDynamicTintIndices(stateId, dynMeta, written);
            }
        }
        dynCaptureCellsTotal++;
        dynCaptureQuadsTotal += written;
        dynCaptureNanosTotal += System.nanoTime() - started;
    }

    // CodeChickenLib's block-rendering registry, reached reflectively: Facet
    // carries no compile dependency on CCL, and the registry class name plus
    // its two static entry points are the stable contract FMP and kin register
    // against. canHandle answers whether a custom EnumBlockRenderType has a
    // handler; renderBlock is package-private in CCL, so it is opened once.
    private static volatile java.lang.reflect.Method cclCanHandle;
    private static volatile java.lang.reflect.Method cclRenderBlock;
    private static volatile boolean cclLookupDone;
    private static final java.util.Map<EnumBlockRenderType, Boolean> CCL_HANDLED =
            new java.util.concurrent.ConcurrentHashMap<EnumBlockRenderType, Boolean>();

    static boolean cclHandles(EnumBlockRenderType type) {
        if (type == EnumBlockRenderType.MODEL || type == EnumBlockRenderType.LIQUID
                || type == EnumBlockRenderType.INVISIBLE
                || type == EnumBlockRenderType.ENTITYBLOCK_ANIMATED) {
            return false;
        }
        Boolean cached = CCL_HANDLED.get(type);
        if (cached != null) {
            return cached.booleanValue();
        }
        boolean handled = false;
        try {
            if (!cclLookupDone) {
                Class<?> registry = Class.forName(
                        "codechicken.lib.render.block.BlockRenderingRegistry");
                cclCanHandle = registry.getMethod("canHandle", EnumBlockRenderType.class);
                cclRenderBlock = registry.getDeclaredMethod("renderBlock",
                        IBlockAccess.class, BlockPos.class, IBlockState.class,
                        net.minecraft.client.renderer.BufferBuilder.class);
                cclRenderBlock.setAccessible(true);
                cclLookupDone = true;
            }
            handled = Boolean.TRUE.equals(cclCanHandle.invoke(null, type));
        } catch (Throwable ignored) {
            // No CCL in this environment: custom types keep the old behaviour.
            cclLookupDone = true;
        }
        CCL_HANDLED.put(type, Boolean.valueOf(handled));
        return handled;
    }

    /**
     * Captures one CCL-handled cell (item 31, q-1149): replays the registry
     * handler the way vanilla's chunk rebuild does - once per render layer
     * with Forge's current-layer slot set, into a BLOCK-format buffer
     * translated to block-local coordinates - and converts the vertices to
     * the dynamic record layout. A part that ignores the layer answers in
     * every pass, so identical quads are recorded once. The vertex colour
     * carries the part's tint times its directional shade; the record split
     * recovers hue as a synthetic extra tint (index 1000+slot, written
     * straight to the snapshot so the scanner's handler-based tint
     * resolution never sees it) and brightness as the shade byte.
     */
    private int captureCclCell(WorldSectionSnapshot snapshot, int cellIndex,
                               IBlockState state, IBlockAccess world, BlockPos pos) {
        dynPositions.clear();
        dynMeta.clear();
        dynUvs.clear();
        dynAtlasUvs.clear();
        dynNeedsCorrection.clear();
        dynCullFaces.clear();
        dynLayerFaces.clear();
        java.util.Set<String> seen = new java.util.HashSet<String>();
        java.util.Map<Integer, Integer> tintSlots = new java.util.HashMap<Integer, Integer>();
        net.minecraft.client.renderer.BufferBuilder buffer =
                new net.minecraft.client.renderer.BufferBuilder(4096);
        BlockRenderLayer previousLayer = net.minecraftforge.client.MinecraftForgeClient.getRenderLayer();
        int written = 0;
        try {
            for (BlockRenderLayer layer : BlockRenderLayer.values()) {
                net.minecraftforge.client.ForgeHooksClient.setRenderLayer(layer);
                buffer.begin(org.lwjgl.opengl.GL11.GL_QUADS,
                        net.minecraft.client.renderer.vertex.DefaultVertexFormats.BLOCK);
                buffer.setTranslation(-pos.getX(), -pos.getY(), -pos.getZ());
                try {
                    cclRenderBlock.invoke(null, world, pos, state, buffer);
                } catch (Throwable ignored) {
                    // A handler that throws mid-pass keeps what it wrote.
                }
                buffer.finishDrawing();
                written += appendCclVertices(buffer.getByteBuffer(), buffer.getVertexCount(),
                        seen, tintSlots, snapshot, cellIndex);
                buffer.reset();
            }
        } finally {
            net.minecraftforge.client.ForgeHooksClient.setRenderLayer(previousLayer);
        }
        if (written > 0) {
            snapshot.setDynamicCellQuads(cellIndex, dynPositions, dynMeta, dynUvs,
                    dynCullFaces, dynLayerFaces);
        }
        return written;
    }

    /** Converts BLOCK-format vertices (28 B: pos 3f, colour 4ub, uv 2f, light 2s, normal 3b). */
    private int appendCclVertices(java.nio.ByteBuffer bytes, int vertexCount,
                                  java.util.Set<String> seen,
                                  java.util.Map<Integer, Integer> tintSlots,
                                  WorldSectionSnapshot snapshot, int cellIndex) {
        java.nio.ByteBuffer in = bytes.duplicate();
        in.order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int written = 0;
        float[] positions = new float[12];
        float[] us = new float[4];
        float[] vs = new float[4];
        int[] reds = new int[4];
        int[] greens = new int[4];
        int[] blues = new int[4];
        int[] alphas = new int[4];
        for (int q = 0; q + 4 <= vertexCount; q += 4) {
            StringBuilder key = new StringBuilder();
            for (int c = 0; c < 4; c++) {
                int v = (q + c) * 28;
                positions[c * 3] = in.getFloat(v);
                positions[c * 3 + 1] = in.getFloat(v + 4);
                positions[c * 3 + 2] = in.getFloat(v + 8);
                int color = in.getInt(v + 12);
                reds[c] = color & 0xFF;
                greens[c] = (color >>> 8) & 0xFF;
                blues[c] = (color >>> 16) & 0xFF;
                alphas[c] = (color >>> 24) & 0xFF;
                us[c] = in.getFloat(v + 16);
                vs[c] = in.getFloat(v + 20);
                key.append(Float.floatToRawIntBits(positions[c * 3])).append(',')
                        .append(Float.floatToRawIntBits(positions[c * 3 + 1])).append(',')
                        .append(Float.floatToRawIntBits(positions[c * 3 + 2])).append(',')
                        .append(color).append(',')
                        .append(Float.floatToRawIntBits(us[c])).append(',')
                        .append(Float.floatToRawIntBits(vs[c])).append(';');
            }
            if (!seen.add(key.toString())) {
                continue;
            }
            float centroidU = (us[0] + us[1] + us[2] + us[3]) * 0.25f;
            float centroidV = (vs[0] + vs[1] + vs[2] + vs[3]) * 0.25f;
            TextureAtlasSprite sprite = spriteForAtlasUv(centroidU, centroidV);
            int textureIndex = sprite == null ? 0 : sprites.indexFor(sprite);
            for (int k = 0; k < 12; k++) {
                dynPositions.add(positions[k]);
            }
            int maxChannel = 0;
            int alpha = 255;
            for (int c = 0; c < 4; c++) {
                maxChannel = Math.max(maxChannel,
                        Math.max(reds[c], Math.max(greens[c], blues[c])));
                alpha = Math.min(alpha, alphas[c]);
            }
            int tintIndex = -1;
            if (maxChannel > 0) {
                int r = Math.max(reds[0], Math.max(reds[1], Math.max(reds[2], reds[3])));
                int g = Math.max(greens[0], Math.max(greens[1], Math.max(greens[2], greens[3])));
                int b = Math.max(blues[0], Math.max(blues[1], Math.max(blues[2], blues[3])));
                int hue = ((r * 255 / maxChannel) << 16) | ((g * 255 / maxChannel) << 8)
                        | (b * 255 / maxChannel);
                if (hue != 0xFFFFFF) {
                    Integer slot = tintSlots.get(Integer.valueOf(hue));
                    if (slot == null) {
                        slot = Integer.valueOf(1000 + tintSlots.size());
                        tintSlots.put(Integer.valueOf(hue), slot);
                        snapshot.setExtraTint(cellIndex, slot.intValue(), hue);
                    }
                    tintIndex = slot.intValue();
                }
            }
            dynMeta.add(textureIndex);
            dynMeta.add(geometricNormalPacked(positions));
            dynMeta.add(tintIndex);
            dynMeta.add(maxChannel | (alpha << 8));
            float du = sprite == null ? 0.0f : sprite.getMaxU() - sprite.getMinU();
            float dv = sprite == null ? 0.0f : sprite.getMaxV() - sprite.getMinV();
            for (int c = 0; c < 4; c++) {
                dynUvs.add(sprite == null
                        ? org.soutalab.facet.core.geometry.GeneralQuad.fullSpriteUvPacked(c)
                        : org.soutalab.facet.core.geometry.GeneralQuad.packUv(
                                du > 0.0f ? (us[c] - sprite.getMinU()) / du : 0.0f,
                                dv > 0.0f ? (vs[c] - sprite.getMinV()) / dv : 0.0f));
            }
            dynCullFaces.add((byte) -1);
            dynLayerFaces.add((byte) -1);
            written++;
        }
        return written;
    }

    /** The geometric normal of one quad, corners 0, 1, 3 (BLOCK bytes carry none usable). */
    private static int geometricNormalPacked(float[] p) {
        float ax = p[3] - p[0];
        float ay = p[4] - p[1];
        float az = p[5] - p[2];
        float bx = p[9] - p[0];
        float by = p[10] - p[1];
        float bz = p[11] - p[2];
        float nx = ay * bz - az * by;
        float ny = az * bx - ax * bz;
        float nz = ax * by - ay * bx;
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1.0e-9f) {
            return org.soutalab.facet.core.geometry.GeneralQuad.packNormal(0.0f, 1.0f, 0.0f);
        }
        return org.soutalab.facet.core.geometry.GeneralQuad.packNormal(
                nx / len, ny / len, nz / len);
    }

    /**
     * The atlas sprite containing an atlas UV, searching the whole texture map
     * (a CCL part's sprite is registered with the atlas but no baked model
     * ever indexed it, so the sprite index alone cannot answer).
     */
    private TextureAtlasSprite spriteForAtlasUv(float u, float v) {
        TextureAtlasSprite indexed = sprites.spriteContaining(u, v);
        if (indexed != null) {
            return indexed;
        }
        try {
            net.minecraft.client.renderer.texture.TextureMap map =
                    Minecraft.getMinecraft().getTextureMapBlocks();
            for (java.lang.reflect.Field field : map.getClass().getDeclaredFields()) {
                if (!Map.class.isAssignableFrom(field.getType())) {
                    continue;
                }
                field.setAccessible(true);
                Object value = field.get(map);
                if (!(value instanceof Map)) {
                    continue;
                }
                TextureAtlasSprite best = null;
                float bestArea = Float.POSITIVE_INFINITY;
                for (Object entry : ((Map<?, ?>) value).values()) {
                    if (!(entry instanceof TextureAtlasSprite)) {
                        continue;
                    }
                    TextureAtlasSprite sprite = (TextureAtlasSprite) entry;
                    float du = sprite.getMaxU() - sprite.getMinU();
                    float dv = sprite.getMaxV() - sprite.getMinV();
                    if (du <= 0.0f || dv <= 0.0f || u < sprite.getMinU() || u > sprite.getMaxU()
                            || v < sprite.getMinV() || v > sprite.getMaxV()) {
                        continue;
                    }
                    float area = du * dv;
                    if (area < bestArea) {
                        bestArea = area;
                        best = sprite;
                    }
                }
                if (best != null) {
                    return best;
                }
            }
        } catch (Throwable ignored) {
            // Sprite 0 (missing) keeps the quad visible and counted by eye.
        }
        return null;
    }

    // One block entity's converted records, reused across captures (the scanner's
    // fill is single-owner, exactly like the dynamic capture's scratch above).
    private final FloatArrayList bePositions = new FloatArrayList();
    private final IntArrayList beMeta = new IntArrayList();
    private final IntArrayList beUvs = new IntArrayList();
    private final ByteArrayList beCullFaces = new ByteArrayList();
    private final ByteArrayList beLayerFaces = new ByteArrayList();

    /**
     * Captures one static block entity's baked quads into the snapshot and records
     * the outcome in the producer's store (#429 section 2, PERF-BUG-HUNT C-3).
     * Called from the scanner's fill for inner cells that hold a tile entity. A
     * baked plan's quads are converted with the block-entity record conversion
     * ({@link #appendBeQuadRecord}) and stored on the snapshot; a decline writes
     * no records and is recorded in the store with zero quads, so the geometry
     * source can never claim geometry this capture did not produce.
     */
    public void captureStaticBlockEntity(WorldSectionSnapshot snapshot, int cellIndex,
                                         net.minecraft.tileentity.TileEntity tileEntity,
                                         net.minecraft.world.IBlockAccess world,
                                         BlockPos pos) {
        StaticBeBaker.Plan plan = StaticBeBaker.plan(tileEntity, world);
        if (plan == null) {
            return;
        }
        if (!plan.baked()) {
            StaticBeBaker.STORE.putDecline(pos.getX(), pos.getY(), pos.getZ(),
                    plan.kind(), plan.signature());
            return;
        }
        bePositions.clear();
        beMeta.clear();
        beUvs.clear();
        beCullFaces.clear();
        beLayerFaces.clear();
        for (StaticBeModelHarvest.Quad quad : plan.quads()) {
            appendBeQuadRecord(bePositions, beMeta, beUvs, beCullFaces, beLayerFaces,
                    sprites, quad, plan.sprite());
        }
        int written = beCullFaces.size();
        if (written > 0) {
            snapshot.setBeCellQuads(cellIndex, bePositions, beMeta, beUvs,
                    beCullFaces, beLayerFaces, plan.cutout());
            StaticBeBaker.STORE.putBaked(pos.getX(), pos.getY(), pos.getZ(),
                    plan.kind(), written, plan.signature());
        } else {
            StaticBeBaker.STORE.putDecline(pos.getX(), pos.getY(), pos.getZ(),
                    plan.kind(), plan.signature());
        }
    }

    /**
     * The record conversion for one harvested block-entity quad: the pool layout
     * {@link #appendQuad} writes for baked-model quads, with the differences the
     * harvest already settled - positions are block-local, UVs are sprite-local
     * (the harvested texture fractions of the model's own texture, whose whole
     * image is the sprite), the normal is the model's face normal, and the quad
     * carries no tint index, the GL standard-lighting shade of its normal
     * ({@link #beGlShadeByte}) and full alpha, and no culling or layer facing
     * (its light is its own cell's flat form, like an internal model quad).
     */
    static void appendBeQuadRecord(FloatList positions, IntList meta, IntList uvs,
                                   ByteList cullFaces, ByteList layerFaces,
                                   AtlasSpriteIndex sprites,
                                   StaticBeModelHarvest.Quad quad,
                                   net.minecraft.client.renderer.texture.TextureAtlasSprite sprite) {
        float[] pos = quad.positions();
        for (int k = 0; k < 12; k++) {
            positions.add(pos[k]);
        }
        meta.add(sprites.indexFor(sprite));
        meta.add(quad.normalPacked());
        meta.add(-1);
        meta.add(beGlShadeByte(quad.normalPacked()) | (255 << 8));
        float[] uv = quad.uvs();
        for (int c = 0; c < 4; c++) {
            uvs.add(org.soutalab.facet.core.geometry.GeneralQuad.packUv(
                    uv[c * 2], uv[c * 2 + 1]));
        }
        cullFaces.add((byte) -1);
        layerFaces.add((byte) -1);
    }

    /**
     * The directional shade byte of one harvested block-entity quad: the diffuse
     * factor the GL fixed-function pipeline multiplies into the quad when the
     * game's own tile-entity renderer draws the same model. That draw does NOT
     * pass through the terrain lighter ({@link #diffuseShadeByte}'s model): the
     * harvested quads come from {@code ModelBase} part trees, and
     * {@code TileEntityRendererDispatcher.render} draws them under
     * {@code RenderHelper.enableStandardItemLighting()} with the vertex colour
     * set to white and the brightness supplied separately by the lightmap - the
     * split this record mirrors (the cell light is the record's light form; this
     * byte is only the directional factor). The standard-lighting setup is, from
     * the game's own {@code RenderHelper} source:
     * <ul>
     *   <li>light-model ambient 0.4, taken by the material through
     *   {@code GL_AMBIENT_AND_DIFFUSE} colour material with the white vertex
     *   colour;</li>
     *   <li>two directional lights, diffuse 0.6 each, ambient and specular 0,
     *   in the directions {@code normalize(0.2, 1, -0.7)} (light 0) and
     *   {@code normalize(-0.2, 1, 0.7)} (light 1);</li>
     *   <li>the resulting colour is clamped to [0, 1] by GL.</li>
     * </ul>
     * So the factor of a unit normal n is
     * {@code min(0.4 + 0.6 * max(n . L0, 0) + 0.6 * max(n . L1, 0), 1)}: up faces
     * saturate to 255, down faces sit at the ambient floor 102, north/south at
     * 189 and west/east at 127. GL stores the light directions in eye space at
     * enable time; the dispatcher enables lighting before applying the entity's
     * own transform, and this bake holds one static byte per quad, so the
     * directions are taken in the model's frame - the same frame the harvested
     * normals live in. Writing 255 unconditionally (the previous behaviour) lit
     * every harvested face as if it faced the sky: chest and shulker-box sides
     * and undersides rendered at full brightness where the game's draw shades
     * them to roughly one half and 0.4 respectively.
     */
    static int beGlShadeByte(int normalPacked) {
        float nx = org.soutalab.facet.core.geometry.GeneralQuad.unpackNormalComponent(normalPacked, 0);
        float ny = org.soutalab.facet.core.geometry.GeneralQuad.unpackNormalComponent(normalPacked, 10);
        float nz = org.soutalab.facet.core.geometry.GeneralQuad.unpackNormalComponent(normalPacked, 20);
        // The unpacked normal is the packed form of a unit vector; renormalise so
        // the quantisation steps cannot push a dot product past its true value.
        double invLength = 1.0 / Math.sqrt((double) nx * nx + (double) ny * ny + (double) nz * nz);
        nx = (float) (nx * invLength);
        ny = (float) (ny * invLength);
        nz = (float) (nz * invLength);
        double invLightLength = 1.0 / Math.sqrt(0.2 * 0.2 + 1.0 + 0.7 * 0.7);
        double l0x = 0.2 * invLightLength;
        double l0y = invLightLength;
        double l0z = -0.7 * invLightLength;
        double diffuse = 0.4
                + 0.6 * Math.max(nx * l0x + ny * l0y + nz * l0z, 0.0)
                + 0.6 * Math.max(-nx * l0x + ny * l0y - nz * l0z, 0.0);
        return Math.round((float) Math.min(diffuse, 1.0) * 255.0f);
    }

    /**
     * Tint-index sets of dynamic-model states, discovered at capture time: the
     * table build cannot know them (it must not query a dynamic model at all -
     * see the fillRow bypass), so each capture publishes the indices its own
     * records carry and {@link #stateTintIndices} serves the union. The union
     * is per state, not per variant: resolving an index a given cell's quads
     * do not use costs one colour lookup and stores an unused extra tint,
     * while missing one would render that cell's tinted quads white.
     */
    // Per-state array beside the baked tintIndices, not a boxed map: stateTintIndices
    // runs per non-liquid cell in every section scan, and for the common untinted
    // state (baked row null) the old ConcurrentHashMap<Integer, int[]> get boxed the
    // state id on every cell. AtomicReferenceArray gives each slot volatile
    // publication semantics, so a capture worker's freshly built union array is
    // safely visible to scanner workers, and published arrays are never mutated
    // (unionTintIndices always builds a new one). Sized in the constructor; the
    // empty field value only serves hand-wired fixtures that never populate it.
    private java.util.concurrent.atomic.AtomicReferenceArray<int[]> dynamicTintSets =
            new java.util.concurrent.atomic.AtomicReferenceArray<>(0);
    private final Object dynamicTintLock = new Object();

    /** Folds one capture's record tint indices into the state's discovered set. */
    private void noteDynamicTintIndices(int stateId, IntArrayList meta, int quads) {
        if (stateId < 0) {
            return;
        }
        IntArrayList found = null;
        for (int q = 0; q < quads; q++) {
            int tintIndex = meta.getInt(q * 4 + 2);
            if (tintIndex != -1) {
                if (found == null) {
                    found = new IntArrayList();
                }
                if (!found.contains(tintIndex)) {
                    found.add(tintIndex);
                }
            }
        }
        if (found == null) {
            return;
        }
        synchronized (dynamicTintLock) {
            if (stateId >= dynamicTintSets.length()) {
                return;
            }
            int[] merged = unionTintIndices(dynamicTintSets.get(stateId), found);
            if (merged != null) {
                dynamicTintSets.set(stateId, merged);
            }
        }
    }

    /**
     * The union of a state's already-discovered tint indices with one capture's:
     * the merged array, or null when the capture adds nothing new.
     */
    static int[] unionTintIndices(int[] existing, IntArrayList found) {
        IntArrayList merged = new IntArrayList();
        if (existing != null) {
            for (int tintIndex : existing) {
                merged.add(tintIndex);
            }
        }
        boolean added = false;
        for (int k = 0; k < found.size(); k++) {
            int tintIndex = found.getInt(k);
            if (!merged.contains(tintIndex)) {
                merged.add(tintIndex);
                added = true;
            }
        }
        return added ? merged.toIntArray() : null;
    }

    /**
     * Distinct baked tint indices for this state, or null when its model is
     * untinted. Dynamic-model states answer from the capture-time discoveries
     * (null until a first cell of the state has been captured); every other
     * state's set is precomputed at build from its pooled records.
     */
    int[] stateTintIndices(int state) {
        if (state < 0 || state >= stateCount) {
            return null;
        }
        int[] baked = tintIndices != null ? tintIndices[state] : null;
        if (baked != null) {
            return baked;
        }
        return dynamicTintSets != null && state < dynamicTintSets.length()
                ? dynamicTintSets.get(state) : null;
    }

    /**
     * Whether the state's tint may be resolved once per column and shared by the
     * column's other cells (R-112, ruling Q11-1). A false answer means the colour
     * handler is custom (or the block is the flower pot) and every cell resolves
     * its own colour.
     */
    public boolean stateUsesColumnTintCache(int state) {
        boolean[] cacheable = columnTintCacheable;
        return cacheable != null && state >= 0 && state < stateCount
                && state < cacheable.length && cacheable[state];
    }

    /** Epoch token that changes whenever {@link #columnTintCacheable} is refreshed. */
    long columnTintCacheEpoch() {
        return blockColorRegistration ^ ((long) blockColorMapSize << 32);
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
        // Publish a fresh immutable classification array: scanner workers read the
        // reference once, never a half-copied boolean row.
        columnTintCacheable = computeColumnTintCacheable(states, handlers);
        blockColorMapSize = size;
        blockColorRegistration = registration;
    }

    /** Called after BlockColors registers handlers, including replacements. */
    public static void blockColorsRegistered() {
        BLOCK_COLOR_REGISTRATIONS.incrementAndGet();
    }

    /** Whether the state samples its render light from its neighbours (precomputed at build, D11-b P1-2). */
    public boolean stateUseNeighborBrightness(int state) {
        if (state < 0 || state >= stateCount) {
            return false;
        }
        StateRow row = row(state);
        return row != null ? row.neighborBrightness
                : neighborBrightness != null && neighborBrightness[state];
    }

    public int stateCount() {
        return stateCount;
    }

    static final class Tables {
        int size;
        List<IBlockState> statesList;
        List<org.soutalab.facet.core.mcpatcher.ScannedCtmRule> ctmGeneralRules = List.of();
        Map<String, org.soutalab.facet.core.mcpatcher.ScannedCtmRule> ctmGeneralPairRules = Map.of();
        Reference2IntOpenHashMap<IBlockState> stateIds;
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
        float[] fluidHeight;
        boolean[] fluidFullLevel;
        boolean[] solidMaterial;
        byte[] fluidAlpha;
        int[] fluidColor;
        boolean[] noGreedy;
        short[] mcEntity;
        float[] aoValue;
        boolean[] translucent;
        byte[] lightEmission;
        int[] faceTexture;
        int[] faceCell;
        int[] faceTintIndices;
        byte[] faceAlpha;
        int[] faceOverlayTexture;
        int[] faceOverlayCell;
        int[] faceOverlayTintIndices;
        byte[] faceOverlayAlpha;
        byte[] faceVariantClass;
        FaceLook[][] faceLooks;
        boolean[] faceGeneral;
        int[][] tintIndices;
        boolean[] neighborBrightness;
        boolean[] columnTintCacheable;
        int blockColorMapSize;
        long blockColorRegistration;
        boolean[] dynamicModel;
        boolean[] pillarState;
        boolean[] positionOffset;
        boolean[] modelAo;
        int[] generalOffset;
        int[] generalCount;
        int[][] generalVariants;
        float[] quadPositions;
        int[] quadMeta;
        int[] quadUvs;
        byte[] quadCullFaces;
        byte[] quadLayerFaces;
        byte[] quadDuplicates;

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
            fluidHeight = new float[size];
            fluidFullLevel = new boolean[size];
            solidMaterial = new boolean[size];
            fluidAlpha = new byte[size];
            java.util.Arrays.fill(fluidAlpha, (byte) 0xFF);
            fluidColor = new int[size];
            java.util.Arrays.fill(fluidColor, 0xFFFFFF);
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
            faceOverlayTexture = new int[size * 6];
            java.util.Arrays.fill(faceOverlayTexture, -1);
            faceOverlayCell = new int[size * 6];
            faceOverlayTintIndices = new int[size * 6];
            java.util.Arrays.fill(faceOverlayTintIndices, -1);
            faceOverlayAlpha = new byte[size * 6];
            java.util.Arrays.fill(faceOverlayAlpha, (byte) 0xFF);
            faceVariantClass = new byte[size * 6];
            faceLooks = new FaceLook[size * 6][];
            faceGeneral = new boolean[size * 6];
            tintIndices = new int[size][];
            neighborBrightness = new boolean[size];
            dynamicModel = new boolean[size];
            pillarState = new boolean[size];
            positionOffset = new boolean[size];
            modelAo = new boolean[size];
            java.util.Arrays.fill(modelAo, true);
            generalOffset = new int[size];
            generalCount = new int[size];
            generalVariants = new int[size][];
        }
    }
}
