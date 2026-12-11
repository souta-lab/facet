package org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.writers;
/*
 * Minimal subset carried into facet from GTNHLib (LGPL-3.0),
 * GTNewHorizons/GTNHLib (LGPL-3.0).
 * Only the types the converted GLSM front references are carried; the library
 * as a whole is NOT imported. See THIRD_PARTY_NOTICES.md.
 */


import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.*;
import static org.soutalab.facet.glcompat.gtnh.client.renderer.cel.util.ModelQuadUtil.*;

import org.joml.Matrix4fc;
import org.joml.Vector3f;

import org.soutalab.facet.glcompat.gtnh.client.renderer.DirectTessellator;

public final class NormalVertexAttributeWriter implements IVertexAttributeWriter {

    @Override
    public int writeAttribute(long pointer, int[] data, int index) {
        memPutInt(pointer, data[index | NORMAL_INDEX]);
        return 4;
    }

    @Override
    public int writeAttributeTransformed(long pointer, int[] data, int index, Matrix4fc m, Vector3f n) {
        // Unpack the three signed bytes, run them through the direction
        // transform, then quantise back into the same packed layout.
        final int packed = data[index | NORMAL_INDEX];
        n.set((byte) packed, (byte) (packed >>> 8), (byte) (packed >>> 16)).div(127f);
        n.mulDirection(m).normalize();

        int repacked = quantise(n.x);
        repacked |= quantise(n.y) << 8;
        repacked |= quantise(n.z) << 16;
        memPutInt(pointer, repacked);
        return 4;
    }

    private static int quantise(float component) {
        return ((byte) (component * 127f)) & 0xFF;
    }

    @Override
    public int writeAttribute(long pointer, DirectTessellator tessellator) {
        memPutInt(pointer, tessellator.getPackedNormal());
        return 4;
    }

    @Override
    public int readAttribute(long pointer, DirectTessellator tessellator) {
        tessellator.setPackedNormalRaw(memGetInt(pointer));
        return 4;
    }
}
