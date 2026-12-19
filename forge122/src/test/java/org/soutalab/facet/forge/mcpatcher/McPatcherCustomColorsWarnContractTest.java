package org.soutalab.facet.forge.mcpatcher;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.mcpatcher.CustomColors;
import org.soutalab.facet.core.mcpatcher.McPatcherProperties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the once-per-reload Custom Colors unsupported-key
 * warning (issue #2429, follow-up to #2151/PR #2152).
 *
 * <p>{@link McPatcherRuntime#ignoredCustomColorKeys} is the production
 * helper {@code install} warns through; it is executed here against real
 * parses. The {@code install} seat itself is game-bound (an atlas-reload
 * install), so its warn emission stays pinned at the source seam:
 * structural-pin label per AGENTS.md — the code's shape (one warn inside
 * {@code install} ahead of the palette-decode early return) is the
 * contract.</p>
 */
class McPatcherCustomColorsWarnContractTest {

    @Test
    void specGrammarKeysAreReturnedForTheWarnSummary() {
        CustomColors colors = CustomColors.parse(McPatcherProperties.parse(
                "particle.water=112233\nlilypad=445566\npotion.water=778899\n"
                        + "fog.nether=AABBCC\nsky.end=DDEEFF\npalette.format=grid\n"
                        + "colormap/grass.png=whatever\n"));
        assertEquals(List.of("particle.water", "lilypad", "potion.water",
                "fog.nether", "sky.end", "palette.format", "colormap/grass.png"),
                McPatcherRuntime.ignoredCustomColorKeys(colors));
        // The honoured-content gate must not silence the warn: this file is "empty".
        assertTrue(colors.isEmpty());
    }

    @Test
    void honouredGrammarYieldsNothingToWarnAbout() {
        CustomColors colors = CustomColors.parse(McPatcherProperties.parse(
                "grass=112233\ngrass.plains=445566\ngrass.palette=colormap/grass.png\n"
                        + "foliage=778899\nwater=AABBCC\n"));
        assertEquals(List.of(), McPatcherRuntime.ignoredCustomColorKeys(colors));
    }

    @Test
    void noColorPropertiesMeansNothingToWarnAbout() {
        assertEquals(List.of(), McPatcherRuntime.ignoredCustomColorKeys(null));
    }

    @Test
    void installWarnsOnUnsupportedKeysBeforeTheEarlyReturn() throws Exception {
        String source = readSource("org/soutalab/facet/forge/mcpatcher/McPatcherRuntime.java")
                .replace("\r\n", "\n");
        int install = source.indexOf("public static void install(McPatcherPackIndex index");
        int warn = source.indexOf("unsupported color.properties keys ignored:");
        int earlyReturn = source.indexOf("colors == null || source == null");
        assertTrue(install >= 0 && warn > install,
                "install must warn on the unsupported color.properties keys");
        assertTrue(warn < earlyReturn,
                "the warn must fire before the palette-decode early return so an "
                        + "isEmpty() colors file still surfaces its ignored keys");
    }

    private static String readSource(String relPath) throws Exception {
        Path[] candidates = {
                Paths.get("forge122/src/main/java").resolve(relPath),
                Paths.get("src/main/java").resolve(relPath),
                Paths.get("../forge122/src/main/java").resolve(relPath),
        };
        for (Path p : candidates) {
            if (Files.isRegularFile(p)) {
                return Files.readString(p);
            }
        }
        throw new IllegalStateException("source file not found: " + relPath);
    }
}
