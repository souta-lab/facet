/*
 * Derived from Iris / Angelica shader pack interpreter (LGPL-3.0).
 * Adapted natively for Facet Vulkan 1.3 with direct VkFormat mapping.
 */
package org.soutalab.facet.shader.model;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL41;
import org.lwjgl.vulkan.VK10;

import java.util.Optional;

public enum InternalTextureFormat {
    // Default
    RGBA(GL11.GL_RGBA, GlVersion.GL_11, PixelFormat.RGBA, VK10.VK_FORMAT_R8G8B8A8_UNORM),
    // 8-bit normalized
    R8(GL30.GL_R8, GlVersion.GL_30, PixelFormat.RED, VK10.VK_FORMAT_R8_UNORM),
    RG8(GL30.GL_RG8, GlVersion.GL_30, PixelFormat.RG, VK10.VK_FORMAT_R8G8_UNORM),
    RGB8(GL11.GL_RGB8, GlVersion.GL_11, PixelFormat.RGB, VK10.VK_FORMAT_R8G8B8A8_UNORM),
    RGBA8(GL11.GL_RGBA8, GlVersion.GL_11, PixelFormat.RGBA, VK10.VK_FORMAT_R8G8B8A8_UNORM),
    // 8-bit signed normalized
    R8_SNORM(GL31.GL_R8_SNORM, GlVersion.GL_31, PixelFormat.RED, VK10.VK_FORMAT_R8_SNORM),
    RG8_SNORM(GL31.GL_RG8_SNORM, GlVersion.GL_31, PixelFormat.RG, VK10.VK_FORMAT_R8G8_SNORM),
    RGB8_SNORM(GL31.GL_RGB8_SNORM, GlVersion.GL_31, PixelFormat.RGB, VK10.VK_FORMAT_R8G8B8A8_SNORM),
    RGBA8_SNORM(GL31.GL_RGBA8_SNORM, GlVersion.GL_31, PixelFormat.RGBA, VK10.VK_FORMAT_R8G8B8A8_SNORM),
    // 16-bit normalized
    R16(GL30.GL_R16, GlVersion.GL_30, PixelFormat.RED, VK10.VK_FORMAT_R16_UNORM),
    RG16(GL30.GL_RG16, GlVersion.GL_30, PixelFormat.RG, VK10.VK_FORMAT_R16G16_UNORM),
    RGB16(GL11.GL_RGB16, GlVersion.GL_11, PixelFormat.RGB, VK10.VK_FORMAT_R16G16B16A16_UNORM),
    RGBA16(GL11.GL_RGBA16, GlVersion.GL_11, PixelFormat.RGBA, VK10.VK_FORMAT_R16G16B16A16_UNORM),
    // 16-bit signed normalized
    R16_SNORM(GL31.GL_R16_SNORM, GlVersion.GL_31, PixelFormat.RED, VK10.VK_FORMAT_R16_SNORM),
    RG16_SNORM(GL31.GL_RG16_SNORM, GlVersion.GL_31, PixelFormat.RG, VK10.VK_FORMAT_R16G16_SNORM),
    RGB16_SNORM(GL31.GL_RGB16_SNORM, GlVersion.GL_31, PixelFormat.RGB, VK10.VK_FORMAT_R16G16B16A16_SNORM),
    RGBA16_SNORM(GL31.GL_RGBA16_SNORM, GlVersion.GL_31, PixelFormat.RGBA, VK10.VK_FORMAT_R16G16B16A16_SNORM),
    // 16-bit float
    R16F(GL30.GL_R16F, GlVersion.GL_30, PixelFormat.RED, VK10.VK_FORMAT_R16_SFLOAT),
    RG16F(GL30.GL_RG16F, GlVersion.GL_30, PixelFormat.RG, VK10.VK_FORMAT_R16G16_SFLOAT),
    RGB16F(GL30.GL_RGB16F, GlVersion.GL_30, PixelFormat.RGB, VK10.VK_FORMAT_R16G16B16A16_SFLOAT),
    RGBA16F(GL30.GL_RGBA16F, GlVersion.GL_30, PixelFormat.RGBA, VK10.VK_FORMAT_R16G16B16A16_SFLOAT),
    // 32-bit float
    R32F(GL30.GL_R32F, GlVersion.GL_30, PixelFormat.RED, VK10.VK_FORMAT_R32_SFLOAT),
    RG32F(GL30.GL_RG32F, GlVersion.GL_30, PixelFormat.RG, VK10.VK_FORMAT_R32G32_SFLOAT),
    RGB32F(GL30.GL_RGB32F, GlVersion.GL_30, PixelFormat.RGB, VK10.VK_FORMAT_R32G32B32A32_SFLOAT),
    RGBA32F(GL30.GL_RGBA32F, GlVersion.GL_30, PixelFormat.RGBA, VK10.VK_FORMAT_R32G32B32A32_SFLOAT),
    // 8-bit integer
    R8I(GL30.GL_R8I, GlVersion.GL_30, PixelFormat.RED_INTEGER, VK10.VK_FORMAT_R8_SINT),
    RG8I(GL30.GL_RG8I, GlVersion.GL_30, PixelFormat.RG_INTEGER, VK10.VK_FORMAT_R8G8_SINT),
    RGB8I(GL30.GL_RGB8I, GlVersion.GL_30, PixelFormat.RGB_INTEGER, VK10.VK_FORMAT_R8G8B8A8_SINT),
    RGBA8I(GL30.GL_RGBA8I, GlVersion.GL_30, PixelFormat.RGBA_INTEGER, VK10.VK_FORMAT_R8G8B8A8_SINT),
    // 8-bit unsigned integer
    R8UI(GL30.GL_R8UI, GlVersion.GL_30, PixelFormat.RED_INTEGER, VK10.VK_FORMAT_R8_UINT),
    RG8UI(GL30.GL_RG8UI, GlVersion.GL_30, PixelFormat.RG_INTEGER, VK10.VK_FORMAT_R8G8_UINT),
    RGB8UI(GL30.GL_RGB8UI, GlVersion.GL_30, PixelFormat.RGB_INTEGER, VK10.VK_FORMAT_R8G8B8A8_UINT),
    RGBA8UI(GL30.GL_RGBA8UI, GlVersion.GL_30, PixelFormat.RGBA_INTEGER, VK10.VK_FORMAT_R8G8B8A8_UINT),
    // 16-bit integer
    R16I(GL30.GL_R16I, GlVersion.GL_30, PixelFormat.RED_INTEGER, VK10.VK_FORMAT_R16_SINT),
    RG16I(GL30.GL_RG16I, GlVersion.GL_30, PixelFormat.RG_INTEGER, VK10.VK_FORMAT_R16G16_SINT),
    RGB16I(GL30.GL_RGB16I, GlVersion.GL_30, PixelFormat.RGB_INTEGER, VK10.VK_FORMAT_R16G16B16A16_SINT),
    RGBA16I(GL30.GL_RGBA16I, GlVersion.GL_30, PixelFormat.RGBA_INTEGER, VK10.VK_FORMAT_R16G16B16A16_SINT),
    // 16-bit unsigned integer
    R16UI(GL30.GL_R16UI, GlVersion.GL_30, PixelFormat.RED_INTEGER, VK10.VK_FORMAT_R16_UINT),
    RG16UI(GL30.GL_RG16UI, GlVersion.GL_30, PixelFormat.RG_INTEGER, VK10.VK_FORMAT_R16G16_UINT),
    RGB16UI(GL30.GL_RGB16UI, GlVersion.GL_30, PixelFormat.RGB_INTEGER, VK10.VK_FORMAT_R16G16B16A16_UINT),
    RGBA16UI(GL30.GL_RGBA16UI, GlVersion.GL_30, PixelFormat.RGBA_INTEGER, VK10.VK_FORMAT_R16G16B16A16_UINT),
    // 32-bit integer
    R32I(GL30.GL_R32I, GlVersion.GL_30, PixelFormat.RED_INTEGER, VK10.VK_FORMAT_R32_SINT),
    RG32I(GL30.GL_RG32I, GlVersion.GL_30, PixelFormat.RG_INTEGER, VK10.VK_FORMAT_R32G32_SINT),
    RGB32I(GL30.GL_RGB32I, GlVersion.GL_30, PixelFormat.RGB_INTEGER, VK10.VK_FORMAT_R32G32B32A32_SINT),
    RGBA32I(GL30.GL_RGBA32I, GlVersion.GL_30, PixelFormat.RGBA_INTEGER, VK10.VK_FORMAT_R32G32B32A32_SINT),
    // 32-bit unsigned integer
    R32UI(GL30.GL_R32UI, GlVersion.GL_30, PixelFormat.RED_INTEGER, VK10.VK_FORMAT_R32_UINT),
    RG32UI(GL30.GL_RG32UI, GlVersion.GL_30, PixelFormat.RG_INTEGER, VK10.VK_FORMAT_R32G32_UINT),
    RGB32UI(GL30.GL_RGB32UI, GlVersion.GL_30, PixelFormat.RGB_INTEGER, VK10.VK_FORMAT_R32G32B32A32_UINT),
    RGBA32UI(GL30.GL_RGBA32UI, GlVersion.GL_30, PixelFormat.RGBA_INTEGER, VK10.VK_FORMAT_R32G32B32A32_UINT),
    // 2-bit / 4-bit normalized
    RGBA2(GL11.GL_RGBA2, GlVersion.GL_11, PixelFormat.RGBA, VK10.VK_FORMAT_R8G8B8A8_UNORM),
    RGBA4(GL11.GL_RGBA4, GlVersion.GL_11, PixelFormat.RGBA, VK10.VK_FORMAT_R4G4B4A4_UNORM_PACK16),
    // Mixed
    R3_G3_B2(GL11.GL_R3_G3_B2, GlVersion.GL_11, PixelFormat.RGB, VK10.VK_FORMAT_R8G8B8A8_UNORM),
    RGB5_A1(GL11.GL_RGB5_A1, GlVersion.GL_11, PixelFormat.RGBA, VK10.VK_FORMAT_R5G5B5A1_UNORM_PACK16),
    RGB565(GL41.GL_RGB565, GlVersion.GL_41, PixelFormat.RGB, VK10.VK_FORMAT_R5G6B5_UNORM_PACK16),
    RGB10_A2(GL11.GL_RGB10_A2, GlVersion.GL_11, PixelFormat.RGBA, VK10.VK_FORMAT_A2B10G10R10_UNORM_PACK32),
    RGB10_A2UI(GL33.GL_RGB10_A2UI, GlVersion.GL_33, PixelFormat.RGBA_INTEGER, VK10.VK_FORMAT_A2B10G10R10_UINT_PACK32),
    R11F_G11F_B10F(GL30.GL_R11F_G11F_B10F, GlVersion.GL_30, PixelFormat.RGB, VK10.VK_FORMAT_B10G11R11_UFLOAT_PACK32),
    RGB9_E5(GL30.GL_RGB9_E5, GlVersion.GL_30, PixelFormat.RGB, VK10.VK_FORMAT_E5B9G9R9_UFLOAT_PACK32);

