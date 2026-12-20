package org.soutalab.facet.forge.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * One missing or {@code null} section of {@code facet-options.json} used to make
 * {@code isUsable} reject the whole file: it was quarantined and every other section reset
 * to defaults. Now only that section is defaulted and every other setting is kept; an empty
 * or {@code null} document still quarantines, and the elements re-read defaults a deleted or
 * {@code null} section the same way instead of keeping the old values live.
 */
class FacetConfigMissingSectionContractTest {

    private static final List<String> SECTIONS = List.of("quality", "performance", "lighting", "advanced",
            "shaders", "presentation", "terrain", "debug", "elements", "font");

    private static long quarantined(Path dir) throws Exception {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().contains(".broken.")).count();
        }
    }

    private static void assertAllSectionsPresent(FacetConfig c) {
        assertNotNull(c.quality);
        assertNotNull(c.performance);
        assertNotNull(c.lighting);
        assertNotNull(c.advanced);
        assertNotNull(c.shaders);
        assertNotNull(c.presentation);
        assertNotNull(c.terrain);
        assertNotNull(c.debug);
        assertNotNull(c.elements);
        assertNotNull(c.font);
        assertNotNull(c.zoom);
        assertNotNull(c.lod);
    }

    @Test
    void eachMissingOrNullSectionIsDefaultedAndTheOthersAreKept(@TempDir Path dir) throws Exception {
        for (String section : SECTIONS) {
            Path path = dir.resolve(section + ".json");
            FacetConfig seed = FacetConfig.load(dir.resolve("seed-" + section + ".json"));
            seed.quality.enableVignette = false;
            seed.performance.chunkBuilderThreads = 2;
            seed.save();
            String json = Files.readString(dir.resolve("seed-" + section + ".json"), StandardCharsets.UTF_8);
            // Drop this one section by nulling it in the JSON, like a hand-edited file.
            com.google.gson.JsonObject root = new com.google.gson.JsonParser().parse(json).getAsJsonObject();
            root.add(section, com.google.gson.JsonNull.INSTANCE);
            Files.writeString(path, root.toString(), StandardCharsets.UTF_8);

            FacetConfig loaded = FacetConfig.load(path);

            assertAllSectionsPresent(loaded);
            if (!section.equals("quality")) {
                assertFalse(loaded.quality.enableVignette, section + ": another section's setting is kept");
            }
            if (!section.equals("performance")) {
                assertEquals(2, loaded.performance.chunkBuilderThreads, section + ": another section is kept");
            }
        }
        assertEquals(0, quarantined(dir), "no file is quarantined for a missing section");
    }

    @Test
    void aSectionAbsentFromTheFileIsDefaultedToo(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("partial.json");
        Files.writeString(path, "{\"quality\": {\"enable_vignette\": false}}", StandardCharsets.UTF_8);

        FacetConfig loaded = FacetConfig.load(path);

        assertAllSectionsPresent(loaded);
        assertFalse(loaded.quality.enableVignette);
        assertEquals(0, quarantined(dir));
    }

    @Test
    void emptyAndNullDocumentsAreStillQuarantined(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("empty.json"), "", StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("null.json"), "null", StandardCharsets.UTF_8);
        assertAllSectionsPresent(FacetConfig.load(dir.resolve("empty.json")));
        assertAllSectionsPresent(FacetConfig.load(dir.resolve("null.json")));
        assertEquals(2, quarantined(dir));
    }

    @Test
    void theElementsRereadDefaultsANullSection(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("elements.json");
        FacetConfig live = FacetConfig.load(path);
        live.elements.drawParticles = false;
        live.save();
        Files.writeString(path, "{\"elements\": null, \"quality\": {\"enable_vignette\": false}}",
                StandardCharsets.UTF_8);

        // The file changed and its elements section is null: like at load time the section
        // defaults, so the deletion takes effect instead of the next save resurrecting it.
        assertTrue(live.refreshElementsFromDisk());
        assertTrue(live.elements.drawParticles);
    }
}
