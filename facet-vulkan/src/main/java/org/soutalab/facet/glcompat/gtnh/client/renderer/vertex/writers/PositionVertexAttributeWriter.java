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

public final class PositionVertexAttributeWriter implements IVertexAttributeWriter {

    @Override
    public int writeAttribute(long pointer, int[] data, int index) {
        // The position is three consecutive raw int slots in the source array.
        for (int component = 0; component < 3; component++) {
            memPutInt(pointer + component * 4L, data[index + component]);
        }
        return 12;
    }

    @Override
    public int writeAttributeTransformed(long pointer, int[] data, int index, Matrix4fc m, Vector3f v) {
        final float x = Float.intBitsToFloat(data[index | X_INDEX]);
        final float y = Float.intBitsToFloat(data[index | Y_INDEX]);
        final float z = Float.intBitsToFloat(data[index | Z_INDEX]);
        v.set(x, y, z).mulPosition(m);
        memPutFloat(pointer, v.x);
        memPutFloat(pointer + 4, v.y);
        memPutFloat(pointer + 8, v.z);
        return 12;
    }

    @Override
    public int writeAttribute(long pointer, DirectTessellator tessellator) {
        throw new UnsupportedOperationException("Cannot write position to tessellator!");
    }

    @Override
    public int readAttribute(long pointer, DirectTessellator tessellator) {
        throw new UnsupportedOperationException("Cannot read position from tessellator!");
    }

}
