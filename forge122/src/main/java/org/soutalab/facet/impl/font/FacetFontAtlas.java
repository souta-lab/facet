package org.soutalab.facet.impl.font;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.util.ResourceLocation;

import java.awt.Graphics;
import java.awt.image.BufferedImage;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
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

    /** The unicode page edge length this build measured from the resources (vanilla ships 256). */
    private static int unicodeDim = 256;

    /** The ASCII sheet edge length this build measured (vanilla ships 128). */
    private static int asciiDim = 128;

    /** Atlas pixel dimensions: 16 page columns and rows of {@link #unicodeDim}, plus the ASCII strip. */
    private static int atlasW;
    private static int atlasH;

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
        float x = (page & 15) * unicodeDim + (ch % 16 * 16) + f;
        float y = (page >> 4) * unicodeDim + (ch & 255) / 16 * 16;
        out[0] = x / atlasW;
        out[1] = y / atlasH;
        out[2] = (x + f4) / atlasW;
        out[3] = (y + 15.98F) / atlasH;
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
        float y = 16 * unicodeDim + (index / 16 * 8) * scale;
        out[0] = x / atlasW;
        out[1] = y / atlasH;
        out[2] = (x + (f - 1.0F) * scale) / atlasW;
        out[3] = (y + 7.99F * scale) / atlasH;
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
        BufferedImage image = rasterise(mc);
        TextureManager tm = mc.getTextureManager();
        if (tm == null) {
            return;
        }
        atlasTexture = new AtlasTexture(image);
        tm.loadTexture(ATLAS_LOCATION, atlasTexture);
        atlasName = atlasTexture.getGlTextureId();
        registerAtlasRemaps();
        System.out.println("[Facet] font atlas built: " + atlasW + "x" + atlasH
                + " unicodeDim=" + unicodeDim + " asciiDim=" + asciiDim + " texture=" + atlasName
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
                                (float) unicodeDim / atlasW, (float) ((p & 15) * unicodeDim) / atlasW,
                                (float) unicodeDim / atlasH, (float) ((p >> 4) * unicodeDim) / atlasH));
            }
        }
        net.minecraft.client.renderer.texture.ITextureObject ascii = tm.getTexture(
                new ResourceLocation("textures/font/ascii.png"));
        if (ascii != null && ascii.getGlTextureId() > 0) {
            org.soutalab.facet.vulkan.FontAtlasRegistry.register(ascii.getGlTextureId(),
                    new org.soutalab.facet.vulkan.FontAtlasRemap(atlasName,
                            (float) asciiDim / atlasW, 0.0F,
                            (float) asciiDim / atlasH, (float) (16 * unicodeDim) / atlasH));
        }
    }

    /** The unicode pages and the ASCII sheet, as the current resource packs serve them, in one image. */
    private static BufferedImage rasterise(Minecraft mc) {
        int measuredPage = 256;
        for (int p = 0; p < 256; p++) {
            ResourceLocation pageLoc = new ResourceLocation(
                    String.format("textures/font/unicode_page_%02x.png", p));
            BufferedImage page = loadSheet("unicode page", pageLoc,
                    () -> mc.getResourceManager().getResource(pageLoc).getInputStream());
            if (page != null) {
                measuredPage = page.getWidth();
                break;
            }
            // A page that is not there just stays blank; try the next.
        }
        int measuredAscii = 128;
        BufferedImage asciiSheet = loadSheet("ascii sheet", ASCII_LOCATION,
                () -> mc.getResourceManager().getResource(ASCII_LOCATION).getInputStream());
        if (asciiSheet != null) {
            measuredAscii = asciiSheet.getWidth();
        }
        // 128 is the vanilla sheet size; a missing one draws a blank strip like a missing page.
        unicodeDim = measuredPage;
        asciiDim = measuredAscii;
        atlasW = 16 * unicodeDim;
        atlasH = 16 * unicodeDim + asciiDim;
        BufferedImage image = rasteriseGrayAlpha(mc);
        if (image == null) {
            image = rasteriseArgb(mc);
        }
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
        return image;
    }

    /**
     * Item 523 (361-D): the atlas as (gray, alpha) bytes - half the heap of ARGB for the same pixels, and what the
     * announced-image registry keeps resident. Only when every page is {@code unicodeDim} square, the ASCII sheet is
     * {@code asciiDim} square and every visible texel is neutral (vanilla's white glyphs); anything else returns null
     * and the caller builds the ARGB image exactly as before, so a coloured or odd-sized pack loses nothing.
     */
    private static BufferedImage rasteriseGrayAlpha(Minecraft mc) {
        BufferedImage image = org.soutalab.facet.vulkan.GrayAlphaImage.create(atlasW, atlasH);
        for (int p = 0; p < 256; p++) {
            ResourceLocation pageLoc = new ResourceLocation(
                    String.format("textures/font/unicode_page_%02x.png", p));
            BufferedImage page = loadSheet("unicode page", pageLoc,
                    () -> mc.getResourceManager().getResource(pageLoc).getInputStream());
            // A missing page (or a counted load failure) leaves its cell blank, like the per-page path.
            if (page != null && (page.getWidth() != unicodeDim || page.getHeight() != unicodeDim
                    || !org.soutalab.facet.vulkan.GrayAlphaImage.blit(image, page,
                            (p & 15) * unicodeDim, (p >> 4) * unicodeDim))) {
                return null;
            }
        }
        BufferedImage ascii = loadSheet("ascii sheet", ASCII_LOCATION,
                () -> mc.getResourceManager().getResource(ASCII_LOCATION).getInputStream());
        if (ascii != null && (ascii.getWidth() != asciiDim || ascii.getHeight() != asciiDim
                || !org.soutalab.facet.vulkan.GrayAlphaImage.blit(image, ascii, 0, 16 * unicodeDim))) {
            return null;
        }
        return image;
    }

    private static BufferedImage rasteriseArgb(Minecraft mc) {
        BufferedImage image = new BufferedImage(atlasW, atlasH, BufferedImage.TYPE_INT_ARGB);
        Graphics g = image.getGraphics();
        for (int p = 0; p < 256; p++) {
            ResourceLocation pageLoc = new ResourceLocation(
                    String.format("textures/font/unicode_page_%02x.png", p));
            BufferedImage page = loadSheet("unicode page", pageLoc,
                    () -> mc.getResourceManager().getResource(pageLoc).getInputStream());
            // A missing page (or a counted load failure) leaves its cell blank, like the per-page path.
            if (page != null) {
                g.drawImage(page, (p & 15) * unicodeDim, (p >> 4) * unicodeDim, null);
            }
        }
        BufferedImage ascii = loadSheet("ascii sheet", ASCII_LOCATION,
                () -> mc.getResourceManager().getResource(ASCII_LOCATION).getInputStream());
        if (ascii != null) {
            g.drawImage(ascii, 0, 16 * unicodeDim, null);
        }
        g.dispose();
        return image;
    }

    /** The resource packs the atlas was rasterised from; a reload with the same packs keeps the uploaded atlas. */
    private static String builtPackSignature;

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

        /**
         * Called at creation and again by every resource reload (F3+T, resource pack changes). A reload used to delete
         * and re-upload the same 4096x4224 image (~200 ms of the reload, measured against Celeritas: 2240 vs 2054 ms)
         * while never picking up a new pack's fonts. Now the uploaded atlas stays when the packs are the same, and is
         * rasterised again from the current resources when they changed.
         */
        @Override
        public void loadTexture(net.minecraft.client.resources.IResourceManager resourceManager) {
            Minecraft mc = Minecraft.getMinecraft();
            if (this.uploaded && mc != null) {
                if (packSignature(mc).equals(builtPackSignature)) {
                    return;
                }
                this.content = rasterise(mc);
            }
            if (this.content == null) {
                // The retained image is dropped after every upload (below), so a load that arrives with no
                // image in hand has to rasterise first. The constructor is the only other source of an image
                // and build() always hands one over, so this is a guard, not a path.
                if (mc == null) {
                    return;
                }
                this.content = rasterise(mc);
            }
            deleteGlTexture();
            this.getGlTextureId();
            TextureUtil.uploadTextureImageAllocate(this.getGlTextureId(), this.content, false, false);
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
