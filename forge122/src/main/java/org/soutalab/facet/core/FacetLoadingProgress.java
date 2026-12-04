package org.soutalab.facet.core;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Properties;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.ProgressManager;
import org.soutalab.facet.forge.splash.cls.ClsSplash;
import org.soutalab.facet.vulkan.FacetBackends;
import org.soutalab.facet.vulkan.VulkanBackendAdapter;

/**
 * Forge's loading screen on the client thread. Forge's {@code SplashProgress} thread needs a shared GL context, so it
 * is not started (FacetGllessSplashTransformer); its frame - layout, assets and {@code config/splash.properties} -
 * is drawn natively instead, every time Forge's {@code ProgressManager} reports progress through
 * {@code processWindowMessages}, with a CPU budget throttle.
 */
public final class FacetLoadingProgress {
    private static boolean active;
    private static boolean refreshing;
    private static long nextRefresh;
    private static long startedNanos;
    private static boolean assetsRead;
    private static boolean clsRead;
    private static ClsSplash cls;
    private static BufferedImage logo;
    private static BufferedImage forge;
    private static BufferedImage font;
    private static int[] colors;
    private static boolean showMemory = true;
    private static boolean rotate;
    private static int logoOffset;
    private static int failures;
    private static int presented;

    private FacetLoadingProgress() { }

    public static void start() {
        active = true;
        clsRead = false;
        assetsRead = false;
        failures = 0;
        presented = 0;
        nextRefresh = 0;
        startedNanos = System.nanoTime();
    }

    public static void finish() {
        active = false;
        cls = null;
        logo = null;
        forge = null;
        font = null;
        Object backend = FacetBackends.current();
        if (backend instanceof VulkanBackendAdapter) {
            try {
                ((VulkanBackendAdapter) backend).finishLoadingProgress();
            } catch (RuntimeException | LinkageError error) {
                System.out.println("[Facet] native loading progress cleanup failed: " + error);
            }
        }
    }

