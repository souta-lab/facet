package org.soutalab.facet.forge.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The font section of {@link FacetConfig} (issue #1179): defaults are the engine's
 * automatic behaviour, a saved choice round-trips through the JSON file, and a
 * partial or null-valued section is repaired by sanitisation instead of reaching
 * a consumer as a null.
 */
class FacetConfigFontSettingsTest {

    @Test
    void defaultsAreTheAutomaticBehaviour() {
        FacetConfig config = new FacetConfig();
        assertEquals(FacetConfig.FontSupersample.AUTO, config.font.fontSupersample);
        assertEquals(FacetConfig.FontFilter.AUTO, config.font.fontFilter);
        // AUTO is the seat's no-request spelling: factor 0.
        assertEquals(0, FacetConfig.FontSupersample.AUTO.requestedFactor());
        assertEquals(1, FacetConfig.FontSupersample.X1.requestedFactor());
        assertEquals(2, FacetConfig.FontSupersample.X2.requestedFactor());
        assertEquals(4, FacetConfig.FontSupersample.X4.requestedFactor());
    }

    @Test
    void fontChoicesRoundTripThroughTheSavedFile(@TempDir Path tempDir) throws Exception {
        Path path = tempDir.resolve(FacetConfig.DEFAULT_FILE_NAME);
        FacetConfig config = FacetConfig.load(path);
        config.font.fontSupersample = FacetConfig.FontSupersample.X4;
        config.font.fontFilter = FacetConfig.FontFilter.SMOOTH;
        config.save();

        String rawJson = Files.readString(path, StandardCharsets.UTF_8);
        assertTrue(rawJson.contains("\"font\""), "the font section is written out");
        assertTrue(rawJson.contains("\"font_supersample\": \"X4\""),
                "the supersample choice is written under its snake_case field name");
        assertTrue(rawJson.contains("\"font_filter\": \"SMOOTH\""),
                "the filter choice is written under its snake_case field name");

        FacetConfig reloaded = FacetConfig.load(path);
        assertEquals(FacetConfig.FontSupersample.X4, reloaded.font.fontSupersample);
        assertEquals(FacetConfig.FontFilter.SMOOTH, reloaded.font.fontFilter);
    }

    @Test
    void nullFontValuesAreSanitizedToAuto(@TempDir Path tempDir) throws Exception {
        Path path = tempDir.resolve(FacetConfig.DEFAULT_FILE_NAME);
        Files.writeString(path,
                "{\"font\": {\"font_supersample\": null, \"font_filter\": null}}",
                StandardCharsets.UTF_8);

        FacetConfig config = FacetConfig.load(path);
        assertEquals(FacetConfig.FontSupersample.AUTO, config.font.fontSupersample,
                "a null supersample token sanitizes back to AUTO");
        assertEquals(FacetConfig.FontFilter.AUTO, config.font.fontFilter,
                "a null filter token sanitizes back to AUTO");
    }
}
