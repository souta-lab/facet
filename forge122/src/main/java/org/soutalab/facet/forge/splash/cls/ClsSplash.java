package org.soutalab.facet.forge.splash.cls;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Supplier;

/** The CLS attempt belongs to one Forge startup splash. */
public final class ClsSplash {
    private static final long MAX_FRAME_PIXELS = 16L * 1024 * 1024;

    @FunctionalInterface
    public interface DefaultResources {
        InputStream open(String namespace, String path) throws IOException;
    }

    public record Progress(String status, String subStatus, double percentage, double seconds) {}

    public static final class ProgressBars {
        private String status = "";
        private String subStatus = "";
        private double percentage;
        private double fraction = 1;
        private boolean first = true;

        public void add(String title, String message, int step, int total) {
            if (first) status = title == null ? "" : title;
            first = false;
            subStatus = message == null ? "" : message;
            // Each inner bar measures progress inside the current step of its parent.
            percentage += fraction * Math.clamp((double) step / (Math.max(0, total) + 1.0), 0, 1);
            fraction /= Math.max(0, total) + 1.0;
            if (step == total && total > 0) percentage += fraction;
        }

        public Progress snapshot(double elapsed) {
            return new Progress(status, subStatus, Math.clamp(percentage, 0, 1), elapsed);
        }
    }

    private ClsScreen screen;
    private BufferedImage frame;
    private final int fps;
    private double furthestProgress;
    private int failures;

    private ClsSplash(ClsScreen screen, int fps) {
        this.screen = screen;
        this.fps = fps;
    }

    public static ClsSplash load(Path game, String language, DefaultResources resources) {
        try {
            if (!Files.isRegularFile(game.resolve("config/customloadingscreen.cfg"))) return null;
            ClsAssets assets = new ClsAssets(game, resources::open);
            String config = assets.config("customloadingscreen.cfg");
            if (config == null) return null;
            ClsSettings settings = ClsSettings.parse(config);
            if (!settings.enabled()) return null;
            return new ClsSplash(ClsScreen.load(assets, settings, language), settings.fps());
        } catch (IOException | RuntimeException | LinkageError error) {
            System.out.println("[Facet] FACET_LOADING_SCREEN cls configuration rejected: " + error);
            return null;
        }
    }

    public boolean enabled() {
        return screen != null;
    }

    public long intervalNanos() {
        return 1_000_000_000L / fps;
    }

    public BufferedImage render(int width, int height, int guiScale, boolean unicode, Progress progress) {
        if (width <= 0 || height <= 0 || (long) width * height > MAX_FRAME_PIXELS) {
            disable();
            return null;
        }
        return attempt(() -> {
            int scale = scale(width, height, guiScale, unicode);
            if (frame == null || frame.getWidth() != width || frame.getHeight() != height) {
                frame = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            }
            furthestProgress = Math.max(progress.percentage(), furthestProgress);
            Progress current = new Progress(progress.status(), progress.subStatus(), furthestProgress, progress.seconds());
            return screen.draw(frame, Math.ceilDiv(width, scale), Math.ceilDiv(height, scale), scale, current) ? frame : null;
        });
    }

    BufferedImage attempt(Supplier<BufferedImage> draw) {
        if (!enabled()) return null;
        try {
            BufferedImage result = draw.get();
            if (result == null) disable();
            return result;
        } catch (RuntimeException | LinkageError error) {
            noteFailure(error);
            return null;
        }
    }

    public void noteFailure(Throwable error) {
        if (!enabled()) return;
        System.out.println("[Facet] FACET_LOADING_SCREEN cls frame failed (" + ++failures + "/3): " + error);
        if (failures >= 3) disable();
    }

    private void disable() {
        screen = null;
        frame = null;
    }

    private static int scale(int width, int height, int guiScale, boolean unicode) {
        int max = guiScale > 0 ? guiScale : Integer.MAX_VALUE;
        int scale = 1;
        while (scale < max && width / (scale + 1) >= 320 && height / (scale + 1) >= 240) scale++;
        if (unicode && scale % 2 != 0 && scale > 1) scale--;
        return scale;
    }
}
