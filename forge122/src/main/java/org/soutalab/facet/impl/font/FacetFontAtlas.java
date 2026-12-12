package org.soutalab.facet.impl.font;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;

import java.awt.image.BufferedImage;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import javax.imageio.ImageIO;
import org.soutalab.facet.core.DebugProps;

/**
 * The one texture every glyph is drawn from.
 * <p>
 * Vanilla addresses a glyph in two steps: the per-page unicode sheet binds a different GL texture for each 256-char
 * block, and the ASCII sheet binds yet another. Under {@code unicodeFlag} every character takes the page path, so a
 * Japanese string pays a texture bind per character - and the GL-less renderer then resolves each page's mirror, its
 * descriptor and its upload separately.
 * <p>
 * This class replaces that whole addressing scheme with one image. At build time it rasterises the same resources the
 * vanilla font loads - {@code textures/font/unicode_page_%02x.png} for every page that exists in the resource manager,
 * plus the {@code ascii.png} sheet - into a single {@code BufferedImage}, publishes it through the normal
 * {@code TextureManager} upload path (so it receives an ordinary GL name and the renderer mirrors it exactly like any
 * other texture), and reports the atlas-space UV rectangle for a character. Because every glyph on the sheet lives in
 * the one texture, a whole string draws with one bind and one texture, and the drawn pixels are the bytes this class
 * wrote - there is no per-page texture resolution left to misaddress.
 * <p>
 * <p>
 * Supersampling (the SmoothFont replacement): the sheets are bitmaps, so a glyph has no outline to re-rasterise
 * at a higher resolution - what fractional GUI scales need is a reconstruction filter instead of nearest-texel
 * stepping, which makes stroke widths alternate by a whole device pixel. The atlas therefore stores each sheet
 * bilinearly upscaled by {@link #supersample} (cell-clamped, so no neighbouring glyph bleeds into an edge texel)
 * and, while the factor is above 1, uploads with linear filtering; sampling the upscaled atlas at a fractional
 * scale then interpolates the glyph instead of snapping it, and at an exact integer scale the sample points land
 * back on the source texels. When the factor falls to 1 there is no upscaled raster to interpolate, so the
 * upload is unfiltered like vanilla's sheets ({@link #atlasLinearFilter}) - linear magnification there only
 * stretches each glyph edge across the GUI-scale factor in device pixels.
 * The factor adapts to the packed size ({@link #chooseSupersample}) so a full unicode pack or an HD font pack
 * keeps a bounded atlas - those already carry more texels per glyph than the vanilla sheets do.
 * <p>
 * Layout: a 16x16 grid of {@link #unicodeDim}-sized page cells, page {@code p} at
 * {@code ((p & 15) * unicodeDim, (p >> 4) * unicodeDim)}, with the ASCII sheet drawn underneath at
 * {@code (0, 16 * unicodeDim)} in its own {@link #asciiDim} square. The UV helpers answer the same rectangle for the
 * same character in both coordinate systems.
 */
public final class FacetFontAtlas {

    private FacetFontAtlas() {
    }

    /** The texture the whole font is bound under once built. */
    private static final ResourceLocation ATLAS_LOCATION = new ResourceLocation("facet", "textures/font/atlas");

    /** The ASCII sheet every build loads, named once so the load sites share the failure wording. */
    private static final ResourceLocation ASCII_LOCATION = new ResourceLocation("textures/font/ascii.png");

    /** Read once: the mirror request runs on every atlas rebuild and the dump path on every dump decision. */
    private static final boolean MIRROR_FONT_ATLAS = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.debug.mirrorFontAtlas");
    private static final String ATLAS_DUMP = org.soutalab.facet.core.FacetDebugFlags.probeString("facet.fontAtlas.dump");

    /**
     * The vector re-rasterisation probe (issue #1179): while set, glyph cells of vanilla-path sheets are
     * re-rendered from the AWT logical font at the supersampled cell size instead of bilinearly upscaled,
     * fitted to the bitmap sheet's scanned ink box so metrics, UVs and advances are untouched. Default off:
     * the build cost and the per-machine logical-font variance are unmeasured, so the bitmap raster stays
     * the shipped default until a leg prices them.
     */
    private static final boolean VECTOR_FONT = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.font.vector");

    /** Whether the last completed raster ran with {@link #VECTOR_FONT} set; the reload gate compares the two. */
    private static boolean builtVectorFont;

    /** Whether the page the most recent {@link #loadUnicodePage} returned came from a pack alternate or carries metrics. */
    private static boolean lastLoadedPageCustom;

    /** The unicode page cell edge in atlas pixels: the measured sheet edge times {@link #supersample}. */
    private static int unicodeDim = 256;

    /** The ASCII strip edge in atlas pixels: the measured sheet edge times {@link #supersample}. */
    private static int asciiDim = 128;

    /** Bilinear upscale factor the current atlas was rasterised with; 1 when the packed atlas is already large. */
    private static int supersample = 1;

    /** Widest/tallest atlas edge the supersampler will produce, whatever the pack ships. */
    static final int MAX_ATLAS_DIM = 8192;

    /**
     * Texel budget for the supersampled atlas (gray+alpha: twice this many heap bytes, transiently). The budget
     * is the largest raster the edge cap can ever produce ({@code MAX_ATLAS_DIM} squared): pricing by a smaller
     * area budget made the factor collapse to 1 exactly for a full unicode page set (222 shipped pages packing
     * to 3840x3968, issue #1179), whose per-glyph resolution is vanilla's 16px cell - page count is language
     * coverage, not per-glyph detail, so it must not price the factor away. What still steps the factor down is
     * the edge cap: a pack whose sheets are already larger per glyph (an HD pack, or every page at a bigger
     * sheet size) overflows 8192 at 2x and stays at 1, because its texels are already there.
     */
    static final long MAX_ATLAS_TEXELS = 67_108_864L;

    /**
     * {@return the AUTO supersample factor for a packed atlas of {@code atlasW x atlasH} source pixels}: 1,
     * whatever the packed size (see the body for the measurement). Explicit X2/X4 requests still price
     * against {@link #MAX_ATLAS_DIM} and {@link #MAX_ATLAS_TEXELS} in the three-argument overload.
     * Pure, so the choice is unit-testable without a resource manager.
     */
    private static boolean supersampleFits(int atlasW, int atlasH, int factor) {
        long w = (long) atlasW * factor;
        long h = (long) atlasH * factor;
        return w <= MAX_ATLAS_DIM && h <= MAX_ATLAS_DIM && w * h <= MAX_ATLAS_TEXELS;
    }

    static int chooseSupersample(int atlasW, int atlasH) {
        // AUTO is factor 1 (issue #1179, measured on RTX 4080): the sheets are bitmaps, so the
        // bilinear-upscaled raster carries no new glyph detail - it only bloats and grays the ink
        // (button p99 luminance 183-195 vs vanilla 224; version-text bright area ~1.8x vanilla).
        // Factor 1 with nearest sampling matched vanilla essentially exactly at GUI scale 2, 3,
        // a fractional-remainder resolution, and the rotated splash. Supersampling stays available
        // as the explicit X2/X4 request below for players who prefer the smooth look.
        return 1;
    }

