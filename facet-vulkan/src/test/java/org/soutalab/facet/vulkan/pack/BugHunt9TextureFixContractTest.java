package org.soutalab.facet.vulkan.pack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.model.InternalTextureFormat;
import org.soutalab.facet.shader.model.PixelFormat;
import org.soutalab.facet.shader.model.PixelType;
import org.soutalab.facet.shader.model.TextureDefinition;
import org.soutalab.facet.shader.model.TextureType;
import org.soutalab.facet.shader.model.Tri;
import org.soutalab.facet.shader.shaderpack.ShaderPack;
import org.soutalab.facet.shader.shaderpack.ShaderProperties;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;
import org.soutalab.facet.shader.shaderpack.texture.CustomTextureData;
import org.soutalab.facet.shader.shaderpack.texture.TextureFilteringData;
import org.soutalab.facet.shader.shaderpack.texture.TextureStage;

import com.google.common.collect.ImmutableList;

/**
 * The bug-hunt-9 fix contract. BH9-1: a raw custom texture uploads in its
 * declared shape - target kind, dimensions and byte layout all come from the
 * declaration, never from a square-root guess over the content length - and a
 * declaration whose bytes cannot be materialised is refused by name into the
 * raw-refusal census instead of silently whitening. (Merge-up composition:
 * the upload machinery pinned here is main's landed rawShape/rawUploadBytes
 * form, which also widens RGB into RGBA storage under the GL fill rule; the
 * branch's verbatim-only plan was absorbed into that form, and the refusal
 * census is the branch's net-new seat wired onto it.) BH9-2: a malformed
 * texture directive (unknown or lowercase format token, non-numeric size, a
 * segment-less key, a trailing-colon resource value) drops only its own line
 * with a log record; the pack as a whole still loads.
 *
 * <p>Structural pins (AGENTS.md): the two source-reading tests below pin
 * wiring that needs a live device / full pack load to execute (uploadRaw's
 * call order into the GPU upload, and the guard seats inside directive
 * parsing); every seat reachable without a device is executed directly.
 */
class BugHunt9TextureFixContractTest {

    private static final TextureFilteringData FILTERING = new TextureFilteringData(true, true);

    private static CustomTextureData.RawData2D raw2d(int width, int height, int contentBytes,
                                                     InternalTextureFormat format,
                                                     PixelFormat pixelFormat, PixelType pixelType) {
        return new CustomTextureData.RawData2D(new byte[contentBytes], FILTERING,
                format, pixelFormat, pixelType, width, height);
    }

    // ---------------------------------------------------------------- BH9-1

    @Test
    void nonSquare2dUploadsAtItsDeclaredShape() {
        // 256x64 RGBA8: the old square guess read the 16384 texels as 128x128
        // and row-scrambled the image.
        CustomTextureData.RawData2D raw = raw2d(256, 64, 256 * 64 * 4,
                InternalTextureFormat.RGBA8, PixelFormat.RGBA, PixelType.UNSIGNED_BYTE);
        PackTextures.RawShape shape = PackTextures.rawShape(raw);
        assertEquals(new PackTextures.RawShape(TextureType.TEXTURE_2D, 256, 64, 1), shape);
        assertNotNull(PackTextures.rawUploadBytes(raw, shape),
                "a declared non-square RGBA8 shape uploads whole");
    }

    @Test
    void oneDimensionalLutKeepsItsKindAndWidth() {
        // The old form uploaded a 256-entry LUT as a 16x16 2D image under a
        // sampler1D declaration.
        CustomTextureData.RawData1D lut = new CustomTextureData.RawData1D(new byte[256 * 4],
                FILTERING, InternalTextureFormat.RGBA8, PixelFormat.RGBA,
                PixelType.UNSIGNED_BYTE, 256);
        PackTextures.RawShape shape = PackTextures.rawShape(lut);
        assertEquals(new PackTextures.RawShape(TextureType.TEXTURE_1D, 256, 1, 1), shape);
        assertNotNull(PackTextures.rawUploadBytes(lut, shape),
                "a declared 1D shape uploads as a 1D image");
    }

