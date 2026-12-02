package org.soutalab.facet.glcompat.capture;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.vulkan.GlsmClientArrayState;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Contract for R-359 audit B low-2: {@code glGetVertexAttribiv(index, GL_VERTEX_ATTRIB_ARRAY_DIVISOR)}
 * on the capture path must return the recorded instancing divisor rather than 0.
 */
final class CaptureVertexAttribDivisorQueryTest {

    private static final int GL_VERTEX_ATTRIB_ARRAY_DIVISOR = 0x88FE;

    @Test
    void getVertexAttribivReturnsRecordedDivisor() {
        GlsmClientArrayState.VaoAttrib attrib = GlsmClientArrayState.current().boundAttribs()[3];
        int previous = attrib.divisor;
        ByteBuffer out = MemoryUtil.memAlloc(4);
        try {
            long addr = MemoryUtil.memAddress(out);
            attrib.divisor = 0;
            DirectGlCaptureEntry.getVertexAttribiv(3, GL_VERTEX_ATTRIB_ARRAY_DIVISOR, addr);
            assertEquals(0, MemoryUtil.memGetInt(addr));

            attrib.divisor = 4;
            DirectGlCaptureEntry.getVertexAttribiv(3, GL_VERTEX_ATTRIB_ARRAY_DIVISOR, addr);
            assertEquals(4, MemoryUtil.memGetInt(addr));
        } finally {
            attrib.divisor = previous;
            MemoryUtil.memFree(out);
        }
    }
}