    /**
     * {@return the supersample factor when the player requested one}: the largest factor
     * not past the request that still fits the same edge and texel budget the automatic
     * choice prices by, so a request can lower the factor freely and raise it only as far
     * as the atlas can hold - an HD pack stays at 1 however it is asked, because its
     * texels are already there. A request of 0 (or less) is AUTO and defers to
     * {@link #chooseSupersample(int, int)}. Pure, like the automatic choice.
     */
    static int chooseSupersample(int atlasW, int atlasH, int requestedFactor) {
        if (requestedFactor <= 0) {
            return chooseSupersample(atlasW, atlasH);
        }
        for (int factor : new int[] {4, 2}) {
            if (factor <= requestedFactor && supersampleFits(atlasW, atlasH, factor)) {
                return factor;
            }
        }
        return 1;
    }

    /** The player's magnification-filter request, pushed by the settings bridge. */
    public enum FontFilterRequest {
        /** The raster-following behaviour of {@link #atlasLinearFilter(int, boolean)}. */
        AUTO,
        /** Nearest at any factor, over a pack's own linear request. */
        SHARP,
        /** Linear at any factor, pack request or not. */
        SMOOTH
    }

    /** Player supersample request (0 = automatic), pushed through EngineSettingsBridge. */
    private static volatile int supersampleOverride;

    /** Player filter request, pushed through EngineSettingsBridge. */
    private static volatile FontFilterRequest filterOverride = FontFilterRequest.AUTO;

    /** Player custom font file ("" = the built-in raster), pushed through EngineSettingsBridge. */
    private static volatile String customFontFile = "";

    /** The override values the most recent raster was built with; the reload gate compares them. */
    private static int builtSupersampleOverride;
    private static FontFilterRequest builtFilterOverride = FontFilterRequest.AUTO;
    private static String builtCustomFontFile = "";

    /** Pushes the player's supersample request: 0 = automatic, otherwise 1, 2 or 4. */
    public static void setSupersampleOverride(int requestedFactor) {
        supersampleOverride = requestedFactor;
    }

    /** Pushes the player's filter request; null is AUTO. */
    public static void setFilterOverride(FontFilterRequest request) {
        filterOverride = request == null ? FontFilterRequest.AUTO : request;
    }

    /** Pushes the player's custom font file; null is the built-in raster, spelled "". */
    public static void setCustomFontFile(String path) {
        customFontFile = path == null ? "" : path;
    }

    static int supersampleOverride() {
        return supersampleOverride;
    }

    static FontFilterRequest filterOverride() {
        return filterOverride;
    }

    static String customFontFile() {
        return customFontFile;
    }

    /**
     * {@return whether a resource reload must re-rasterise because the font settings the
     * current raster was built with no longer match the pushed ones}. The reload gate in
     * {@code AtlasTexture.loadTexture} skips the rasterise entirely when the packs are
     * unchanged; without this comparison a settings change would be silently ignored by
     * that skip. Pure, so the gate's contract is unit-testable.
     */
    static boolean fontSettingsReloadNeeded(int builtSupersample, FontFilterRequest builtFilter,
                                            int currentSupersample, FontFilterRequest currentFilter,
                                            String builtFontFile, String currentFontFile) {
        return builtSupersample != currentSupersample || builtFilter != currentFilter
                || !java.util.Objects.equals(
                        builtFontFile == null ? "" : builtFontFile,
                        currentFontFile == null ? "" : currentFontFile);
    }

    /**
     * {@return whether the atlas upload asks GL for linear filtering}. A supersampled atlas holds
     * interpolated texels, so it samples linearly - that is what the factor is for. At factor 1 there
     * is nothing to interpolate: linear magnification stretches every glyph edge across the GUI-scale
     * factor in device pixels (a ~3px ramp at scale 3), which is the blur issue #1179 measured, so the
     * upload stays unfiltered (nearest) exactly like vanilla's font sheets. A pack whose metrics ask
     * for linear keeps it at any factor. Pure, so the filter contract is unit-testable without a
     * resource manager.
     */
    static boolean atlasLinearFilter(int supersampleFactor, boolean packLinear) {
        return supersampleFactor > 1 || packLinear;
    }

    /**
     * {@return whether the atlas upload asks GL for linear filtering, under the player's
     * filter request}. AUTO is exactly {@link #atlasLinearFilter(int, boolean)} - the
     * behaviour PR #1278 landed. SHARP and SMOOTH are the player's explicit choice and
     * win over both the factor and the pack's own request. Pure, like the AUTO choice.
     */
    static boolean atlasLinearFilter(int supersampleFactor, boolean packLinear,
                                     FontFilterRequest request) {
        return switch (request) {
            case SHARP -> false;
            case SMOOTH -> true;
            case AUTO -> atlasLinearFilter(supersampleFactor, packLinear);
        };
    }
    private static ResourceLocation asciiSource = ASCII_LOCATION;
    private static boolean asciiLinear;

    /** Atlas pixel dimensions, as the packing planes them (page grid plus the ASCII strip). */
    private static int atlasW;
    private static int atlasH;

    /**
     * The page placement the current atlas was rasterised with (issue #429 section 11, atlas compaction). Every
     * geometry helper - {@link #unicodeUV}, {@link #asciiUV}, the page remaps and the rasteriser - reads its
     * origins from here, so a compacted atlas and its UVs cannot disagree. Null before the first build.
     */
    private static FacetFontAtlasPacking packing;

    /** The published texture object and the GL name it was given, or 0 while unbuilt. */
    private static AbstractTexture atlasTexture;
    private static int atlasName;

    /**
     * The heap bytes of the raster the atlas was last built from ({@code atlasW x atlasH x 4}). The raster
     * itself is no longer retained (item 387): its only consumer was the upload in
     * {@link AtlasTexture#loadTexture}, so what stays behind is the count, not the 69.2 MB image.
     */
    private static long atlasImageBytes;

    private static boolean buildFailed;

    /**
     * Abnormal sheet-load failures during rasterisation, counted since start: a sheet a pack ships but that
     * cannot be read or decoded, a runtime failure inside a pack's resource path, and a failed diagnostic
     * dump write. A sheet no pack ships is the expected case - {@link FileNotFoundException} from the
     * resource manager - and is neither logged nor counted: a missing page is how a pack without the full
     * unicode set says so, and its cell stays blank exactly as the per-page path drew it. Before this count
     * existed, every load site below swallowed its exceptions silently (#436), so a corrupt font PNG or an
     * I/O failure surfaced only as blank glyphs, with no log line and no number anywhere to diagnose from.
     */
    private static final AtomicInteger LOAD_FAILURES = new AtomicInteger();
    private static final AtomicInteger LOAD_FAILURES_LOGGED = new AtomicInteger();
    /** Warning lines printed for load failures; the count itself is not capped. */
    private static final int LOAD_FAILURE_LOG_LIMIT = 8;

    /** {@return how many abnormal sheet-load failures rasterisation has recorded}. */
    public static int loadFailureCount() {
        return LOAD_FAILURES.get();
    }

    /** Drops the failure counters; legs and tests use it to read a clean window. */
    static void resetLoadFailures() {
        LOAD_FAILURES.set(0);
        LOAD_FAILURES_LOGGED.set(0);
    }

    private static void noteLoadFailure(String what, Throwable failure) {
        LOAD_FAILURES.incrementAndGet();
        if (LOAD_FAILURES_LOGGED.incrementAndGet() <= LOAD_FAILURE_LOG_LIMIT) {
            System.out.println("[Facet] font atlas: failed to load " + what + ": " + failure);
        }
    }