    public static void refresh() {
        if (!active || refreshing || failures >= 3 || System.nanoTime() < nextRefresh) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || !mc.isCallingFromMinecraftThread() || mc.world != null) return;
        Object current = FacetBackends.current();
        if (!(current instanceof VulkanBackendAdapter)) return;
        VulkanBackendAdapter backend = (VulkanBackendAdapter) current;
        if (!backend.facet$isWindowBackend() || mc.displayWidth <= 0 || mc.displayHeight <= 0) return;
        refreshing = true;
        long frameStart = System.nanoTime();
        try {
            if (!clsRead) {
                clsRead = true;
                cls = ClsSplash.load(mc.gameDir.toPath(), mc.gameSettings.language, (namespace, path) ->
                        openResource(mc, new ResourceLocation(namespace, path)));
            }
            ClsSplash.ProgressBars clsBars = cls == null ? null : new ClsSplash.ProgressBars();
            // Forge's choice of bars: the first, and the last two of the rest.
            ProgressManager.ProgressBar first = null;
            ProgressManager.ProgressBar penult = null;
            ProgressManager.ProgressBar last = null;
            Iterator<ProgressManager.ProgressBar> iterator = ProgressManager.barIterator();
            while (iterator.hasNext()) {
                ProgressManager.ProgressBar bar = iterator.next();
                if (clsBars != null) clsBars.add(bar.getTitle(), bar.getMessage(), bar.getStep(), bar.getSteps());
                if (first == null) {
                    first = bar;
                } else {
                    penult = last;
                    last = bar;
                }
            }
            if (cls != null) {
                ClsSplash.Progress progress = clsBars.snapshot((frameStart - startedNanos) / 1_000_000_000.0);
                ClsSplash splash = cls;
                try {
                    int scale = mc.gameSettings.guiScale;
                    boolean unicode = mc.gameSettings.forceUnicodeFont;
                    int[] size = backend.presentCustomLoadingProgress(mc.displayWidth, mc.displayHeight,
                            (width, height) -> splash.render(width, height, scale, unicode, progress),
                            first != null && first.getStep() > 0);
                    if (size != null) {
                        if (presented++ == 0) {
                            System.out.println("[Facet] FACET_LOADING_SCREEN first CLS splash frame presented, size="
                                    + size[0] + "x" + size[1]);
                        }
                        return;
                    }
                } catch (RuntimeException | LinkageError error) {
                    splash.noteFailure(error);
                }
                if (!splash.enabled()) cls = null;
            }
            if (!assetsRead) {
                assetsRead = true;
                readAssets(mc);
            }
            List<ProgressManager.ProgressBar> bars = new ArrayList<>(3);
            if (first != null) bars.add(first);
            if (penult != null) bars.add(penult);
            if (last != null) bars.add(last);
            String[] titles = new String[bars.size()];
            String[] messages = new String[bars.size()];
            int[] steps = new int[bars.size()];
            int[] totals = new int[bars.size()];
            for (int i = 0; i < bars.size(); i++) {
                ProgressManager.ProgressBar bar = bars.get(i);
                titles[i] = bar.getTitle();
                messages[i] = bar.getMessage();
                steps[i] = bar.getStep();
                totals[i] = bar.getSteps();
            }
            int angle = (int) ((System.nanoTime() - startedNanos) / 10_000_000L);
            int[] presentedSize = backend.presentLoadingProgress(mc.displayWidth, mc.displayHeight, colors,
                    showMemory, rotate, logoOffset, logo, forge, font, titles, messages, steps, totals, angle);
            if (presented++ == 0) {
                // The size the frame was actually laid out at, not the requested size this passes in: the two
                // differ whenever the window did not get the size the game asked for, and the log line is the
                // record a reader compares against the swapchain's own extent records.
                int sizeWidth = presentedSize != null ? presentedSize[0] : mc.displayWidth;
                int sizeHeight = presentedSize != null ? presentedSize[1] : mc.displayHeight;
                System.out.println("[Facet] FACET_LOADING_SCREEN first Forge splash frame presented, bars="
                        + bars.size() + " size=" + sizeWidth + "x" + sizeHeight);
            }
        } catch (Exception | LinkageError error) {
            failures++;
            System.out.println("[Facet] native loading progress failed: " + error);
            if (failures == 3) {
                // DP-27: refresh() returns at its head from here on, so without this line the splash simply
                // stops mid-startup with nothing naming the stop - three failure lines and then silence,
                // indistinguishable from a finished load.
                System.out.println("[Facet] FACET_LOADING_SCREEN native loading progress disabled after"
                        + " 3 failures; the splash will not refresh again this startup");
            }
        } finally {
            refreshing = false;
            // This frame is drawn on the thread that is loading the game: at most ~30 frames a second, and never more
            // than a fifth of the thread (the next frame waits four times as long as this one took). A leg whose
            // refreshes ran every 16 ms spent the whole startup drawing the splash and never reached the menu.
            long took = System.nanoTime() - frameStart;
            long interval = cls == null ? 33_000_000L : Math.max(33_000_000L, cls.intervalNanos());
            nextRefresh = System.nanoTime() + Math.max(interval, 4L * took);
        }
    }

    /** Forge's assets and its {@code config/splash.properties}, with Forge's defaults for anything missing. */
    private static void readAssets(Minecraft mc) {
        Properties config = new Properties();
        File configFile = new File(mc.gameDir, "config/splash.properties");
        if (configFile.isFile()) {
            try (InputStreamReader reader = new InputStreamReader(new FileInputStream(configFile), StandardCharsets.UTF_8)) {
                config.load(reader);
            } catch (Exception error) {
                System.out.println("[Facet] FACET_LOADING_SCREEN splash.properties unreadable: " + error);
            }
        }
        colors = new int[] {
                hex(config, "background", 0xFFFFFF), hex(config, "barBorder", 0xC0C0C0), hex(config, "bar", 0xCB3D35),
                hex(config, "barBackground", 0xFFFFFF), hex(config, "memoryGood", 0x78CB34),
                hex(config, "memoryWarn", 0xE6E84A), hex(config, "memoryLow", 0xE42F2F)};
        showMemory = !"false".equalsIgnoreCase(config.getProperty("showMemory", "true"));
        rotate = "true".equalsIgnoreCase(config.getProperty("rotate", "false"));
        try {
            logoOffset = Integer.parseInt(config.getProperty("logoOffset", "0").trim());
        } catch (NumberFormatException ignored) {
            logoOffset = 0;
        }
        logo = image(mc, new ResourceLocation("textures/gui/title/mojang.png"));
        font = image(mc, new ResourceLocation(config.getProperty("fontTexture", "textures/font/ascii.png")));
        forge = image(mc, new ResourceLocation(config.getProperty("forgeTexture", "fml:textures/gui/forge.png")));
        if (forge == null) {
            forge = image(mc, new ResourceLocation("fml:textures/gui/forge.png"));
        }
    }

    private static int hex(Properties config, String key, int fallback) {
        try {
            return Integer.decode(config.getProperty(key, "0x" + Integer.toHexString(fallback)).trim()) & 0xFFFFFF;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static InputStream openResource(Minecraft mc, ResourceLocation location) {
        try {
            InputStream input = mc.defaultResourcePack.getInputStream(location);
            if (input != null) return input;
        } catch (IOException ignored) {
            // Forge and Facet assets can live directly on the classpath.
        }
        return FacetLoadingProgress.class.getResourceAsStream(
                "/assets/" + location.getNamespace() + "/" + location.getPath());
    }

    /** From the default resource pack, else from the classpath (Forge's own {@code fml} assets live there). */
    private static BufferedImage image(Minecraft mc, ResourceLocation location) {
        try (InputStream input = mc.defaultResourcePack.getInputStream(location)) {
            return ImageIO.read(input);
        } catch (Exception notInPack) {
            String path = "/assets/" + location.getNamespace() + "/" + location.getPath();
            try (InputStream input = FacetLoadingProgress.class.getResourceAsStream(path)) {
                return input == null ? null : ImageIO.read(input);
            } catch (Exception error) {
                return null;
            }
        }
    }
}
