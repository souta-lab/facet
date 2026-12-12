package org.soutalab.facet.forge.terrain;

import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.properties.IProperty;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.block.model.ItemOverrideList;
import net.minecraft.client.renderer.block.model.WeightedBakedModel;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.init.Bootstrap;
import net.minecraft.util.EnumBlockRenderType;
import net.minecraft.util.EnumFacing;
import net.minecraftforge.common.property.ExtendedBlockState;
import net.minecraftforge.common.property.IUnlistedProperty;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import team.chisel.ctm.client.model.CtmModelStub;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The contract of the R-143 dynamic-model mesh path: a state whose block container
 * declares unlisted properties (and which renders through the block-model path)
 * cannot be pooled per state - the IE conveyor's model reads the belt entity out
 * of the extended state and bakes the missing sprite when the pool build calls it
 * with the plain registry state - so its quads are captured per cell from
 * {@code Block.getExtendedState} and emitted from the snapshot. The build must
 * not query such a model at all: the conveyor's model caches the first list it
 * builds under a key blind to the tile entity, so the table build's plain-state
 * call decided the geometry of every later call (measured on the acceptance
 * leg: one cache entry, a degenerate belt; the extended-state build after a
 * cache clear is the true flat belt). These pins cover
 * the three load-bearing pieces: the detection predicate, the capture conversion
 * (which must produce records identical to the pool's own {@code appendQuad}
 * conversion), and the snapshot store's round trip and per-fill reset. The wiring
 * (fillRow bypass, scanner capture, mesher emission) is pinned by source shape,
 * like the other forge wiring pins; the live proof rides the compat-ie leg.
 * <p>
 * Structural pin per AGENTS.md: one seat stays source-form, labelled below -
 * the fillRow bypass ordering and its never-query-the-model discipline, which
 * need a live baked model to observe. The scanner and mesher seats resolve
 * from the compiled classes, and fillRow, the capture, and the dynamic flag
 * execute directly.
 */
class DynamicModelMeshContractTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    // ---------------------------------------------------------------------------------------------
    // Detection
    // ---------------------------------------------------------------------------------------------

    private static final IUnlistedProperty<String> UNLISTED = new IUnlistedProperty<>() {
        @Override
        public String getName() {
            return "test_value";
        }

        @Override
        public boolean isValid(String value) {
            return value != null;
        }

        @Override
        public Class<String> getType() {
            return String.class;
        }

        @Override
        public String valueToString(String value) {
            return value;
        }
    };

    private static Block extendedBlock(IUnlistedProperty<?>... unlisted) {
        return new Block(Material.ROCK) {
            @Override
            protected BlockStateContainer createBlockState() {
                return new ExtendedBlockState(this, new IProperty[0], unlisted);
            }
        };
    }

    @Test
    void extendedContainerWithUnlistedPropertiesIsDynamic() {
        Block block = extendedBlock(UNLISTED);
        assertTrue(ForgeBlockFaceData.isDynamicModelState(block.getDefaultState(), null));
    }

    @Test
    void plainContainerIsNotDynamic() {
        Block block = new Block(Material.ROCK) {
        };
        assertFalse(ForgeBlockFaceData.isDynamicModelState(block.getDefaultState(), null));
    }

    @Test
    void extendedContainerWithoutUnlistedPropertiesIsNotDynamic() {
        Block block = extendedBlock();
        assertFalse(ForgeBlockFaceData.isDynamicModelState(block.getDefaultState(), null));
    }

    @Test
    void weightedCtmVariantNeedsLiveStateEvenWhenItIsNotTheBaseModel() {
        IBlockState state = new Block(Material.ROCK) {}.getDefaultState();
        IBakedModel plain = model(null, null);
        WeightedBakedModel inner = new WeightedBakedModel.Builder()
                .add(plain, 2).add(new CtmModelStub(), 1).build();
        WeightedBakedModel outer = new WeightedBakedModel.Builder()
                .add(plain, 2).add(inner, 1).build();
        assertTrue(ForgeBlockFaceData.isDynamicModelState(state, outer));
    }

    @Test
    void weightedModelWithOnlyPlainVariantsStaysStatic() {
        IBlockState state = new Block(Material.ROCK) {}.getDefaultState();
        WeightedBakedModel weighted = new WeightedBakedModel.Builder()
                .add(model(null, null), 2).add(model(null, null), 1).build();
        assertFalse(ForgeBlockFaceData.isDynamicModelState(state, weighted));
    }

    @Test
    void ctmModelInsideWeightedWrapperIsDetected() {
        assertTrue(ForgeBlockFaceData.isCtmContextModel(new net.minecraft.client.renderer.block.model.WeightedWrapperStub(
                new team.chisel.ctm.client.model.CtmShapedModelStub())),
                "a CTM model wrapped in a weighted variant list is still a CTM context model");
    }

    @Test
    void plainModelInsideWeightedWrapperIsNotCtm() {
        assertFalse(ForgeBlockFaceData.isCtmContextModel(
                new net.minecraft.client.renderer.block.model.WeightedWrapperStub(model(null, null))));
    }

    @Test
    void ctmModelInsideMultipartWrapperIsDetected() {
        assertTrue(ForgeBlockFaceData.isCtmContextModel(new MultipartWrapperStub(
                new team.chisel.ctm.client.model.CtmShapedModelStub())));
    }

    @Test
    void plainModelInsideMultipartWrapperIsNotCtm() {
        assertFalse(ForgeBlockFaceData.isCtmContextModel(
                new MultipartWrapperStub(model(null, null))));
    }

    @Test
    void plainModelIsNotCtmContextModel() {
        assertFalse(ForgeBlockFaceData.isCtmContextModel(model(null, null)));
        assertFalse(ForgeBlockFaceData.isCtmContextModel(null));
    }

    @Test
    void nonModelRenderTypeIsNotDynamicEvenWithUnlistedProperties() {
        Block block = new Block(Material.ROCK) {
            @Override
            protected BlockStateContainer createBlockState() {
                return new ExtendedBlockState(this, new IProperty[0],
                        new IUnlistedProperty<?>[]{UNLISTED});
            }

            @Override
            public EnumBlockRenderType getRenderType(IBlockState state) {
                return EnumBlockRenderType.ENTITYBLOCK_ANIMATED;
            }
        };
        assertFalse(ForgeBlockFaceData.isDynamicModelState(block.getDefaultState(), new CtmModelStub()),
                "a TESR-only block's model is never consulted by the game either");
    }

    @Test
    void plainContainerReturningDistinctExtendedStateWrapperIsDynamic() {
        // S4-CTM shape: plain BlockStateContainer with no unlisted properties,
        // where getExtendedState wraps the state in a distinct IExtendedBlockState
        // (such as CTMExtendedState injected by CTM's ASM hook).
        Block block = new Block(Material.ROCK) {
            @Override
            public IBlockState getExtendedState(IBlockState state,
                                                net.minecraft.world.IBlockAccess world,
                                                net.minecraft.util.math.BlockPos pos) {
                return new ExtendedBlockState(this, new IProperty[0],
                        new IUnlistedProperty<?>[]{UNLISTED}).getBaseState();
            }
        };
        assertTrue(ForgeBlockFaceData.isDynamicModelState(block.getDefaultState(), null),
                "a plain-container block whose getExtendedState returns a distinct IExtendedBlockState must be dynamic");
    }

    @Test
    void throwingGetExtendedStateProbeFallsBackToStatic() {
        Block block = new Block(Material.ROCK) {
            @Override
            public IBlockState getExtendedState(IBlockState state,
                                                net.minecraft.world.IBlockAccess world,
                                                net.minecraft.util.math.BlockPos pos) {
                throw new NullPointerException("simulated stub-access failure");
            }
        };
        assertFalse(ForgeBlockFaceData.isDynamicModelState(block.getDefaultState(), null),
                "a throwing getExtendedState probe must degrade safely to static");
    }

    @Test
    void nonModelRenderTypeDoesNotProbeGetExtendedState() {
        boolean[] probed = {false};
        Block block = new Block(Material.ROCK) {
            @Override
            public EnumBlockRenderType getRenderType(IBlockState state) {
                return EnumBlockRenderType.ENTITYBLOCK_ANIMATED;
            }

            @Override
            public IBlockState getExtendedState(IBlockState state,
                                                net.minecraft.world.IBlockAccess world,
                                                net.minecraft.util.math.BlockPos pos) {
                probed[0] = true;
                return new ExtendedBlockState(this, new IProperty[0], new IUnlistedProperty<?>[0])
                        .getBaseState();
            }
        };
        assertFalse(ForgeBlockFaceData.isDynamicModelState(block.getDefaultState(), null));
        assertFalse(probed[0], "non-MODEL states must return false before probing getExtendedState");
    }

    // ---------------------------------------------------------------------------------------------
    // The capture conversion
    // ---------------------------------------------------------------------------------------------

    private static final float[][] POSITIONS = {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}};

    private static TextureAtlasSprite sprite(String name, int x, int y) {
        TextureAtlasSprite sprite = new TextureAtlasSprite(name) {
        };
        sprite.setIconWidth(16);
        sprite.setIconHeight(16);
        sprite.initSprite(1024, 1024, x, y, false);
        return sprite;
    }

    /** An ITEM-format quad over the top face, its UVs exactly on its sprite's rect. */
    private static BakedQuad quad(TextureAtlasSprite sprite, int tint, EnumFacing face,
                                  int normalInt) {
        float[][] corners = {
                {sprite.getMinU(), sprite.getMinV()},
                {sprite.getMinU(), sprite.getMaxV()},
                {sprite.getMaxU(), sprite.getMaxV()},
                {sprite.getMaxU(), sprite.getMinV()}};
        int[] data = new int[28];
        for (int c = 0; c < 4; c++) {
            int base = c * 7;
            data[base] = Float.floatToRawIntBits(POSITIONS[c][0]);
            data[base + 1] = Float.floatToRawIntBits(POSITIONS[c][1]);
            data[base + 2] = Float.floatToRawIntBits(POSITIONS[c][2]);
            data[base + 3] = -1;
            data[base + 4] = Float.floatToRawIntBits(corners[c][0]);
            data[base + 5] = Float.floatToRawIntBits(corners[c][1]);
            data[base + 6] = normalInt;
        }
        return new BakedQuad(data, tint, face, sprite, true, DefaultVertexFormats.ITEM);
    }

    /** A model with one unculled quad and one UP quad; every other facing is empty. */
    private static IBakedModel model(BakedQuad unculled, BakedQuad up) {
        return new IBakedModel() {
            @Override
            public List<BakedQuad> getQuads(IBlockState state, EnumFacing side, long rand) {
                if (side == null) {
                    return List.of(unculled);
                }
                return side == EnumFacing.UP ? List.of(up) : List.of();
            }

            @Override
            public boolean isAmbientOcclusion() {
                return true;
            }

            @Override
            public boolean isGui3d() {
                return false;
            }

            @Override
            public boolean isBuiltInRenderer() {
                return false;
            }

            @Override
            public TextureAtlasSprite getParticleTexture() {
                return null;
            }

            @Override
            public ItemOverrideList getOverrides() {
                return null;
            }
        };
    }

    /** The record lists of one capture, over a fresh 1024 atlas index. */
    private static final class Records {
        final AtlasSpriteIndex sprites = new AtlasSpriteIndex();
        final FloatArrayList positions = new FloatArrayList();
        final IntArrayList meta = new IntArrayList();
        final IntArrayList uvs = new IntArrayList();
        final FloatArrayList atlasUvs = new FloatArrayList();
        final IntArrayList needsCorrection = new IntArrayList();
        final ByteArrayList cullFaces = new ByteArrayList();
        final ByteArrayList layerFaces = new ByteArrayList();

        Records() {
            sprites.setAtlasSize(1024, 1024);
        }
    }

    @Test
    void captureConversionMatchesThePoolConversionRecordForRecord() {
        TextureAtlasSprite belt = sprite("immersiveengineering:blocks/conveyor", 256, 512);
        TextureAtlasSprite casing = sprite("immersiveengineering:blocks/metal_device", 0, 0);
        BakedQuad unculled = quad(casing, 3, EnumFacing.DOWN, 129 << 8);
        BakedQuad up = quad(belt, -1, EnumFacing.UP, 127 << 8);
        IBlockState anyState = net.minecraft.init.Blocks.AIR.getDefaultState();

        Records captured = new Records();
        int written = ForgeBlockFaceData.appendModelQuads(model(unculled, up), anyState, 0L,
                captured.sprites, captured.positions, captured.meta, captured.uvs,
                captured.atlasUvs, captured.needsCorrection, captured.cullFaces,
                captured.layerFaces);
        assertEquals(2, written);
        // The pool's cull tagging: the unculled list at -1, the UP list at UP's index.
        assertArrayEquals(new byte[]{-1, (byte) EnumFacing.UP.getIndex()},
                captured.cullFaces.toByteArray());
        // The AO layer tagging (Forge lighter form, DIAG-AO-BELT-2026-12-04):
        // both quads are planar, so each takes its own declared face's layer -
        // the lighter shifts a vertex along its normal before sampling, so the
        // DOWN-declared unculled quad reads the cell below and the UP-declared
        // one the cell above, even though their geometry is identical and
        // neither state shape flag enters the choice.
        assertArrayEquals(new byte[]{(byte) EnumFacing.DOWN.getIndex(),
                        (byte) EnumFacing.UP.getIndex()},
                captured.layerFaces.toByteArray());

        // The reference: the same two quads through appendQuad directly, in the
        // same order and with the same tags - the capture must not drift from the
        // pool conversion in any field.
        Records reference = new Records();
        assertTrue(ForgeBlockFaceData.appendQuad(reference.positions, reference.meta,
                reference.uvs, reference.atlasUvs, reference.needsCorrection,
                reference.sprites, unculled, reference.cullFaces, -1,
                reference.layerFaces));
        assertTrue(ForgeBlockFaceData.appendQuad(reference.positions, reference.meta,
                reference.uvs, reference.atlasUvs, reference.needsCorrection,
                reference.sprites, up, reference.cullFaces, EnumFacing.UP.getIndex(),
                reference.layerFaces));
        assertArrayEquals(reference.positions.toFloatArray(), captured.positions.toFloatArray());
        assertArrayEquals(reference.meta.toIntArray(), captured.meta.toIntArray());
        assertArrayEquals(reference.uvs.toIntArray(), captured.uvs.toIntArray());
        assertArrayEquals(reference.cullFaces.toByteArray(), captured.cullFaces.toByteArray());
        assertArrayEquals(reference.layerFaces.toByteArray(), captured.layerFaces.toByteArray());
        // And the belt quad kept its own sprite: the whole point of the path.
        assertEquals(captured.sprites.indexFor(belt), captured.meta.getInt(4));
        assertEquals(captured.sprites.indexFor(casing), captured.meta.getInt(0));
    }

    /** A model that ignores the side argument entirely, like IE's ModelConveyor. */
    private static IBakedModel sideIgnoringModel(List<BakedQuad> unculled,
                                                 List<BakedQuad> upList) {
        return new IBakedModel() {
            @Override
            public List<BakedQuad> getQuads(IBlockState state, EnumFacing side, long rand) {
                return side == EnumFacing.UP ? upList : unculled;
            }

            @Override
            public boolean isAmbientOcclusion() {
                return true;
            }

            @Override
            public boolean isGui3d() {
                return false;
            }

            @Override
            public boolean isBuiltInRenderer() {
                return false;
            }

            @Override
            public TextureAtlasSprite getParticleTexture() {
                return null;
            }

            @Override
            public ItemOverrideList getOverrides() {
                return null;
            }
        };
    }

    @Test
    void sideIgnoringModelRecordsEachQuadOnceAtItsUnculledOccurrence() {
        // DIAG-AO-BELT3-2026-12-04 section 6 item 3: a model that ignores the
        // getQuads side argument answers the same quad in the unculled list
        // and in every facing list. The scan must record each quad once -
        // 1 quad = 1 record - and the surviving copy is the unculled one
        // (cull face -1, the null-priority form): it is the copy whose
        // layerFace the lighter form computes, and the copy vanilla never
        // culls. Before the dedup, the belt top quad was recorded seven
        // times and the depth test (LESS_OR_EQUAL, later copies win) let a
        // cull-tagged copy decide the pixel, so PR #492's corrected layer
        // record never reached the screen.
        TextureAtlasSprite belt = sprite("immersiveengineering:blocks/conveyor", 256, 512);
        TextureAtlasSprite casing = sprite("immersiveengineering:blocks/metal_device", 0, 0);
        BakedQuad beltTop = quad(belt, -1, EnumFacing.UP, 127 << 8);
        BakedQuad casingQuad = quad(casing, 3, EnumFacing.DOWN, 129 << 8);
        // A distinct instance with identical data, as a model that re-bakes
        // per call would answer in the UP list: data equality dedups it too.
        BakedQuad beltTopRebake = quad(belt, -1, EnumFacing.UP, 127 << 8);
        IBlockState anyState = net.minecraft.init.Blocks.AIR.getDefaultState();

        Records captured = new Records();
        int written = ForgeBlockFaceData.appendModelQuads(
                sideIgnoringModel(List.of(beltTop, casingQuad), List.of(beltTopRebake)),
                anyState, 0L, captured.sprites, captured.positions, captured.meta,
                captured.uvs, captured.atlasUvs, captured.needsCorrection,
                captured.cullFaces, captured.layerFaces);
        assertEquals(2, written,
                "the record count equals the real quad count, not the seven-list total");
        assertArrayEquals(new byte[]{-1, -1}, captured.cullFaces.toByteArray(),
                "both survivors are the unculled copies");
        assertArrayEquals(new byte[]{(byte) EnumFacing.UP.getIndex(),
                        (byte) EnumFacing.DOWN.getIndex()},
                captured.layerFaces.toByteArray(),
                "each survivor keeps its declared face's layer");
        assertEquals(captured.sprites.indexFor(belt), captured.meta.getInt(0));
        assertEquals(captured.sprites.indexFor(casing), captured.meta.getInt(4));
    }

    @Test
    void beltShapedQuadAtInteriorHeightTakesDeclaredFaceLayer() {
        // The real IE conveyor belt top quad (DIAG-AO-BELT-2026-12-04):
        // declared UP, planar at y=0.13 - not flush with the cell boundary,
        // and the conveyor state is not a full cube (BlockConveyor marks
        // every meta not-normal-block, so isFullCube() is false). The old
        // vanilla-bit0 form returned -1 for exactly this shape and the belt
        // kept its own cell's dark light in the acceptance leg; the Forge
        // lighter form takes the declared face's layer for any planar quad.
        TextureAtlasSprite belt = sprite("immersiveengineering:blocks/conveyor", 256, 512);
        BakedQuad up = quad(belt, -1, EnumFacing.UP, 127 << 8);
        FloatArrayList beltPositions = new FloatArrayList(new float[]{
                0, 0.13f, 0, 0, 0.13f, 1, 1, 0.13f, 1, 1, 0.13f, 0});
        assertEquals(EnumFacing.UP.getIndex(),
                ForgeBlockFaceData.vanillaLayerFace(up, beltPositions, 0));
        // A non-planar quad (a cross diagonal) keeps the flat own-cell form.
        FloatArrayList diagonal = new FloatArrayList(new float[]{
                0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 0, 0});
        assertEquals(-1, ForgeBlockFaceData.vanillaLayerFace(up, diagonal, 0));
    }

    // ---------------------------------------------------------------------------------------------
    // The snapshot store
    // ---------------------------------------------------------------------------------------------

    @Test
    void snapshotRoundTripsDynamicRecordsAndClearsThemOnTheNextFill() {
        TextureAtlasSprite belt = sprite("immersiveengineering:blocks/conveyor", 256, 512);
        TextureAtlasSprite casing = sprite("immersiveengineering:blocks/metal_device", 0, 0);
        BakedQuad unculled = quad(casing, 3, EnumFacing.DOWN, 129 << 8);
        BakedQuad up = quad(belt, -1, EnumFacing.UP, 127 << 8);
        IBlockState anyState = net.minecraft.init.Blocks.AIR.getDefaultState();

        Records records = new Records();
        ForgeBlockFaceData.appendModelQuads(model(unculled, up), anyState, 0L, records.sprites,
                records.positions, records.meta, records.uvs, records.atlasUvs,
                records.needsCorrection, records.cullFaces, records.layerFaces);

        WorldSectionSnapshot snapshot = new WorldSectionSnapshot();
        snapshot.fill(0, 0, 0);
        int cellA = WorldSectionSnapshot.index(3, 4, 5);
        int cellB = WorldSectionSnapshot.index(6, 7, 8);
        assertEquals(0, snapshot.dynamicQuadCount(cellA),
                "a snapshot that captured nothing answers zero without a store");
        snapshot.setDynamicCellQuads(cellA, records.positions, records.meta, records.uvs,
                records.cullFaces, records.layerFaces);

        // A one-quad record set for the second cell: the first quad of the same
        // conversion, copied element by element.
        FloatArrayList onePositions = new FloatArrayList();
        for (int k = 0; k < 12; k++) {
            onePositions.add(records.positions.getFloat(k));
        }
        IntArrayList oneMeta = new IntArrayList();
        IntArrayList oneUvs = new IntArrayList();
        for (int k = 0; k < 4; k++) {
            oneMeta.add(records.meta.getInt(k));
            oneUvs.add(records.uvs.getInt(k));
        }
        ByteArrayList oneCull = new ByteArrayList();
        oneCull.add(records.cullFaces.getByte(0));
        ByteArrayList oneLayer = new ByteArrayList();
        oneLayer.add(records.layerFaces.getByte(0));
        snapshot.setDynamicCellQuads(cellB, onePositions, oneMeta, oneUvs, oneCull, oneLayer);

        assertEquals(2, snapshot.dynamicQuadCount(cellA));
        assertEquals(1, snapshot.dynamicQuadCount(cellB),
                "two cells' records must not alias");

        BlockFaceData.ModelQuadView view = new BlockFaceData.ModelQuadView();
        snapshot.readDynamicQuad(cellA, 0, view);
        assertEquals(records.meta.getInt(0), view.textureIndex);
        assertEquals(3, view.tintIndex);
        assertEquals(-1, view.cullFace);
        // The Forge lighter form gives the planar quad its declared DOWN layer.
        assertEquals(EnumFacing.DOWN.getIndex(), view.layerFace);
        assertArrayEquals(
                new int[]{records.uvs.getInt(0), records.uvs.getInt(1),
                        records.uvs.getInt(2), records.uvs.getInt(3)},
                view.uvPacked);
        snapshot.readDynamicQuad(cellA, 1, view);
        assertEquals(records.sprites.indexFor(belt), view.textureIndex);
        assertEquals(EnumFacing.UP.getIndex(), view.cullFace);
        assertEquals(EnumFacing.UP.getIndex(), view.layerFace);
        assertEquals(-1, view.tintIndex);
        snapshot.readDynamicQuad(cellB, 0, view);
        assertEquals(records.meta.getInt(0), view.textureIndex);

        snapshot.fill(1, 0, 0);
        assertEquals(0, snapshot.dynamicQuadCount(cellA),
                "one fill's captured quads must not survive into the next section");
        assertEquals(0, snapshot.dynamicQuadCount(cellB));
        // And the clear re-arms: a later capture is cleared again.
        snapshot.setDynamicCellQuads(cellA, onePositions, oneMeta, oneUvs, oneCull, oneLayer);
        assertEquals(1, snapshot.dynamicQuadCount(cellA));
        snapshot.fill(2, 0, 0);
        assertEquals(0, snapshot.dynamicQuadCount(cellA));
    }

    // ---------------------------------------------------------------------------------------------
    // Wiring: fillRow, capture and the flag executed; scanner/mesher seats
    // resolved from bytecode; the bypass ordering structural (see header).
    // ---------------------------------------------------------------------------------------------

    /**
     * fillRow itself, executed on a dynamic state: the row is flagged dynamic
     * and records no pooled geometry. (No client means the model lookup
     * answers null and fillRow returns at its no-model seat, before the
     * dynamic bypass, so this observes the flag, the empty pool, and the
     * scalar shape row that seat leaves standing; that the bypass clears
     * fullCube and never queries a present model is the structural pin
     * below.)
     */
    @Test
    void fillRowFlagsDynamicStateAndPoolsNoGeometry() throws Exception {
        IBlockState state = extendedBlock(UNLISTED).getDefaultState();
        Object tables = tables(state);
        Records records = new Records();
        Method fillRow = ForgeBlockFaceData.class.getDeclaredMethod("fillRow",
                tables.getClass(), AtlasSpriteIndex.class, int.class, IBlockState.class,
                it.unimi.dsi.fastutil.floats.FloatList.class,
                it.unimi.dsi.fastutil.ints.IntList.class,
                it.unimi.dsi.fastutil.ints.IntList.class,
                it.unimi.dsi.fastutil.floats.FloatList.class,
                it.unimi.dsi.fastutil.ints.IntList.class,
                it.unimi.dsi.fastutil.bytes.ByteList.class,
                it.unimi.dsi.fastutil.bytes.ByteList.class,
                Class.forName("org.soutalab.facet.shader.block_rendering.BlockRenderingSettings"));
        fillRow.setAccessible(true);
        fillRow.invoke(null, tables, records.sprites, 0, state, records.positions,
                records.meta, records.uvs, records.atlasUvs, records.needsCorrection,
                records.cullFaces, records.layerFaces, null);

        assertTrue(((boolean[]) field(tables, "dynamicModel"))[0],
                "the row is flagged dynamic");
        assertTrue(((boolean[]) field(tables, "fullCube"))[0],
                "with no model, fillRow returns before the dynamic bypass and "
                        + "the opaque-cube scalar shape stands; the bypass's "
                        + "fullCube clearing is pinned structurally below");
        assertEquals(0, ((int[]) field(tables, "generalCount"))[0],
                "the pool range stays empty");
        assertTrue(records.positions.isEmpty() && records.meta.isEmpty(),
                "no geometry was recorded for the dynamic state");
    }

    /** The dynamic flag as the mesher reads it, bounds included. */
    @Test
    void dynamicFlagAnswersPerStateWithinBounds() throws Exception {
        ForgeBlockFaceData data = table(net.minecraft.init.Blocks.STONE.getDefaultState(),
                extendedBlock(UNLISTED).getDefaultState());
        assertFalse(data.isDynamicModel(0));
        assertTrue(data.isDynamicModel(1));
        assertFalse(data.isDynamicModel(-1));
        assertFalse(data.isDynamicModel(2));
    }

    /**
     * The capture with no model to ask (no client): captures nothing, stores
     * nothing, and a throwing extended-state assembly degrades the same way
     * instead of breaking the scan.
     */
    @Test
    void captureWithoutAModelCapturesNothingAndNeverThrows() throws Exception {
        IBlockState dynamic = extendedBlock(UNLISTED).getDefaultState();
        ForgeBlockFaceData data = table(dynamic);
        WorldSectionSnapshot snapshot = new WorldSectionSnapshot();
        snapshot.fill(0, 0, 0);
        int cell = WorldSectionSnapshot.index(1, 2, 3);
        assertDoesNotThrow(() -> data.captureDynamicCell(snapshot, cell, 0, dynamic,
                null, net.minecraft.util.math.BlockPos.ORIGIN));
        assertEquals(0, snapshot.dynamicQuadCount(cell),
                "a missing model captures nothing");

        Block throwing = new Block(Material.ROCK) {
            @Override
            public IBlockState getExtendedState(IBlockState state,
                                                net.minecraft.world.IBlockAccess world,
                                                net.minecraft.util.math.BlockPos pos) {
                throw new IllegalStateException("extended state assembly blew up");
            }
        };
        assertDoesNotThrow(() -> data.captureDynamicCell(snapshot, cell, 0,
                throwing.getDefaultState(), null, net.minecraft.util.math.BlockPos.ORIGIN),
                "a throwing extended-state assembly keeps the stored state");
        assertEquals(0, snapshot.dynamicQuadCount(cell));
    }


    /**
     * Structural pin (game-bound seat): the bypass ordering and its
     * never-query-the-model discipline, observable only with a live model.
     */
    @Test
    void fillRowBypassesThePoolForDynamicStatesBeforeAnyShapeRecording() throws IOException {
        String source = read("forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java");
        int gate = source.indexOf("!recordsGeometry(state.getRenderType())");
        int bypass = source.indexOf("if (t.dynamicModel[id]) {", gate);
        int fullCube = source.indexOf("if (t.fullCube[id]) {", gate);
        assertTrue(gate >= 0, "fillRow consults recordsGeometry on the state's render type");
        assertTrue(bypass > gate, "the dynamic bypass follows the render-type gate");
        assertTrue(fullCube > bypass, "the dynamic bypass precedes the full-cube axis branch");
        // The bypass must not query the model at all: a dynamic model may cache
        // its first-built list under a key blind to its per-cell inputs, so a
        // build-time call poisons the capture's later calls (the IE conveyor's
        // modelCache held exactly one, wrong, entry on the acceptance leg).
        String bypassBody = source.substring(bypass, fullCube);
        assertFalse(bypassBody.contains("safeQuads"),
                "the dynamic bypass never calls getQuads with the plain state");
        assertFalse(bypassBody.contains("appendQuad"),
                "the dynamic bypass records no geometry");
        assertTrue(bypassBody.contains("t.fullCube[id] = false;"),
                "the dynamic bypass clears fullCube, so a dynamic state with a "
                        + "model never joins the axis path");
    }

    @Test
    void dynamicTintDiscoveryUnionsCaptureSetsWithoutDuplicates() {
        IntArrayList found = new IntArrayList();
        found.add(0);
        found.add(3);
        assertArrayEquals(new int[]{0, 3},
                ForgeBlockFaceData.unionTintIndices(null, found));
        assertArrayEquals(new int[]{0, 3, 5},
                ForgeBlockFaceData.unionTintIndices(new int[]{0, 3},
                        new IntArrayList(new int[]{3, 5})));
        assertTrue(ForgeBlockFaceData.unionTintIndices(new int[]{0, 3},
                        new IntArrayList(new int[]{3})) == null,
                "a capture that adds nothing new leaves the set untouched");
    }

    /** The scanner capture and mesher emission seats, resolved from bytecode. */
    @Test
    void scannerCapturesInnerDynamicCellsAndTheMesherEmitsTheCapturedRecords() throws Exception {
        ClassModel scanner = classModel(
                "org/soutalab/facet/forge/terrain/ForgeSectionScanner.class");
        assertTrue(hasMethodRef(scanner, "captureDynamicCell"),
                "the scanner captures dynamic cells while it still has the world");
        ClassModel mesher = classModel(
                "org/soutalab/facet/forge/terrain/SectionMesher.class");
        assertTrue(hasMethodRef(mesher, "readDynamicQuad"),
                "the mesher emits the snapshot's captured records through emitGeneralCell");
        assertTrue(hasMethodRef(mesher, "isDynamicModel"),
                "the mesher gates the dynamic branch on the face table's flag");
    }

    // ------------------------------------------------------------------
    // Table construction without a client, and class-file resolution.
    // ------------------------------------------------------------------

    private static Object tables(IBlockState... states) throws Exception {
        Class<?> tablesClass = Class.forName(
                "org.soutalab.facet.forge.terrain.ForgeBlockFaceData$Tables");
        Constructor<?> tablesCtor = tablesClass.getDeclaredConstructor();
        tablesCtor.setAccessible(true);
        Object tables = tablesCtor.newInstance();
        setField(tables, "size", states.length);
        Method allocate = tablesClass.getDeclaredMethod("allocate");
        allocate.setAccessible(true);
        allocate.invoke(tables);
        setField(tables, "statesList", List.of(states));
        Map<IBlockState, Integer> ids = new IdentityHashMap<>();
        for (int i = 0; i < states.length; i++) {
            ids.put(states[i], i);
        }
        setField(tables, "stateIds", ids);
        setField(tables, "columnTintCacheable", new boolean[states.length]);
        setField(tables, "blockColorMapSize", -1);
        boolean[] dynamic = (boolean[]) field(tables, "dynamicModel");
        for (int i = 0; i < states.length; i++) {
            dynamic[i] = ForgeBlockFaceData.isDynamicModelState(states[i], null);
        }
        return tables;
    }

    private static ForgeBlockFaceData table(IBlockState... states) throws Exception {
        Object tables = tables(states);
        Constructor<ForgeBlockFaceData> ctor = ForgeBlockFaceData.class.getDeclaredConstructor(
                AtlasSpriteIndex.class, tables.getClass(),
                Class.forName("org.soutalab.facet.shader.block_rendering.BlockRenderingSettings"));
        ctor.setAccessible(true);
        return ctor.newInstance(new AtlasSpriteIndex(), tables, null);
    }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static ClassModel classModel(String resource) throws Exception {
        try (InputStream in = DynamicModelMeshContractTest.class.getClassLoader()
                .getResourceAsStream(resource)) {
            assertNotNull(in, "compiled class on the test classpath: " + resource);
            return ClassFile.of().parse(in.readAllBytes());
        }
    }

    private static boolean hasMethodRef(ClassModel model, String name) {
        for (var entry : model.constantPool()) {
            // MemberRefEntry covers both plain method refs and interface
            // method refs: the mesher reads isDynamicModel through the
            // BlockFaceData interface, so that seat is an InterfaceMethodRef.
            if (entry instanceof MemberRefEntry ref
                    && ref.name().stringValue().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }
}