    /** Opens one sheet's stream; {@link FileNotFoundException} from it is the expected absence case. */
    interface SheetOpener {
        InputStream open() throws IOException;
    }

    /**
     * {@return the decoded sheet behind {@code opener}, or null when there is nothing to draw}. Absence
     * ({@link FileNotFoundException}) returns null quietly; every other failure - an I/O error, a decode
     * error, undecodable bytes, a runtime failure inside a pack - is counted and warned about
     * (rate-limited) via {@link #noteLoadFailure} before returning null, so each caller's blank-cell
     * behaviour is unchanged but no longer silent.
     */
    static BufferedImage loadSheet(String what, ResourceLocation location, SheetOpener opener) {
        try (InputStream stream = opener.open()) {
            BufferedImage image = ImageIO.read(stream);
            if (image == null) {
                noteLoadFailure(what + " " + location, new IOException("undecodable image data"));
                return null;
            }
            return image;
        } catch (FileNotFoundException absent) {
            return null;
        } catch (Exception failure) {
            noteLoadFailure(what + " " + location, failure);
            return null;
        }
    }

    /**
     * {@return whether the atlas path is the active one}. When the build failed, every caller takes
     * the per-page path it took before.
     */
    public static boolean active() {
        if (buildFailed) {
            return false;
        }
        if (atlasTexture == null) {
            build();
        }
        return atlasTexture != null;
    }

    /** {@return the location {@code bindTexture} resolves the atlas under}. */
    public static ResourceLocation location() {
        return ATLAS_LOCATION;
    }

    /** Settings-only changes compare the effective raster and sampler. Resource
     * reloads still run the normal loader to pick up in-place pack edits. */
    static boolean sameFontRendering(int width, int height, int factor, boolean linear,
                                     FontFilterRequest built, int requested, FontFilterRequest filter) {
        return width > 0 && height > 0 && factor > 0
                && chooseSupersample(width / factor, height / factor, requested) == factor
                && atlasLinearFilter(factor, linear, built) == atlasLinearFilter(factor, linear, filter);
    }

