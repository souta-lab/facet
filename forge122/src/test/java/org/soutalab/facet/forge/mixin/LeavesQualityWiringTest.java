package org.soutalab.facet.forge.mixin;

import org.soutalab.facet.forge.ui.FacetConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the leaves-quality wiring end to end.
 *
 * <p>The option spent its life bound in the video-settings GUI with no consumer anywhere:
 * vanilla drives {@code BlockLeaves.leavesFancy} from the raw graphics mode inside
 * {@code RenderGlobal.loadRenderers}, and nothing ever substituted the facet setting.
 * The wiring is: {@code SodiumGameOptions.QualitySettings.leavesQuality} (this test pins the
 * field and its default), the GUI binding in {@code SodiumGameOptionPages} (pinned by the
 * option name and lang keys in its constant pool), and {@code RenderGlobalMixin}'s RETURN
 * inject in loadRenderers rewriting the flag via {@code setGraphicsLevel} (pinned by the
 * handler name and the {@code setGraphicsLevel}/{@code leavesQuality} references in its
 * constant pool, read from the compiled class bytes the way Mixin reads them).
 *
 * <p>STRUCTURAL PIN (explicit, per AGENTS.md): the {@code RenderGlobalMixin} inject seat
 * and the video-settings GUI binding are game-bound (a live {@code RenderGlobal} /
 * {@code Minecraft} and the options screen), so those two seats stay pinned by class-file
 * constant-pool resolution below. Everything device-free - the option's resolution rule,
 * its default, its translation keys, and its save/load round trip through
 * {@link FacetConfig} - is executed directly.
 */
class LeavesQualityWiringTest {

    @Test
    void graphicsQualityResolvesAgainstVanillaMode() {
        assertTrue(FacetConfig.GraphicsQuality.DEFAULT.isFancy(true));
        assertFalse(FacetConfig.GraphicsQuality.DEFAULT.isFancy(false));
        assertFalse(FacetConfig.GraphicsQuality.FAST.isFancy(true));
        assertFalse(FacetConfig.GraphicsQuality.FAST.isFancy(false));
        assertTrue(FacetConfig.GraphicsQuality.FANCY.isFancy(true));
        assertTrue(FacetConfig.GraphicsQuality.FANCY.isFancy(false));
    }

    @Test
    void leavesQualityDefaultsToVanillaBehaviour() {
        assertEquals(FacetConfig.GraphicsQuality.DEFAULT,
                new FacetConfig().quality.leavesQuality);
    }

    @Test
    void renderGlobalMixinAppliesTheOptionAtRendererReload() throws Exception {
        Set<String> utf8 = constantPoolUtf8(readClassBytes(
                "/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.class"));
        assertTrue(utf8.contains("facet$applyLeavesQuality"),
                "RenderGlobalMixin must carry the leaves-quality inject");
        assertTrue(utf8.contains("func_72712_a"),
                "the inject must name the SRG alias of loadRenderers, not only the MCP name");
        assertTrue(utf8.contains("setGraphicsLevel"),
                "the inject must drive BlockLeaves.setGraphicsLevel, the flag the mesher reads");
        assertTrue(utf8.contains("leavesQuality"),
                "the inject must read the leavesQuality option");
        assertTrue(utf8.contains("LEAVES") && utf8.contains("LEAVES2"),
                "the inject must rewrite both vanilla leaf blocks, not only one");
        assertTrue(utf8.contains("fancyGraphics"),
                "the inject must resolve the option against the vanilla graphics mode");
        assertTrue(utf8.contains("loadRenderers"),
                "the inject must also name the MCP alias of loadRenderers");
    }

    @Test
    void optionPagesBindLeavesQuality() throws Exception {
        Set<String> utf8 = constantPoolUtf8(readClassBytes(
                "/org/soutalab/facet/forge/ui/FacetVideoSettingsPages.class"));
        assertTrue(utf8.contains("leavesQuality"),
                "FacetVideoSettingsPages must bind the leavesQuality field");
        assertTrue(utf8.contains("facet.options.leaves_quality.name"),
                "the binding must use the leaves quality lang keys");
    }