    @Test
    void threeDimensionalAndRectangleKeepTheirKinds() {
        CustomTextureData.RawData3D volume = new CustomTextureData.RawData3D(
                new byte[4 * 4 * 4 * 4], FILTERING, InternalTextureFormat.RGBA8,
                PixelFormat.RGBA, PixelType.UNSIGNED_BYTE, 4, 4, 4);
        assertEquals(new PackTextures.RawShape(TextureType.TEXTURE_3D, 4, 4, 4),
                PackTextures.rawShape(volume));
        assertNotNull(PackTextures.rawUploadBytes(volume, PackTextures.rawShape(volume)),
                "a declared 3D shape uploads");

        CustomTextureData.RawDataRect rect = new CustomTextureData.RawDataRect(
                new byte[100 * 50 * 4], FILTERING, InternalTextureFormat.RGBA8,
                PixelFormat.RGBA, PixelType.UNSIGNED_BYTE, 100, 50);
        assertEquals(new PackTextures.RawShape(TextureType.TEXTURE_RECTANGLE, 100, 50, 1),
                PackTextures.rawShape(rect));
        assertNotNull(PackTextures.rawUploadBytes(rect, PackTextures.rawShape(rect)),
                "a declared rectangle shape uploads");
    }

    @Test
    void nonRgba8FormatsUploadWhenTheLayoutMatches() {
        // Every one of these went 1x1 white under the old RGBA8-only gate.
        CustomTextureData.RawData2D r8 = raw2d(64, 32, 64 * 32,
                InternalTextureFormat.R8, PixelFormat.RED, PixelType.UNSIGNED_BYTE);
        assertNotNull(PackTextures.rawUploadBytes(r8, PackTextures.rawShape(r8)),
                "R8 uploads");

        CustomTextureData.RawData2D halfFloat = raw2d(8, 8, 8 * 8 * 8,
                InternalTextureFormat.RGBA16F, PixelFormat.RGBA, PixelType.HALF_FLOAT);
        assertNotNull(PackTextures.rawUploadBytes(halfFloat, PackTextures.rawShape(halfFloat)),
                "RGBA16F uploads");

        CustomTextureData.RawData2D floatR = raw2d(16, 16, 16 * 16 * 4,
                InternalTextureFormat.R32F, PixelFormat.RED, PixelType.FLOAT);
        assertNotNull(PackTextures.rawUploadBytes(floatR, PackTextures.rawShape(floatR)),
                "R32F uploads");

        CustomTextureData.RawData2D packed = raw2d(4, 4, 4 * 4 * 2,
                InternalTextureFormat.RGB565, PixelFormat.RGB, PixelType.UNSIGNED_SHORT_5_6_5);
        assertNotNull(PackTextures.rawUploadBytes(packed, PackTextures.rawShape(packed)),
                "a packed layout uploads");
    }

    @Test
    void rgbIntoRgbaStorageWidensWithTheGlFillRule() {
        // RGB data (3 bytes/texel) into the RGBA8-aliased RGB8 storage: the
        // branch's verbatim-only plan refused this declaration; main's landed
        // form widens it under the GL fill rule (missing alpha is 1), which
        // the merge-up kept. The widened bytes are pinned here instead.
        CustomTextureData.RawData2D raw = raw2d(2, 1, 2 * 3,
                InternalTextureFormat.RGB8, PixelFormat.RGB, PixelType.UNSIGNED_BYTE);
        byte[] upload = PackTextures.rawUploadBytes(raw, PackTextures.rawShape(raw));
        assertNotNull(upload, "RGB widens into RGBA storage");
        assertEquals(2 * 4, upload.length);
        assertEquals((byte) 0xFF, upload[3], "the gained alpha is opaque");
        assertEquals((byte) 0xFF, upload[7], "the gained alpha is opaque");
    }

    @Test
    void swappedComponentOrderIsRefusedNotScrambled() {
        // BGRA client bytes against an RGBA internal format: the declared
        // arrangement is not the format's own pixel format, so the bytes
        // cannot be taken as the format's texels.
        CustomTextureData.RawData2D raw = raw2d(4, 4, 4 * 4 * 4,
                InternalTextureFormat.RGBA8, PixelFormat.BGRA, PixelType.UNSIGNED_BYTE);
        assertNull(PackTextures.rawUploadBytes(raw, PackTextures.rawShape(raw)),
                "a swapped component order is refused");
    }

    @Test
    void contentLengthAndDimensionsAreValidated() {
        CustomTextureData.RawData2D shortContent = raw2d(64, 64, 100,
                InternalTextureFormat.RGBA8, PixelFormat.RGBA, PixelType.UNSIGNED_BYTE);
        assertNull(PackTextures.rawUploadBytes(shortContent,
                        PackTextures.rawShape(shortContent)),
                "content shorter than the declared shape is refused");

        CustomTextureData.RawData2D zeroWidth = raw2d(0, 64, 0,
                InternalTextureFormat.RGBA8, PixelFormat.RGBA, PixelType.UNSIGNED_BYTE);
        assertNull(PackTextures.rawUploadBytes(zeroWidth, PackTextures.rawShape(zeroWidth)),
                "a non-positive dimension is refused");
    }

