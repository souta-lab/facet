package org.soutalab.facet.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

/**
 * The failure edge of the dimension wiring (R-203), pinned at the source
 * seams: the happy path - the world pass head supplies the world's dimension
 * and a recompile re-supplies the terrain seats - is covered behaviourally by
 * the runtime's PackDimensionLoaderContractTest, but the head itself needs a
 * Minecraft instance and cannot run offline. What the offline suite pins is
 * that when a dimension recompile FAILS (the runtime then holds no pack, the
 * state PackDimensionLoaderContractTest's broken-folder case proves), the
 * head performs the same failure bookkeeping as a failed activation through
 * syncSelection: the terrain build contract falls back to the no-pack form
 * (BH13-1's seat contract - the dimension path was the one deactivation path
 * that did not come through the clear) and the failed-selection fingerprint
 * is recorded so the T1-5g fix-and-retry can release the failure when the
 * pack's files change on disk. The head itself is game-bound, so that seat
 * stays a structural pin (code shape is the contract, per AGENTS.md); the
 * seats it drives - the terrain pack seats and the failed-selection
 * fingerprint - are executed directly below. The second pin covers the Q-3 remainder at
 * the same seat: the smoothing half-life reader's failure fallback must be
 * logged with the dimension named, like its sibling readers, never swallowed.
 */
class PackDimensionSwitchPinTest {

    private static final String ACCESS =
            "forge122/src/main/java/org/soutalab/facet/forge/ui/ShaderPackAccess.java";

    private static String source(String repoRelative) throws Exception {
        return Files.readString(findRepoFile(repoRelative, "../" + repoRelative))
                .replace("\r\n", "\n");
    }

    /** The body of one method: from its declaration marker to the next marker. */
    private static String bodyBetween(String text, String startMarker, String endMarker) {
        int start = text.indexOf(startMarker);
        assertTrue(start >= 0, "marker not found: " + startMarker);
        int end = text.indexOf(endMarker, start + startMarker.length());
        assertTrue(end > start, "end marker not found after: " + startMarker);
        return text.substring(start, end);
    }

    @Test
    void aFailedDimensionRecompileClearsTheTerrainSeatsAndRecordsTheFingerprint()
            throws Exception {
        String access = source(ACCESS);
        String head = bodyBetween(access,
                "public static void onWorldPassBegin", "public static void onCameraSetupComplete");
        int note = head.indexOf("noteDimension(");
        assertTrue(note >= 0, "the world pass head no longer supplies the dimension");
        assertTrue(head.indexOf("clearTerrainPackSeats()", note) > note,
                "a failed dimension recompile leaves the terrain seats holding the "
                        + "dead pack's build contract: the not-active return after the "
                        + "dimension supply does not clear them (R-203 / BH13-1)");
        assertTrue(head.substring(note).contains("failedSelectionFingerprint"),
                "a failed dimension recompile does not record the failed-selection "
                        + "fingerprint, so the T1-5g fix-and-retry can never release "
                        + "it (R-203)");
    }

    @Test
    void theSmoothingHalfLifeReadFailureIsLoggedNotSwallowed() throws Exception {
        String access = source(ACCESS);
        String body = bodyBetween(access,
                "private static float[] packSmoothingHalfLives", "public static void onWorldPassEnd");
        assertTrue(body.contains("LOGGER.warn"),
                "the half-life reader swallows its read failure again: Q-3 requires "
                        + "the logged fallback its sibling readers carry");
        assertTrue(body.contains("dimensionName()"),
                "the half-life reader's fallback warning does not name the dimension (Q-3)");
    }


    @Test
    void clearingTheTerrainPackSeatsReturnsThemToTheNoPackForm() {
        var settings = new org.soutalab.facet.shader.block_rendering.BlockRenderingSettings(
                java.util.Map.of(), new it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<>(),
                java.util.Map.of(), new it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<>(),
                new it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<>(),
                1.0f, false, false, false);
        var requirements = new org.soutalab.facet.core.shader.TerrainVertexRequirements(
                true, true, false, false, false);
        try {
            org.soutalab.facet.forge.terrain.FacetTerrainDriver.setPackBlockSettings(settings);
            org.soutalab.facet.forge.terrain.FacetTerrainDriver
                    .setPackVertexRequirements(requirements);
            assertSame(settings,
                    org.soutalab.facet.forge.terrain.FacetTerrainDriver.packBlockSettings(),
                    "the pushed block settings are the seat's live value");
            // The exact clear the failed-dimension head performs.
            org.soutalab.facet.forge.terrain.FacetTerrainDriver.setPackBlockSettings(null);
            org.soutalab.facet.forge.terrain.FacetTerrainDriver.setPackVertexRequirements(null);
            assertNull(org.soutalab.facet.forge.terrain.FacetTerrainDriver.packBlockSettings(),
                    "after the clear the mc_Entity column is back to raw ids (no-pack form)");
        } finally {
            org.soutalab.facet.forge.terrain.FacetTerrainDriver.setPackBlockSettings(null);
            org.soutalab.facet.forge.terrain.FacetTerrainDriver.setPackVertexRequirements(null);
        }
    }

    @Test
    void theFailedSelectionFingerprintMovesWhenANestedPackFileChanges() throws Exception {
        Path root = Files.createTempDirectory("facet-dimension-fingerprint");
        Path shaders = root.resolve("pack").resolve("shaders").resolve("world0");
        Files.createDirectories(shaders);
        Path program = shaders.resolve("composite.fsh");
        Files.writeString(program, "void main() {}");
        java.lang.reflect.Method fingerprint = org.soutalab.facet.forge.ui.ShaderPackAccess.class
                .getDeclaredMethod("packFingerprint", Path.class, String.class);
        fingerprint.setAccessible(true);
        String before = (String) fingerprint.invoke(null, root, "pack");
        assertNotNull(before, "a readable pack fingerprints");
        assertEquals(before, fingerprint.invoke(null, root, "pack"),
                "an unchanged pack keeps its fingerprint, so no retry fires");
        Files.writeString(program, "void main() { /* fixed */ }");
        assertNotEquals(before, fingerprint.invoke(null, root, "pack"),
                "editing a dimension program moves the fingerprint (BH13-2), "
                        + "releasing the T1-5g fix-and-retry");
        assertNull(fingerprint.invoke(null, root, "missing-pack"),
                "an unreadable pack never triggers a retry");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative, String moduleRelative) {
        for (String candidate : new String[] {repoRelative, moduleRelative, "../" + repoRelative}) {
            Path path = Paths.get(candidate);
            if (Files.exists(path)) {
                return path;
            }
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }
}
