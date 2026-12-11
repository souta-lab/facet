package org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.writers;
/*
 * Minimal subset carried into facet from GTNHLib (LGPL-3.0),
 * GTNewHorizons/GTNHLib (LGPL-3.0).
 * Only the types the converted GLSM front references are carried; the library
 * as a whole is NOT imported. See THIRD_PARTY_NOTICES.md.
 */


import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.*;
import static org.soutalab.facet.glcompat.gtnh.client.renderer.cel.util.ModelQuadUtil.*;

import org.soutalab.facet.glcompat.gtnh.client.renderer.DirectTessellator;

public final class TextureVertexAttributeWriter implements IVertexAttributeWriter {

    /** Two 4-byte components (U then V). */
    private static final int BYTE_SIZE = 8;

    @Override
    public int writeAttribute(long pointer, int[] data, int index) {
        final int u = data[index | TEX_X_INDEX];
        final int v = data[index | TEX_Y_INDEX];
        memPutInt(pointer, u);
        memPutInt(pointer + 4, v);
        return BYTE_SIZE;
    }

    @Override
    public int writeAttribute(long pointer, DirectTessellator tessellator) {
        memPutFloat(pointer, (float) tessellator.getLastTextureU());
        memPutFloat(pointer + 4, (float) tessellator.getLastTextureV());
        return BYTE_SIZE;
    }

    @Override
    public int readAttribute(long pointer, DirectTessellator tessellator) {
        tessellator.setLastTextureUVRaw(memGetFloat(pointer), memGetFloat(pointer + 4));
        return BYTE_SIZE;
    }
}
