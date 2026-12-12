package org.soutalab.facet.impl;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import org.soutalab.facet.core.DebugProps;

/**
 * Item 387 (361-B, absorption rank #9 - the TexFix rule): give back the CPU-side texture data that nothing
 * reads again once every atlas has loaded.
 * <p>
 * Three holders are covered, in the disposition's order. First the census: every sprite the atlas loader path
 * saw is registered by {@link #noteSprite} and measured at the end of a resource reload - how many sprites,
 * how many are animated, how many frame elements the static ones hold and what those elements weigh. That
 * census is what decides the release scope: the survey's "a static sprite holds exactly one frame element"
 * was an inference from the {@code framesTextureData} structure, and the census prints the measured
 * distribution (single-frame vs multi-frame static sprites) next to the byte counts on every reload, release
 * on or off.
 * <p>
 * Second, the sprite frames themselves. The release runs only from {@link #onResourceReloadComplete} - after
 * {@code Minecraft.refreshResources} has run every reload listener, so every {@code TextureMap} has finished
 * loading, never per atlas: a custom loader in a later atlas may still read an earlier sprite's frame 0 while
 * its own atlas loads (the Tinkers coloured-parts case {@link FacetAtlasLoader} documents). Animated
 * sprites are never released - {@code updateAnimation} reads their frames every tick. Static sprites are
 * safe to clear because a reload rebuilds them from the resource: {@code loadTexture} calls
 * {@code initSprite}, which resets the frame list, before {@code loadSpriteFrames} reads the PNG again.
 * A mod that reads frame data after the load is the known counterexample, so the release starts default-off
 * ({@code -Dfacet.releaseTextureCpuData=true} to enable) with an exclusion list
 * ({@code -Dfacet.releaseTextureCpuData.exclude=name,name} - icon-name substrings never released).
 * Sprites whose custom loader succeeded take neither the census nor the release: they never reach the
 * {@code generateMipmaps} call this class is fed from, which is the conservative direction.
 * <p>
 * Third, the capture store's own captures, through its {@code releaseSettledTextureCaptures} under the
 * same switch: the store keeps an RGBA8 copy of every upload as the mirrors' supply source, and the settled
 * rule there drops only the copies a mirror has already taken in full and nothing has patched since.
 */
public final class FacetFrameRelease {
    /**
     * Explicit override from {@code -Dfacet.releaseTextureCpuData}:
     * {@code "true"} always releases, {@code "false"} never releases, and unset ({@code ""})
     * automatically releases once retained static sprite CPU frames exceed
     * {@link #AUTO_RELEASE_THRESHOLD_BYTES} (preventing 500 MiB - 1 GiB heap retention in
     * 250-mod packs while leaving small vanilla atlases untouched).
     */
    private static final String RELEASE_PROP =
            org.soutalab.facet.core.FacetDebugFlags.probeString("facet.releaseTextureCpuData", "");
    public static final boolean RELEASE = "true".equalsIgnoreCase(RELEASE_PROP);
    private static final boolean RELEASE_EXPLICIT_OFF = "false".equalsIgnoreCase(RELEASE_PROP);
    static final long AUTO_RELEASE_THRESHOLD_BYTES = 64L * 1024L * 1024L;

    /** Icon-name substrings that are never released, from {@code -Dfacet.releaseTextureCpuData.exclude}. */
    private static final String[] EXCLUDED = parseExcluded();

    /**
     * Every sprite the loader path has seen, by identity. Weak: a sprite its map drops is nobody's release
     * target, and the maps hold the live ones strongly, so the set tracks the current generation on its own.
     * Sprites are reused across reloads (the map's registered set persists), so entries stay valid targets
     * for the next pass without re-registration.
     */
    private static final Set<TextureAtlasSprite> SPRITES =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private static long passes;

    private FacetFrameRelease() {
    }

    private static String[] parseExcluded() {
        String raw = org.soutalab.facet.core.FacetDebugFlags.probeString("facet.releaseTextureCpuData.exclude", "");
        List<String> out = new ArrayList<>();
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out.toArray(new String[0]);
    }

    /** Registers a sprite the atlas load path just handled. Called on the render thread from the load redirect. */
    public static void noteSprite(TextureAtlasSprite sprite) {
        if (sprite != null) {
            SPRITES.add(sprite);
        }
    }

