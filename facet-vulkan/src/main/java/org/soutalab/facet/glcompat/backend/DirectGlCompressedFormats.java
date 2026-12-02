package org.soutalab.facet.glcompat.backend;

/**
 * The block-compressed texture formats the direct-GL converter serves (R-356): the GL
 * compressed internal formats whose Vulkan counterparts are the core BC formats, with
 * the byte size of one 4x4 block each. The mapping is the whole of the converter's BC
 * knowledge on the store side - a GL internal format absent from this table is not a
 * format the converter mis-serves, it is one it refuses counted, the disposition every
 * unserved texture shape already takes.
 * <p>
 * The Vulkan values are VkFormat enum values (BC1_RGB_UNORM_BLOCK = 131 and its
 * neighbours), carried as plain ints: facet-core's sink contract carries formats
 * opaquely, and this table is where the GL-to-Vulkan translation is written down.
 * <p>
 * The sink side needs only the block size of a format it was handed, and derives it
 * from the VkFormat value's own ranges ({@code DirectGlSampledImage}); the full table
 * lives here, beside the GL names only the store speaks.
 */
final class DirectGlCompressedFormats {

    private DirectGlCompressedFormats() {
    }

    /** One table row: a GL compressed internal format, its VkFormat, and its block size. */
    record Format(int glInternalFormat, int vkFormat, int blockBytes) {
    }

    private static final Format[] TABLE = {
            new Format(0x83F0, 131, 8),   // GL_COMPRESSED_RGB_S3TC_DXT1_EXT        -> BC1_RGB_UNORM
            new Format(0x83F1, 133, 8),   // GL_COMPRESSED_RGBA_S3TC_DXT1_EXT       -> BC1_RGBA_UNORM
            new Format(0x83F2, 135, 16),  // GL_COMPRESSED_RGBA_S3TC_DXT3_EXT       -> BC2_UNORM
            new Format(0x83F3, 137, 16),  // GL_COMPRESSED_RGBA_S3TC_DXT5_EXT       -> BC3_UNORM
            new Format(0x8C4C, 132, 8),   // GL_COMPRESSED_SRGB_S3TC_DXT1_EXT       -> BC1_RGB_SRGB
            new Format(0x8C4D, 134, 8),   // GL_COMPRESSED_SRGB_ALPHA_S3TC_DXT1_EXT -> BC1_RGBA_SRGB
            new Format(0x8C4E, 136, 16),  // GL_COMPRESSED_SRGB_ALPHA_S3TC_DXT3_EXT -> BC2_SRGB
            new Format(0x8C4F, 138, 16),  // GL_COMPRESSED_SRGB_ALPHA_S3TC_DXT5_EXT -> BC3_SRGB
            new Format(0x8DBB, 139, 8),   // GL_COMPRESSED_RED_RGTC1                -> BC4_UNORM
            new Format(0x8DBC, 140, 8),   // GL_COMPRESSED_SIGNED_RED_RGTC1         -> BC4_SNORM
            new Format(0x8DBD, 141, 16),  // GL_COMPRESSED_RG_RGTC2                 -> BC5_UNORM
            new Format(0x8DBE, 142, 16),  // GL_COMPRESSED_SIGNED_RG_RGTC2          -> BC5_SNORM
            new Format(0x8E8E, 143, 16),  // GL_COMPRESSED_RGB_BPTC_SIGNED_FLOAT    -> BC6H_SFLOAT
            new Format(0x8E8F, 144, 16),  // GL_COMPRESSED_RGB_BPTC_UNSIGNED_FLOAT  -> BC6H_UFLOAT
            new Format(0x8E8C, 145, 16),  // GL_COMPRESSED_RGBA_BPTC_UNORM          -> BC7_UNORM
            new Format(0x8E8D, 146, 16),  // GL_COMPRESSED_SRGB_ALPHA_BPTC_UNORM    -> BC7_SRGB
    };

    /** The table row for a GL compressed internal format, or null when it is not a BC format. */
    static Format lookup(int glInternalFormat) {
        for (Format format : TABLE) {
            if (format.glInternalFormat() == glInternalFormat) {
                return format;
            }
        }
        return null;
    }

    /** Whether a GL internal format is one of this table's BC formats. */
    static boolean isCompressed(int glInternalFormat) {
        return lookup(glInternalFormat) != null;
    }

    /**
     * The bytes one whole level of {@code width} x {@code height} occupies in a BC
     * format: blocks are 4x4 and a partial block at the edge still costs a whole one.
     */
    static long expectedBytes(Format format, int width, int height) {
        if (format == null || width <= 0 || height <= 0) {
            return 0L;
        }
        long blocksX = (width + 3L) / 4L;
        long blocksY = (height + 3L) / 4L;
        return blocksX * blocksY * format.blockBytes();
    }
}
