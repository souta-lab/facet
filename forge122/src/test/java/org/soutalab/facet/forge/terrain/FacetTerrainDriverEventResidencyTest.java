package org.soutalab.facet.forge.terrain;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.util.math.ChunkPos;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.lang.classfile.constantpool.StringEntry;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The event-driven residency transitions (redesign PR-1) at the key level: the load /
 * unload / emptiness bookkeeping the ChunkProviderClient seats drive, exercised
 * without a world through the same set-level seams the diff's own tests use. The
 * world-reading halves (which storage a chunk carries, which chunk a column maps to)
 * stay thin adapters over these.
 * <p>
 * No structural source pins remain: the mixin seats resolve from the compiled
 * mixin's annotations, the driver's probe and routing seats from its constant
 * pool, and every transition executes. The world-reading seats execute their
 * no-world arm here; their filled-chunk arm is the key-level transitions above.
 */
class FacetTerrainDriverEventResidencyTest {

    @Test
    void sectionAppearanceQueuesOnceAndSkipsResidentAndInFlight() {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        long k = key(1, 2, 1);
        assertTrue(driver.applySectionAppeared(k), "a new section is newly queued");
        assertTrue(longSet(driver, "present").contains(k));
        assertTrue(longSet(driver, "dirty").contains(k));
        assertFalse(driver.applySectionAppeared(k), "already present: not queued twice");
        assertEquals(1, longSet(driver, "dirty").size());

        long residentKey = key(2, 2, 1);
        longSet(driver, "resident").add(residentKey);
        assertFalse(driver.applySectionAppeared(residentKey),
                "resident sections are registered, not rebuilt");
        assertTrue(longSet(driver, "present").contains(residentKey));
        assertFalse(longSet(driver, "dirty").contains(residentKey));

        long inFlightKey = key(3, 2, 1);
        pending(driver).put(inFlightKey, CompletableFuture.completedFuture(null));
        assertFalse(driver.applySectionAppeared(inFlightKey),
                "an in-flight section is registered, not double-queued");
        assertTrue(longSet(driver, "present").contains(inFlightKey));
        assertFalse(longSet(driver, "dirty").contains(inFlightKey));
    }

    @Test
    void columnUnloadVanishesOnlyThatColumnWithoutFanOut() {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        // Two loaded columns side by side; column (0,0) holds two resident sections
        // and one queued, column (1,0) one resident section face-adjacent to them.
        driver.applyColumnLoaded(ChunkPos.asLong(0, 0), true);
        driver.applyColumnLoaded(ChunkPos.asLong(1, 0), true);
        for (int y = 0; y <= 1; y++) {
            longSet(driver, "present").add(key(0, y, 0));
            longSet(driver, "resident").add(key(0, y, 0));
        }
        longSet(driver, "present").add(key(0, 2, 0));
        longSet(driver, "dirty").add(key(0, 2, 0));
        longSet(driver, "present").add(key(1, 0, 0));
        longSet(driver, "resident").add(key(1, 0, 0));

        driver.applyColumnUnloaded(0, 0);

        assertFalse(longSet(driver, "present").contains(key(0, 0, 0)));
        assertFalse(longSet(driver, "present").contains(key(0, 1, 0)));
        assertFalse(longSet(driver, "present").contains(key(0, 2, 0)));
        assertFalse(longSet(driver, "resident").contains(key(0, 0, 0)));
        assertFalse(longSet(driver, "resident").contains(key(0, 1, 0)));
        assertFalse(longSet(driver, "loadedChunkColumns").contains(ChunkPos.asLong(0, 0)));
        assertFalse(longSet(driver, "populatedChunks").contains(ChunkPos.asLong(0, 0)));
        // The neighbour column is untouched, and its resident section did NOT gain a
        // rebuild from the vanish: a whole-column unload is the fan-out's skip case.
        assertTrue(longSet(driver, "present").contains(key(1, 0, 0)));
        assertTrue(longSet(driver, "resident").contains(key(1, 0, 0)));
        assertFalse(longSet(driver, "dirty").contains(key(1, 0, 0)),
                "no fan-out on a column unload");
        assertTrue(longSet(driver, "loadedChunkColumns").contains(ChunkPos.asLong(1, 0)));
    }

    @Test
    void emptinessFillQueuesAndEmptyingVanishesWithFanOut() {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        long k = key(4, 1, 4);
        long neighbour = key(5, 1, 4);
        longSet(driver, "present").add(neighbour);
        longSet(driver, "resident").add(neighbour);

        assertTrue(driver.applySectionEmptiness(k, true), "a fill queues like an appearance");
        assertTrue(longSet(driver, "present").contains(k));
        assertTrue(longSet(driver, "dirty").contains(k));

        // Simulate the build landing: resident, no longer queued.
        longSet(driver, "dirty").remove(k);
        longSet(driver, "resident").add(k);
        assertFalse(driver.applySectionEmptiness(k, false), "an emptying queues nothing itself");
        assertFalse(longSet(driver, "present").contains(k), "the emptied section leaves present");
        assertFalse(longSet(driver, "resident").contains(k), "the emptied section leaves resident");
        assertTrue(longSet(driver, "dirty").contains(neighbour),
                "the column is still loaded, so the face neighbour re-queues (the diff's fan-out case)");

        assertFalse(driver.applySectionEmptiness(key(9, 9, 9), false),
                "emptying a section the world never had is a no-op");
    }