    /** The retained frame bytes of one sprite: every frame element's whole mip chain, ints at 4 bytes. */
    static long frameBytes(int frames, java.util.function.IntFunction<int[][]> read) {
        long bytes = 0L;
        for (int f = 0; f < frames; f++) {
            int[][] frame;
            try {
                frame = read.apply(f);
            } catch (RuntimeException unavailable) {
                // Modded sprites can expose a logical animation length larger than
                // their backing frames. Never clear a partially inspected sprite.
                return -1L;
            }
            if (frame == null) {
                continue;
            }
            for (int[] level : frame) {
                if (level != null) {
                    bytes += 4L * level.length;
                }
            }
        }
        return bytes;
    }

    private static boolean excluded(String iconName) {
        if (iconName == null) {
            return false;
        }
        for (String token : EXCLUDED) {
            if (iconName.contains(token)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The end-of-reload pass, called from {@code Minecraft.refreshResources} at RETURN - the one point where
     * every reload listener (and with it every {@code TextureMap} load) has completed. Prints the census line
     * on every pass; with the release switch on, also clears the static sprites' frames and asks the stub to
     * drop its settled captures, then prints what was given back.
     */
    public static void onResourceReloadComplete() {
        passes++;
        List<TextureAtlasSprite> snapshot;
        synchronized (SPRITES) {
            snapshot = new ArrayList<>(SPRITES);
        }
        long sprites = 0L;
        long animated = 0L;
        long animatedBytes = 0L;
        long staticSprites = 0L;
        long staticBytes = 0L;
        long singleFrameSprites = 0L;
        long singleFrameBytes = 0L;
        long unreadable = 0L;
        long[] releasable = new long[snapshot.size()];
        java.util.Arrays.fill(releasable, -1L);
        for (int i = 0; i < snapshot.size(); i++) {
            TextureAtlasSprite sprite = snapshot.get(i);
            int frames = sprite.getFrameCount();
            if (frames == 0) {
                continue;
            }
            long bytes = frameBytes(frames, sprite::getFrameTextureData);
            if (bytes < 0) {
                if (++unreadable <= 3) {
                    System.err.println("[Facet] Skipping unreadable sprite " + sprite.getIconName()
                            + " in frame census (reported frames=" + frames + ")");
                }
                continue;
            }
            sprites++;
            if (sprite.hasAnimationMetadata()) {
                animated++;
                animatedBytes += bytes;
            } else {
                releasable[i] = bytes;
                staticSprites++;
                staticBytes += bytes;
                if (frames == 1) {
                    singleFrameSprites++;
                    singleFrameBytes += bytes;
                }
            }
        }
        long captureBytes = org.soutalab.facet.vulkan.VulkanTextureRegistry.captureStore().textureCaptureBytes();
        boolean shouldRelease = RELEASE
                || (!RELEASE_EXPLICIT_OFF && staticBytes >= AUTO_RELEASE_THRESHOLD_BYTES);
        System.out.println("[Facet] FACET_FRAME_CENSUS pass=" + passes
                + " sprites=" + sprites
                + " animated=" + animated + " animatedBytes=" + animatedBytes
                + " static=" + staticSprites + " staticBytes=" + staticBytes
                + " singleFrameStatic=" + singleFrameSprites + " singleFrameBytes=" + singleFrameBytes
                + " captureBytes=" + captureBytes
                + " releaseEnabled=" + shouldRelease + " unreadable=" + unreadable);
        if (!shouldRelease) {
            return;
        }
        long releasedSprites = 0L;
        long releasedBytes = 0L;
        long excludedSprites = 0L;
        for (int i = 0; i < snapshot.size(); i++) {
            if (releasable[i] < 0L) continue;
            TextureAtlasSprite sprite = snapshot.get(i);
            if (excluded(sprite.getIconName())) {
                excludedSprites++;
                continue;
            }
            releasedBytes += releasable[i];
            sprite.clearFramesTextureData();
            releasedSprites++;
        }
        long[] captures = org.soutalab.facet.vulkan.VulkanTextureRegistry.captureStore().releaseSettledTextureCaptures();
        System.out.println("[Facet] FACET_FRAME_RELEASE pass=" + passes
                + " spritesReleased=" + releasedSprites + " spriteBytesFreed=" + releasedBytes
                + " excluded=" + excludedSprites
                + " capturesReleased=" + captures[0] + " captureBytesFreed=" + captures[1]);
    }
}