    @Test
    void graphicsQualityNamesAndTranslationKeysAreTheGuiVocabulary() {
        assertEquals(List.of("DEFAULT", "FANCY", "FAST"),
                java.util.Arrays.stream(FacetConfig.GraphicsQuality.values())
                        .map(Enum::name).toList(),
                "the cycle option in the GUI walks GraphicsQuality.values() in this order");
        assertEquals("facet.options.quality.default",
                FacetConfig.GraphicsQuality.DEFAULT.translationKey());
        assertEquals("options.clouds.fancy",
                FacetConfig.GraphicsQuality.FANCY.translationKey());
        assertEquals("options.clouds.fast",
                FacetConfig.GraphicsQuality.FAST.translationKey());
        for (FacetConfig.GraphicsQuality quality : FacetConfig.GraphicsQuality.values()) {
            assertEquals(quality, FacetConfig.GraphicsQuality.valueOf(quality.name()),
                    "the persisted name must round-trip through valueOf: " + quality);
        }
    }

    @Test
    void configInstancesDoNotShareTheQualitySection() {
        FacetConfig first = new FacetConfig();
        FacetConfig second = new FacetConfig();
        assertNotSame(first.quality, second.quality);
        first.quality.leavesQuality = FacetConfig.GraphicsQuality.FAST;
        assertEquals(FacetConfig.GraphicsQuality.DEFAULT, second.quality.leavesQuality,
                "mutating one config's leaves quality must not leak into another config");
        assertFalse(first.quality.leavesQuality.isFancy(true));
        assertTrue(second.quality.leavesQuality.isFancy(true));
    }

    @Test
    void leavesQualitySurvivesASaveLoadRoundTrip(@TempDir Path dir) {
        Path file = dir.resolve("facet-options.json");
        FacetConfig config = FacetConfig.load(file);
        assertEquals(FacetConfig.GraphicsQuality.DEFAULT, config.quality.leavesQuality,
                "a fresh config file starts at the vanilla-behaviour default");
        config.quality.leavesQuality = FacetConfig.GraphicsQuality.FANCY;
        config.save();
        FacetConfig reloaded = FacetConfig.load(file);
        assertEquals(FacetConfig.GraphicsQuality.FANCY, reloaded.quality.leavesQuality);
        assertTrue(reloaded.quality.leavesQuality.isFancy(false),
                "the reloaded FANCY setting pins fancy leaves even in fast vanilla mode");
    }

    @Test
    void aNullLeavesQualityHealsToTheDefaultOnLoad(@TempDir Path dir) {
        Path file = dir.resolve("facet-options.json");
        FacetConfig config = FacetConfig.load(file);
        config.quality.leavesQuality = null;
        config.save();
        FacetConfig reloaded = FacetConfig.load(file);
        assertEquals(FacetConfig.GraphicsQuality.DEFAULT, reloaded.quality.leavesQuality,
                "a missing/null leavesQuality in the file must heal to DEFAULT, "
                        + "never reach the RenderGlobal inject as null");
    }

    private static byte[] readClassBytes(String resource) throws IOException {
        try (InputStream in = LeavesQualityWiringTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, "compiled class not on the test classpath: " + resource);
            return in.readAllBytes();
        }
    }

    /** Every CONSTANT_Utf8 entry of the class file's constant pool. */
    private static Set<String> constantPoolUtf8(byte[] bytes) throws IOException {
        Set<String> out = new HashSet<>();
        DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(bytes));
        try {
            in.readInt(); // magic
            in.readUnsignedShort(); // minor
            in.readUnsignedShort(); // major
            int count = in.readUnsignedShort();
            for (int i = 1; i < count; i++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1 -> out.add(in.readUTF());
                    case 3, 4 -> in.skipBytes(4);
                    case 5, 6 -> {
                        in.skipBytes(8);
                        i++; // long/double take two slots
                    }
                    case 7, 8, 16, 19, 20 -> in.skipBytes(2);
                    case 9, 10, 11, 12, 17, 18 -> in.skipBytes(4);
                    case 15 -> in.skipBytes(3);
                    default -> throw new IOException("unknown constant pool tag " + tag);
                }
            }
        } catch (EOFException e) {
            throw new IOException("truncated class file", e);
        }
        return out;
    }
}
