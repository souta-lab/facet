package org.soutalab.facet.forge.ui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The world-pass-end failure count's wiring contract (Wave 4 smoke pack
 * section 4): the forge seat notes each swallowed failure into the core
 * registry {@code WorldPassEndFailures} - the one count the Vulkan backend's
 * verify summary can read - and the readable getter delegates to the same
 * registry, so the logged running count, this getter and the verify line can
 * never diverge. The seat keeps no counter of its own.
 * <p>
 * Structural pin per AGENTS.md: the no-own-counter shape stays source-form;
 * the seat/getter/registry agreement executes below.
 */
class ShaderPackAccessWorldPassEndTest {

    private static Path repoRoot() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (int i = 0; i < 8 && dir != null; i++) {
            if (Files.isDirectory(dir.resolve("forge122")) && Files.isDirectory(dir.resolve("facet-vulkan"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        return fail("could not locate the repository root from " + System.getProperty("user.dir"));
    }

    private static String accessSource() throws IOException {
        return Files.readString(repoRoot().resolve(
                "forge122/src/main/java/org/soutalab/facet/forge/ui/ShaderPackAccess.java"));
    }

    @Test
    void notingAdvancesGetterAndRegistryTogether() {
        long before = ShaderPackAccess.worldPassEndFailures();
        assertEquals(before, org.soutalab.facet.core.shader.WorldPassEndFailures.count(),
                "getter and registry agree before noting");
        ShaderPackAccess.noteWorldPassEndFailure(new RuntimeException("probe"));
        assertEquals(before + 1, ShaderPackAccess.worldPassEndFailures(),
                "one noted failure advances the getter by one");
        assertEquals(before + 1, org.soutalab.facet.core.shader.WorldPassEndFailures.count(),
                "the same note is the registry's count");
        ShaderPackAccess.noteWorldPassEndFailure(new IllegalStateException("probe"));
        assertEquals(before + 2, ShaderPackAccess.worldPassEndFailures(),
                "each swallowed failure counts exactly once");
    }

    @Test
    void failureSeatNotesIntoTheCoreRegistry() throws IOException {
        String access = accessSource();
        int seat = access.indexOf("public static void noteWorldPassEndFailure");
        int getter = access.indexOf("public static long worldPassEndFailures()");
        assertTrue(seat >= 0 && getter > seat, "failure seat not found");
        assertTrue(access.substring(seat, getter).contains("WorldPassEndFailures.note()"),
                "the seat notes the failure into the core registry");
        assertFalse(access.contains("worldPassEndFailures.incrementAndGet()"),
                "the seat keeps no counter of its own");
    }

    @Test
    void getterReadsTheSameRegistry() throws IOException {
        String access = accessSource();
        int getter = access.indexOf("public static long worldPassEndFailures()");
        assertTrue(getter >= 0, "getter not found");
        assertTrue(access.substring(getter, getter + 200).contains("WorldPassEndFailures.count()"),
                "the getter delegates to the registry the seat notes into");
    }
}
