package org.soutalab.facet.glcompat.gtnh.client.renderer.vbo;
/*
 * Minimal subset carried into facet from GTNHLib (LGPL-3.0),
 * GTNewHorizons/GTNHLib (LGPL-3.0).
 * Only the types the converted GLSM front references are carried; the library
 * as a whole is NOT imported. See THIRD_PARTY_NOTICES.md.
 */


import java.nio.ByteBuffer;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL44;

import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFormat;

/**
 * A vertex buffer backed by either mutable {@code glBufferData} storage (default) or
 * immutable {@code glBufferStorage} storage (when constructed with storage flags).
 */
public class VertexBuffer implements IVertexBuffer {

    protected int id;
    protected int vertexCount;
    protected final VertexFormat format;
    protected final int drawMode;
    /** Storage flags for glBufferStorage, or -1 when using mutable glBufferData storage. */
    protected final int storageFlags;

    public VertexBuffer(VertexFormat format, int drawMode) {
        this(format, drawMode, -1);
    }

    public VertexBuffer(VertexFormat format, int drawMode, int storageFlags) {
        this.id = GL15.glGenBuffers();
        this.format = format;
        this.drawMode = drawMode;
        this.storageFlags = storageFlags;
    }

    public VertexBuffer(VertexFormat format, int drawMode, ByteBuffer buffer, int vertexCount) {
        this(format, drawMode);
        allocate(buffer, vertexCount);
    }

    public VertexBuffer(VertexFormat format, int drawMode, ByteBuffer buffer, int vertexCount, int storageFlags) {
        this(format, drawMode, storageFlags);
        allocate(buffer, vertexCount);
    }

    @Override
    public void bind() {
        bindArrayBuffer(this.id);
    }

    @Override
    public void unbind() {
        bindArrayBuffer(0);
    }

    // Same as the methods above, but these are safer to use internally (no override indirection)
    protected final void bindVBO() {
        bindArrayBuffer(this.id);
    }

    protected final void unbindVBO() {
        bindArrayBuffer(0);
    }

    private static void bindArrayBuffer(int id) {
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, id);
    }

    /**
     * Replaces the buffer contents: records the vertex count, binds, stores, unbinds.
     * No try/finally (kept as-is): a GL failure leaves the buffer bound.
     */
    private void replaceContents(ByteBuffer buffer, int vertexCount, Runnable store) {
        this.vertexCount = vertexCount;
        this.bindVBO();
        store.run();
        this.unbindVBO();
    }

    public void upload(ByteBuffer buffer, int vertexCount, int type) {
        replaceContents(buffer, vertexCount,
                () -> GL15.glBufferData(GL15.GL_ARRAY_BUFFER, buffer, type));
    }

    @Override
    public void allocate(ByteBuffer buffer, int vertexCount) {
        if (storageFlags >= 0) {
            replaceContents(buffer, vertexCount,
                    () -> GL44.glBufferStorage(GL15.GL_ARRAY_BUFFER, buffer, this.storageFlags));
        } else {
            upload(buffer, vertexCount, GL15.GL_STATIC_DRAW);
        }
    }

    @Override
    public void update(ByteBuffer buffer, long offset) {
        // Immutable storage (created without the dynamic bit) rejects updates.
        final boolean immutable = storageFlags >= 0 && (storageFlags & GL44.GL_DYNAMIC_STORAGE_BIT) == 0;
        if (immutable) {
            throw new UnsupportedOperationException("Cannot call update() on an immutable buffer!");
        }
        bindVBO();
        try {
            GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, offset, buffer);
        } finally {
            unbindVBO();
        }
    }

    public VertexBuffer upload(ByteBuffer buffer) {
        uploadDerivedCount(buffer, GL15.GL_STATIC_DRAW);
        return this;
    }

    public void upload(ByteBuffer buffer, int vertexCount) {
        upload(buffer, vertexCount, GL15.GL_STATIC_DRAW);
    }

    /** Uploads with the vertex count derived from the buffer size and this format. */
    private void uploadDerivedCount(ByteBuffer buffer, int type) {
        upload(buffer, format.getVertexCount(buffer), type);
    }

    /**
     * Upload hint for data that is rewritten often and consumed many times
     * (GL_DYNAMIC_DRAW).
     */
    public void uploadDynamic(ByteBuffer buffer, int vertexCount) {
        upload(buffer, vertexCount, GL15.GL_DYNAMIC_DRAW);
    }

    public void uploadDynamic(ByteBuffer buffer) {
        uploadDerivedCount(buffer, GL15.GL_DYNAMIC_DRAW);
    }

    /**
     * Upload hint for data that is rewritten often but consumed only a handful
     * of times before being replaced (GL_STREAM_DRAW) — for example a vertex
     * set drawn a few times at most.
     */
    public void uploadStream(ByteBuffer buffer, int vertexCount) {
        upload(buffer, vertexCount, GL15.GL_STREAM_DRAW);
    }

    public void uploadStream(ByteBuffer buffer) {
        uploadDerivedCount(buffer, GL15.GL_STREAM_DRAW);
    }

    @Override
    public void delete() {
        if (id <= 0) return;
        GL15.glDeleteBuffers(id);
        id = -1;
    }

    @Override
    public void setupState() {
        bindVBO();
        final VertexFormat fmt = format;
        fmt.setupBufferState(0L);
    }

    @Override
    public void cleanupState() {
        final VertexFormat fmt = format;
        fmt.clearBufferState();
        unbindVBO();
    }

    @Override
    public final void draw() {
        draw(this.drawMode, 0, this.vertexCount);
    }

    @Override
    public final void draw(int first, int count) {
        draw(this.drawMode, first, count);
    }

    @Override
    public final void draw(int drawMode, int first, int count) {
        GL11.glDrawArrays(drawMode, first, count);
    }

    @Override
    public final VertexFormat getVertexFormat() {
        return format;
    }

    @Override
    public final int getId() {
        return id;
    }

    @Override
    public final int getDrawMode() {
        return drawMode;
    }

    @Override
    public final int getVertexCount() {
        return vertexCount;
    }
}
