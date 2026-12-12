package org.soutalab.facet.forge.terrain;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.color.BlockColors;
import net.minecraft.client.renderer.color.IBlockColor;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraftforge.registries.IRegistryDelegate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.InterfaceMethodRefEntry;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The contract for the R-112 bound on the D11-b P1-1 tint column cache (Neon ruling
 * Q11, from the D11-b conformance audit's finding 中-1): the column cache may only
 * serve states whose colour handler cannot depend on the cell's own position.
 * The four tests are the ruling's mandatory set, in its order: (1) vanilla
 * {@link BlockColors} handlers and unregistered blocks are column-cacheable,
 * (2) the flower pot falls back to per-cell resolution, (3) an external handler
 * registered over a vanilla block switches that block to per-cell resolution,
 * (4) a custom handler whose colour varies with y inside one column keeps every
 * cell's own colour through the scanner.
 * <p>
 * The classification tests run against a real {@code BlockColors.init()}
 * registry - the production decision function is only meaningful against the
 * genuine vanilla handler classes, which are anonymous classes inside
 * {@code BlockColors} and cannot be fabricated. The registry map is read by
 * reflection here because the mixin accessor is not applied in a unit test;
 * production reads the same field through Facet's own accessor.
 * <p>
 * Structural pin per AGENTS.md: one seat stays source-form, labelled below -
 * the registration hook's try/finally ordering (the hook body only runs inside
 * the game's mixin application). The hook's annotation seat and the scanner's
 * refresh call resolve from the compiled classes, and the refresh decision
 * itself executes against a real table.
 */
class ColumnTintCacheContractTest {

    private static BlockColors vanillaColors;
    private static Map<IRegistryDelegate<Block>, IBlockColor> vanillaHandlers;

    @BeforeAll
    static void bootstrapRegistriesAndVanillaColors() throws Exception {
        Bootstrap.register();
        vanillaColors = BlockColors.init();
        vanillaHandlers = handlerMap(vanillaColors);
    }

    @SuppressWarnings("unchecked")
    private static Map<IRegistryDelegate<Block>, IBlockColor> handlerMap(BlockColors colors) throws Exception {
        Field field = BlockColors.class.getDeclaredField("blockColorMap");
        field.setAccessible(true);
        return (Map<IRegistryDelegate<Block>, IBlockColor>) field.get(colors);
    }

    /** Every registered block state by {@code Block.BLOCK_STATE_IDS} id (nulls in id gaps). */
    private static List<IBlockState> statesById() {
        List<IBlockState> states = new ArrayList<>();
        for (Block block : Block.REGISTRY) {
            for (IBlockState state : block.getBlockState().getValidStates()) {
                int id = Block.BLOCK_STATE_IDS.get(state);
                while (states.size() <= id) {
                    states.add(null);
                }
                states.set(id, state);
            }
        }
        return states;
    }

    private static int stateId(Block block) {
        return Block.BLOCK_STATE_IDS.get(block.getDefaultState());
    }

    @Test
    void vanillaHandlersAndUnregisteredBlocksAreColumnCacheable() {
        // The genuine vanilla handlers: anonymous classes owned by BlockColors itself.
        assertTrue(ForgeBlockFaceData.columnTintCacheableFor(false,
                vanillaHandlers.get(Blocks.GRASS.delegate)), "grass");
        assertTrue(ForgeBlockFaceData.columnTintCacheableFor(false,
                vanillaHandlers.get(Blocks.LEAVES.delegate)), "leaves");
        assertTrue(ForgeBlockFaceData.columnTintCacheableFor(false,
                vanillaHandlers.get(Blocks.WATER.delegate)), "water");
        // No handler at all: resolution falls back to the model colour.
        assertNull(vanillaHandlers.get(Blocks.STONE.delegate));
        assertTrue(ForgeBlockFaceData.columnTintCacheableFor(false, null), "unregistered");

        boolean[] cacheable = ForgeBlockFaceData.computeColumnTintCacheable(statesById(), vanillaHandlers);
        assertTrue(cacheable[stateId(Blocks.GRASS)], "grass states");
        assertTrue(cacheable[stateId(Blocks.LEAVES)], "leaves states");
        assertTrue(cacheable[stateId(Blocks.WATER)], "water states");
        assertTrue(cacheable[stateId(Blocks.STONE)], "stone states");
    }

    @Test
    void flowerPotFallsBackToPerCellResolution() {
        // The flower pot's handler IS one of BlockColors' own classes - the explicit
        // exclusion is what keeps it out of the column cache, because it reads the
        // tile entity (the potted plant) at the cell's own position.
        IBlockColor potHandler = vanillaHandlers.get(Blocks.FLOWER_POT.delegate);
        assertNotNull(potHandler);
        assertFalse(ForgeBlockFaceData.columnTintCacheableFor(true, potHandler));

        boolean[] cacheable = ForgeBlockFaceData.computeColumnTintCacheable(statesById(), vanillaHandlers);
        for (IBlockState state : Blocks.FLOWER_POT.getBlockState().getValidStates()) {
            assertFalse(cacheable[Block.BLOCK_STATE_IDS.get(state)],
                    "flower pot state " + state);
        }
    }

    @Test
    void externalOverrideOnAVanillaBlockSwitchesToPerCell() throws Exception {
        // A mod re-registering its own handler over a vanilla block (Q11-2): the
        // replacement entry's class is defined outside BlockColors, so the block
        // must leave the column cache even though it is a vanilla block.
        BlockColors colors = BlockColors.init();
        IBlockColor external = new IBlockColor() {
            @Override
            public int colorMultiplier(IBlockState state, IBlockAccess world, BlockPos pos, int tintIndex) {
                return 0x123456;
            }
        };
        Map<IRegistryDelegate<Block>, IBlockColor> handlers = handlerMap(colors);
        int originalSize = handlers.size();
        colors.registerBlockColorHandler(external, Blocks.GRASS);
        assertEquals(originalSize, handlers.size(), "an overwrite must invalidate without growing the map");
        assertSame(external, handlers.get(Blocks.GRASS.delegate));
        assertFalse(ForgeBlockFaceData.columnTintCacheableFor(false,
                handlers.get(Blocks.GRASS.delegate)), "overridden grass");

        boolean[] cacheable = ForgeBlockFaceData.computeColumnTintCacheable(statesById(), handlers);
        assertFalse(cacheable[stateId(Blocks.GRASS)], "overridden grass states");
        assertTrue(cacheable[stateId(Blocks.LEAVES)], "untouched leaves keep the cache");
    }

    /**
     * The refresh decision, executed: with size and registration both standing
     * the classification is left alone; a registration (the hook's call, which
     * is what a same-size handler replacement produces) forces a recompute
     * even though the map size never moved. No client means the live handler
     * map is unreadable here, so the recompute lands on the safe side -
     * nothing column-cacheable - which is exactly the observable the epoch
     * mechanism exists to produce.
     */
    @Test
    void scannerRefreshUsesTheRegistrationHookEvenWhenMapSizeIsUnchanged() throws Exception {
        ForgeBlockFaceData data = table(Blocks.GRASS.getDefaultState(),
                Blocks.LEAVES.getDefaultState());
        assertTrue(data.stateUsesColumnTintCache(0));
        assertTrue(data.stateUsesColumnTintCache(1));
        long epoch = data.columnTintCacheEpoch();

        data.refreshColumnTintCacheable();
        assertEquals(epoch, data.columnTintCacheEpoch(),
                "nothing registered, map size standing: no recompute");
        assertTrue(data.stateUsesColumnTintCache(0));

        ForgeBlockFaceData.blockColorsRegistered();
        data.refreshColumnTintCacheable();
        assertTrue(data.columnTintCacheEpoch() != epoch,
                "a registration moves the epoch even at unchanged map size");
        assertFalse(data.stateUsesColumnTintCache(0),
                "the classification was recomputed, not left stale");
        assertFalse(data.stateUsesColumnTintCache(1));

        long refreshedEpoch = data.columnTintCacheEpoch();
        data.refreshColumnTintCacheable();
        assertEquals(refreshedEpoch, data.columnTintCacheEpoch(),
                "the refresh settles: a second call with nothing new is a no-op");
    }

    /** The hook and scanner seats, resolved from the compiled classes. */
    @Test
    void registrationHookAndScannerSeatsResolveFromBytecode() throws Exception {
        ClassModel mixin = classModel(
                "org/soutalab/facet/forge/mixin/terrain/BlockColorsRegistrationMixin.class");
        Annotation mixinAnn = annotation(mixin, "Lorg/spongepowered/asm/mixin/Mixin;");
        assertTrue(mixinAnn != null, "@Mixin on the registration hook");
        assertEquals(List.of("Lnet/minecraft/client/renderer/color/BlockColors;"),
                classArray(mixinAnn, "value"), "the hook hangs on BlockColors");

        Annotation wrap = null;
        for (MethodModel method : mixin.methods()) {
            Annotation candidate = annotation(method,
                    "Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;");
            if (candidate != null) {
                wrap = candidate;
            }
        }
        assertTrue(wrap != null, "@WrapMethod on the registration hook");
        assertEquals(List.of("registerBlockColorHandler", "func_186722_a"),
                stringArray(wrap, "method"),
                "both the deobfuscated and obfuscated registration names are wrapped");
        assertEquals(1, intElement(wrap, "require"),
                "the wrap is required: losing it would silently stale the classification");
        assertTrue(hasMethodRef(mixin, "blockColorsRegistered"),
                "the hook calls ForgeBlockFaceData.blockColorsRegistered()");
        // Operation is an interface, so the delegation is an
        // InterfaceMethodRef, not a plain MethodRef.
        assertTrue(hasInterfaceMethodRef(mixin,
                        "com/llamalad7/mixinextras/injector/wrapoperation/Operation", "call"),
                "the hook delegates to the original registration");

        ClassModel scanner = classModel(
                "org/soutalab/facet/forge/terrain/ForgeSectionScanner.class");
        assertTrue(hasMethodRef(scanner, "refreshColumnTintCacheable"),
                "the scanner refreshes the classification at its fill head");
    }

    /**
     * Structural pin (game-bound seat): the hook's try/finally ordering, which
     * only runs inside the game's mixin application - a registration that
     * throws partway must still invalidate.
     */
    @Test
    void registrationHookInvalidatesInFinally() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.isDirectory(root.resolve("forge122/src/main"))) {
            root = root.getParent();
        }
        assertNotNull(root, "repository root");
        String hook = Files.readString(root.resolve(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/terrain/"
                        + "BlockColorsRegistrationMixin.java"));
        assertTrue(hook.indexOf("finally {") > hook.indexOf("original.call(handler, blocks);")
                        && hook.indexOf("ForgeBlockFaceData.blockColorsRegistered();")
                                > hook.indexOf("finally {"),
                "invalidation runs in finally, after the original registration");
    }

    // ------------------------------------------------------------------
    // Table construction without a client, and class-file resolution.
    // ------------------------------------------------------------------

    /** A table whose classification starts cacheable, registered at the current epoch. */
    private static ForgeBlockFaceData table(IBlockState... states) throws Exception {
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
        boolean[] cacheable = new boolean[states.length];
        java.util.Arrays.fill(cacheable, true);
        setField(tables, "columnTintCacheable", cacheable);
        setField(tables, "blockColorMapSize", -1);
        Field registrations = ForgeBlockFaceData.class
                .getDeclaredField("BLOCK_COLOR_REGISTRATIONS");
        registrations.setAccessible(true);
        setField(tables, "blockColorRegistration",
                ((AtomicLong) registrations.get(null)).get());

        Constructor<ForgeBlockFaceData> ctor = ForgeBlockFaceData.class.getDeclaredConstructor(
                AtlasSpriteIndex.class, tablesClass,
                Class.forName("org.soutalab.facet.shader.block_rendering.BlockRenderingSettings"));
        ctor.setAccessible(true);
        return ctor.newInstance(new AtlasSpriteIndex(), tables, null);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static ClassModel classModel(String resource) throws Exception {
        try (InputStream in = ColumnTintCacheContractTest.class.getClassLoader()
                .getResourceAsStream(resource)) {
            assertNotNull(in, "compiled class on the test classpath: " + resource);
            return ClassFile.of().parse(in.readAllBytes());
        }
    }

    private static Annotation annotation(java.lang.classfile.AttributedElement element,
                                         String descriptor) {
        List<Annotation> all = new ArrayList<>();
        element.findAttribute(Attributes.runtimeVisibleAnnotations())
                .ifPresent(attr -> all.addAll(attr.annotations()));
        element.findAttribute(Attributes.runtimeInvisibleAnnotations())
                .ifPresent(attr -> all.addAll(attr.annotations()));
        for (Annotation annotation : all) {
            if (annotation.className().stringValue().equals(descriptor)) {
                return annotation;
            }
        }
        return null;
    }

    private static AnnotationValue element(Annotation annotation, String name) {
        for (AnnotationElement element : annotation.elements()) {
            if (element.name().stringValue().equals(name)) {
                return element.value();
            }
        }
        return null;
    }

    private static List<String> stringArray(Annotation annotation, String name) {
        List<String> out = new ArrayList<>();
        if (element(annotation, name) instanceof AnnotationValue.OfArray array) {
            for (AnnotationValue value : array.values()) {
                out.add(((AnnotationValue.OfString) value).stringValue());
            }
        }
        return out;
    }

    private static List<String> classArray(Annotation annotation, String name) {
        List<String> out = new ArrayList<>();
        if (element(annotation, name) instanceof AnnotationValue.OfArray array) {
            for (AnnotationValue value : array.values()) {
                out.add(((AnnotationValue.OfClass) value).className().stringValue());
            }
        }
        return out;
    }

    private static int intElement(Annotation annotation, String name) {
        return element(annotation, name) instanceof AnnotationValue.OfInt value
                ? value.intValue() : Integer.MIN_VALUE;
    }

    private static boolean hasInterfaceMethodRef(ClassModel model, String owner, String name) {
        for (var entry : model.constantPool()) {
            if (entry instanceof InterfaceMethodRefEntry ref
                    && ref.owner().asInternalName().equals(owner)
                    && ref.name().stringValue().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasMethodRef(ClassModel model, String name) {
        for (var entry : model.constantPool()) {
            if (entry instanceof MethodRefEntry ref
                    && ref.name().stringValue().equals(name)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void customHandlerColoursArePreservedPerCell() {
        IBlockState grass = Blocks.GRASS.getDefaultState();
        int stateId = Block.BLOCK_STATE_IDS.get(grass);
        long column = 7L; // an arbitrary (z * SIZE + x) column index
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        // A custom handler whose colour depends on the cell's own y.
        ForgeSectionScanner.TintSource yDependent =
                (world, p, state, tintIndex) -> 0x100000 + p.getY();

        ForgeSectionScanner.clearTintCache();
        ForgeSectionScanner.TintStats stats = new ForgeSectionScanner.TintStats();
        pos.setPos(3, 4, 5);
        int low = ForgeSectionScanner.resolveTintedCell(false, column, stateId, 0,
                null, pos, grass, yDependent, stats);
        pos.setPos(3, 9, 5);
        int high = ForgeSectionScanner.resolveTintedCell(false, column, stateId, 0,
                null, pos, grass, yDependent, stats);
        assertEquals(0x100000 + 4, low);
        assertEquals(0x100000 + 9, high);
        assertEquals(2, stats.tintCells, "both cells resolved: nothing shared, nothing flattened");

        // The control: the column-cacheable path DOES share the first resolution
        // down the column - that sharing is exactly what the classification keeps
        // custom handlers away from.
        ForgeSectionScanner.clearTintCache();
        ForgeSectionScanner.TintStats cacheStats = new ForgeSectionScanner.TintStats();
        pos.setPos(3, 4, 5);
        int first = ForgeSectionScanner.resolveTintedCell(true, column, stateId, 0,
                null, pos, grass, yDependent, cacheStats);
        pos.setPos(3, 9, 5);
        int shared = ForgeSectionScanner.resolveTintedCell(true, column, stateId, 0,
                null, pos, grass, yDependent, cacheStats);
        assertEquals(first, shared);
        assertEquals(1, cacheStats.tintCells, "one resolution served the whole column");
    }

    @Test
    void columnCacheKeepsCollidingTintIndicesIndependent() {
        IBlockState state = Blocks.GRASS.getDefaultState();
        int stateId = stateId(Blocks.GRASS);
        ForgeSectionScanner.TintSource source = (world, pos, block, tintIndex) -> tintIndex + 17;
        ForgeSectionScanner.clearTintCache();
        ForgeSectionScanner.TintStats stats = new ForgeSectionScanner.TintStats();

        for (int i = 0; i < 2; i++) {
            assertEquals(18, ForgeSectionScanner.resolveTintedCell(true, 7, stateId, 1,
                    null, BlockPos.ORIGIN, state, source, stats));
            assertEquals(1042, ForgeSectionScanner.resolveTintedCell(true, 7, stateId, 1025,
                    null, BlockPos.ORIGIN, state, source, stats));
        }
        assertEquals(2, stats.tintCells);
    }

    @Test
    void vanillaWaterIsColumnCacheableAndScannerRoutesLiquidsThroughColumnCacheGate() throws Exception {
        IBlockColor waterHandler = vanillaHandlers.get(Blocks.WATER.delegate);
        IBlockColor flowingWaterHandler = vanillaHandlers.get(Blocks.FLOWING_WATER.delegate);
        assertTrue(ForgeBlockFaceData.columnTintCacheableFor(false, waterHandler),
                "vanilla still water handler must be column-cacheable");
        assertTrue(ForgeBlockFaceData.columnTintCacheableFor(false, flowingWaterHandler),
                "vanilla flowing water handler must be column-cacheable");

        // Verify a custom modded liquid handler is still rejected by the column cache gate.
        IBlockColor customLiquid = (state, world, pos, tintIndex) -> pos == null ? 0 : pos.getY();
        assertFalse(ForgeBlockFaceData.columnTintCacheableFor(false, customLiquid),
                "custom modded liquid handler must stay per-cell");
    }
}
