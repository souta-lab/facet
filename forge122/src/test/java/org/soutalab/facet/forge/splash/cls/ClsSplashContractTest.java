package org.soutalab.facet.forge.splash.cls;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClsSplashContractTest {
    @TempDir Path game;

    @Test
    void evaluatesPackExpressionsAndShortCircuits() {
        var functions = Map.of("twice", new ClsExpression.Function(List.of("n"), ClsExpression.compile("n * 2")));
        ClsExpression expression = ClsExpression.compile(
                "status == 'Loading' & 10 > 0 ? 'step ' + twice(3) + '-' + (0xFF_00 | 1) : 1 / 0");
        assertEquals("step 6-65281", expression.evaluate(Map.of("status", "Loading"), functions, this::builtin));
        assertEquals(31L, evaluate("(1 + 3).max(30) + 1"));
        assertEquals(true, evaluate("true || 1 / 0"));
        assertThrows(IllegalArgumentException.class, () -> evaluate("1.0 / 0"));
    }

    @Test
    void enforcesDepthAndStepBudgetsIndependently() {
        assertEquals(32L, evaluate("1+".repeat(31) + "1"));
        assertThrows(IllegalArgumentException.class, () -> ClsExpression.compile("1+".repeat(32) + "1"));
        assertThrows(IllegalArgumentException.class, () -> ClsExpression.compile("(".repeat(33) + "1" + ")".repeat(33)));
        var functions = Map.of(
                "twice", new ClsExpression.Function(List.of("n"), ClsExpression.compile("n <= 0 ? 1 : twice(n-1) + twice(n-1)")));
        assertEquals(8L, ClsExpression.compile("twice(3)").evaluate(Map.of(), functions, this::builtin));
        var failure = assertThrows(IllegalArgumentException.class,
                () -> ClsExpression.compile("twice(15)").evaluate(Map.of(), functions, this::builtin));
        assertTrue(failure.getMessage().contains("step limit"));
    }

    @Test
    void parsesForgeConfigAndResolvesRandomChoice() throws IOException {
        write("config/customloadingscreen.cfg", """
                general {
                    I:fps_limit=12
                    B:use_custom=true
                    S:screen_config=builtin/random
                    S:random_configs <
                        sample/white
                    >
                }
                """);
        ClsSplash splash = load();
        assertNotNull(splash);
        assertEquals(1_000_000_000L / 12, splash.intervalNanos());
        assertEquals(0xffffffff, frame(splash).getRGB(0, 0));
    }

    @Test
    void rendersInlineAndExternalDefinitionsInOrderAndSkipsBadElements() throws IOException {
        root("""
                {"renders":[
                  {"image":{"parent":"builtin/image","image":"customloadingscreen:pixel.png",
                            "position":{"width":"screen_width","height":"screen_height"}}},
                  {"parent":"builtin/panorama"},
                  {"parent":"builtin/image","image":"missing.png"},
                  "sample/overlay",
                  {"parent":"builtin/image","image":"customloadingscreen:pixel.png","position":{"x":"1/0"}}
                ],"variables":{"left":"screen_width/2","paint":"power(0x80)"},
                  "functions":{"power(int a)":"a << 24"}}
                """);
        write("resources/customloadingscreen/image/sample/overlay.json", """
                {"parent":"builtin/image","image":"customloadingscreen:pixel.png",
                 "colour":"paint | 0x0000ff","position":{"x":"left","width":"left","height":"screen_height"},
                 "texture":{"x":0.5,"width":0.5}}
                """);
        Path asset = game.resolve("resources/customloadingscreen/pixel.png");
        BufferedImage source = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        source.setRGB(0, 0, 0xffff0000);
        source.setRGB(1, 0, 0xffffffff);
        ImageIO.write(source, "png", asset.toFile());
        BufferedImage frame = frame(load());
        assertEquals(0xffff0000, frame.getRGB(0, 0));
        assertEquals(0xff7f7fff, frame.getRGB(99, 0));
    }

    @Test
    void resolvesEarlyAssetsInPriorityOrder() throws IOException {
        write("options.txt", "resourcePacks:[\"low\",\"high.zip\"]\n");
        Path config = write("config/customloadingscreen/image/test.json", "config");
        Path resources = write("resources/customloadingscreen/image/test.json", "resources");
        Path low = write("resourcepacks/low/assets/customloadingscreen/image/test.json", "directory");
        Path high = game.resolve("resourcepacks/high.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(high))) {
            zip.putNextEntry(new ZipEntry("assets/customloadingscreen/image/test.json"));
            zip.write("zip".getBytes(StandardCharsets.UTF_8));
        }
        ClsAssets assets = new ClsAssets(game, (namespace, path) -> new ByteArrayInputStream("default".getBytes()));
        assertEquals("config", assets.text(ClsAssets.NAMESPACE, "image/test.json"));
        Files.delete(config);
        assertEquals("resources", assets.text(ClsAssets.NAMESPACE, "image/test.json"));
        Files.delete(resources);
        assertEquals("zip", assets.text(ClsAssets.NAMESPACE, "image/test.json"));
        Files.delete(high);
        assertEquals("directory", assets.text(ClsAssets.NAMESPACE, "image/test.json"));
        Files.delete(low);
        assertEquals("default", assets.text(ClsAssets.NAMESPACE, "image/test.json"));
        assertThrows(IOException.class, () -> assets.text(ClsAssets.NAMESPACE, "../test.json"));
    }

    @Test
    void fallsBackForAbsentDisabledBrokenAndEmptyRoots() throws IOException {
        assertNull(load());
        write("config/customloadingscreen.cfg", "B:use_custom=false");
        assertNull(load());
        root("{renders:[]}");
        assertNull(load());
        root("{\"renders\":[]}");
        assertNull(load());
        root("{\"renders\":[{\"parent\":\"builtin/panorama\"}]}");
        assertNull(load());
        root("{\"renders\":[{\"parent\":\"builtin/text\",\"text\":\"3 / 0\"}]}");
        ClsSplash splash = load();
        assertNull(frame(splash));
        assertFalse(splash.enabled());
    }

    @Test
    void disablesAfterThirdFrameException() throws IOException {
        root("{\"renders\":[{\"parent\":\"builtin/text\",\"text\":\"status\"}]}");
        ClsSplash splash = load();
        for (int i = 0; i < 3; i++) {
            assertTrue(splash.enabled());
            assertNull(splash.attempt(() -> { throw new IllegalStateException("fixture"); }));
        }
        assertFalse(splash.enabled());
        assertNull(splash.attempt(() -> fail("disabled draw must never execute")));
    }

    @Test
    void changeFactoryRetainsAtMost64Snapshots() throws IOException {
        root("""
                {"factories":[{"parent":"builtin/change","change":"status",
                "kept_variables":{"saved":"status"},
                "to_create":{"image":{"parent":"builtin/image","image":"customloadingscreen:pixel.png",
                "colour":"saved == 'old' ? 0xffff0000 : 0xff00ff00",
                "position":{"x":"factory_count-factory_index","width":1,"height":1}}}}]}
                """);
        BufferedImage white = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        white.setRGB(0, 0, 0xffffffff);
        ImageIO.write(white, "png", game.resolve("config/customloadingscreen/pixel.png").toFile());
        ClsSplash splash = load();
        BufferedImage frame = splash.render(100, 100, 1, false, progress("old"));
        assertEquals(0xffff0000, frame.getRGB(1, 0));
        for (int i = 0; i < 64; i++) frame = splash.render(100, 100, 1, false, progress("new " + i));
        assertEquals(0xff00ff00, frame.getRGB(64, 0));
        assertEquals(0xff000000, frame.getRGB(65, 0));
    }

    private Object evaluate(String source) {
        return ClsExpression.compile(source).evaluate(Map.of(), Map.of(), this::builtin);
    }

    private Object builtin(String name, List<Object> args) {
        assertEquals("max", name);
        return Math.max(((Long) args.get(0)), ((Long) args.get(1)));
    }

    private Path write(String path, String content) throws IOException {
        Path file = game.resolve(path);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, content);
    }

    private void root(String json) throws IOException {
        write("config/customloadingscreen.cfg", "S:screen_config=config/example");
        write("config/customloadingscreen/example.json", json);
    }

    private ClsSplash load() {
        return ClsSplash.load(game, "en_us", (namespace, path) -> null);
    }

    private BufferedImage frame(ClsSplash splash) {
        return splash.render(100, 100, 1, false, progress("Loading"));
    }

    private static ClsSplash.Progress progress(String status) {
        return new ClsSplash.Progress(status, "example", .5, 1);
    }
}