    @Test
    void refusalIsRecordedByNameInTheCensusAndSummary() {
        long before = PackTextures.rawRefusals();
        PackTextures.noteRawRefusal("bh9contracttex", "contract reason");
        assertEquals(before + 1, PackTextures.rawRefusals(),
                "every refusal advances the census count");
        assertTrue(PackTextures.rawRefusalNames().stream()
                        .anyMatch(entry -> entry.contains("bh9contracttex")),
                "the refusal is recorded under the texture's name: "
                        + PackTextures.rawRefusalNames());

        String summary = ShaderPackRuntime.verifySummary();
        assertTrue(summary.contains(" packRawRefusals=" + PackTextures.rawRefusals()),
                "the summary prints the refusal count: " + summary);
        assertTrue(summary.contains(" packRawRefusalNames=" + PackTextures.rawRefusalNames()),
                "the summary prints the refused names: " + summary);
    }

    @Test
    void uploadRawDerivesFromTheDeclaration() throws IOException {
        String textures = source("org/soutalab/facet/vulkan/pack/PackTextures.java");
        assertTrue(textures.contains("RawShape shape = rawShape(raw);"),
                "uploadRaw derives its shape from the declaration");
        assertTrue(textures.contains("byte[] upload = rawUploadBytes(raw, shape);"),
                "uploadRaw materialises the declared bytes from the shape");
        assertFalse(textures.contains("Math.sqrt"),
                "the square-root shape guess is gone");
        assertTrue(textures.contains("uploadRaw(entry.getKey(), raw)"),
                "the load seat passes the texture's name for the census");
        assertTrue(textures.contains("noteRawRefusal(name, rawRefusalReason(raw, shape))"),
                "a refused declaration is recorded by name before falling back");
    }

    // ---------------------------------------------------------------- BH9-2

    private static ShaderProperties properties(Path tempDir, String contents) {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        return new ShaderProperties(contents, new ShaderPackOptions(graph, Map.of()),
                List.of(), () -> false);
    }

    @Test
    void brokenRawLinesDropOnlyThemselves(@TempDir Path tempDir) {
        ShaderProperties properties = properties(tempDir, """
                texture.composite.lower=tex/lut.raw texture_2d rgba8 256 256 rgba unsigned_byte
                texture.composite.badformat=tex/bad.raw TEXTURE_2D NOT_A_FORMAT 64 64 RGBA UNSIGNED_BYTE
                texture.composite.badsize=tex/bad2.raw TEXTURE_2D RGBA8 abc 64 RGBA UNSIGNED_BYTE
                texture.composite.upper=tex/lut2.raw TEXTURE_2D RGBA8 128 128 RGBA UNSIGNED_BYTE
                """);

        // The lowercase line parses (case-normalised like the customTexture.
        // path); the two broken lines are gone; the valid lines survive with
        // their declared sizes intact. Construction itself not throwing is
        // the primary assertion - the old form threw out of the constructor.
        assertEquals(2, properties.getIrisCustomTextures().size(),
                "only the two valid raw definitions survive: "
                        + properties.getIrisCustomTextures().keySet());
        String lowerName = properties.getCustomTexturePatching().get(
                new Tri<>("lower", TextureType.TEXTURE_2D, TextureStage.COMPOSITE_AND_FINAL));
        assertNotNull(lowerName, "the lowercase raw line registers a patching entry");
        TextureDefinition lower = properties.getIrisCustomTextures().get(lowerName);
        assertTrue(lower instanceof TextureDefinition.RawDefinition,
                "the lowercase line stored a raw definition");
        assertEquals(256, ((TextureDefinition.RawDefinition) lower).getSizeX());
        assertEquals(256, ((TextureDefinition.RawDefinition) lower).getSizeY());
        assertNotNull(properties.getCustomTexturePatching().get(
                        new Tri<>("upper", TextureType.TEXTURE_2D, TextureStage.COMPOSITE_AND_FINAL)),
                "the valid line after the broken ones still registers");
        assertNull(properties.getCustomTexturePatching().get(
                        new Tri<>("badformat", TextureType.TEXTURE_2D, TextureStage.COMPOSITE_AND_FINAL)),
                "the unknown-format line registered nothing");
        assertNull(properties.getCustomTexturePatching().get(
                        new Tri<>("badsize", TextureType.TEXTURE_2D, TextureStage.COMPOSITE_AND_FINAL)),
                "the non-numeric-size line registered nothing");
    }

    @Test
    void segmentlessTextureKeyIsSkipped(@TempDir Path tempDir) {
        // texture.<stage> with no sampler segment used to throw
        // StringIndexOutOfBoundsException out of handleTwoArgDirective.
        ShaderProperties properties = properties(tempDir, """
                texture.composite=tex/whatever.png
                texture.composite.colortex7=tex/dirt.png
                """);
        assertNotNull(properties.getCustomTexturePatching().get(
                        new Tri<>("colortex7", TextureType.TEXTURE_2D, TextureStage.COMPOSITE_AND_FINAL)),
                "the well-formed line after the segment-less key still registers");
    }

