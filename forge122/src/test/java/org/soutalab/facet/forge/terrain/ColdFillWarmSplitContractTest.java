package org.soutalab.facet.forge.terrain;

import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.TestInstances;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicIntegerArray;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Item 21 cold-fill warm split (q-facet-v040-1321; background form
 * q-facet-v040-1362). The first form populated lazy face-table rows on the
 * render thread under a per-frame warm budget, but the agera join leg
 * measured a single cold row at ~90 ms of render-thread CPU (stWarmRow p95
 * 93.9 ms / worst 107.8 ms in the frames=200 window, with stCapture p95
 * 0.6 ms and stFill 0 beside it), so stAsync p95 stayed at 95-99 ms after
 * PR #1167: the deadline check runs before the row and can never bound the
 * row itself. The contract pinned here:
 *
 * <ul>
 *   <li>{@code scheduleBuilds} prices the neighbourhood palettes' rows
 *       before it captures, inside the stAsync span;</li>
 *   <li>a section whose rows are not all warm is deferred (stays dirty)
 *       and the next pick still schedules;</li>
 *   <li>the palette scan queues cold rows for the background row warmer
 *       and never populates on the render thread;</li>
 *   <li>row publication is atomic, so the warmer's table writes are
 *       visible to the render thread that observes the row as warm.</li>
 * </ul>
 *
 * <p>Conversion (#451): the table seats are executed directly below on an
 * unconstructed {@link ForgeBlockFaceData} wired by hand (dense-id pricing
 * without population, the background warmer queue and its dedup gate, atomic
 * row publication), and the scanner's warm scan is executed on its
 * world-free arm. Structural pin (AGENTS.md): only the ordering inside the
 * two game-bound seats stays source-pinned - {@code scheduleBuilds} (price
 * before capture, defer instead of capture, never un-dirty a deferred
 * section) and the palette scan inside {@code warmNeighbourhoodStates}
 * (cached slices skipped, cold rows queued, never populated on the render
 * thread) - because both need a live world/chunk/palette the unit tests
 * cannot stand up, and that call order is itself the contract. Those pins
 * are labelled at their tests.
 */
class ColdFillWarmSplitContractTest {

    private static String read(String name) throws Exception {
        Path path = Path.of("forge122/src/main/java/org/soutalab/facet/forge/terrain", name);
        if (!Files.exists(path)) {
            path = Path.of("src/main/java/org/soutalab/facet/forge/terrain", name);
        }
        return Files.readString(path);
    }

    // Structural pin (AGENTS.md): scheduleBuilds is game-bound (live world,
    // capture, build issue), so price-before-capture / defer-stays-dirty /
    // un-dirty-only-on-warm is pinned on the source order, which is itself
    // the contract. The warm scan and table seats it calls are executed below.
    @Test
    void scheduleBuildsPricesBeforeCaptureAndDefersColdSections() throws Exception {
        String driver = read("FacetTerrainDriver.java");
        int schedule = driver.indexOf("private void scheduleBuilds(");
        int warm = driver.indexOf("warmNeighbourhoodStates(", schedule);
        int capture = driver.indexOf("ForgeSectionScanner.captureRaw(", schedule);
        assertTrue(schedule >= 0 && warm > schedule && capture > warm,
                "the warm split runs before the capture it protects");
        assertTrue(driver.indexOf("if (deferred) {", capture) > capture,
                "a section whose rows are not all warm defers to a later frame");
        int unmark = driver.indexOf("unmarkDirty(k);", schedule);
        assertTrue(unmark > warm,
                "a deferred section was never un-dirtied, so its dirty age survives");
    }

    // ------------------------------------------------------------------
    // Executed table seats: pricing, queueing, atomic publication
    // ------------------------------------------------------------------

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    /**
     * An unconstructed table wired with three rows whose states are null, so
     * population takes populateStateRow's null-state arm (mark air, publish)
     * without baked models. Ids: stone 0, glass 1, ice unregistered (-1);
     * row 2 is a spare cold row no state maps to.
     */
    private static ForgeBlockFaceData coldTable() throws Exception {
        ForgeBlockFaceData table = TestInstances.allocate(ForgeBlockFaceData.class);
        Map<IBlockState, Integer> ids = new HashMap<>();
        ids.put(Blocks.STONE.getDefaultState(), 0);
        ids.put(Blocks.GLASS.getDefaultState(), 1);
        setField(table, "stateIds", ids);
        setField(table, "stateCount", 3);
        setField(table, "states", Arrays.asList(null, null, null));
        setField(table, "rowPopulated", new AtomicIntegerArray(3));
        setField(table, "populateQueued", new AtomicIntegerArray(3));
        Object tables = TestInstances.allocate(
                Class.forName(ForgeBlockFaceData.class.getName() + "$Tables"));
        setField(tables, "air", new boolean[3]);
        setField(table, "tables", tables);
        return table;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static AtomicIntegerArray atomicField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return (AtomicIntegerArray) field.get(target);
    }

    private static void awaitPopulated(ForgeBlockFaceData table, int id) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!table.isRowPopulated(id)) {
            assertTrue(System.nanoTime() < deadline,
                    "row " + id + " never landed from the background warmer");
            Thread.sleep(5);
        }
    }

    @Test
    void denseIdPricingDoesNotPopulateTheRow() throws Exception {
        ForgeBlockFaceData table = coldTable();
        assertEquals(0, table.denseIdOfState(Blocks.STONE.getDefaultState()));
        assertEquals(1, table.denseIdOfState(Blocks.GLASS.getDefaultState()));
        assertEquals(-1, table.denseIdOfState(Blocks.ICE.getDefaultState()),
                "an unregistered state prices as -1, never as another row");
        assertFalse(table.isRowPopulated(0),
                "pricing a row must not populate it (that is the whole warm split)");
        assertFalse(table.isRowPopulated(1));
        assertEquals(0, atomicField(table, "populateQueued").get(0),
                "pricing does not queue either; queueing is the scan's decision");

        // The contrast seat: idOfState is the mesher's population guarantee.
        assertEquals(0, table.idOfState(Blocks.STONE.getDefaultState()));
        assertTrue(table.isRowPopulated(0), "idOfState populates before it answers");
        assertEquals(-1, table.idOfState(Blocks.ICE.getDefaultState()));
    }

    @Test
    void requestPopulateWarmsColdRowsOnTheBackgroundWarmer() throws Exception {
        ForgeBlockFaceData table = coldTable();
        assertFalse(table.isRowPopulated(1));
        table.requestPopulate(1);
        awaitPopulated(table, 1);
        assertEquals(0, atomicField(table, "populateQueued").get(1),
                "the queued flag clears once the row lands, so a later eviction can re-queue");

        // Already-warm and out-of-range requests are exact no-ops.
        table.requestPopulate(1);
        table.requestPopulate(-1);
        table.requestPopulate(99);
        assertTrue(table.isRowPopulated(1));
        assertFalse(table.isRowPopulated(-1));
        assertFalse(table.isRowPopulated(99));
    }

    @Test
    void requestPopulateDedupsAgainstAnAlreadyQueuedRow() throws Exception {
        ForgeBlockFaceData table = coldTable();
        // Prove the warmer is live first, so the cold assertion below is the
        // dedup gate and not a dead executor.
        table.requestPopulate(0);
        awaitPopulated(table, 0);

        atomicField(table, "populateQueued").set(2, 1);
        table.requestPopulate(2);
        Thread.sleep(250);
        assertFalse(table.isRowPopulated(2),
                "a row already queued is not queued (or populated) twice");

        atomicField(table, "populateQueued").set(2, 0);
        table.requestPopulate(2);
        awaitPopulated(table, 2);
    }

    @Test
    void rowPublicationIsAtomicAndTheWarmerIsOneDaemonExecutor() throws Exception {
        // Atomic publication is what lets the render thread's isRowPopulated
        // acquire-load observe the warmer's table writes; the field types are
        // the contract, resolved reflectively rather than by source text.
        assertEquals(AtomicIntegerArray.class,
                ForgeBlockFaceData.class.getDeclaredField("rowPopulated").getType());
        assertEquals(AtomicIntegerArray.class,
                ForgeBlockFaceData.class.getDeclaredField("populateQueued").getType());
        Field warmer = ForgeBlockFaceData.class.getDeclaredField("ROW_WARMER");
        assertEquals(ExecutorService.class, warmer.getType());
        assertTrue(Modifier.isStatic(warmer.getModifiers())
                        && Modifier.isFinal(warmer.getModifiers()),
                "one shared warmer for every table, read once at class load");
        // The queue seat exists with its exact shape.
        ForgeBlockFaceData.class.getDeclaredMethod("requestPopulate", int.class);
        ForgeBlockFaceData.class.getDeclaredMethod("populateRow", int.class);
        // No render-thread warm budget survives anywhere on the driver.
        assertThrows(NoSuchFieldException.class,
                () -> FacetTerrainDriver.class.getDeclaredField("warmBudgetNanos"),
                "no render-thread warm budget remains: a single row outran it");
    }

    @Test
    void warmScanWithoutAWorldAnswersWarmAndQueuesNothing() throws Exception {
        // When raw capture cannot read palettes (no live World), the scan
        // answers true and the old fill behaviour stands - and it must not
        // queue rows on the way through.
        ForgeBlockFaceData table = coldTable();
        assertTrue(ForgeSectionScanner.warmNeighbourhoodStates(null, null, table, 0, 0, 0),
                "no world: nothing to price, so nothing defers");
        assertFalse(table.isRowPopulated(0));
        assertEquals(0, atomicField(table, "populateQueued").get(0));
        assertEquals(0, atomicField(table, "populateQueued").get(1));
    }

    // Structural pin (AGENTS.md): the palette scan inside
    // warmNeighbourhoodStates reads a live world's chunks and palettes, so
    // its seat shape - cached slices skipped, cold rows queued through
    // requestPopulate, populateRow never called on the render thread - is
    // pinned on the source. The seats it delegates to are executed above.
    @Test
    void paletteScanQueuesRowsWithoutPopulatingThem() throws Exception {
        String scanner = read("ForgeSectionScanner.java");
        int warm = scanner.indexOf("static boolean warmNeighbourhoodStates(");
        assertTrue(warm >= 0, "warm split exists");
        String warmBody = scanner.substring(warm,
                scanner.indexOf("captureStaticBlockEntities", warm));
        assertTrue(warmBody.contains("peekSection("),
                "cached slices are skipped: their rows warmed at install");
        assertTrue(warmBody.contains("table.requestPopulate(id)"),
                "cold rows queue for the background warmer");
        assertFalse(warmBody.contains("populateRow"),
                "the render thread never populates a row inside the scan");
        assertFalse(warmBody.contains("ensurePopulated"),
                "the render thread never populates a row inside the scan");
    }

}