    /**
     * Re-runs the built atlas texture's own load path after a font settings change
     * (issue #1562). {@code AtlasTexture.loadTexture} gates on
     * {@link #fontSettingsReloadNeeded} and the pack signature, so it re-rasterises
     * only when the pushed settings (or the packs) actually differ from the built
     * raster - and it touches no other texture, sprite or model. A no-op while the
     * atlas has not been built yet (the pushed values are picked up by the first
     * build) or while no client exists, so config-load callers stay safe.
     */
    public static void reloadFontAtlasIfBuilt() {
        if (buildFailed || atlasTexture == null) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.getResourceManager() == null) {
            return;
        }
        if (atlasTexture instanceof AtlasTexture built && built.uploaded && built.content == null
                && builtCustomFontFile.equals(customFontFile)
                && sameFontRendering(atlasW, atlasH, supersample, asciiLinear, builtFilterOverride,
                        supersampleOverride, filterOverride)) {
            builtSupersampleOverride = supersampleOverride;
            builtFilterOverride = filterOverride;
            return;
        }
        try {
            atlasTexture.loadTexture(mc.getResourceManager());
        } catch (IOException | RuntimeException failure) {
            noteLoadFailure("font atlas targeted reload", failure);
        }
    }

    /**
     * {@return the UV rectangle of unicode glyph {@code ch} in atlas space}.
     * <p>
     * The geometry is the vanilla {@code renderUnicodeChar} layout, shifted by the page's atlas origin:
     * {@code f = glyphWidth[ch] >>> 4} (the glyph's left edge inside its 16px cell),
     * {@code width = (glyphWidth[ch] & 15) + 1 - f - 0.02F} (the ink width), cell
     * {@code ((ch % 16) * 16 + f, ((ch & 255) >> 4) * 16)} inside its 256-char page, page at
     * {@code ((page & 15) * unicodeDim, (page >> 4) * unicodeDim)}.
     */
    public static void unicodeUV(char ch, byte[] glyphWidth, float[] out) {
        int i = glyphWidth[ch] & 255;
        float f = i >>> 4;
        float f1 = (i & 15) + 1;
        float f4 = f1 - f - 0.02F;
        int page = ch >> 8;
        // The page's origin in the compacted atlas: present pages are packed, absent ones share the blank cell.
        float pageX = pageOriginX(page);
        float pageY = pageOriginY(page);
        // Source texels scale by the supersampled cell size (vanilla sheet: 256). No half-texel inset
        // (issue #1179): the rasteriser's cell-clamped bilinear upscale already keeps neighbouring glyphs
        // out of an edge texel, and the inset shrank every presented glyph's UV window half a texel inside
        // its cell, so LINEAR filtering blended every edge - the same seat #1213 removed from packAsciiUV.
        // This is the path presented menu text actually takes (packAsciiUV only runs with a font pack).
        float scale = unicodeDim / 256.0F;
        float x = pageX + ((ch % 16 * 16) + f) * scale;
        float y = pageY + ((ch & 255) / 16 * 16) * scale;
        out[0] = x / atlasW;
        out[1] = y / atlasH;
        out[2] = (x + Math.max(1.0F, f4 * scale)) / atlasW;
        out[3] = (y + 15.98F * scale) / atlasH;
    }

    /** {@return the atlas-space x origin of unicode page {@code page}, from the packing that built this atlas}. */
    private static float pageOriginX(int page) {
        FacetFontAtlasPacking current = packing;
        return current != null ? current.pageOriginX(page) : (page & 15) * unicodeDim;
    }

    /** {@return the atlas-space y origin of unicode page {@code page}, from the packing that built this atlas}. */
    private static float pageOriginY(int page) {
        FacetFontAtlasPacking current = packing;
        return current != null ? current.pageOriginY(page) : (page >> 4) * unicodeDim;
    }

    /** {@return the y origin of the ASCII strip, from the packing that built this atlas}. */
    private static float asciiOriginY() {
        FacetFontAtlasPacking current = packing;
        return current != null ? current.asciiOriginY() : 16 * unicodeDim;
    }

    /**
     * {@return the UV rectangle of ASCII glyph {@code index} (the 0-255 character index into the sheet) in atlas
     * space}. The sheet is drawn at {@code (0, 16 * unicodeDim)} at {@link #asciiDim} pixels; vanilla's
     * {@code renderDefaultChar} computes texels on a 128-unit sheet, so each unit scales by
     * {@code asciiDim / 128}.
     */
    public static void asciiUV(int index, int width, float[] out) {
        float scale = asciiDim / 128.0F;
        float f = (float) width - 0.01F;
        float x = (index % 16 * 8) * scale;
        float y = asciiOriginY() + (index / 16 * 8) * scale;
        // No half-texel inset, as in unicodeUV (issue #1179): this is the UV function presented vanilla
        // menu text actually samples through - FacetFontGlyphCapture picks packAsciiUV only when a font
        // pack supplies metrics, and PackFont.metrics returns null for the vanilla sheet - so #1213's
        // packAsciiUV fix never reached the presentation. The cell-clamped rasteriser already guards
        // neighbour bleed; sample the full cell at its boundaries, as vanilla does.
        out[0] = x / atlasW;
        out[1] = y / atlasH;
        out[2] = (x + Math.max(1.0F, (f - 1.0F) * scale)) / atlasW;
        out[3] = (y + 7.99F * scale) / atlasH;
    }

    /** Coordinates for pack glyphs whose ink width is independent of the pen advance. */
    static void packAsciiUV(int index, float ink, float[] out) {
        float scale = asciiDim / 128.0F;
        float left = (index % 16 * 8) * scale;
        float top = asciiOriginY() + (index / 16 * 8) * scale;
        // No half-texel inset (issue #1179): the probe leg facet-fontsep1380-1212 showed every captured
        // pack-path vertex sat half a texel inside its cell, so LINEAR filtering blended every glyph edge
        // with its neighbour texel and the presentation blurred while the atlas itself stayed sharp.
        // Sample the full cell at its boundaries, as vanilla does on its own sheet; if neighbour bleed
        // ever needs handling, pad the cells in the atlas instead of moving the UV window.
        float inset = 0.0F;
        out[0] = (left + inset) / atlasW;
        out[1] = (top + inset) / atlasH;
        out[2] = (left + Math.max(inset, ink * scale - inset)) / atlasW;
        out[3] = (top + 7.99F * scale - inset) / atlasH;
    }

    /** {@return the advance vanilla's {@code renderUnicodeChar} returns for {@code ch}}. */
    public static float unicodeAdvance(byte[] glyphWidth, char ch) {
        int i = glyphWidth[ch] & 255;
        return ((i & 15) + 1 - (i >>> 4)) / 2.0F + 1.0F;
    }

    /**
     * Rasterises the atlas and hands it to the texture manager.
     * <p>
     * Every page that exists in the resource manager is drawn; missing pages leave their cell blank, which is exactly
     * what the per-page path drew for a glyph on an absent page. The publish goes through
     * {@code TextureManager.loadTexture} + {@code AbstractTexture.loadTexture}, so the GL name, the announce and the
     * mirror all follow the path any other texture takes.
     */
    private static void build() {
        Minecraft mc;
        try {
            mc = Minecraft.getMinecraft();
        } catch (LinkageError ignored) {
            return;
        }
        if (mc == null || mc.getResourceManager() == null) {
            return;
        }
        PackFont.Page page = FontPackResources.load(mc.getResourceManager(), ASCII_LOCATION);
        BufferedImage image = rasterise(mc, page);
        TextureManager tm = mc.getTextureManager();
        if (tm == null) {
            return;
        }
        atlasTexture = new AtlasTexture(image);
        tm.loadTexture(ATLAS_LOCATION, atlasTexture);
        atlasName = atlasTexture.getGlTextureId();
        registerAtlasRemaps();
        System.out.println("[Facet] font atlas built: " + atlasW + "x" + atlasH
                + " " + (packing != null ? packing.toString() : "packing=none")
                + " unicodeDim=" + unicodeDim + " asciiDim=" + asciiDim + " supersample=" + supersample
                + " texture=" + atlasName
                + " imageBytes=" + atlasImageBytes + " loadFailures=" + loadFailureCount()
                + " format=" + (org.soutalab.facet.vulkan.GrayAlphaImage.isGrayAlpha(image) ? "gray+alpha" : "argb"));
        if (MIRROR_FONT_ATLAS) {
            // Reproducing the tester's black screen needs a group that samples this atlas; menus that draw text through
            // the renderer's own font path have none. This hands the exact GL name to the renderer, which mirrors it the
            // way the group path would - including the whole-content upload the crash ends on.
            org.soutalab.facet.vulkan.Lane2ImmediateRecorder.facet$requestDebugMirror(atlasName);
        }
    }

    /**
     * Publishes this atlas's page rectangles to the renderer's font run keying (QUEUE 631).
     * <p>
     * The fast path above draws every glyph from the atlas, but a segment can still reach {@code FontBatch} bound
     * with a per-page texture - the window path's glyphs, interleaved with atlas segments of the same string - and
     * there the texture witness closes the run the atlas segments opened. For every page texture the texture
     * manager already holds, this registers the affine map from that page's UV space into this atlas, so the batch
     * can rewrite such a segment's UVs and key it by the atlas instead. A page the manager has not loaded yet has
     * no GL name to register; under an active atlas the vanilla body that would create it never runs, so the gap
     * is a page only another renderer created, and its segments keep the per-page keying they have today.
     * <p>
     * Called at build and again after every reload re-upload ({@link AtlasTexture#loadTexture}), because a
     * reload deletes the atlas texture and publishes a new GL name - registrations naming the old one must not
     * survive it, which the registry enforces by only honouring entries for the current atlas name.
     */
    private static void registerAtlasRemaps() {
        if (atlasName <= 0 || atlasW <= 0 || atlasH <= 0) {
            org.soutalab.facet.vulkan.FontAtlasRegistry.invalidate();
            return;
        }
        org.soutalab.facet.vulkan.FontAtlasRegistry.setCurrentAtlas(atlasName);
        Minecraft mc = Minecraft.getMinecraft();
        TextureManager tm = mc == null ? null : mc.getTextureManager();
        if (tm == null) {
            return;
        }
        for (int p = 0; p < 256; p++) {
            net.minecraft.client.renderer.texture.ITextureObject page = tm.getTexture(new ResourceLocation(
                    String.format("textures/font/unicode_page_%02x.png", p)));
            if (page != null && page.getGlTextureId() > 0) {
                org.soutalab.facet.vulkan.FontAtlasRegistry.register(page.getGlTextureId(),
                        new org.soutalab.facet.vulkan.FontAtlasRemap(atlasName,
                                (float) unicodeDim / atlasW, pageOriginX(p) / atlasW,
                                (float) unicodeDim / atlasH, pageOriginY(p) / atlasH));
            }
        }
        net.minecraft.client.renderer.texture.ITextureObject ascii = tm.getTexture(asciiSource);
        if (ascii != null && ascii.getGlTextureId() > 0) {
            org.soutalab.facet.vulkan.FontAtlasRegistry.register(ascii.getGlTextureId(),
                    new org.soutalab.facet.vulkan.FontAtlasRemap(atlasName,
                            (float) asciiDim / atlasW, 0.0F,
                            (float) asciiDim / atlasH, asciiOriginY() / atlasH));
        }
    }

    /** The unicode pages and the ASCII sheet, as the current resource packs serve them, in one image. */
    private static BufferedImage rasterise(Minecraft mc, PackFont.Page packAscii) {
        // Which pages a pack actually ships, probed without decoding: the probe opens the resource stream and
        // closes it, so a 256-page modpack pays 256 resource lookups (cheap) instead of 256 PNG decodes for
        // pages it does not have. The compacted layout is planned from this set.
        boolean[] present = new boolean[FacetFontAtlasPacking.PAGE_COUNT];
        int measuredPage = 256;
        boolean pageMeasured = false;
        builtCustomUnicode = false;
        for (int p = 0; p < 256; p++) {
            if (!unicodePagePresent(mc, p)) {
                continue;
            }
            present[p] = true;
            if (!pageMeasured) {
                BufferedImage page = loadUnicodePage(mc, p);
                if (page != null) {
                    measuredPage = page.getWidth();
                }
                pageMeasured = true;
            }
        }
        int measuredAscii = 128;
        BufferedImage asciiSheet = packAscii != null ? packAscii.image() : loadSheet("ascii sheet", ASCII_LOCATION,
                () -> mc.getResourceManager().getResource(ASCII_LOCATION).getInputStream());
        asciiSource = packAscii != null ? new ResourceLocation(ASCII_LOCATION.getNamespace(), packAscii.path())
                : ASCII_LOCATION;
        asciiLinear = packAscii != null && packAscii.metrics() != null && packAscii.metrics().linear();
        if (asciiSheet != null) {
            measuredAscii = asciiSheet.getWidth();
        }
        // 128 is the vanilla sheet size; a missing one draws a blank strip like a missing page.
        // Supersampling: plan once at source size to price the factor, then plan the atlas at the scaled cell
        // size. Every geometry helper reads unicodeDim/asciiDim, so the scaled dims are the one place the
        // factor enters the UV math (unicodeUV/asciiUV divide by the vanilla sheet size).
        FacetFontAtlasPacking sourcePlan = FacetFontAtlasPacking.plan(measuredPage, measuredAscii, present);
        supersample = chooseSupersample(sourcePlan.atlasWidth(), sourcePlan.atlasHeight(),
                supersampleOverride);
        unicodeDim = measuredPage * supersample;
        asciiDim = measuredAscii * supersample;
        // Compacted placement (issue #429 section 11): the grid is as small as the shipped pages allow, and the
        // glyphs of a page no pack ships share one blank cell instead of a reserved 256-cell grid.
        packing = FacetFontAtlasPacking.plan(unicodeDim, asciiDim, present);
        atlasW = packing.atlasWidth();
        atlasH = packing.atlasHeight();
        // The custom font (issue #1319) drives the same vector re-rasterisation the
        // probe gates, with the player's file as the glyph source instead of the AWT
        // logical font. An unset setting resolves to null without touching the disk,
        // so the default build is unchanged; a set-but-unusable file also resolves to
        // null (counted below) and the build keeps the built-in raster.
        java.awt.Font customFont = loadCustomFont(mc);
        boolean vectorFont = VECTOR_FONT || customFont != null;
        boolean vectorAscii = vectorFont && (packAscii == null || packAscii.metrics() == null);
        BufferedImage image = rasteriseGrayAlpha(mc, asciiSheet, vectorAscii, vectorFont, customFont);
        if (image == null) {
            image = rasteriseArgb(mc, asciiSheet, vectorAscii, vectorFont, customFont);
        }
        builtVectorFont = VECTOR_FONT;
        builtSupersampleOverride = supersampleOverride;
        builtFilterOverride = filterOverride;
        builtCustomFontFile = customFontFile;
        atlasImageBytes = (long) image.getColorModel().getPixelSize() / 8 * atlasW * atlasH;
        // Diagnostics: write the rasterised sheet where a probe asks for it, so "the atlas cell a glyph samples
        // holds what the resource manager served" is a picture and not an assumption.
        String dump = ATLAS_DUMP;
        if (dump != null && !dump.isEmpty()) {
            try {
                BufferedImage out = image;
                if (org.soutalab.facet.vulkan.GrayAlphaImage.isGrayAlpha(image)) {
                    // PNG writers do not know the gray+alpha model's sRGB contract; dump the ARGB equivalent.
                    out = new BufferedImage(atlasW, atlasH, BufferedImage.TYPE_INT_ARGB);
                    out.setRGB(0, 0, atlasW, atlasH, image.getRGB(0, 0, atlasW, atlasH, null, 0, atlasW), 0, atlasW);
                }
                ImageIO.write(out, "png", new java.io.File(dump));
            } catch (IOException failure) {
                // The dump is a diagnostic the operator asked for by name; failing to write it is an
                // abnormal I/O failure, counted like the sheet loads above (#436).
                noteLoadFailure("atlas dump " + dump, failure);
            }
        }
        builtPackSignature = packSignature(mc);
        builtCustomAscii = packAscii != null && packAscii.metrics() != null;
        return image;
    }

    /**
     * {@return the player's custom font, loaded from the pushed path, or null when the
     * setting is blank or the file cannot be used}. A configured-but-unusable file is
     * counted like a sheet load failure (#436), so the fallback is diagnosable instead
     * of silent; the build then proceeds with the built-in raster exactly as if the
     * setting were blank.
     */
    private static java.awt.Font loadCustomFont(Minecraft mc) {
        String configured = customFontFile;
        if (configured == null || configured.isBlank()) {
            return null;
        }
        java.nio.file.Path gameDir = mc.gameDir != null ? mc.gameDir.toPath() : null;
        java.nio.file.Path file = CustomFont.resolve(configured, gameDir);
        java.awt.Font font = file == null ? null : CustomFont.load(file);
        if (font == null) {
            noteLoadFailure("custom font " + configured,
                    new java.io.FileNotFoundException("unresolvable or unreadable font file"));
        }
        return font;
    }

    /**
     * Item 523 (361-D): the atlas as (gray, alpha) bytes - half the heap of ARGB for the same pixels, and what the
     * announced-image registry keeps resident. Only when every page is {@code unicodeDim} square, the ASCII sheet is
     * {@code asciiDim} square and every visible texel is neutral (vanilla's white glyphs); anything else returns null
     * and the caller builds the ARGB image exactly as before, so a coloured or odd-sized pack loses nothing.
     */
    /** {@return the resource location of unicode page {@code p}}. */
    private static ResourceLocation pageLocation(int p) {
        return new ResourceLocation(String.format("textures/font/unicode_page_%02x.png", p));
    }

    /** Whether the atlas raster came from a pack unicode page (alternate path or custom metrics). */
    private static boolean builtCustomUnicode;

    /**
     * {@return whether any enabled pack serves unicode page {@code p}} - at the vanilla path or at a
     * {@link PackFont} alternate ({@code mcpatcher/} / {@code optifine/}). Probing only the vanilla path
     * missed packs that ship the page solely under an alternate root (q-facet-v041-0056).
     */
    private static boolean unicodePagePresent(Minecraft mc, int p) {
        if (sheetExists(mc, pageLocation(p))) {
            return true;
        }
        for (String root : List.of("mcpatcher", "optifine")) {
            if (sheetExists(mc, new ResourceLocation(
                    String.format("%s/font/unicode_page_%02x.png", root, p)))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Loads unicode page {@code p} the way {@link PackFont} resolves the ASCII sheet: the first readable
     * alternate wins over the vanilla sheet, so a pack replacing {@code unicode_page_XX} under
     * {@code mcpatcher/font/} or {@code optifine/font/} reaches the atlas instead of being silently
     * ignored while the vanilla page shows (q-facet-v041-0056). Falls back to the counted
     * {@link #loadSheet} path when no pack page decodes.
     */
    private static BufferedImage loadUnicodePage(Minecraft mc, int p) {
        ResourceLocation pageLoc = pageLocation(p);
        PackFont.Page page = FontPackResources.load(mc.getResourceManager(), pageLoc);
        lastLoadedPageCustom = false;
        if (page != null) {
            if (!page.path().equals(pageLoc.getPath()) || page.metrics() != null) {
                builtCustomUnicode = true;
                lastLoadedPageCustom = true;
            }
            return page.image();
        }
        return loadSheet("unicode page", pageLoc,
                () -> mc.getResourceManager().getResource(pageLoc).getInputStream());
    }

    /**
     * {@return whether the resource manager serves {@code location}, without decoding it}. The stream is opened
     * and closed unused: existence is what the packing decision needs, and a missing sheet is the expected case.
     */
    private static boolean sheetExists(Minecraft mc, ResourceLocation location) {
        try (InputStream stream = mc.getResourceManager().getResource(location).getInputStream()) {
            return stream != null;
        } catch (java.io.IOException | RuntimeException absent) {
            return false;
        }
    }

    private static BufferedImage rasteriseGrayAlpha(Minecraft mc, BufferedImage ascii, boolean vectorAscii,
                                                    boolean vectorFont, java.awt.Font customFont) {
        FacetFontAtlasPacking current = packing;
        BufferedImage image = org.soutalab.facet.vulkan.GrayAlphaImage.create(atlasW, atlasH);
        for (int p = 0; p < 256; p++) {
            if (current != null && !current.shipped(p)) {
                continue;
            }
            BufferedImage page = loadUnicodePage(mc, p);
            boolean pageCustom = lastLoadedPageCustom;
            // A missing page (or a counted load failure) leaves its cell blank, like the per-page path.
            if (page != null && (page.getWidth() * supersample != unicodeDim
                    || page.getHeight() * supersample != unicodeDim
                    || !blitSupersampledGray(image, page, (int) pageOriginX(p), (int) pageOriginY(p)))) {
                return null;
            }
            if (page != null && vectorFont && !pageCustom) {
                overlayVectorGlyphs(image, page, (int) pageOriginX(p), (int) pageOriginY(p), p * 256,
                        customFont);
            }
        }
        if (ascii != null && (ascii.getWidth() * supersample != asciiDim
                || ascii.getHeight() * supersample != asciiDim
                || !blitSupersampledGray(image, ascii, 0, (int) asciiOriginY()))) {
            return null;
        }
        if (ascii != null && vectorAscii) {
            overlayVectorGlyphs(image, ascii, 0, (int) asciiOriginY(), 0, customFont);
        }
        return image;
    }

    /**
     * One axis of the supersampling reconstruction: for each destination texel, the two source texels it
     * interpolates between and the weight of the second. Source coordinates are clamped inside the glyph cell
     * (a sheet is a 16x16 grid of cells) so an edge texel never mixes in the neighbouring glyph - the UV
     * half-texel inset then only has to guard the linear filter, not the rasteriser.
     */
    private static void supersampleAxis(int srcDim, int factor, int[] lo, int[] hi, float[] weight) {
        int cells = Math.min(16, srcDim);
        for (int d = 0; d < srcDim * factor; d++) {
            float src = (d + 0.5F) / factor - 0.5F;
            // Invert floor(cell * srcDim / cells) so an uneven pack sheet
            // keeps its final partial row and column within the source bounds.
            int cell = ((d / factor + 1) * cells - 1) / srcDim;
            int cellStart = cell * srcDim / cells;
            int last = (cell + 1) * srcDim / cells - 1;
            float clamped = Math.max(cellStart, Math.min(last, src));
            int a = (int) Math.floor(clamped);
            lo[d] = a;
            hi[d] = Math.min(last, a + 1);
            weight[d] = clamped - a;
        }
    }

    /**
     * Bilinearly upscales {@code src} by {@link #supersample} into the gray+alpha atlas at ({@code x}, {@code y}),
     * interpolating premultiplied (gray*alpha, alpha) so transparent texels do not halo. Returns false - the
     * caller then builds the ARGB atlas - when a visible texel is not neutral, exactly as the 1:1 blit did.
     */
    static boolean blitSupersampledGray(BufferedImage dst, BufferedImage src, int x, int y) {
        int factor = supersample;
        if (factor == 1) {
            return org.soutalab.facet.vulkan.GrayAlphaImage.blit(dst, src, x, y);
        }
        int sw = src.getWidth();
        int sh = src.getHeight();
        if (x < 0 || y < 0 || x + sw * factor > dst.getWidth() || y + sh * factor > dst.getHeight()) {
            return false;
        }
        int[] pixels = src.getRGB(0, 0, sw, sh, null, 0, sw);
        for (int argb : pixels) {
            int a = argb >>> 24;
            if (a != 0 && (((argb >> 16) & 0xFF) != ((argb >> 8) & 0xFF)
                    || ((argb >> 8) & 0xFF) != (argb & 0xFF))) {
                return false;
            }
        }
        int[] xLo = new int[sw * factor];
        int[] xHi = new int[sw * factor];
        float[] xW = new float[sw * factor];
        int[] yLo = new int[sh * factor];
        int[] yHi = new int[sh * factor];
        float[] yW = new float[sh * factor];
        supersampleAxis(sw, factor, xLo, xHi, xW);
        supersampleAxis(sh, factor, yLo, yHi, yW);
        int[] corners = new int[4];
        float[] weights = new float[4];
        byte[] out = org.soutalab.facet.vulkan.GrayAlphaImage.data(dst);
        int stride = dst.getWidth();
        for (int dy = 0; dy < sh * factor; dy++) {
            int rowA = yLo[dy] * sw;
            int rowB = yHi[dy] * sw;
            float wy = yW[dy];
            int outRow = ((y + dy) * stride + x) * 2;
            for (int dx = 0; dx < sw * factor; dx++) {
                float wx = xW[dx];
                float alpha = 0.0F;
                float grayAlpha = 0.0F;
                corners[0] = pixels[rowA + xLo[dx]];
                corners[1] = pixels[rowA + xHi[dx]];
                corners[2] = pixels[rowB + xLo[dx]];
                corners[3] = pixels[rowB + xHi[dx]];
                weights[0] = (1 - wx) * (1 - wy);
                weights[1] = wx * (1 - wy);
                weights[2] = (1 - wx) * wy;
                weights[3] = wx * wy;
                for (int c = 0; c < 4; c++) {
                    float a = (corners[c] >>> 24) * weights[c];
                    alpha += a;
                    grayAlpha += a * (corners[c] & 0xFF);
                }
                int alphaByte = Math.round(alpha);
                out[outRow + dx * 2] = (byte) (alphaByte == 0 ? 0 : Math.round(grayAlpha / alpha));
                out[outRow + dx * 2 + 1] = (byte) alphaByte;
            }
        }
        return true;
    }

    /** The ARGB twin of {@link #blitSupersampledGray} for coloured or odd-sized pack sheets. */
    static void blitSupersampledArgb(BufferedImage dst, BufferedImage src, int x, int y) {
        int factor = supersample;
        int sw = src.getWidth();
        int sh = src.getHeight();
        int[] pixels = src.getRGB(0, 0, sw, sh, null, 0, sw);
        if (factor == 1) {
            // Match the interpolator's transparent black for invisible coloured texels.
            for (int i = 0; i < pixels.length; i++) {
                if ((pixels[i] >>> 24) == 0) pixels[i] = 0;
            }
            dst.setRGB(x, y, sw, sh, pixels, 0, sw);
            return;
        }
        int[] xLo = new int[sw * factor];
        int[] xHi = new int[sw * factor];
        float[] xW = new float[sw * factor];
        int[] yLo = new int[sh * factor];
        int[] yHi = new int[sh * factor];
        float[] yW = new float[sh * factor];
        supersampleAxis(sw, factor, xLo, xHi, xW);
        supersampleAxis(sh, factor, yLo, yHi, yW);
        int[] corners = new int[4];
        float[] weights = new float[4];
        int[] row = new int[sw * factor];
        for (int dy = 0; dy < sh * factor; dy++) {
            int rowA = yLo[dy] * sw;
            int rowB = yHi[dy] * sw;
            float wy = yW[dy];
            for (int dx = 0; dx < sw * factor; dx++) {
                float wx = xW[dx];
                corners[0] = pixels[rowA + xLo[dx]];
                corners[1] = pixels[rowA + xHi[dx]];
                corners[2] = pixels[rowB + xLo[dx]];
                corners[3] = pixels[rowB + xHi[dx]];
                weights[0] = (1 - wx) * (1 - wy);
                weights[1] = wx * (1 - wy);
                weights[2] = (1 - wx) * wy;
                weights[3] = wx * wy;
                float alpha = 0.0F;
                float red = 0, green = 0, blue = 0;
                for (int c = 0; c < 4; c++) {
                    float a = (corners[c] >>> 24) * weights[c];
                    alpha += a;
                    red += a * ((corners[c] >> 16) & 0xFF);
                    green += a * ((corners[c] >> 8) & 0xFF);
                    blue += a * (corners[c] & 0xFF);
                }
                int alphaByte = Math.round(alpha);
                row[dx] = alphaByte == 0 ? 0 : (alphaByte << 24)
                        | (Math.round(red / alpha) << 16)
                        | (Math.round(green / alpha) << 8)
                        | Math.round(blue / alpha);
            }
            dst.setRGB(x, y + dy, sw * factor, 1, row, 0, sw * factor);
        }
    }

    private static BufferedImage rasteriseArgb(Minecraft mc, BufferedImage ascii, boolean vectorAscii,
                                               boolean vectorFont, java.awt.Font customFont) {
        FacetFontAtlasPacking current = packing;
        BufferedImage image = new BufferedImage(atlasW, atlasH, BufferedImage.TYPE_INT_ARGB);
        for (int p = 0; p < 256; p++) {
            if (current != null && !current.shipped(p)) {
                continue;
            }
            BufferedImage page = loadUnicodePage(mc, p);
            boolean pageCustom = lastLoadedPageCustom;
            // A missing page (or a counted load failure) leaves its cell blank, like the per-page path.
            if (page != null) {
                blitSupersampledArgb(image, page, (int) pageOriginX(p), (int) pageOriginY(p));
                if (vectorFont && !pageCustom) {
                    overlayVectorGlyphs(image, page, (int) pageOriginX(p), (int) pageOriginY(p), p * 256,
                            customFont);
                }
            }
        }
        if (ascii != null) {
            blitSupersampledArgb(image, ascii, 0, (int) asciiOriginY());
            if (vectorAscii) {
                overlayVectorGlyphs(image, ascii, 0, (int) asciiOriginY(), 0, customFont);
            }
        }
        return image;
    }

    /**
     * The vector overlay (issue #1179): re-renders every glyph cell of one already-blitted sheet from the
     * AWT logical font at the supersampled cell size, replacing the bilinear upscale inside the cell. The
     * glyph is fitted to the ink box scanned from the bitmap sheet itself, so the cell rectangle - and with
     * it every UV and advance, which are pure functions of the sheet geometry - is exactly the bitmap one.
     * A glyph the font cannot display, whose bitmap cell scans empty, or whose render matches the font's
     * {@code .notdef} box keeps its bitmap cell untouched. Only vanilla-path sheets reach this method:
     * pack alternates and metric-carrying sheets are gated out by the callers, so a pack's own raster is
     * never whitewashed. White-on-transparent rendering keeps every visible texel neutral, so the
     * gray+alpha atlas format is preserved.
     */
    static void overlayVectorGlyphs(BufferedImage atlas, BufferedImage sheet, int originX, int originY,
                                            int firstChar) {
        overlayVectorGlyphs(atlas, sheet, originX, originY, firstChar, null);
    }

    /**
     * The overlay with an explicit glyph source: {@code prototype} is the player's
     * custom font (issue #1319), derived to the cell size; null keeps the AWT logical
     * font the probe path has always used. Everything else - eligibility, tofu
     * rejection, ink-box fitting - is the same for both sources, so a custom font
     * changes glyph shapes only, never the sheet geometry the UVs are computed from.
     */
    static void overlayVectorGlyphs(BufferedImage atlas, BufferedImage sheet, int originX, int originY,
                                            int firstChar, java.awt.Font prototype) {
        int srcCell = sheet.getWidth() / 16;
        int cellPx = srcCell * supersample;
        if (srcCell <= 0 || cellPx <= 0) {
            return;
        }
        java.awt.Font font = prototype != null
                ? prototype.deriveFont(java.awt.Font.PLAIN, (float) cellPx)
                : new java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.PLAIN, cellPx);
        // Padded temp (issue #1179): at font size cellPx the AWT ascent alone can exceed the cell
        // (size 16 -> ascent ~18), so rendering into a cell-sized image clipped every glyph's
        // bottom/descenders before placement ever saw true bounds. One cell of padding on each
        // side keeps the whole glyph; placement then aligns the true ink box into the cell.
        BufferedImage temp = new BufferedImage(cellPx * 3, cellPx * 3, BufferedImage.TYPE_INT_ARGB);
        int[] tofu = renderVectorCell(temp, font, '\uFFFF');
        int tofuW = tofu == null ? 0 : tofu[2] - tofu[0];
        int tofuH = tofu == null ? 0 : tofu[3] - tofu[1];
        boolean gray = org.soutalab.facet.vulkan.GrayAlphaImage.isGrayAlpha(atlas);
        for (int i = 0; i < 256; i++) {
            int sx = (i % 16) * srcCell;
            int sy = (i / 16) * srcCell;
            int[] ink = scanInk(sheet, sx, sy, srcCell);
            char ch = (char) (firstChar + i);
            if (!VectorGlyphRaster.eligible(font.canDisplay(ch),
                    ink == null ? 0 : ink[0], ink == null ? 0 : ink[2],
                    ink == null ? 0 : ink[1], ink == null ? 0 : ink[3])) {
                continue;
            }
            int[] bounds = renderVectorCell(temp, font, ch);
            if (bounds == null || VectorGlyphRaster.looksLikeTofu(
                    bounds[2] - bounds[0], bounds[3] - bounds[1], tofuW, tofuH)) {
                continue;
            }
            // Fit scale to the bitmap ink box, not just translation: a cellPx-sized logical font
            // is typically taller than the bitmap ink, so an unscaled glyph would overflow the
            // cell and clip. One re-render at the fitted size; placement below does the rest.
            double fit = Math.min((double) (ink[2] - ink[0]) * supersample / (bounds[2] - bounds[0]),
                    (double) (ink[3] - ink[1]) * supersample / (bounds[3] - bounds[1]));
            if (fit < 0.98) {
                java.awt.Font fitted = font.deriveFont((float) Math.max(1.0, cellPx * fit));
                int[] fittedBounds = renderVectorCell(temp, fitted, ch);
                if (fittedBounds != null) {
                    bounds = fittedBounds;
                } else {
                    bounds = renderVectorCell(temp, font, ch);
                    if (bounds == null) {
                        continue;
                    }
                }
            }
            int[] translate = VectorGlyphRaster.placement(
                    ink[0] * supersample, ink[1] * supersample, cellPx,
                    bounds[0], bounds[1], bounds[2] - bounds[0], bounds[3] - bounds[1]);
            // placement() already returns the copy offset that lands the ink box on the bitmap
            // ink box (bounds + translate == ink). Subtracting bounds again here shifted every
            // glyph up/left by its ink origin and clipped it to a sliver (issue #1179).
            int dx = originX + (i % 16) * cellPx + translate[0];
            int dy = originY + (i / 16) * cellPx + translate[1];
            replaceCell(atlas, gray, temp, originX + (i % 16) * cellPx, originY + (i / 16) * cellPx,
                    cellPx, dx, dy);
        }
    }

    /** {@return the ink box {left, top, right, bottom} of the alpha in one sheet cell, or null when empty}. */
    private static int[] scanInk(BufferedImage sheet, int x, int y, int cell) {
        int left = cell, top = cell, right = 0, bottom = 0;
        for (int py = 0; py < cell; py++) {
            for (int px = 0; px < cell; px++) {
                if ((sheet.getRGB(x + px, y + py) >>> 24) != 0) {
                    left = Math.min(left, px);
                    top = Math.min(top, py);
                    right = Math.max(right, px + 1);
                    bottom = Math.max(bottom, py + 1);
                }
            }
        }
        return right == 0 ? null : new int[] {left, top, right, bottom};
    }

    /**
     * Renders {@code ch} into {@code temp} (cleared first) at the font's natural baseline and returns its
     * ink box in temp coordinates, or null when nothing was painted.
     */
    private static int[] renderVectorCell(BufferedImage temp, java.awt.Font font, char ch) {
        java.awt.Graphics2D g = temp.createGraphics();
        try {
            g.setComposite(java.awt.AlphaComposite.Clear);
            g.fillRect(0, 0, temp.getWidth(), temp.getHeight());
            g.setComposite(java.awt.AlphaComposite.SrcOver);
            int pad = temp.getWidth() / 3;
            int baseline = pad + g.getFontMetrics(font).getAscent();
            VectorGlyphRaster.renderCell(g, font, ch, temp.getWidth(), pad, baseline);
        } finally {
            g.dispose();
        }
        return scanInk(temp, 0, 0, temp.getWidth());
    }

    /**
     * Clears one atlas cell and copies the rendered temp cell into it at ({@code dx}, {@code dy}), clipped
     * to the cell so vector ink never bleeds into a neighbour. Gray+alpha atlases receive the temp alpha
     * with a white gray byte; ARGB atlases receive the temp pixels verbatim.
     */
    private static void replaceCell(BufferedImage atlas, boolean gray, BufferedImage temp,
                                    int cellX, int cellY, int cellPx, int dx, int dy) {
        if (gray) {
            byte[] out = org.soutalab.facet.vulkan.GrayAlphaImage.data(atlas);
            int stride = atlas.getWidth();
            for (int y = 0; y < cellPx; y++) {
                int row = ((cellY + y) * stride + cellX) * 2;
                for (int x = 0; x < cellPx; x++) {
                    out[row + x * 2] = 0;
                    out[row + x * 2 + 1] = 0;
                }
            }
            for (int y = 0; y < cellPx; y++) {
                int ty = y + cellY - dy;
                if (ty < 0 || ty >= temp.getHeight()) {
                    continue;
                }
                int row = ((cellY + y) * stride + cellX) * 2;
                for (int x = 0; x < cellPx; x++) {
                    int tx = x + cellX - dx;
                    if (tx < 0 || tx >= temp.getWidth()) {
                        continue;
                    }
                    int argb = temp.getRGB(tx, ty);
                    int alpha = argb >>> 24;
                    if (alpha != 0) {
                        out[row + x * 2] = (byte) (argb & 0xFF);
                        out[row + x * 2 + 1] = (byte) alpha;
                    }
                }
            }
            return;
        }
        for (int y = 0; y < cellPx; y++) {
            for (int x = 0; x < cellPx; x++) {
                atlas.setRGB(cellX + x, cellY + y, 0);
            }
        }
        for (int y = 0; y < cellPx; y++) {
            int ty = y + cellY - dy;
            if (ty < 0 || ty >= temp.getHeight()) {
                continue;
            }
            for (int x = 0; x < cellPx; x++) {
                int tx = x + cellX - dx;
                if (tx < 0 || tx >= temp.getWidth()) {
                    continue;
                }
                int argb = temp.getRGB(tx, ty);
                if ((argb >>> 24) != 0) {
                    atlas.setRGB(cellX + x, cellY + y, argb);
                }
            }
        }
    }

    /** The vanilla atlas stays resident across a reload with no custom inputs. */
    private static String builtPackSignature;
    private static boolean builtCustomAscii;

    private static String packSignature(Minecraft mc) {
        StringBuilder signature = new StringBuilder();
        try {
            for (Object entry : mc.getResourcePackRepository().getRepositoryEntries()) {
                signature.append(((net.minecraft.client.resources.ResourcePackRepository.Entry) entry)
                        .getResourcePackName()).append('|');
            }
        } catch (RuntimeException ignored) {
            signature.append("unknown");
        }
        return signature.toString();
    }

    /** {@return the GL name the atlas texture received}, or 0 while unbuilt. */
    public static int textureName() {
        return atlasName;
    }

    /**
     * The texture object the atlas publishes under {@link #ATLAS_LOCATION}. An {@link AbstractTexture} (rather than a
     * {@code DynamicTexture}) so its {@code loadTexture} calls {@code TextureUtil.uploadTextureImageAllocate} - the
     * same entry the announce hook mirrors - with the atlas's own image.
     */
    private static final class AtlasTexture extends AbstractTexture {
        /** The raster awaiting upload, or the one a pack change just produced. Null between uploads (item 387). */
        private BufferedImage content;
        private boolean uploaded;

        private AtlasTexture(BufferedImage content) {
            this.content = content;
        }

        /** Pack reloads can edit font images in place, including when the pack's file name is unchanged. */
        @Override
        public void loadTexture(IResourceManager resourceManager) {
            Minecraft mc = Minecraft.getMinecraft();
            if (this.uploaded || this.content == null) {
                if (mc == null) return;
                PackFont.Page page = FontPackResources.load(resourceManager, ASCII_LOCATION);
                if (this.uploaded && packSignature(mc).isEmpty() && "".equals(builtPackSignature)
                        && !builtCustomAscii && !builtCustomUnicode
                        && !VectorGlyphRaster.reloadNeeded(VECTOR_FONT, builtVectorFont)
                        && !fontSettingsReloadNeeded(builtSupersampleOverride, builtFilterOverride,
                                supersampleOverride, filterOverride,
                                builtCustomFontFile, customFontFile)
                        && (page == null || page.metrics() == null)) {
                    return;
                }
                this.content = rasterise(mc, page);
            }
            org.soutalab.facet.vulkan.FontAtlasRegistry.invalidate();
            deleteGlTexture();
            this.getGlTextureId();
            // The filter follows the raster (see atlasLinearFilter): linear while the atlas is
            // supersampled or a pack asked for it, nearest at factor 1 like vanilla - unless
            // the player's filter setting rules otherwise.
            TextureUtil.uploadTextureImageAllocate(this.getGlTextureId(), this.content,
                    atlasLinearFilter(supersample, asciiLinear, filterOverride), false);
            this.uploaded = true;
            atlasName = this.getGlTextureId();
            // The re-upload published a new GL name for the same atlas; the run keying's registrations must
            // name this one, not the deleted texture (QUEUE 631).
            registerAtlasRemaps();
            // Item 387: the upload was the image's only consumer. A reload with the same packs returns at the
            // signature check above without touching the image, and a changed pack re-rasterises into a fresh
            // one - the pack signature alone carries the "do not re-rasterise" contract, so the raster itself
            // (69.2 MB of heap at vanilla page size) does not stay resident between uploads.
            this.content = null;
        }
    }
}