    @Test
    void directiveParsingSeatsAreGuarded() throws IOException {
        String properties = source("org/soutalab/facet/shader/shaderpack/ShaderProperties.java");
        int helper = properties.indexOf("private static void handleTwoArgDirective");
        int guard = properties.indexOf("endOfPassIndex < 0", helper);
        assertTrue(helper >= 0 && guard > helper,
                "handleTwoArgDirective guards the missing second segment");
        assertFalse(properties.contains("orElseThrow(IllegalArgumentException::new)"),
                "the texture. raw branch no longer throws on unknown formats");

        String pack = source("org/soutalab/facet/shader/shaderpack/ShaderPack.java");
        int readTexture = pack.indexOf("public CustomTextureData readTexture(Path root, String path)");
        int colonGuard = pack.indexOf("resourceParts.length < 2", readTexture);
        assertTrue(readTexture >= 0 && colonGuard > readTexture,
                "readTexture guards the trailing-colon split before indexing parts[1]");
    }

    @Test
    void refusalReasonNamesTheFirstFailingGate() throws Exception {
        Method reason = PackTextures.class.getDeclaredMethod("rawRefusalReason",
                CustomTextureData.RawData.class, PackTextures.RawShape.class);
        reason.setAccessible(true);

        CustomTextureData.RawData2D swapped = raw2d(4, 4, 4 * 4 * 4,
                InternalTextureFormat.RGBA8, PixelFormat.BGRA, PixelType.UNSIGNED_BYTE);
        String swappedReason = (String) reason.invoke(null, swapped,
                PackTextures.rawShape(swapped));
        assertTrue(swappedReason.contains("BGRA") && swappedReason.contains("RGBA"),
                "component-order refusal names both formats: " + swappedReason);

        CustomTextureData.RawData2D zeroWidth = raw2d(0, 64, 0,
                InternalTextureFormat.RGBA8, PixelFormat.RGBA, PixelType.UNSIGNED_BYTE);
        String zeroReason = (String) reason.invoke(null, zeroWidth,
                PackTextures.rawShape(zeroWidth));
        assertTrue(zeroReason.contains("positive") && zeroReason.contains("0x64x1"),
                "dimension refusal names the shape: " + zeroReason);

        CustomTextureData.RawData2D shortContent = raw2d(64, 64, 100,
                InternalTextureFormat.RGBA8, PixelFormat.RGBA, PixelType.UNSIGNED_BYTE);
        String shortReason = (String) reason.invoke(null, shortContent,
                PackTextures.rawShape(shortContent));
        assertTrue(shortReason.contains("100 bytes") && shortReason.contains("64x64x1"),
                "length refusal names content and shape: " + shortReason);

        // Gate order: a swapped format with also-short content reports the
        // format gate first, matching rawUploadBytes' check order.
        CustomTextureData.RawData2D both = raw2d(64, 64, 100,
                InternalTextureFormat.RGBA8, PixelFormat.BGRA, PixelType.UNSIGNED_BYTE);
        String bothReason = (String) reason.invoke(null, both, PackTextures.rawShape(both));
        assertTrue(bothReason.contains("BGRA"),
                "the first failing gate wins: " + bothReason);
    }

    @Test
    void trailingColonResourceValueFailsAsOrdinaryMissingFile(@TempDir Path tempDir)
            throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        ShaderPack pack = new ShaderPack(shaders, Map.of(), List.of());
        // "minecraft:" splits to one part; the guard treats it as a plain
        // pack path, so the read fails as an ordinary missing-file
        // IOException callers skip per-texture - never the
        // ArrayIndexOutOfBoundsException that killed the whole pack load.
        // On Windows the colon also makes the plain path itself invalid;
        // either failure is a per-texture read failure, not the indexing
        // crash. (InvalidPathException is a RuntimeException, so callers
        // catching only IOException would still see it on Windows.)
        Exception failure = assertThrows(Exception.class,
                () -> pack.readTexture(tempDir, "minecraft:"));
        assertFalse(failure instanceof ArrayIndexOutOfBoundsException,
                "the trailing colon must not index past the split: " + failure);
        // A well-formed resource location still resolves to its marker.
        CustomTextureData marker = pack.readTexture(tempDir, "minecraft:dynamic/lightmap_1");
        assertTrue(marker instanceof CustomTextureData.LightmapMarker,
                "the lightmap resource location keeps its marker seat");
    }

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
    }
}
