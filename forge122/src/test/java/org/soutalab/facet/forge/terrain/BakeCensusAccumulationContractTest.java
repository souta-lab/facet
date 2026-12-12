package org.soutalab.facet.forge.terrain;

import it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReferenceArray;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the FACET_BAKE_CENSUS restoration after the lazy ForgeBlockFaceData change
 * (063d79167): the eager quad pool is gone, so {@code build()} used to print
 * {@code censusLine(0L, 0L, ...)} unconditionally and duplicateRate stayed a
 * structural 0.000 in every leg log (SHADOW-Q0041 verdict, section 3). The census
 * now accumulates the real totals in {@code populateStateRow} - the one place
 * {@code SpecialFaceCullRules.markDuplicateQuads} still runs, per state - and
 * {@code build()} passes the accumulated values to {@code censusLine}. A state
 * counts only on its first population: eviction clears {@code rowPopulated} and
 * a later re-population must not double-count the same state's quads, or the
 * census total would drift above the number of distinct quads that exist.
 * <p>
 * Structural pins per AGENTS.md: the accumulation seat itself is game-bound -
 * a state's quad and duplicate counts come from its live baked model, which a
 * unit test has no client to supply - so the build()/populateStateRow wiring
 * (accumulate after markDuplicateQuads, guarded by bakeCensusCounted, printed
 * through bakeCensusLine) stays source-form, labelled below. Everything
 * reachable without a model executes: the census line and accessors over
 * accumulated totals, the once-per-state guard and the reprint cadence through
 * real row population, and eviction leaving the census untouched.
 */
class BakeCensusAccumulationContractTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    /** Structural pin (game-bound seat): build() prints the accumulated line, not zero literals. */
    @Test
    void buildPassesAccumulatedTotalsNotZeroLiterals() throws Exception {
        String text = read(faceDataSource());

        assertFalse(text.contains("0L, 0L"),
                "ForgeBlockFaceData must not pass 0L, 0L to censusLine: that was the "
                        + "lazy-build regression that pinned duplicateRate at 0.000");

        int build = text.indexOf("public static ForgeBlockFaceData build(AtlasSpriteIndex sprites,");
        assertTrue(build >= 0, "the two-argument build overload is missing");
        int print = text.indexOf("System.out.println(data.bakeCensusLine());", build);
        assertTrue(print >= 0,
                "build() must print the census through data.bakeCensusLine(), which "
                        + "feeds the accumulated populateStateRow totals to ModelBakePolicy.censusLine");
    }

    /**
     * Structural pin (game-bound seat): the accumulation wiring inside
     * populateStateRow, whose quad counts need live baked models.
     */
    @Test
    void populateStateRowAccumulatesMarkDuplicateQuadsResultOncePerState() throws Exception {
        String text = read(faceDataSource());

        int populate = text.indexOf("private synchronized void populateStateRow");
        assertTrue(populate >= 0, "populateStateRow is missing");
        int mark = text.indexOf("SpecialFaceCullRules.markDuplicateQuads", populate);
        int accumulate = text.indexOf("bakeCensusTotalQuads += quadCount;", populate);
        assertTrue(mark >= 0, "populateStateRow must still mark duplicates via markDuplicateQuads");
        assertTrue(accumulate > mark,
                "the quad total must be accumulated after markDuplicateQuads has run "
                        + "for the state, inside populateStateRow");
        int duplicates = text.indexOf("bakeCensusDuplicateQuads += duplicateCount;", populate);
        assertTrue(duplicates > mark,
                "the duplicate total must accumulate countMarked over the markDuplicateQuads "
                        + "result (duplicateCount) inside populateStateRow");

        int guard = text.indexOf("if (!bakeCensusCounted[id])", populate);
        assertTrue(guard >= 0 && guard < accumulate,
                "accumulation must be guarded by bakeCensusCounted[id] so only a state's "
                        + "first population counts toward the census");
        assertTrue(text.indexOf("bakeCensusCounted[id] = true;", populate) >= 0,
                "the guard must be set when the state is counted");
        assertTrue(text.contains("System.out.println(bakeCensusLine());"),
                "populateStateRow must re-print the accumulated census line on the "
                        + "cadence, or a leg log would only ever carry the build-time "
                        + "probe states and never the real totals");
    }

    /** The census line and accessors over accumulated totals, executed. */
    @Test
    void censusLineAndAccessorsCarryTheAccumulatedTotals() throws Exception {
        ForgeBlockFaceData data = table(Blocks.STONE.getDefaultState());
        setLong(data, "bakeCensusTotalQuads", 1234L);
        setLong(data, "bakeCensusDuplicateQuads", 56L);

        assertEquals(1234L, data.bakeCensusTotalQuads());
        assertEquals(56L, data.bakeCensusDuplicateQuads());
        String line = data.bakeCensusLine();
        assertTrue(line.contains("FACET_BAKE_CENSUS totalQuads=1234 duplicateQuads=56"),
                "the line carries the accumulated totals, not zero literals: " + line);
        assertTrue(ForgeBlockFaceData.BAKE_CENSUS_REPRINT_ROWS > 0,
                "the reprint cadence is a positive bound");
    }

    /**
     * Real row population, executed: the first population sets the counted
     * guard, crossing the reprint cadence prints the accumulated line, and a
     * re-population after the row is cleared counts nothing a second time.
     * (No client means no baked model, so this state's quad count is zero and
     * the totals stand - the guard and cadence are what execute here; the
     * nonzero accumulation seat is the structural pin above.)
     */
    @Test
    void populationSetsTheGuardOnceAndReprintsOnCadence() throws Exception {
        ForgeBlockFaceData data = table(Blocks.STONE.getDefaultState());
        setLong(data, "bakeCensusTotalQuads", 1234L);
        setLong(data, "bakeCensusDuplicateQuads", 56L);
        setLong(data, "populatedRowsCount", ForgeBlockFaceData.BAKE_CENSUS_REPRINT_ROWS - 1);
        boolean[] counted = (boolean[]) field(data, "bakeCensusCounted");
        assertFalse(counted[0]);

        String printed = captureStdout(() -> data.populateRow(0));

        assertTrue(counted[0], "first population marks the state counted");
        assertTrue(data.isRowPopulated(0));
        assertEquals(ForgeBlockFaceData.BAKE_CENSUS_REPRINT_ROWS, data.populatedRowsCount());
        assertTrue(printed.contains("FACET_BAKE_CENSUS totalQuads=1234 duplicateQuads=56"),
                "crossing the cadence re-prints the accumulated line: " + printed);
        assertEquals(1234L, data.bakeCensusTotalQuads());
        assertEquals(56L, data.bakeCensusDuplicateQuads());

        // Eviction's shape: the row clears, the state re-populates, the census
        // must not count it again.
        ((AtomicIntegerArray) field(data, "rowPopulated")).set(0, 0);
        captureStdout(() -> data.populateRow(0));
        assertTrue(data.isRowPopulated(0), "the cleared row re-populates");
        assertEquals(1234L, data.bakeCensusTotalQuads(),
                "re-population does not double-count the state");
        assertEquals(56L, data.bakeCensusDuplicateQuads());
    }

    /** Eviction, executed: the cold row goes, the census and its guard stand. */
    @Test
    @SuppressWarnings("unchecked")
    void evictionDoesNotResetTheCensusCountedGuard() throws Exception {
        ForgeBlockFaceData data = table(Blocks.STONE.getDefaultState(),
                Blocks.GLASS.getDefaultState());
        setLong(data, "bakeCensusTotalQuads", 1234L);
        setLong(data, "bakeCensusDuplicateQuads", 56L);
        boolean[] counted = (boolean[]) field(data, "bakeCensusCounted");
        counted[0] = true;
        ((AtomicIntegerArray) field(data, "rowPopulated")).set(0, 1);
        AtomicReferenceArray<Object> stateQuads =
                (AtomicReferenceArray<Object>) field(data, "stateQuads");
        stateQuads.set(0, newStateQuads());
        ((IntLinkedOpenHashSet) field(data, "quadLru")).add(0);
        setLong(data, "residentQuadBytes", ForgeBlockFaceData.MAX_RESIDENT_QUAD_BYTES + 1);

        Method evict = ForgeBlockFaceData.class.getDeclaredMethod(
                "evictColdQuadRowsLocked", int.class, long.class);
        evict.setAccessible(true);
        evict.invoke(data, 1, ForgeBlockFaceData.EVICT_EPOCH_GRACE + 1);

        assertEquals(1L, data.evictedQuadRowsCount(), "the cold row was evicted");
        assertFalse(data.isRowPopulated(0), "eviction clears the row");
        assertTrue(counted[0],
                "eviction must not reset the counted guard: a re-populated state "
                        + "would otherwise be counted a second time");
        assertEquals(1234L, data.bakeCensusTotalQuads(),
                "eviction does not touch the census totals");
        assertEquals(56L, data.bakeCensusDuplicateQuads());
    }

    // ------------------------------------------------------------------
    // Table construction without a client: the private Tables + constructor
    // seats, with only the fields the constructor and population read.
    // ------------------------------------------------------------------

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
        List<IBlockState> stateList = List.of(states);
        setField(tables, "statesList", stateList);
        Map<IBlockState, Integer> ids = new IdentityHashMap<>();
        for (int i = 0; i < states.length; i++) {
            ids.put(states[i], i);
        }
        setField(tables, "stateIds", ids);
        setField(tables, "columnTintCacheable", new boolean[states.length]);
        setField(tables, "blockColorMapSize", -1);

        Constructor<ForgeBlockFaceData> ctor = ForgeBlockFaceData.class.getDeclaredConstructor(
                AtlasSpriteIndex.class, tablesClass,
                Class.forName("org.soutalab.facet.shader.block_rendering.BlockRenderingSettings"));
        ctor.setAccessible(true);
        return ctor.newInstance(new AtlasSpriteIndex(), tables, null);
    }

    private static Object newStateQuads() throws Exception {
        Class<?> quadsClass = Class.forName(
                "org.soutalab.facet.forge.terrain.ForgeBlockFaceData$StateQuads");
        Constructor<?> ctor = quadsClass.getDeclaredConstructor(float[].class, int[].class,
                int[].class, byte[].class, byte[].class, byte[].class, int.class, long.class);
        ctor.setAccessible(true);
        return ctor.newInstance(new float[12], new int[4], new int[4],
                new byte[1], new byte[1], new byte[1], 1, 0L);
    }

    private static String captureStdout(Runnable action) {
        PrintStream original = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
        try {
            action.run();
        } finally {
            System.setOut(original);
        }
        return buffer.toString(StandardCharsets.UTF_8);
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

    private static void setLong(Object target, String name, long value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.setLong(target, value);
    }

    private static String read(Path source) throws Exception {
        return Files.readString(source).replace("\r\n", "\n");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path faceDataSource() {
        String relative = "org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java";
        Path[] candidates = {
                Paths.get("forge122/src/main/java").resolve(relative),
                Paths.get("src/main/java").resolve(relative),
                Paths.get("../forge122/src/main/java").resolve(relative),
        };
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return candidates[0];
    }
}
