package org.soutalab.facet.forge.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The elements section promises that an edit to the file takes effect without a restart, and that the
 * next settings-screen save does not write the old values back over it.
 */
class FacetConfigElementsRereadContractTest {

    private static void editFile(Path file, String from, String to) throws IOException {
        String text = Files.readString(file);
        assertTrue(text.contains(from), from + " in " + text);
        Files.writeString(file, text.replace(from, to));
        // A same-millisecond, same-size rewrite must still count as a change on a coarse clock.
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 5_000L));
    }

    @Test
    void anExternalEditToTheElementsSectionIsPickedUpOnce(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("facet-options.json");
        FacetConfig config = FacetConfig.load(file);
        assertTrue(config.elements.drawParticles);
        assertFalse(config.refreshElementsFromDisk(), "an untouched file is not re-read");

        editFile(file, "\"draw_particles\": true", "\"draw_particles\": false");
        assertTrue(config.refreshElementsFromDisk());
        assertFalse(config.elements.drawParticles, "the edit took effect without a restart");
        assertFalse(config.refreshElementsFromDisk(), "the same edit is read once");
    }

    @Test
    void aLaterSaveKeepsTheExternalEditAndOurOwnSaveIsNotReread(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("facet-options.json");
        FacetConfig config = FacetConfig.load(file);
        editFile(file, "\"draw_particles\": true", "\"draw_particles\": false");
        assertTrue(config.refreshElementsFromDisk());

        config.elements.drawEntities = false;   // a pending change made in memory
        config.save();
        String saved = Files.readString(file);
        assertTrue(saved.contains("\"draw_particles\": false"), "the save does not clobber the external edit");
        assertTrue(saved.contains("\"draw_entities\": false"), "and keeps the in-memory change");
        assertFalse(config.refreshElementsFromDisk(), "our own write is not an external edit");
    }

    @Test
    void deletingTheElementsSectionResetsItToDefaultsAndSaveDoesNotResurrectIt(@TempDir Path dir)
            throws IOException {
        Path file = dir.resolve("facet-options.json");
        FacetConfig config = FacetConfig.load(file);
        config.elements.drawParticles = false;
        config.elements.particleSpawnRate = 0.25;
        config.save();

        Files.writeString(file, "{ \"quality\": {} }");
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 5_000L));
        assertTrue(config.refreshElementsFromDisk(), "a deleted section is still an edit");
        assertTrue(config.elements.drawParticles, "the section reverts to defaults live");
        assertTrue(config.elements.particleSpawnRate == 1.0, "rates revert too");

        config.save();
        String saved = Files.readString(file);
        assertTrue(saved.contains("\"draw_particles\": true"),
                "the next save writes the defaults, not the deleted values back");
    }

    @Test
    void aNullElementsSectionResetsItToDefaults(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("facet-options.json");
        FacetConfig config = FacetConfig.load(file);
        config.elements.drawEntities = false;
        config.save();

        Files.writeString(file, "{ \"elements\": null }");
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 5_000L));
        assertTrue(config.refreshElementsFromDisk());
        assertTrue(config.elements.drawEntities, "null defaults the section, as at load time");
    }

    @Test
    void anUnreadableFileLeavesTheCurrentValues(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("facet-options.json");
        FacetConfig config = FacetConfig.load(file);
        config.elements.drawBlockEntities = false;
        Files.writeString(file, "{ not json");
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 5_000L));
        assertFalse(config.refreshElementsFromDisk());
        assertFalse(config.elements.drawBlockEntities, "a broken file never replaces the live values");
    }
}
