package org.soutalab.facet.glcompat.gtnh.client.renderer;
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
import org.soutalab.facet.glcompat.gtnh.client.renderer.vbo.IVertexBuffer;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFlags;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFormat;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexOptimizer;

/**
 * Immediate-mode vertex sink writing straight into a native buffer that can
 * be uploaded to a VBO. Attribute setters record the current texture/normal/
 * colour/brightness state; the vertex format is derived from which of them
 * have been supplied (or pinned up front with {@link #setVertexFormat}).
 */
public class DirectTessellator {

    private boolean isDrawing;
    private int vertexCount;
    private boolean hasColor;
    private boolean hasTexture;
    private boolean hasNormals;
    private boolean hasBrightness;
    private boolean isColorDisabled;
    private int drawMode;
    private int color;
    private int normal;
    private int brightness;
    private double textureU;
    private double textureV;
    private double xOffset;
    private double yOffset;
    private double zOffset;

    protected VertexFormat format;

    protected VertexFormat preDefinedFormat;

    protected final ByteBuffer baseBuffer; // never resized; freed only when deleteAfter
    protected final long baseAddress;
    protected final boolean deleteAfter;

    protected long startPtr;
    protected long writePtr;
    protected long endPtr;

    public DirectTessellator(ByteBuffer initial) {
        this(initial, false);
    }

    public DirectTessellator(int capacity) {
        this(memAlloc(capacity), true);
    }

    public DirectTessellator(int capacity, boolean deleteAfter) {
        this(memAlloc(capacity), deleteAfter);
    }

    public DirectTessellator(ByteBuffer initial, boolean deleteAfter) {
        this.baseBuffer = initial;
        this.deleteAfter = deleteAfter;

        // All three cursors start at the base of the initial buffer.
        final long base = memAddress0(initial);
        this.baseAddress = base;
        this.startPtr = base;
        this.writePtr = base;
        this.endPtr = base + initial.capacity();
    }

    public int draw() {
        this.isDrawing = false;
        // Vanilla Tessellator.draw() accounting: 32 per vertex, not a byte size.
        return this.vertexCount * 32;
    }

    protected long writeVertexData(VertexFormat format, int[] rawBuffer, int rawBufferIndex) {
        return format.writeToBuffer0(writePtr, rawBuffer, rawBufferIndex);
    }

    /** Back to a clean slate for the next batch; a grown buffer is freed. */
    public void reset() {
        vertexCount = 0;
        isDrawing = false;
        isColorDisabled = false;
        hasNormals = hasColor = hasTexture = hasBrightness = false;

        format = null;
        preDefinedFormat = null;

        if (isResized()) {
            // Return to the never-resized base buffer.
            nmemFree(startPtr);
            startPtr = baseAddress;
            endPtr = baseAddress + baseBuffer.capacity();
        }

        writePtr = startPtr;
    }

    public final void startDrawing(int p_78371_1_) {
        if (this.isDrawing) {
            throw new IllegalStateException("Already tesselating!");
        }
        this.isDrawing = true;
        this.drawMode = p_78371_1_;
    }

    private void ensureCapacity(int bytes) {
        if (bufferRemaining() >= bytes) return;

        final long used = bufferLimit();
        final long required = used + bytes;

        // Grow geometrically until the request fits.
        int newCapacity = bufferCapacity();
        do {
            newCapacity *= 2;
        } while (newCapacity < required);

        if (isResized()) {
            startPtr = nmemReallocChecked(startPtr, newCapacity);
        } else {
            final long fresh = nmemAllocChecked(newCapacity);
            memCopy(startPtr, fresh, used);
            startPtr = fresh;
        }

        writePtr = startPtr + used;
        endPtr = startPtr + newCapacity;
    }

    public void addVertex(double x, double y, double z) {
        if (format == null) {
            this.format = getOptimalVertexFormat();
        }

        ensureCapacity(this.format.getVertexSize());

        writePtr = format.writeToBuffer0(
                writePtr,
                this,
                (float) (x + this.xOffset),
                (float) (y + this.yOffset),
                (float) (z + this.zOffset));
        this.vertexCount++;
    }

    /** Records an offset added to every following vertex, mirroring {@code Tessellator.setTranslation}. */
    public void setTranslation(double x, double y, double z) {
        this.xOffset = x;
        this.yOffset = y;
        this.zOffset = z;
    }

    public final void addVertexWithUV(double x, double y, double z, double u, double v) {
        this.setTextureUV(u, v);
        this.addVertex(x, y, z);
    }

