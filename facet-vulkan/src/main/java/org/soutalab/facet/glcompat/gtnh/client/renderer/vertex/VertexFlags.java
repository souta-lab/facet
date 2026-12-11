package org.soutalab.facet.glcompat.gtnh.client.renderer.vertex;
/*
 * Minimal subset carried into facet from GTNHLib (LGPL-3.0),
 * GTNewHorizons/GTNHLib (LGPL-3.0).
 * Only the types the converted GLSM front references are carried; the library
 * as a whole is NOT imported. See THIRD_PARTY_NOTICES.md.
 */


public final class VertexFlags {

    public static final int POSITION_BIT = 0x0; // Always enabled by default
    public static final int TEXTURE_BIT = 0x1;
    public static final int COLOR_BIT = 0x2;
    public static final int NORMAL_BIT = 0x4;
    public static final int BRIGHTNESS_BIT = 0x8;

    public static final int BITSET_SIZE = 0x10;

    public static int convertToFlags(boolean hasTexture, boolean hasColor, boolean hasNormal, boolean hasBrightness) {
        int flags = 0;
        if (hasTexture) flags |= TEXTURE_BIT;
        if (hasColor) flags |= COLOR_BIT;
        if (hasNormal) flags |= NORMAL_BIT;
        if (hasBrightness) flags |= BRIGHTNESS_BIT;
        return flags;
    }

    public static VertexFormat getFormat(boolean hasTexture, boolean hasColor, boolean hasNormal,
            boolean hasBrightness) {
        final int flags = convertToFlags(hasTexture, hasColor, hasNormal, hasBrightness);
        return getFormat(flags);
    }

    public static VertexFormat getFormat(int flags) {
        return DefaultVertexFormat.ALL_FORMATS[flags];
    }
}
