package org.soutalab.facet.glcompat.gtnh.client.renderer.vertex;
/*
 * Minimal subset carried into facet from GTNHLib (LGPL-3.0),
 * GTNewHorizons/GTNHLib (LGPL-3.0).
 * Only the types the converted GLSM front references are carried; the library
 * as a whole is NOT imported. See THIRD_PARTY_NOTICES.md.
 */


import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.*;
import static org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFlags.*;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.joml.Matrix4fc;
import org.joml.Vector3f;

import org.soutalab.facet.glcompat.gtnh.client.renderer.cel.model.quad.ModelQuadView;
import org.soutalab.facet.glcompat.gtnh.client.renderer.cel.model.quad.ModelQuadViewMutable;
import org.soutalab.facet.glcompat.gtnh.client.renderer.DirectTessellator;


public class VertexFormat {

    protected final List<VertexFormatElement> elements;
    protected final int vertexSize;
    protected final int[] offsets;

    protected static final List<SetupBufferState> setupBufferStateOverrride = new ArrayList<>();
    protected static final List<ClearBufferState> clearBufferStateOverrride = new ArrayList<>();

    protected final int vertexFlags;

    public static void registerSetupBufferStateOverride(SetupBufferState override) {
        setupBufferStateOverrride.add(override);
    }

    public static void registerClearBufferStateOverride(ClearBufferState override) {
        clearBufferStateOverrride.add(override);
    }

    public VertexFormat(VertexFormatElement... elements) {
        this.offsets = new int[elements.length];

        // Walk the elements once, stamping each with its running byte offset
        // and accumulating the format's attribute flag set.
        int runningOffset = 0;
        int accumulatedFlags = 0;
        int index = 0;
        for (VertexFormatElement element : elements) {
            offsets[index++] = runningOffset;
            runningOffset += element.getByteSize();
            accumulatedFlags |= element.vertexBit;
        }

        this.vertexSize = runningOffset;
        this.vertexFlags = accumulatedFlags;
        this.elements = Collections.unmodifiableList(Arrays.asList(elements.clone()));

        DefaultVertexFormat.ALL_FORMATS[accumulatedFlags] = this;
    }

    public void setupBufferState(long l) {
        if (runSetupOverrides(l)) return;

        final int stride = this.getVertexSize();
        final List<VertexFormatElement> list = this.getElements();
        for (int j = 0; j < list.size(); ++j) {
            list.get(j).setupBufferState(l + this.offsets[j], stride);
        }
    }

    public void clearBufferState() {
        if (runClearOverrides()) return;

        final List<VertexFormatElement> list = this.getElements();
        for (int i = 0; i < list.size(); ++i) {
            list.get(i).clearBufferState();
        }
    }

    // Overrides run in registration order (size snapshotted at entry); the first
    // one returning true claims the operation and skips every element call.
    private boolean runSetupOverrides(long l) {
        final int overrideSize = setupBufferStateOverrride.size();
        for (int i = 0; i < overrideSize; i++) {
            if (setupBufferStateOverrride.get(i).run(this, l)) return true;
        }
        return false;
    }

    private boolean runClearOverrides() {
        final int overrideSize = clearBufferStateOverrride.size();
        for (int i = 0; i < overrideSize; i++) {
            if (clearBufferStateOverrride.get(i).run(this)) return true;
        }
        return false;
    }

    private void requireRemaining(ByteBuffer out, int needed) {
        if (out.remaining() < needed) throw new IllegalArgumentException(
                "Buffer only has " + out.remaining() + " out of " + needed + " bytes remaining.");
    }

    /** Writes {@code rawVertexCount / 8} vertices (8 ints each), element loop innermost. */
    private long writeVertices(List<VertexFormatElement> list, long pointer, int[] data, int rawVertexCount) {
        for (int index = 0; index < rawVertexCount; index += 8) {
            for (int i = 0; i < list.size(); i++) {
                pointer += list.get(i).writer.writeAttribute(pointer, data, index);
            }
        }
        return pointer;
    }