    // Attribute slots for admitAttribute.
    private static final int ATTR_TEXTURE = 0, ATTR_NORMAL = 1, ATTR_COLOR = 2, ATTR_BRIGHTNESS = 3;

    /**
     * First supply of an attribute fixes it into the format. Returns false
     * when a predefined format does not carry the attribute, in which case
     * the setter must drop the value entirely. The flag flips before
     * fixBufferFormat so the re-derived format includes the new attribute.
     */
    private boolean admitAttribute(int attribute) {
        final boolean present = switch (attribute) {
            case ATTR_TEXTURE -> hasTexture;
            case ATTR_NORMAL -> hasNormals;
            case ATTR_COLOR -> hasColor;
            default -> hasBrightness;
        };
        if (present) return true;
        if (preDefinedFormat != null) return false;
        switch (attribute) {
            case ATTR_TEXTURE -> hasTexture = true;
            case ATTR_NORMAL -> hasNormals = true;
            case ATTR_COLOR -> hasColor = true;
            default -> hasBrightness = true;
        }
        if (format != null) {
            fixBufferFormat();
        }
        return true;
    }

    private static int clamp255(int value) {
        return value > 255 ? 255 : Math.max(value, 0);
    }

    private static int packNormalComponent(float value) {
        return (byte) ((int) (value * 127.0F)) & 255;
    }

    public final void setTextureUV(double p_78385_1_, double p_78385_3_) {
        if (!admitAttribute(ATTR_TEXTURE)) return;
        this.textureU = p_78385_1_;
        this.textureV = p_78385_3_;
    }

    public void setNormal(float nx, float ny, float nz) {
        if (!admitAttribute(ATTR_NORMAL)) return;
        this.normal = packNormalComponent(nx)
                | packNormalComponent(ny) << 8
                | packNormalComponent(nz) << 16;
    }

    public final void setColorRGBA(int red, int green, int blue, int alpha) {
        if (this.isColorDisabled) return;
        if (!admitAttribute(ATTR_COLOR)) return;
        this.color = clamp255(alpha) << 24 | clamp255(blue) << 16 | clamp255(green) << 8 | clamp255(red);
    }

    public final void setBrightness(int p_78380_1_) {
        if (!admitAttribute(ATTR_BRIGHTNESS)) return;
        this.brightness = p_78380_1_;
    }

    public final IVertexArrayObject uploadToVBO(VertexBufferType bufferType) {
        final ByteBuffer written = getWriteBuffer();
        // Quads detour through the optimiser, which expands them to triangles.
        if (this.drawMode != GL11.GL_QUADS) {
            return bufferType.allocate(this.format, this.drawMode, written, vertexCount);
        }
        return VertexOptimizer.optimizeQuads(bufferType, format, vertexCount, written);
    }

    /** Re-upload into an already allocated VBO; may throw {@link UnsupportedOperationException}. */
    public final void updateToVBO(IVertexBuffer vbo) {
        vbo.update(getWriteBuffer());
    }

    /** Allocate-and-upload; some VBO kinds allow this only once. */
    public final void allocateToVBO(IVertexBuffer vbo) {
        vbo.allocate(getWriteBuffer(), this.vertexCount);
    }

    /** Upload vertices to the VAO's VBO and the matching indices to the EBO. */
    public final void allocateToVBO(IVertexArrayObject vao, IndexBuffer ebo) {
        vao.getVBO().allocate(getWriteBuffer(), this.vertexCount / 4 * 6);
        ebo.upload(vertexCount);
    }

    public ByteBuffer getWriteBuffer() {
        final ByteBuffer buffer;
        if (isResized()) {
            buffer = memByteBuffer(startPtr, bufferCapacity());
        } else {
            buffer = this.baseBuffer;
        }
        buffer.limit(bufferLimit());
        return buffer;
    }

    /** A native copy of the drawn bytes; free it with {@code MemoryUtilities.memFree}. */
    public final ByteBuffer allocateBufferCopy() {
        final int size = bufferLimit();
        final ByteBuffer copy = memAlloc(size);
        final long copyAddress = memAddress0(copy);
        memCopy(startPtr, copyAddress, size);
        return copy;
    }