    @Test
    void columnTileEntityRemovalSubtractsExactlyTheRecordedShare() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        long colKey = ChunkPos.asLong(2, 2);
        // One (empty) bucket in the column, a recorded share of 5, a population of 7:
        // the removal must drop the bucket and exactly the recorded share, nothing else.
        Object bucket = newTileEntitySectionBucket();
        tileEntitiesBySection(driver).put(key(2, 3, 2), bucket);
        tileEntityPopulationByColumn(driver).put(colKey, 5);
        setIntField(driver, "tileEntityPopulation", 7);

        driver.removeColumnTileEntities(colKey, 2, 2);

        assertFalse(tileEntitiesBySection(driver).containsKey(key(2, 3, 2)),
                "the column's bucket leaves the index");
        assertEquals(1, tileEntityBucketPool(driver).size(), "the bucket is recycled to the pool");
        assertEquals(2, intField(driver, "tileEntityPopulation"),
                "the population loses exactly the recorded share");
        assertFalse(tileEntityPopulationByColumn(driver).containsKey(colKey),
                "the recorded share is consumed by the removal");

        driver.removeColumnTileEntities(colKey, 2, 2);
        assertEquals(2, intField(driver, "tileEntityPopulation"),
                "a second removal for the same column subtracts nothing");
    }

    @Test
    void columnLoadedTogglesLightPopulationAndQueuesLodOnce() {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        long colKey = ChunkPos.asLong(3, 4);

        driver.applyColumnLoaded(colKey, true);
        assertTrue(longSet(driver, "loadedChunkColumns").contains(colKey));
        assertTrue(longSet(driver, "populatedChunks").contains(colKey),
                "a light-populated arrival registers as populated");

        driver.applyColumnLoaded(colKey, false);
        assertTrue(longSet(driver, "loadedChunkColumns").contains(colKey),
                "a re-send keeps the column loaded");
        assertFalse(longSet(driver, "populatedChunks").contains(colKey),
                "a re-send that lost light population leaves populatedChunks");

        driver.applyColumnLoaded(colKey, true);
        assertTrue(longSet(driver, "populatedChunks").contains(colKey));
    }

    @Test
    void eventResidencyIsOnByDefaultAndEntryPointsAreInertWithoutAWorld() throws Exception {
        // The reworked seat was verified by the ffresidency-verify-1208 leg, so
        // the default is on - a constant, not a launch probe.
        assertTrue(FacetTerrainDriver.EVENT_RESIDENCY,
                "event residency is on by default since the seat was verified");
        Field lightSweep = FacetTerrainDriver.class.getDeclaredField("EVENT_LIGHT_SWEEP");
        lightSweep.setAccessible(true);
        assertTrue(lightSweep.getBoolean(null),
                "the light sweep's kill switch defaults on");

        // With no world bound, every world-reading entry point is an exact
        // no-op: chunk events can fire before the first setupTerrain.
        FacetTerrainDriver driver = new FacetTerrainDriver();
        longSet(driver, "present").add(key(0, 0, 0));
        longSet(driver, "resident").add(key(0, 0, 0));
        driver.onChunkUnloaded(0, 0);
        driver.onChunkLoaded(null);
        driver.reconcileArrivedColumn(0, 0);
        assertFalse(driver.reconcileSectionEmptiness(0, 0, 0),
                "no world: the section reconcile queues nothing");
        assertTrue(longSet(driver, "present").contains(key(0, 0, 0)));
        assertTrue(longSet(driver, "resident").contains(key(0, 0, 0)));
        assertTrue(longSet(driver, "dirty").isEmpty());
    }

    /** The mixin seats, resolved from the compiled mixin's annotations. */
    @Test
    void residencyMixinSeatsResolveFromBytecode() throws Exception {
        ClassModel mixin = classModel("org/soutalab/facet/forge/mixin/core/terrain/"
                + "ChunkProviderClientResidencyMixin.class");
        Annotation mixinAnn = annotation(mixin, "Lorg/spongepowered/asm/mixin/Mixin;");
        assertNotNull(mixinAnn, "@Mixin on the residency seats");
        assertEquals(List.of("Lnet/minecraft/client/multiplayer/ChunkProviderClient;"),
                classArray(mixinAnn, "value"),
                "the seats hang on the client chunk provider");

        List<String> injectTargets = new ArrayList<>();
        for (MethodModel method : mixin.methods()) {
            Annotation inject = annotation(method,
                    "Lorg/spongepowered/asm/mixin/injection/Inject;");
            if (inject == null) {
                continue;
            }
            injectTargets.addAll(stringArray(inject, "method"));
            assertEquals(0, intElement(inject, "require"),
                    "a differently shaped tree loses the events, not the game");
            assertEquals(List.of("RETURN"), atValues(inject),
                    "both hooks sit at RETURN, against the provider map's transitions");
        }
        assertEquals(List.of("loadChunk", "unloadChunk"), injectTargets.stream().sorted().toList(),
                "the load and unload seats both exist");
        // EVENT_RESIDENCY is a compile-time constant (true, default on since
        // the seat was verified), so javac inlines it at the hooks and no
        // field read survives in the mixin's constant pool; the hooks run
        // unconditionally and route straight to the driver.
        assertFalse(hasFieldRef(mixin, "EVENT_RESIDENCY"),
                "the residency gate is a compile-time constant, inlined at the hooks");
        assertTrue(hasMethodRef(mixin, "instanceNullable"),
                "the hooks resolve the live driver");
        assertTrue(hasMethodRef(mixin, "onChunkLoaded"),
                "the load hook routes to the driver's load seat");
        assertTrue(hasMethodRef(mixin, "onChunkUnloaded"),
                "the unload hook routes to the driver's unload seat");
    }

    /** The driver's probe and routing seats, resolved from its constant pool. */
    @Test
    void driverProbeAndRoutingSeatsResolveFromBytecode() throws Exception {
        ClassModel driver = classModel(
                "org/soutalab/facet/forge/terrain/FacetTerrainDriver.class");
        assertFalse(hasString(driver, "facet.terrain.eventResidency"),
                "the residency probe is not read by the driver: default on since the "
                        + "ffresidency-verify-1208 leg verified the reworked seat");
        assertFalse(hasString(driver, "facet.terrain.eventResidencyParity"),
                "the parity audit is not a driver probe string");
        assertTrue(hasString(driver, "facet.terrain.lightFingerprintSweep"),
                "the light sweep's kill switch is a probe, not a deletion");
        assertTrue(hasMethodRef(driver, "tickEventResidency"),
                "the tick routes to the event bookkeeping");
        assertTrue(hasMethodRef(driver, "reconcileArrivedColumn"),
                "the arrival seats drive the arrived-column reconcile");
        assertTrue(hasMethodRef(driver, "reconcileSectionEmptiness"),
                "the rebuild box reconciles section emptiness in event mode");
    }

    // ------------------------------------------------------------------
    // Helpers (the FacetTerrainDriverTest reflection style)
    // ------------------------------------------------------------------

    private static long key(int x, int y, int z) {
        try {
            Method key = FacetTerrainDriver.class.getDeclaredMethod(
                    "key", int.class, int.class, int.class);
            key.setAccessible(true);
            return (long) key.invoke(null, x, y, z);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static LongOpenHashSet longSet(Object target, String fieldName) {
        return (LongOpenHashSet) field(target, fieldName);
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, CompletableFuture<?>> pending(Object target) {
        return (Map<Long, CompletableFuture<?>>) field(target, "pending");
    }

    @SuppressWarnings("unchecked")
    private static Long2ObjectOpenHashMap<Object> tileEntitiesBySection(Object target) {
        return (Long2ObjectOpenHashMap<Object>) field(target, "tileEntitiesBySection");
    }

    private static Long2IntOpenHashMap tileEntityPopulationByColumn(Object target) {
        return (Long2IntOpenHashMap) field(target, "tileEntityPopulationByColumn");
    }

    @SuppressWarnings("unchecked")
    private static List<Object> tileEntityBucketPool(Object target) {
        return (List<Object>) field(target, "tileEntityBucketPool");
    }

    private static Object newTileEntitySectionBucket() throws Exception {
        Class<?> bucketClass = Class.forName(
                "org.soutalab.facet.forge.terrain.FacetTerrainDriver$TileEntitySectionBucket");
        var constructor = bucketClass.getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
    }

    private static void setIntField(Object target, String fieldName, int value) {
        try {
            Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.setInt(target, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static int intField(Object target, String fieldName) {
        try {
            Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.getInt(target);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static Object field(Object target, String fieldName) {
        try {
            Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static ClassModel classModel(String resource) throws Exception {
        try (InputStream in = FacetTerrainDriverEventResidencyTest.class.getClassLoader()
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

    /** The {@code value} of each nested {@code @At} in an {@code @Inject}. */
    private static List<String> atValues(Annotation inject) {
        List<String> out = new ArrayList<>();
        if (element(inject, "at") instanceof AnnotationValue.OfArray array) {
            for (AnnotationValue value : array.values()) {
                if (value instanceof AnnotationValue.OfAnnotation at
                        && element(at.annotation(), "value")
                                instanceof AnnotationValue.OfString atValue) {
                    out.add(atValue.stringValue());
                }
            }
        }
        return out;
    }

    private static int intElement(Annotation annotation, String name) {
        return element(annotation, name) instanceof AnnotationValue.OfInt value
                ? value.intValue() : Integer.MIN_VALUE;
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

    private static boolean hasFieldRef(ClassModel model, String name) {
        for (var entry : model.constantPool()) {
            if (entry instanceof java.lang.classfile.constantpool.FieldRefEntry ref
                    && ref.name().stringValue().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasString(ClassModel model, String value) {
        for (var entry : model.constantPool()) {
            if (entry instanceof StringEntry string && string.equalsString(value)) {
                return true;
            }
        }
        return false;
    }
}