    private final int glFormat;
    private final GlVersion minimumGlVersion;
    private final PixelFormat expectedPixelFormat;
    private final int vkFormat;

    InternalTextureFormat(int glFormat, GlVersion minimumGlVersion, PixelFormat expectedPixelFormat, int vkFormat) {
        this.glFormat = glFormat;
        this.minimumGlVersion = minimumGlVersion;
        this.expectedPixelFormat = expectedPixelFormat;
        this.vkFormat = vkFormat;
    }

    public static Optional<InternalTextureFormat> fromString(String name) {
        if (name == null) {
            return Optional.empty();
        }

        // Format tokens are fixed known names, recognised in any ASCII
        // case: GAUX4FORMAT and the shaders.properties texture entries
        // already upper-case before lookup, so a const directive written
        // colortex0Format = rgba16f names the same format, not an
        // unknown one to warn about and ignore. The upper-casing is
        // ASCII-only, because String.toUpperCase also folds Unicode
        // case: a long-s or dotless-i spelling landed as the canonical
        // format instead of refusing as unknown like any mistyped one.
        // Exact switch instead of valueOf in a try/catch: a mistyped
        // spelling refuses as empty without throwing and catching an
        // IllegalArgumentException first. Only the canonical names
        // resolve, exactly as valueOf resolved them.
        return switch (asciiUpperCase(name)) {
            case "RGBA" -> Optional.of(RGBA);
            case "R8" -> Optional.of(R8);
            case "RG8" -> Optional.of(RG8);
            case "RGB8" -> Optional.of(RGB8);
            case "RGBA8" -> Optional.of(RGBA8);
            case "R8_SNORM" -> Optional.of(R8_SNORM);
            case "RG8_SNORM" -> Optional.of(RG8_SNORM);
            case "RGB8_SNORM" -> Optional.of(RGB8_SNORM);
            case "RGBA8_SNORM" -> Optional.of(RGBA8_SNORM);
            case "R16" -> Optional.of(R16);
            case "RG16" -> Optional.of(RG16);
            case "RGB16" -> Optional.of(RGB16);
            case "RGBA16" -> Optional.of(RGBA16);
            case "R16_SNORM" -> Optional.of(R16_SNORM);
            case "RG16_SNORM" -> Optional.of(RG16_SNORM);
            case "RGB16_SNORM" -> Optional.of(RGB16_SNORM);
            case "RGBA16_SNORM" -> Optional.of(RGBA16_SNORM);
            case "R16F" -> Optional.of(R16F);
            case "RG16F" -> Optional.of(RG16F);
            case "RGB16F" -> Optional.of(RGB16F);
            case "RGBA16F" -> Optional.of(RGBA16F);
            case "R32F" -> Optional.of(R32F);
            case "RG32F" -> Optional.of(RG32F);
            case "RGB32F" -> Optional.of(RGB32F);
            case "RGBA32F" -> Optional.of(RGBA32F);
            case "R8I" -> Optional.of(R8I);
            case "RG8I" -> Optional.of(RG8I);
            case "RGB8I" -> Optional.of(RGB8I);
            case "RGBA8I" -> Optional.of(RGBA8I);
            case "R8UI" -> Optional.of(R8UI);
            case "RG8UI" -> Optional.of(RG8UI);
            case "RGB8UI" -> Optional.of(RGB8UI);
            case "RGBA8UI" -> Optional.of(RGBA8UI);
            case "R16I" -> Optional.of(R16I);
            case "RG16I" -> Optional.of(RG16I);
            case "RGB16I" -> Optional.of(RGB16I);
            case "RGBA16I" -> Optional.of(RGBA16I);
            case "R16UI" -> Optional.of(R16UI);
            case "RG16UI" -> Optional.of(RG16UI);
            case "RGB16UI" -> Optional.of(RGB16UI);
            case "RGBA16UI" -> Optional.of(RGBA16UI);
            case "R32I" -> Optional.of(R32I);
            case "RG32I" -> Optional.of(RG32I);
            case "RGB32I" -> Optional.of(RGB32I);
            case "RGBA32I" -> Optional.of(RGBA32I);
            case "R32UI" -> Optional.of(R32UI);
            case "RG32UI" -> Optional.of(RG32UI);
            case "RGB32UI" -> Optional.of(RGB32UI);
            case "RGBA32UI" -> Optional.of(RGBA32UI);
            case "RGBA2" -> Optional.of(RGBA2);
            case "RGBA4" -> Optional.of(RGBA4);
            case "R3_G3_B2" -> Optional.of(R3_G3_B2);
            case "RGB5_A1" -> Optional.of(RGB5_A1);
            case "RGB565" -> Optional.of(RGB565);
            case "RGB10_A2" -> Optional.of(RGB10_A2);
            case "RGB10_A2UI" -> Optional.of(RGB10_A2UI);
            case "R11F_G11F_B10F" -> Optional.of(R11F_G11F_B10F);
            case "RGB9_E5" -> Optional.of(RGB9_E5);
            default -> Optional.empty();
        };
    }