    // An attribute first supplied after vertices exist (illegal in vanilla,
    // seen in the wild) re-packs the emitted vertices into the wider format.
    protected final void fixBufferFormat() {
        final VertexFormat oldFormat = this.format;
        final VertexFormat newFormat = this.getOptimalVertexFormat();

        final int vertexCount = this.vertexCount;
        final int newBufferSize = vertexCount * newFormat.getVertexSize();

        final ByteBuffer temp = memAlloc(newBufferSize);
        final long tempPtr = memAddress0(temp);

        long readCursor = startPtr;
        long writeCursor = tempPtr;
        int remaining = vertexCount;
        while (remaining-- > 0) {
            final float x = memGetFloat(readCursor);
            final float y = memGetFloat(readCursor + 4);
            final float z = memGetFloat(readCursor + 8);
            readCursor += 12;

            readCursor = oldFormat.readFromBuffer0(readCursor, this);
            writeCursor = newFormat.writeToBuffer0(writeCursor, this, x, y, z);
        }

        ensureCapacity(newBufferSize);
        memCopy(tempPtr, startPtr, newBufferSize);
        writePtr = startPtr + newBufferSize;

        memFree(temp);
        this.format = newFormat;
    }

    private VertexFormat getOptimalVertexFormat() {
        return VertexFlags.getFormat(this.hasTexture, this.hasColor, this.hasNormals, this.hasBrightness);
    }

    public final void setVertexFormat(VertexFormat format) {
        if (this.format != null) {
            throw new IllegalStateException("Cannot call setVertexFormat() after a vertex has already been emitted!");
        }
        this.preDefinedFormat = format;
        this.format = format;
        // Mirror the format's attribute set into the admission flags.
        this.hasColor = format.hasColor();
        this.hasBrightness = format.hasBrightness();
        this.hasNormals = format.hasNormals();
        this.hasTexture = format.hasTexture();
    }

    protected final int bufferCapacity() {
        return (int) (endPtr - startPtr);
    }

    protected final int bufferLimit() {
        return (int) (writePtr - startPtr);
    }

    protected final int bufferRemaining() {
        return (int) (endPtr - writePtr);
    }

    protected final boolean isResized() {
        return startPtr != baseAddress;
    }

    public final boolean isDrawing() {
        return this.isDrawing;
    }

    public final void setDrawing(boolean drawing) {
        this.isDrawing = drawing;
    }

    public final int getVertexCount() {
        return this.vertexCount;
    }

    public final boolean isEmpty() {
        return startPtr == writePtr;
    }

    public final VertexFormat getVertexFormat() {
        return format;
    }

    public final boolean hasTexture() {
        return this.hasTexture;
    }

    public final boolean hasColor() {
        return this.hasColor;
    }

    public final boolean hasNormals() {
        return this.hasNormals;
    }

    public final boolean hasBrightness() {
        return this.hasBrightness;
    }

    public final double getLastTextureU() {
        return this.textureU;
    }

    public final double getLastTextureV() {
        return this.textureV;
    }

    public final void setLastTextureUVRaw(double textureU, double textureV) {
        this.textureU = textureU;
        this.textureV = textureV;
    }

    public final int getPackedNormal() {
        return this.normal;
    }

    public void setPackedNormalRaw(int normal) {
        this.normal = normal;
    }

    public final int getPackedColor() {
        return this.color;
    }

    public final int getPackedBrightness() {
        return this.brightness;
    }

    public final void setPackedColorRaw(int color) {
        this.color = color;
    }

    public final void setPackedBrightnessRaw(int brightness) {
        this.brightness = brightness;
    }

    public final int getDrawMode() {
        return this.drawMode;
    }

    public final double getXOffset() {
        return this.xOffset;
    }

    public final double getYOffset() {
        return this.yOffset;
    }

    public final double getZOffset() {
        return this.zOffset;
    }

    protected void onRemovedFromStack() {
        reset();
        if (this.deleteAfter) {
            delete();
        }
    }

    /** Reset and free the backing buffer. */
    public void delete() {
        reset();
        nmemFree(baseAddress);
    }

    // Capture entry points, forwarded to TessellatorManager.

    public static DirectTessellator startCapturing() {
        return TessellatorManager.startCapturingDirect();
    }

    public static DirectTessellator startCapturing(int capacity) {
        return TessellatorManager.startCapturingDirect(capacity);
    }

    public static void startCapturing(DirectTessellator tessellator) {
        TessellatorManager.startCapturingDirect(tessellator);
    }

    public static DirectTessellator startCapturing(VertexFormat format) {
        return TessellatorManager.startCapturingDirect(format);
    }

    public static CallbackTessellator startCapturing(DirectDrawCallback callback) {
        return TessellatorManager.startCapturingDirect(callback);
    }

    public static void stopCapturing() {
        TessellatorManager.stopCapturingDirect();
    }

    public static IVertexArrayObject stopCapturingToVBO(VertexBufferType bufferType) {
        return TessellatorManager.stopCapturingDirectToVBO(bufferType);
    }
}
