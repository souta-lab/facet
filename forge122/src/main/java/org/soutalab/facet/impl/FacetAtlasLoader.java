package org.soutalab.facet.impl;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.ReportedException;
import net.minecraft.crash.CrashReport;
import net.minecraft.crash.CrashReportCategory;
import net.minecraft.crash.ICrashReportDetail;
import net.minecraftforge.fml.client.FMLClientHandler;
import org.apache.commons.io.IOUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.Closeable;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Runs {@code TextureMap.generateMipmaps} - the per-sprite resource read, PNG decode and mip pyramid - on a
 * bounded worker pool instead of the render thread.
 * <p>
 * What a sprite's generateMipmaps touches is sprite-local: its own {@code framesTextureData}, its animation
 * metadata and its own pixels. What the stitch touches is not, so the caller-side contract stays sequential:
 * {@link #submit} returns a placeholder that lets {@code loadTexture} keep walking sprites and progress, and
 * {@link #awaitAndStitch} blocks at the {@code stitcher.addSprite} call - per sprite, in the original order -
 * until that sprite's task finishes, then adds only on a true result. Ordering, the stitch and every FML
 * tracking call all stay on the render thread.
 * <p>
 * The failure semantics of the original private method are reproduced one for one: a runtime exception while
 * loading the frames logs and skips the sprite, an IO exception logs and skips it, and a throwable inside
 * {@code generateMipmaps} still produces the same {@code ReportedException} - rethrown at the await point so
 * it lands on the same thread the original would have thrown it on.
 * <p>
 * Kill switch: {@code -Dfacet.parallelAtlas=false} routes every sprite through the original method again.
 */
public final class FacetAtlasLoader {
    private static final Logger LOGGER = LogManager.getLogger("FacetAtlasLoader");
    public static final boolean ENABLED = !"false".equals(org.soutalab.facet.core.FacetDebugFlags.probeString("facet.parallelAtlas", "true"));
    private static final int WORKERS = Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors() - 1));
    private static final ExecutorService POOL = Executors.newFixedThreadPool(WORKERS, new ThreadFactory() {
        private final AtomicInteger counter = new AtomicInteger();

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "facet-atlas-worker-" + this.counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    });

    /**
     * One outstanding task per sprite, keyed by identity: a map entry exists only between the submit call in
     * {@code loadTexture} and the matching await at {@code stitcher.addSprite}, so the map never grows past the
     * window between those two calls on a single stitch.
     */
    private static final Map<TextureAtlasSprite, Future<Boolean>> PENDING = new ConcurrentHashMap<>();
    private static long submittedSprites;
    private static long awaitedSprites;
    private static long awaitedMillis;
    private static long parallelLoads;
    private static long lastReportedStitch;
    private static long firstSubmitNanos;
    private static long windowMillis;
    private static final AtomicLong workerBusyMillis = new AtomicLong();

    private FacetAtlasLoader() {
    }

    /**
     * Submits the sprite's resource read and mip generation to the pool and reports success so
     * {@code loadTexture} proceeds to the (gated) stitch call. The sprite itself is the future's identity.
     */
    public static boolean submit(final TextureMap map, final String basePath, final int mipmapLevels,
            final IResourceManager resourceManager, final TextureAtlasSprite sprite) {
        if (sprite.hasCustomLoader(resourceManager, resourceLocationOf(basePath, sprite))) {
            // A custom loader is the sprite's own code; keep the whole call synchronous. Forge's
            // TextureMap.loadTexture only calls stitcher.addSprite when this return value is true.
            // A false return therefore never reaches await(): retaining a REFUSED marker here
            // used to leak the sprite and could reject it on a subsequent successful reload.
            boolean loaded = generateMipmapsBody(resourceManager, resourceLocationOf(basePath, sprite), mipmapLevels,
                    sprite, true);
            reportFailure(sprite);
            return loaded;
        }
        final ResourceLocation resourceLocation = resourceLocationOf(basePath, sprite);
        PENDING.put(sprite, POOL.submit(() -> {
            long started = System.nanoTime();
            try {
                return generateMipmapsBody(resourceManager, resourceLocation, mipmapLevels, sprite, false);
            } finally {
                workerBusyMillis.addAndGet((System.nanoTime() - started) / 1000000L);
            }
        }));
        if (submittedSprites++ == 0 || firstSubmitNanos == 0L) {
            firstSubmitNanos = System.nanoTime();
        }
        parallelLoads++;
        return true;
    }

    /**
     * Waits for every submitted frame load to finish, before a custom loader runs. A custom loader reads other
     * sprites' frames through its getter - Tinkers' Construct's coloured parts copy their base texture's frame 0
     * and give up with {@code width = height = 1} and no frames when it has none. In vanilla the base (a
     * dependency) was fully loaded by then; here its frame load may still be on the pool, which crashed the
     * atlas at {@code tconstruct:items/arrow/head_obsidian} ({@code getFrameTextureData(0)}, IndexOutOfBounds).
     * Failures are not reported here: each sprite's own await reports its result.
     */
    public static void awaitSubmitted() {
        for (Future<Boolean> future : PENDING.values()) {
            try {
                future.get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (ExecutionException ignored) {
                // Reported by await(sprite).
            }
        }
    }

    /**
     * Awaits the sprite's pending task at the drain point - the head of {@code finishLoading} - and reports
     * whether the sprite may be added to the stitcher. A null future means the sprite never took the async
     * path (custom loader ran synchronously): the caller stitches it directly.
     */
    public static boolean await(TextureAtlasSprite sprite) throws Throwable {
        // Never examine async frame data before the worker has finished populating it: a normal sprite
        // starts with zero frames, and an early check would falsely refuse it, leaving its Future in PENDING.
        Future<Boolean> future = PENDING.remove(sprite);
        if (future == null) {
            return stitchable(sprite);
        }
        long started = System.nanoTime();
        try {
            Boolean result = future.get();
            reportFailure(sprite);
            // Worker success does not guarantee that a modded sprite supplied frame 0.
            // Conversely, missing frames before future.get() says nothing about the eventual result.
            return Boolean.TRUE.equals(result) && stitchable(sprite);
        } finally {
            awaitedSprites++;
            awaitedMillis += (System.nanoTime() - started) / 1000000L;
            if (PENDING.isEmpty() && awaitedSprites > lastReportedStitch) {
                windowMillis = (System.nanoTime() - firstSubmitNanos) / 1000000L;
                // The drain emptied the pipeline for this atlas: print the parallel window's cost - the
                // time the render thread still had to block on futures - once, not once per sprite.
                lastReportedStitch = awaitedSprites;
                System.out.println("[Facet] " + summary());
            }
        }
    }

    /**
     * A sprite whose frames could not be read. It is reported to FML's texture-error summary - the same place
     * Forge's own {@code loadTexture} reports a missing or broken texture - on the render thread, at the await:
     * FML's tracking maps are not thread-safe. This also keeps the report where the pack expects it: VintageFix
     * routes vanilla's per-texture stack trace from {@code generateMipmaps} into the same summary, and this
     * loader replaces that method, so logging here produced ~880 stack traces E2E-E does not print.
     */
    private static final class Failure {
        final ResourceLocation location;
        final String message;
        final boolean missing;

        Failure(ResourceLocation location, String message, boolean missing) {
            this.location = location;
            this.message = message;
            this.missing = missing;
        }
    }

    private static final Map<TextureAtlasSprite, Failure> FAILURES = new ConcurrentHashMap<>();

    private static void reportFailure(TextureAtlasSprite sprite) {
        Failure failure = FAILURES.remove(sprite);
        if (failure == null) {
            return;
        }
        if (failure.missing) {
            FMLClientHandler.instance().trackMissingTexture(failure.location);
        } else {
            FMLClientHandler.instance().trackBrokenTexture(failure.location, failure.message);
        }
    }

    /** Only call after the sprite's worker finishes (or when it never had an async worker). */
    private static boolean stitchable(TextureAtlasSprite sprite) {
        if (sprite.getFrameCount() == 0) {
            // Stitcher subsequently requests frame 0, which would throw for an empty modded sprite.
            LOGGER.error("Refusing to stitch {} with no frames; it would crash the atlas", sprite.getIconName());
            return false;
        }
        return true;
    }

    /**
     * The body of {@code TextureMap.generateMipmaps}, faithfully: custom-loader sprites skip the frame load
     * entirely, a runtime exception in the frame load logs and refuses the sprite, an IO exception refuses it,
     * and a throwable from the mip pass is wrapped in the same crash report the original builds.
     */
    private static boolean generateMipmapsBody(IResourceManager resourceManager,
            final ResourceLocation resourceLocation, int mipmapLevels, final TextureAtlasSprite sprite,
            boolean customLoader) {
        // A sprite with a custom loader never has its frames read from a file, exactly as vanilla: its loader is
        // the source. (OpenBlocks' canvas sprites have no file at all; reading one logged 256 "Using missing
        // texture" errors and refused every canvas sprite, which vanilla stitches.) A custom sprite that still
        // has no frames is refused at the await by stitchable() rather than crashing the atlas.
        if (!customLoader && sprite.getFrameCount() == 0) {
            IResource resource = null;
            try {
                resource = resourceManager.getResource(resourceLocation);
                sprite.loadSpriteFrames(resource, mipmapLevels + 1);
            } catch (RuntimeException runtimeException) {
                FAILURES.put(sprite, new Failure(resourceLocation, runtimeException.getMessage(), false));
                return false;
            } catch (IOException ioException) {
                FAILURES.put(sprite, new Failure(resourceLocation, null, true));
                return false;
            } finally {
                IOUtils.closeQuietly((Closeable) resource);
            }
        }
        ensureMipmapFrameCapacity(sprite, mipmapLevels);
        try {
            sprite.generateMipmaps(mipmapLevels);
            return true;
        } catch (Throwable throwable) {
            CrashReport crashReport = CrashReport.makeCrashReport(throwable, "Applying mipmap");
            CrashReportCategory category = crashReport.makeCategory("Sprite being mipmapped");
            category.addDetail("Sprite name", new ICrashReportDetail<String>() {
                @Override
                public String call() {
                    return sprite.getIconName();
                }
            });
            category.addDetail("Sprite size", new ICrashReportDetail<String>() {
                @Override
                public String call() {
                    return sprite.getIconWidth() + " x " + sprite.getIconHeight();
                }
            });
            category.addDetail("Sprite frames", new ICrashReportDetail<String>() {
                @Override
                public String call() {
                    return sprite.getFrameCount() + " frames";
                }
            });
            category.addCrashSection("Mipmap levels", Integer.valueOf(mipmapLevels));
            throw new ReportedException(crashReport);
        }
    }

    /**
     * Vanilla's frame contract, which {@code TextureUtil.generateMipmapData} assumes without checking: every
     * frame's {@code int[][]} has one slot per mipmap level plus level 0. {@code loadSpriteFrames} allocates
     * exactly that ({@code new int[mipmapLevels + 1][]}, nulls beyond level 0 meaning "downsample me"), but a
     * sprite that supplies its own pixels - a custom loader, or a synthetic sprite composed in memory - may
     * hand over a level-0-only array, and {@code generateMipmapData} then dies reading slot 1 with
     * {@code ArrayIndexOutOfBoundsException} (the ctm_compact composed sprites did exactly this). Pad any
     * short frame array with nulls up to the full length before the mip pass, for every sprite: null slots
     * are the vanilla spelling of "generate this level", so the pyramid that comes out is the one vanilla
     * would have built from the same level-0 pixels. Frames already at (or beyond) the full length, and null
     * frames, are left untouched.
     */
    static void ensureMipmapFrameCapacity(TextureAtlasSprite sprite, int mipmapLevels) {
        int required = mipmapLevels + 1;
        java.util.List<int[][]> padded = null;
        for (int i = 0; i < sprite.getFrameCount(); i++) {
            int[][] frame = sprite.getFrameTextureData(i);
            if (frame != null && frame.length < required) {
                if (padded == null) {
                    padded = new java.util.ArrayList<>(sprite.getFrameCount());
                    for (int j = 0; j < i; j++) {
                        padded.add(sprite.getFrameTextureData(j));
                    }
                }
                padded.add(java.util.Arrays.copyOf(frame, required));
            } else if (padded != null) {
                padded.add(frame);
            }
        }
        if (padded != null) {
            sprite.setFramesTextureData(padded);
        }
    }

    private static ResourceLocation resourceLocationOf(String basePath, TextureAtlasSprite sprite) {
        ResourceLocation name = new ResourceLocation(sprite.getIconName());
        return new ResourceLocation(name.getNamespace(),
                String.format("%s/%s%s", basePath, name.getPath(), ".png"));
    }

    /** {@return the instrument line}: how many sprites went parallel and how long awaits actually blocked. */
    public static String summary() {
        return "atlasParallel=[submitted=" + submittedSprites + " awaited=" + awaitedSprites
                + " awaitMillis=" + awaitedMillis + " windowMillis=" + windowMillis
                + " workerBusyMillis=" + workerBusyMillis.get() + " workers=" + WORKERS
                + " enabled=" + ENABLED + "]";
    }

    /** Drops the instrument counters between legs. */
    public static void reset() {
        submittedSprites = 0;
        awaitedSprites = 0;
        awaitedMillis = 0;
        parallelLoads = 0;
        workerBusyMillis.set(0);
        windowMillis = 0;
        firstSubmitNanos = 0;
    }
}
