package org.soutalab.facet.glcompat.gtnh.client.renderer.vbo;
/*
 * Minimal subset carried into facet from GTNHLib (LGPL-3.0),
 * GTNewHorizons/GTNHLib (LGPL-3.0).
 * Only the types the converted GLSM front references are carried; the library
 * as a whole is NOT imported. See THIRD_PARTY_NOTICES.md.
 */


import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

import org.lwjgl.opengl.GL11;

import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFormat;

/**
 * Represents a GPU-side vertex buffer object (VBO).
 */
public interface IVertexBuffer {

    /**
     * Binds this buffer as the current {@code GL_ARRAY_BUFFER}.
     */
    void bind();

    /**
     * Detaches whatever buffer is bound to {@code GL_ARRAY_BUFFER}.
     */
    void unbind();

    /**
     * (Re)creates the storage for this buffer and uploads the initial data.
     * <p>
     * The call fixes the buffer's size and drops whatever contents it held
     * before. Some implementations accept only a single allocate() call per
     * buffer; see
     * {@link org.soutalab.facet.glcompat.gtnh.client.renderer.vao.VertexBufferType}.
     * </p>
     *
     * @param buffer the vertex data to upload; its remaining bytes set the size
     */
    void allocate(ByteBuffer buffer, int vertexCount);

    default void allocate(ByteBuffer buffer) {
        final int count = getVertexFormat().getVertexCount(buffer);
        allocate(buffer, count);
    }

    /**
     * Overwrites part of this buffer's contents in place.
     * <p>
     * Some implementations refuse mutation and throw
     * {@link UnsupportedOperationException}; see
     * {@link org.soutalab.facet.glcompat.gtnh.client.renderer.vao.VertexBufferType}.
     * </p>
     *
     * @param offset byte offset at which writing starts
     *
     * @throws UnsupportedOperationException if the buffer forbids mutation
     */
    void update(ByteBuffer buffer, long offset);

    default void update(ByteBuffer buffer) {
        update(buffer, 0L);
    }

    /**
     * Sets up the vertex attribute state needed to read this buffer's data —
     * normally the attribute pointers implied by the associated
     * {@link VertexFormat}. The buffer is bound as part of the call.
     */
    void setupState();

    /**
     * Tears down the attribute state installed by {@link #setupState()}, so
     * later draws are unaffected by this buffer's attribute layout.
     */
    void cleanupState();

    /**
     * Draws the buffer's full contents; mode and vertex count come from the
     * implementation.
     */
    void draw();

    /**
     * Draws a subset of the buffer's vertices.
     */
    void draw(int first, int count);

    void draw(int drawMode, int first, int count);

    /**
     * Releases the GPU buffer. The buffer must not be used afterwards.
     */
    void delete();

    /**
     * The format describing this buffer's vertex layout.
     */
    VertexFormat getVertexFormat();

    /**
     * The GL name of the underlying buffer, or a negative value once deleted.
     */
    int getId();

    int getDrawMode();

    int getVertexCount();

    default void render() {
        setupState();
        draw();
        cleanupState();
    }

    default void draw(FloatBuffer matrix) {
        GL11.glPushMatrix();
        try {
            GL11.glLoadIdentity();
            GL11.glMultMatrixf(matrix);
            draw();
        } finally {
            GL11.glPopMatrix();
        }
    }
}
