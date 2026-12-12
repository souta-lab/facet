package org.soutalab.facet.forge.terrain;

import net.minecraft.tileentity.TileEntity;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The R-122 remainder: when the per-tick block-entity index does not describe the
 * loaded population, {@code FacetTerrainDriver.renderBlockEntities} falls back to a
 * full walk of the world's loaded tile entities. The walk calls arbitrary mod
 * renderers, which may load or unload tile entities while it runs - iterating the
 * live list directly throws ConcurrentModificationException in that case (the
 * single observed crash that opened the row). Bundle M moved the main path to
 * snapshot iteration; this contract pins the fallback to the same discipline:
 * the walk visits the population as of walk start, in list order, and a mutation
 * of the live list mid-walk neither throws nor changes the visited set.
 *
 * <p>Conversion (#451): the snapshot walk itself is executed directly below.
 * Structural pin (AGENTS.md): only the fallback branch's routing inside
 * {@code renderBlockEntities} stays source-pinned - that seat needs a live
 * world, camera and tile-entity renderer dispatcher, and the shape of the
 * call (snapshot helper, never a direct live-list loop) is itself the
 * contract. It is labelled as such at the test.
 */
class TileEntityFallbackWalkContractTest {

    @Test
    void walkVisitsTheWalkStartPopulationWhileTheLiveListMutates() {
        List<TileEntity> live = population(4);
        List<TileEntity> walkStart = List.copyOf(live);
        TileEntity addedMidWalk = tileEntity();
        List<TileEntity> visited = new ArrayList<>();
        assertDoesNotThrow(() -> FacetTerrainDriver.walkLoadedTileEntities(live, te -> {
            visited.add(te);
            if (visited.size() == 2) {
                // A renderer that unloads one tile entity and loads another,
                // mid-walk: the mutation the live list must survive.
                live.remove(walkStart.get(2));
                live.add(addedMidWalk);
            }
        }));
        assertEquals(walkStart, visited,
                "the visited set is the walk-start population, in order - "
                        + "the removed entity still renders this frame, the added one waits for the next");
        assertEquals(List.of(walkStart.get(0), walkStart.get(1), walkStart.get(3), addedMidWalk),
                live, "the mutation really happened during the walk");
    }

    @Test
    void directLiveIterationThrowsUnderTheSameMutation() {
        // The pre-fix shape, pinned so the snapshot's survival above is the fix
        // and not luck: the same mutation pattern is fatal to a live walk.
        List<TileEntity> live = population(4);
        List<TileEntity> walkStart = List.copyOf(live);
        assertThrows(ConcurrentModificationException.class, () -> {
            for (TileEntity te : live) {
                if (te == walkStart.get(1)) {
                    live.remove(walkStart.get(2));
                }
            }
        });
    }

    @Test
    void walkWithoutMutationVisitsEveryElementInListOrder() {
        List<TileEntity> live = population(5);
        List<TileEntity> visited = new ArrayList<>();
        FacetTerrainDriver.walkLoadedTileEntities(live, visited::add);
        assertEquals(live, visited, "no mutation: the walk is exactly the live list, in order");
    }

    @Test
    void walkSurvivesClearingTheLiveListAndVisitsEmptyAndSingletonPopulations() {
        // Clearing is the extreme unload: every entity goes mid-walk, yet the
        // walk-start population is still visited whole.
        List<TileEntity> live = population(3);
        List<TileEntity> walkStart = List.copyOf(live);
        List<TileEntity> visited = new ArrayList<>();
        assertDoesNotThrow(() -> FacetTerrainDriver.walkLoadedTileEntities(live, te -> {
            visited.add(te);
            live.clear();
        }));
        assertEquals(walkStart, visited, "clearing the live list does not truncate the walk");
        assertEquals(List.of(), live, "the clear really happened during the walk");

        List<TileEntity> emptyVisited = new ArrayList<>();
        FacetTerrainDriver.walkLoadedTileEntities(new ArrayList<>(), emptyVisited::add);
        assertEquals(List.of(), emptyVisited, "an empty population visits nothing");

        TileEntity only = tileEntity();
        List<TileEntity> singleton = new ArrayList<>(List.of(only));
        List<TileEntity> singletonVisited = new ArrayList<>();
        FacetTerrainDriver.walkLoadedTileEntities(singleton, te -> {
            singletonVisited.add(te);
            singleton.add(tileEntity());
        });
        assertEquals(List.of(only), singletonVisited,
                "an entity loaded during a singleton walk waits for the next frame");
    }

    @Test
    void throwingActionPropagatesAndStopsTheWalkAtTheThrower() {
        // The snapshot guards against mutation, not against a renderer that
        // throws: the failure surfaces to the caller and later entities are
        // not visited behind its back.
        List<TileEntity> live = population(4);
        List<TileEntity> visited = new ArrayList<>();
        IllegalStateException boom = new IllegalStateException("renderer blew up");
        IllegalStateException thrown = assertThrows(IllegalStateException.class, () ->
                FacetTerrainDriver.walkLoadedTileEntities(live, te -> {
                    visited.add(te);
                    if (visited.size() == 2) {
                        throw boom;
                    }
                }));
        assertEquals(boom, thrown, "the action's own exception propagates unwrapped");
        assertEquals(live.subList(0, 2), visited,
                "the walk stops at the thrower; the tail is not visited");
    }

    // Structural pin (AGENTS.md): renderBlockEntities is game-bound (live
    // world, camera, renderer dispatcher), so its fallback routing - snapshot
    // helper, no direct live-list iteration - is pinned on the source shape,
    // which is itself the contract. The helper it routes to is executed above.
    @Test
    void fallbackBranchRoutesThroughTheSnapshotWalk() throws Exception {
        String source = readMainSource(
                "org/soutalab/facet/forge/terrain/FacetTerrainDriver.java");
        assertEquals(1, countOccurrences(source,
                        "walkLoadedTileEntities(world.loadedTileEntityList"),
                "renderBlockEntities' fallback branch walks through the snapshot helper");
        assertEquals(0, countOccurrences(source,
                        "for (TileEntity te : world.loadedTileEntityList)"),
                "no direct live-list iteration remains in the driver");
    }

    private static List<TileEntity> population(int size) {
        List<TileEntity> list = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            list.add(tileEntity());
        }
        return list;
    }

    private static TileEntity tileEntity() {
        return new TileEntity() {
        };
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