    private long writeVerticesTransformed(List<VertexFormatElement> list, long pointer, int[] data,
            int rawVertexCount, Matrix4fc transform, Vector3f scratch) {
        for (int index = 0; index < rawVertexCount; index += 8) {
            for (int i = 0; i < list.size(); i++) {
                pointer += list.get(i).writer.writeAttributeTransformed(pointer, data, index, transform, scratch);
            }
        }
        return pointer;
    }

    public final void writeQuads(List<ModelQuadViewMutable> quads, ByteBuffer out) {
        final int size = quads.size();
        requireRemaining(out, this.getVertexSize() * size);

        final List<VertexFormatElement> list = this.getElements();
        final long baseAddress = memAddress0(out);
        long cursor = baseAddress + out.position();

        for (ModelQuadViewMutable quad : quads) {
            cursor = writeVertices(list, cursor, quad.getDataArray(), 32);
        }

        out.position((int) (cursor - baseAddress));
    }

    public final void writeQuad(ModelQuadView quad, ByteBuffer out) {
        // Capacity is one vertexSize, not a whole quad's worth (kept as-is).
        requireRemaining(out, this.getVertexSize());

        final int[] data = quad.getDataArray();
        final long address = memAddress0(out);
        final long writePointer = writeVertices(
                this.getElements(), address + out.position(), data, 32);
        out.position((int) (writePointer - address));
    }

    public final long writeToBuffer0(long pointer, int[] data, int rawVertexCount) {
        return writeVertices(this.getElements(), pointer, data, rawVertexCount);
    }

    public final long writeToBuffer0(long pointer, int[] data, int rawVertexCount, Matrix4fc transform,
            Vector3f scratch) {
        return writeVerticesTransformed(this.getElements(), pointer, data, rawVertexCount, transform, scratch);
    }

    public final long writeToBuffer0(long pointer, DirectTessellator tessellator, float x, float y, float z) {
        // The position triple goes first; the remaining elements follow it.
        final float[] position = { x, y, z };
        for (int component = 0; component < position.length; component++) {
            memPutFloat(pointer + component * 4L, position[component]);
        }
        return writeRemainingAttributes(pointer + 12, tessellator);
    }

    /** Attributes after position (element 0): the tessellator paths handle position separately. */
    private long writeRemainingAttributes(long pointer, DirectTessellator tessellator) {
        final List<VertexFormatElement> list = this.getElements();
        long cursor = pointer;
        for (VertexFormatElement element : list.subList(1, list.size())) {
            cursor += element.writer.writeAttribute(cursor, tessellator);
        }
        return cursor;
    }

    /**
     * Populate the passed-in Tessellator with the data of the buffer. Position data needs to be read before calling
     * this method.
     */
    public final long readFromBuffer0(long pointer, DirectTessellator tessellator) {
        final List<VertexFormatElement> list = this.getElements();
        long cursor = pointer;
        for (VertexFormatElement element : list.subList(1, list.size())) {
            cursor += element.writer.readAttribute(cursor, tessellator);
        }
        return cursor;
    }

    public final int getVertexCount(ByteBuffer buffer) {
        return getVertexCount(buffer.limit());
    }

    public final int getVertexCount(int bufferSize) {
        return bufferSize / vertexSize;
    }

    public final int getVertexFlags() {
        return this.vertexFlags;
    }

    public final boolean hasTexture() {
        return hasFlag(TEXTURE_BIT);
    }

    public final boolean hasColor() {
        return hasFlag(COLOR_BIT);
    }

    public final boolean hasNormals() {
        return hasFlag(NORMAL_BIT);
    }

    public final boolean hasBrightness() {
        return hasFlag(BRIGHTNESS_BIT);
    }

    private boolean hasFlag(int bit) {
        return (vertexFlags & bit) != 0;
    }

    @FunctionalInterface
    public interface SetupBufferState {

        boolean run(VertexFormat format, long l);
    }

    @FunctionalInterface
    public interface ClearBufferState {

        boolean run(VertexFormat format);
    }

    // -- explicit accessors (delomboked during the S4 native conversion) --
    public List<VertexFormatElement> getElements() { return elements; }
    public int getVertexSize() { return vertexSize; }
}