    // Package-private so the contract test can pin the no-allocation
    // ruling. Canonical format tokens are already upper-case (and the
    // shaders.properties seats upper-case before lookup), but the old
    // body built a StringBuilder and a fresh String for every lookup
    // regardless. Scan first and hand the input back unchanged when no
    // ASCII lower-case is present; strings are immutable, so sharing
    // the instance cannot move the exact-switch lookup. Only a lower/mixed
    // spelling pays for the folded copy, seeded with the prefix
    // already scanned.
    static String asciiUpperCase(String name) {
        int firstLower = -1;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c >= 'a' && c <= 'z') {
                firstLower = i;
                break;
            }
        }
        if (firstLower < 0) {
            return name;
        }
        final StringBuilder builder = new StringBuilder(name.length());
        builder.append(name, 0, firstLower);
        for (int i = firstLower; i < name.length(); i++) {
            final char c = name.charAt(i);
            builder.append(c >= 'a' && c <= 'z' ? (char) (c - ('a' - 'A')) : c);
        }
        return builder.toString();
    }

    public int getGlFormat() {
        return glFormat;
    }

    public int getVkFormat() {
        return vkFormat;
    }

    public PixelFormat getPixelFormat() {
        return expectedPixelFormat;
    }

    public GlVersion getMinimumGlVersion() {
        return minimumGlVersion;
    }

    public InternalTextureFormat getColorRenderableFallback() {
        return switch (this) {
            case RGB8 -> RGBA8;
            case RGB16 -> RGBA16;
            case RGB16F -> RGBA16F;
            case RGB32F -> RGBA32F;
            case RGB8_SNORM -> RGBA8_SNORM;
            case RGB16_SNORM -> RGBA16_SNORM;
            default -> this;
        };
    }
}
