package org.soutalab.facet.glcompat.capture;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.vulkan.GlsmClientArrayState;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Contract for the #449 split owner: the vertex-attrib query answers live in
 * {@code DirectGlCaptureVertexAttribQuery} and read the bound VAO record.
 */
final class DirectGlCaptureVertexAttribQueryTest {

    private static final int GL_VERTEX_ATTRIB_ARRAY_SIZE = 0x8623;
    private static final int GL_VERTEX_ATTRIB_ARRAY_POINTER = 0x8645;

    @Test
    void answerReadsRecordedSizeAndZeroForOutOfRange() {
        GlsmClientArrayState.VaoAttrib attrib = GlsmClientArrayState.current().boundAttribs()[2];
        int previous = attrib.size;
        try {
            attrib.size = 3;
            assertEquals(3, DirectGlCaptureVertexAttribQuery.vertexAttribAnswer(2, GL_VERTEX_ATTRIB_ARRAY_SIZE));
            assertEquals(0, DirectGlCaptureVertexAttribQuery.vertexAttribAnswer(-1, GL_VERTEX_ATTRIB_ARRAY_SIZE));
            assertEquals(0, DirectGlCaptureVertexAttribQuery.vertexAttribAnswer(2, 0x9999));
        } finally {
            attrib.size = previous;
        }
    }

    @Test
    void pointerWritesRecordedOffsetOnlyForPointerPname() {
        GlsmClientArrayState.VaoAttrib attrib = GlsmClientArrayState.current().boundAttribs()[1];
        long previous = attrib.offset;
        ByteBuffer out = MemoryUtil.memAlloc(8);
        try {
            long addr = MemoryUtil.memAddress(out);
            attrib.offset = 0x1234L;
            DirectGlCaptureVertexAttribQuery.getVertexAttribPointer(1, GL_VERTEX_ATTRIB_ARRAY_POINTER, addr);
            assertEquals(0x1234L, MemoryUtil.memGetLong(addr));
            DirectGlCaptureVertexAttribQuery.getVertexAttribPointer(1, GL_VERTEX_ATTRIB_ARRAY_SIZE, addr);
            assertEquals(0L, MemoryUtil.memGetLong(addr));
        } finally {
            attrib.offset = previous;
            MemoryUtil.memFree(out);
        }
    }
}
