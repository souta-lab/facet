package org.soutalab.facet.impl.compat.littletiles;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The form A adapter's observability contract (COMPAT-LT-PATH-DISCRIM-2026-11-30).
 * The discriminator leg (COMPAT-LT-DISCRIM-VERDICTS-2026-11-30) ran two full runs
 * with {@code -Dfacet.debug.ltCacheProbe=1} and got zero probe lines, for two
 * independent reasons pinned here: the probe flag was read with
 * {@code Boolean.getBoolean}, which parses the leg's {@code =1} as false; and the
 * CACHE line only existed at the poll seat, which a build-once run never reaches.
 * The third pin is the census wiring: the adapter's counters must ride the terrain
 * driver's census line (the validation fixture's renderer-debug seat) with no
 * probe flag involved, and must leave that line byte-identical without the mod.
 * <p>
 * Executed here: the arming parse, the latched probe flag's value against that
 * parse, the per-layer first-consumption tracking state, and the census seats
 * in the no-LittleTiles environment. Structural pins (AGENTS.md): the two CACHE
 * print seats inside {@code appendTo}/{@code pollDirty} and the census fragment's
 * seat on the driver's census line - both need a live world with LittleTiles
 * tile entities, which no unit test can stand up - and the banned
 * {@code Boolean.getBoolean} identifier, whose return the latched-flag check
 * alone cannot distinguish while the property is unset.
 */
class LittleTilesTerrainAdapterTest {

    @Test
    void probeParseAcceptsOnlyOneAndTrue() {
        // The leg's arming form is "=1": it must arm. This is the exact value the
        // old Boolean.getBoolean read as false for two whole runs.
        assertTrue(LittleTilesTerrainAdapter.parseProbe("1"));
        assertTrue(LittleTilesTerrainAdapter.parseProbe("true"));
        assertTrue(LittleTilesTerrainAdapter.parseProbe("TRUE"));
        assertFalse(LittleTilesTerrainAdapter.parseProbe("0"));
        assertFalse(LittleTilesTerrainAdapter.parseProbe("false"));
        assertFalse(LittleTilesTerrainAdapter.parseProbe("yes"));
        assertFalse(LittleTilesTerrainAdapter.parseProbe(""));
        assertFalse(LittleTilesTerrainAdapter.parseProbe(null));
    }

    @Test
    void latchedProbeFlagIsTheParserAppliedToTheProperty() throws Exception {
        assertEquals("facet.debug.ltCacheProbe", LittleTilesTerrainAdapter.PROBE_PROPERTY);
        Field probe = LittleTilesTerrainAdapter.class.getDeclaredField("PROBE");
        probe.setAccessible(true);
        assertEquals(
                LittleTilesTerrainAdapter.parseProbe(
                        System.getProperty(LittleTilesTerrainAdapter.PROBE_PROPERTY)),
                probe.getBoolean(null),
                "the latched probe flag is the arming parser applied to the property, "
                        + "so a leg's =1 arms it");
    }

    @Test
    void booleanGetBooleanStaysBannedFromTheAdapter() throws Exception {
        // Structural pin (banned identifier): with the property unset, a
        // Boolean.getBoolean latch and the parser latch agree, so only the
        // identifier's absence keeps the =1 misparse from returning silently.
        String adapter = readMainSource(
                "org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java");
        assertFalse(adapter.contains("Boolean.getBoolean("),
                "Boolean.getBoolean reads the leg's =1 as false and must not return");
    }

    @Test
    void firstConsumptionTrackingStartsUnreportedPerLayer() throws Exception {
        // The state the first-consumption CACHE seat stands on: one stamp slot
        // and one reported flag per LT layer (4), all unreported at tracking
        // start, so the first filled consumption of each layer prints once.
        Class<?> trackedClass = Class.forName(
                "org.soutalab.facet.impl.compat.littletiles.LittleTilesTerrainAdapter$Tracked");
        Constructor<?> constructor = trackedClass.getDeclaredConstructor(
                net.minecraft.tileentity.TileEntity.class);
        constructor.setAccessible(true);
        Object tracked = constructor.newInstance(new Object[] {null});

        Field cacheReported = trackedClass.getDeclaredField("cacheReported");
        cacheReported.setAccessible(true);
        boolean[] reported = (boolean[]) cacheReported.get(tracked);
        assertEquals(4, reported.length, "one first-consumption flag per LT layer");
        for (boolean layerReported : reported) {
            assertFalse(layerReported, "no layer starts out reported");
        }
        Field stamps = trackedClass.getDeclaredField("stamps");
        stamps.setAccessible(true);
        assertEquals(4, ((Object[]) stamps.get(tracked)).length,
                "one cache-entry stamp per LT layer for the poll seat's identity check");
    }

    @Test
    void cacheLineHasAFirstConsumptionSeat() throws Exception {
        // Structural pin (world/LittleTiles-bound seats): the registered
        // discriminator reading ("a filled cache was consumed", FACET_LT_CACHE
        // with len > 0 and verts > 0) must be reachable on a build-once run:
        // one print seat at first consumption in appendTo, in addition to the
        // poll seat's identity-change print.
        String adapter = readMainSource(
                "org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java");
        assertTrue(adapter.contains("cacheReported[layer]"),
                "the first-consumption report is tracked per tile entity and layer");
        assertEquals(2, countOccurrences(adapter, "FACET_LT_CACHE te="),
                "two CACHE print seats: first consumption and poll-side identity change");
    }

    @Test
    void censusStartsAtZeroWithTheRegisteredKeys() {
        LittleTilesTerrainAdapter adapter = new LittleTilesTerrainAdapter();
        assertEquals("ltTracked=0 ltQuads=0 ltSpriteMisses=0", adapter.census());
    }

    @Test
    void censusFragmentIsEmptyWithoutLittleTiles() {
        // No LittleTiles in the test environment: the fragment must be empty so
        // the driver's census line stays byte-identical without the mod, and the
        // seat must stay defensive (a census must never break the line it rides).
        LittleTilesTerrainAdapter adapter = new LittleTilesTerrainAdapter();
        assertFalse(LittleTilesTerrainAdapter.present(),
                "the test environment has no LittleTiles: present() must say so");
        assertEquals("", adapter.censusFragment());
    }

    @Test
    void resetReturnsTheCensusToZero() {
        LittleTilesTerrainAdapter adapter = new LittleTilesTerrainAdapter();
        adapter.reset();
        assertEquals("ltTracked=0 ltQuads=0 ltSpriteMisses=0", adapter.census());
        assertEquals("", adapter.censusFragment());
    }

    @Test
    void censusFragmentRidesTheDriverCensusLine() throws Exception {
        // Structural pin (world-bound driver seat): the fragment only counts as
        // observability if the driver's census line actually carries it, with
        // no probe flag involved in the seat.
        String driver = readMainSource(
                "org/soutalab/facet/forge/terrain/FacetTerrainDriver.java");
        assertTrue(driver.contains("littleTiles.censusFragment()"),
                "the terrain driver's census line carries the adapter's fragment");
    }

    private static String readMainSource(String relative) throws Exception {
        Path moduleRelative = Path.of("src/main/java", relative);
        if (Files.exists(moduleRelative)) {
            return Files.readString(moduleRelative);
        }
        return Files.readString(Path.of("forge122/src/main/java", relative));
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }
}
