package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.vulkan.pack.ShaderPackRuntime;

/**
 * A pack's {@code lang/*.lang} files were loaded into a {@link LanguageMap} that nothing read,
 * so the options screen showed raw option, screen and profile names. {@code translate} is the
 * seat the screen now asks: the requested language (case-normalised), then {@code en_us}, then
 * empty so the caller keeps its raw label.
 */
class LanguageMapTranslateContractTest {

    private static LanguageMap map(Path dir) throws IOException {
        Path lang = Files.createDirectory(dir.resolve("lang"));
        Files.writeString(lang.resolve("en_US.lang"),
                "option.SHADOWS=Shadows\nscreen.LIGHTING=Lighting Settings\nprofile.HIGH=High Quality\n"
                        + "option.ONLY_ENGLISH=Only in English\n", StandardCharsets.UTF_8);
        Files.writeString(lang.resolve("de_de.lang"),
                "option.SHADOWS=Schatten\nscreen.LIGHTING=Beleuchtung\nprofile.HIGH=Hohe Qualit\u00e4t\n",
                StandardCharsets.UTF_8);
        return new LanguageMap(lang);
    }

    @Test
    void translatesInTheRequestedLanguageWithCaseNormalisation(@TempDir Path dir) throws IOException {
        LanguageMap map = map(dir);
        for (String language : new String[] {"de_de", "de_DE", "DE_de", "de-de", " de_de "}) {
            assertEquals(Optional.of("Schatten"), map.translate(language, "option.SHADOWS"), language);
        }
        assertEquals(Optional.of("Hohe Qualit\u00e4t"), map.translate("de_DE", "profile.HIGH"));
        assertEquals(Optional.of("Beleuchtung"), map.translate("de_DE", "screen.LIGHTING"));
    }

    @Test
    void fallsBackToEnglishAndThenToEmpty(@TempDir Path dir) throws IOException {
        LanguageMap map = map(dir);
        // the German file lacks this key, an unknown language has no file at all, null has none
        assertEquals(Optional.of("Only in English"), map.translate("de_DE", "option.ONLY_ENGLISH"));
        assertEquals(Optional.of("Shadows"), map.translate("fr_FR", "option.SHADOWS"));
        assertEquals(Optional.of("Shadows"), map.translate(null, "option.SHADOWS"));
        assertEquals(Optional.of("Shadows"), map.translate("en_us", "option.SHADOWS"));
        // a key in no file, and a null key, are empty
        assertEquals(Optional.empty(), map.translate("de_DE", "option.MISSING"));
        assertEquals(Optional.empty(), map.translate("de_DE", null));
    }

    @Test
    void aPackWithoutLangFilesTranslatesNothing(@TempDir Path dir) throws IOException {
        LanguageMap none = new LanguageMap(dir.resolve("no-lang-dir"));
        assertEquals(Optional.empty(), none.translate("en_us", "option.SHADOWS"));
    }

    @Test
    void theRuntimeKeepsItsRawLabelWhenNoPackIsActive(@TempDir Path dir) {
        ShaderPackRuntime runtime = new ShaderPackRuntime(dir);
        assertTrue(!runtime.packActive());
        assertEquals("SHADOWS", runtime.translate("en_us", "option.SHADOWS", "SHADOWS"));
    }

    @Test
    void hyphenatedLangFilesAreReachable(@TempDir Path dir) throws IOException {
        Path lang = Files.createDirectory(dir.resolve("lang"));
        Files.writeString(lang.resolve("en-us.lang"), "option.SHADOWS=Shadows\n", StandardCharsets.UTF_8);
        Files.writeString(lang.resolve("de-de.lang"), "option.SHADOWS=Schatten\n", StandardCharsets.UTF_8);
        LanguageMap map = new LanguageMap(lang);
        // the file side is normalised like the request side, fallback included
        assertEquals(Optional.of("Schatten"), map.translate("de_DE", "option.SHADOWS"));
        assertEquals(Optional.of("Schatten"), map.translate("de-de", "option.SHADOWS"));
        assertEquals(Optional.of("Shadows"), map.translate("fr_FR", "option.SHADOWS"));
        assertEquals(Optional.of("Shadows"), map.translate(null, "option.SHADOWS"));
        assertEquals(java.util.Set.of("en_us", "de_de"), map.getLanguages());
        // getTranslations normalises the same way
        assertEquals("Schatten", map.getTranslations("DE-de").get("option.SHADOWS"));
        assertNull(map.getTranslations(null));
        assertNull(map.getTranslations("fr_FR"));
    }

    @Test
    void canonicalUnderscoreFileWinsAHyphenCollision(@TempDir Path dir) throws IOException {
        Path lang = Files.createDirectory(dir.resolve("lang"));
        Files.writeString(lang.resolve("en-us.lang"), "option.SHADOWS=Hyphen\n", StandardCharsets.UTF_8);
        Files.writeString(lang.resolve("en_US.lang"), "option.SHADOWS=Underscore\n", StandardCharsets.UTF_8);
        LanguageMap map = new LanguageMap(lang);
        assertEquals(Optional.of("Underscore"), map.translate("en_us", "option.SHADOWS"));
    }
}
