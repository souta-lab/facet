package org.soutalab.facet.forge.terrain;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contracts for the bug-hunt round 7 fixes. BH7-2 is pinned by behaviour (a failed
 * build's buffers must come back to the pool - observable as instance identity on the
 * next build). BH7-1 and BH7-3 live inside world-bound driver methods, so - like the
 * other forge wiring pins - they are pinned by source shape: the fill call sits inside
 * a {@code catch (Throwable)} whose failure path re-dirties the section and skips the
 * rest of the issue, {@code fillFailures} rides the census line, and the diff's vanish
 * branch fans out to the 26 neighbours while the appear branch deliberately does not.
 */
class BugHunt7FixContractTest {

    private static final String DRIVER =
            "forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java";
    private static final String SCHEDULER =
            "forge122/src/main/java/org/soutalab/facet/forge/terrain/TerrainBuildScheduler.java";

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
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }

    // ---------------------------------------------------------------------------------------------
    // BH7-2: an exception-completed build returns its MeshBuffers to the pool
    // ---------------------------------------------------------------------------------------------

    @Test
    void failedBuildReturnsItsBuffersToThePool() throws Exception {
        WorldSectionSnapshot snap = new WorldSectionSnapshot();
        snap.fill(0, 0, 0);
        try (TerrainBuildScheduler scheduler = new TerrainBuildScheduler(2)) {
            MeshBuffers first = scheduler.build(snap, new SectionMesherTest.Stub(),
                    MesherOptions.PACK_OFF).get(30, TimeUnit.SECONDS);
            scheduler.releaseBuffers(first);
            // A null snapshot throws after the checkout (the render-light rule
            // dereferences it), so the future completes exceptionally - the exact
            // shape whose buffers used to leak out of the pool.
            CompletableFuture<MeshBuffers> failed = scheduler.build(null,
                    new SectionMesherTest.Stub(), MesherOptions.PACK_OFF);
            assertThrows(ExecutionException.class, () -> failed.get(30, TimeUnit.SECONDS),
                    "the throwing build completes exceptionally");
            MeshBuffers again = scheduler.build(snap, new SectionMesherTest.Stub(),
                    MesherOptions.PACK_OFF).get(30, TimeUnit.SECONDS);
            assertSame(first, again,
                    "the failed build's buffers came back: the next build reuses the instance");
            scheduler.releaseBuffers(again);
        }
    }

    @Test
    void buildReturnsBuffersFromAnExceptionGuard() throws IOException {
        String scheduler = read(SCHEDULER);
        int build = scheduler.indexOf("public CompletableFuture<MeshBuffers> build(");
        int guard = scheduler.indexOf("catch (RuntimeException | Error failure)", build);
        int release = scheduler.indexOf("releaseBuffers(out);", guard);
        assertTrue(build >= 0 && guard > build && release > guard,
                "build's supplier guards the checkout and returns the buffers on failure");
    }

    // ---------------------------------------------------------------------------------------------
    // BH7-1: a throwing fill is isolated per section and the section is re-dirtied
    // ---------------------------------------------------------------------------------------------

    @Test
    void fillFailureIsCaughtPerSectionAndRequeues() throws IOException {
        String driver = read(DRIVER);
        int fill = driver.indexOf(
                "ForgeSectionScanner.fill(snapshot, world, faceData, fluids, sx, sy, sz);");
        int caught = driver.indexOf("catch (Throwable", fill);
        assertTrue(fill >= 0 && caught > fill,
                "the fill call sits inside a catch (Throwable), not just the timings try/finally");
        String failurePath = driver.substring(caught, Math.min(driver.length(), caught + 1400));
        assertTrue(failurePath.contains("fillFailures++;"),
                "the failure path counts the fill failure");
        assertTrue(failurePath.contains("buildFailureSurface.note(sx, sy, sz,"),
                "the failure path surfaces what threw");
        assertTrue(failurePath.contains("markDirty(k);"),
                "the failure path re-dirties the section (the upload-refusal recovery)");
        assertTrue(failurePath.contains("if (!filled) {") && failurePath.contains("continue;"),
                "the failure path skips the rest of the issue for this section");
    }

    @Test
    void fillFailuresRideTheCensusLine() throws IOException {
        String driver = read(DRIVER);
        int census = driver.indexOf("String censusLine()");
        String body = driver.substring(census, Math.min(driver.length(), census + 1600));
        assertTrue(body.contains("\" fillFailures=\" + fillFailures"),
                "the census line reads the fill-failure count");
    }

    // ---------------------------------------------------------------------------------------------
    // BH7-3: a vanished section re-queues its still-loaded neighbours; appearances do not
    // (the fan-out was narrowed by warmrise W1-2: still-loaded column only, six face
    // neighbours only - the 26-neighbour cube was a quarter of all dirty supply in
    // sustained flight, and the diagonal neighbours share no face with the vanished
    // section, so the occlusion culling never reads them against it)
    // ---------------------------------------------------------------------------------------------

    @Test
    void vanishRequeuesLoadedNeighbours() throws IOException {
        String driver = read(DRIVER);
        int vanish = driver.indexOf("// Sections that vanished");
        int purge = driver.indexOf("int purgedGhosts = purgeVanishedGhosts();", vanish);
        String branch = driver.substring(vanish, purge);
        assertTrue(branch.contains("loadedChunkColumns.contains("),
                "the fan-out only fires when the vanished section's column stayed loaded");
        assertTrue(branch.contains("requeueFaceNeighbours(x, y, z)"),
                "the vanish branch re-queues through the face-neighbour helper");
        int helper = driver.indexOf("int requeueFaceNeighbours(int x, int y, int z)");
        String body = driver.substring(helper, Math.min(driver.length(), helper + 900));
        assertTrue(body.contains("FACE_NEIGHBOUR_OFFSETS"),
                "the helper scans the six face neighbours, not the 26-neighbour cube");
        assertTrue(body.contains("present.contains(nk)"),
                "only still-loaded neighbours are re-queued");
        assertTrue(body.contains("resident.contains(nk) || pending.containsKey(nk)"),
                "resident and in-flight neighbours are both re-queued");
        assertTrue(body.contains("markDirty(nk)"),
                "the re-queue goes through markDirty");
    }

    @Test
    void appearBranchHasNoNeighbourFanOut() throws IOException {
        String driver = read(DRIVER);
        // The appearance seat moved into the chunk pass (single-pass diff):
        // a newly present section queues itself there, still with no fan-out.
        int appear = driver.indexOf("if (present.add(k)) {");
        int passEnd = driver.indexOf("FacetBackend backend = FacetBackends.current();", appear);
        String branch = driver.substring(appear, passEnd);
        assertFalse(branch.contains("markDirty(nk)"),
                "appearances deliberately get no neighbour fan-out (the asymmetry is the scope)");
        assertFalse(branch.contains("for (int dx"),
                "appearances deliberately get no neighbour scan");
    }
}
