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
     * Explicit override from {@code -Dfacet.releaseTextureCpuData}, in the
     * tree's one boolean grammar ({@link DebugProps}: {@code "1"} /
     * {@code "true"} on, {@code "0"} / {@code "false"} off, ASCII pad
     * ignored, any ASCII case): on always releases, off never releases, and
     * unset ({@code ""}) or unrecognised automatically releases once
     * retained static sprite CPU frames exceed
     * {@link #AUTO_RELEASE_THRESHOLD_BYTES} (preventing 500 MiB - 1 GiB heap retention in
     * 250-mod packs while leaving small vanilla atlases untouched).
     */
    private static final String RELEASE_PROP = selectReleaseProp(
            System.getProperty("facet.releaseTextureCpuData"),
            org.soutalab.facet.core.FacetDebugFlags.probeString("facet.releaseTextureCpuData"));
    public static final boolean RELEASE = releaseExplicitOn(RELEASE_PROP);
    private static final boolean RELEASE_EXPLICIT_OFF = releaseExplicitOff(RELEASE_PROP);

    /**
     * Which written form of the switch counts: the documented direct
     * {@code -Dfacet.releaseTextureCpuData} property wins, and the
     * {@code facet.debug.probes} token is only the fallback. Reading the
     * probe token alone searched just the token list, so the documented
     * direct form was silently ignored - {@code =false} never blocked the
     * auto-release and {@code =true} never forced it on a small atlas.
     * An ASCII-blank direct value is no written switch and falls through
     * to the probe token (the shadow-cache {@code propertyOrProbe}
     * precedent); a present-but-unrecognised direct value still wins and
     * stays in auto mode. Pure and package-private so the contract test
     * can drive it.
     */
    static String selectReleaseProp(String direct, String probe) {
        if (direct != null && !asciiTrim(direct).isEmpty()) {
            return direct;
        }
        return probe == null ? "" : probe;
    }

    /**
     * Whether a written switch value counts as explicit-on, through
     * {@link DebugProps#parse} with an off default: only a recognised on
     * spelling ({@code "1"} / ASCII any-case {@code "true"}, ASCII pad
     * ignored) forces the release; unset and unrecognised values stay in
     * auto mode. Pure and package-private so the contract test can drive it.
     */
    static boolean releaseExplicitOn(String prop) {
        return DebugProps.parse(prop, false);
    }

    /**
     * Whether a written switch value counts as explicit-off, through
     * {@link DebugProps#parse} with an on default: only a recognised off
     * spelling ({@code "0"} / ASCII any-case {@code "false"}, ASCII pad
     * ignored) blocks the auto-release. A long-s spelling (fal\u017fe) is
     * unrecognised - {@code DebugProps} folds ASCII case only - so it stays
     * in auto mode like any other mistyped value, as do control/Unicode
     * pads. Pure and package-private so the contract test can drive it.
     */
    static boolean releaseExplicitOff(String prop) {
        return !DebugProps.parse(prop, true);
    }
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
        return parseExcluded(selectExcludeProp(
                System.getProperty("facet.releaseTextureCpuData.exclude"),
                org.soutalab.facet.core.FacetDebugFlags.probeString("facet.releaseTextureCpuData.exclude", "")));
    }

    /**
     * Which written form of the exclusion list counts: the documented
     * direct {@code -Dfacet.releaseTextureCpuData.exclude} property wins,
     * and the {@code facet.debug.probes} token is only the fallback.
     * Reading the probe token alone searched just the token list, so the
     * documented direct form was silently ignored - no icon name was ever
     * excluded by it and the named sprites' CPU data was released anyway
     * (the parent switch's repair in {@link #selectReleaseProp}, one key
     * down). Selection follows that seam exactly: an ASCII-blank direct
     * value is no written list and falls through to the probe token,
     * while a present direct value wins even when it parses to no tokens
     * (an explicit empty list). Pure and package-private so the contract
     * test can drive it composed with {@link #parseExcluded(String)}.
     */
    static String selectExcludeProp(String direct, String probe) {
        return selectReleaseProp(direct, probe);
    }

    /**
     * The exclusion tokens in one raw property value; pure, so the contract test judges it directly.
     * Comma segments and their ASCII-trim bounds are scanned in the raw value itself instead of
     * {@code split(",")} copying every raw segment into an array and {@link #asciiTrim} copying
     * each padded segment again: only a kept token is copied out, once. Empty segments (leading,
     * interior or trailing) are skipped exactly as the split-plus-empty-filter ruled, and a
     * control/Unicode pad stays on its token because the trim alphabet is unchanged.
     */
    static String[] parseExcluded(String raw) {
        List<String> out = new ArrayList<>();
        int segmentStart = 0;
        while (true) {
            int comma = raw.indexOf(',', segmentStart);
            int segmentEnd = comma < 0 ? raw.length() : comma;
            int start = segmentStart;
            int end = segmentEnd;
            while (start < end && isAsciiWhitespace(raw.charAt(start))) {
                start++;
            }
            while (end > start && isAsciiWhitespace(raw.charAt(end - 1))) {
                end--;
            }
            if (end > start) {
                out.add(raw.substring(start, end));
            }
            if (comma < 0) {
                break;
            }
            segmentStart = comma + 1;
        }
        return out.toArray(new String[0]);
    }

    /**
     * Trims ASCII whitespace only. {@code String.trim} also removes every control at or below space, so a
     * control-padded exclusion token would land as the canonical icon-name substring even though token
     * whitespace is ASCII; keeping the pad makes it match nothing, like an em-space pad.
     */
    private static String asciiTrim(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isAsciiWhitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000b' || c == '\f';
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

    /**
     * Per-sprite absorption contract (#1122): a lazy sprite can throw {@link RuntimeException} from any
     * accessor when a mod handler rejects its frames on first load (VintageFix via LoliASM
     * {@code FramesTextureData} on the broken Chisel {@code strobe.png}). Vanilla absorbs that per sprite
     * during stitch; this pass must do the same and never let one sprite abort the whole reload.
     * Returns {@code -1} when the frame count is unreadable.
     */
    static int frameCountOrUnreadable(java.util.function.IntSupplier read) {
        try {
            return read.getAsInt();
        } catch (RuntimeException unavailable) {
            return -1;
        }
    }

    /** {@code null} when the animation flag is unreadable (see {@link #frameCountOrUnreadable}). */
    static Boolean animationMetadataOrNull(java.util.function.BooleanSupplier read) {
        try {
            return read.getAsBoolean();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** The icon name for logging, or {@code "<unknown>"} when even that accessor throws. */
    static String iconNameOrUnknown(java.util.function.Supplier<String> read) {
        try {
            String name = read.get();
            return name != null ? name : "<unknown>";
        } catch (RuntimeException unavailable) {
            return "<unknown>";
        }
    }

    /** {@code true} when the clear ran; {@code false} when the sprite threw and was skipped. */
    static boolean clearFramesOrSkip(Runnable clear) {
        try {
            clear.run();
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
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
            int frames = frameCountOrUnreadable(sprite::getFrameCount);
            if (frames < 0) {
                if (++unreadable <= 3) {
                    System.err.println("[Facet] Skipping unreadable sprite "
                            + iconNameOrUnknown(sprite::getIconName)
                            + " in frame census (frame count unreadable)");
                }
                continue;
            }
            if (frames == 0) {
                continue;
            }
            long bytes = frameBytes(frames, sprite::getFrameTextureData);
            if (bytes < 0) {
                if (++unreadable <= 3) {
                    System.err.println("[Facet] Skipping unreadable sprite "
                            + iconNameOrUnknown(sprite::getIconName)
                            + " in frame census (reported frames=" + frames + ")");
                }
                continue;
            }
            Boolean animatedFlag = animationMetadataOrNull(sprite::hasAnimationMetadata);
            if (animatedFlag == null) {
                if (++unreadable <= 3) {
                    System.err.println("[Facet] Skipping unreadable sprite "
                            + iconNameOrUnknown(sprite::getIconName)
                            + " in frame census (animation metadata unreadable)");
                }
                continue;
            }
            sprites++;
            if (animatedFlag) {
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
        long clearSkipped = 0L;
        for (int i = 0; i < snapshot.size(); i++) {
            if (releasable[i] < 0L) continue;
            TextureAtlasSprite sprite = snapshot.get(i);
            if (excluded(iconNameOrUnknown(sprite::getIconName))) {
                excludedSprites++;
                continue;
            }
            if (!clearFramesOrSkip(sprite::clearFramesTextureData)) {
                clearSkipped++;
                continue;
            }
            releasedBytes += releasable[i];
            releasedSprites++;
        }
        long[] captures = org.soutalab.facet.vulkan.VulkanTextureRegistry.captureStore().releaseSettledTextureCaptures();
        System.out.println("[Facet] FACET_FRAME_RELEASE pass=" + passes
                + " spritesReleased=" + releasedSprites + " spriteBytesFreed=" + releasedBytes
                + " excluded=" + excludedSprites + " clearSkipped=" + clearSkipped
                + " capturesReleased=" + captures[0] + " captureBytesFreed=" + captures[1]);
    }
}
