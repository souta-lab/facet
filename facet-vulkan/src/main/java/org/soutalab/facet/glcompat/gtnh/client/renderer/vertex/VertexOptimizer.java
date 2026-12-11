package org.soutalab.facet.glcompat.gtnh.client.renderer.vertex;
/*
 * Minimal subset carried into facet from GTNHLib (LGPL-3.0),
 * GTNewHorizons/GTNHLib (LGPL-3.0).
 * Only the types the converted GLSM front references are carried; the library
 * as a whole is NOT imported. See THIRD_PARTY_NOTICES.md.
 */


import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.*;

import java.nio.ByteBuffer;

import org.lwjgl.opengl.GL11;

import org.soutalab.facet.glcompat.gtnh.client.renderer.vao.IVertexArrayObject;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vao.IndexBuffer;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vao.VertexBufferType;

public final class VertexOptimizer {

    public static IVertexArrayObject optimizeQuads(VertexBufferType type, VertexFormat format, int vertexCount,
            ByteBuffer data) {
        // Each quad becomes two triangles, i.e. six indices.
        final int indexCount = vertexCount / 4 * 6;
        final IndexBuffer indices = IndexBuffer.convertQuadsToTrigs(vertexCount);
        return type.allocate(format, GL11.GL_TRIANGLES, data, indexCount, indices);
    }
}
