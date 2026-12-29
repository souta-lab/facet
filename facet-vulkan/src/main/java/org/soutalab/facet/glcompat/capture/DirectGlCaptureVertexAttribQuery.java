package org.soutalab.facet.glcompat.capture;

import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.vulkan.GlsmClientArrayState;
import org.soutalab.facet.vulkan.GlsmEnableState;

/**
 * The {@code glGetVertexAttrib*} query answers split out of
 * {@link DirectGlCaptureEntry} (issue #449).
 *
 * <p>Pure structural split, no behaviour change: every answer still comes
 * from the bound VAO's per-attribute record, and the owning entry keeps
 * thin delegating wrappers with the original public signatures.
 */
final class DirectGlCaptureVertexAttribQuery {

    /** One recorded attribute answer, from the bound VAO's per-attribute record. */
    static int vertexAttribAnswer(int index, int pname) {
        if (index < 0 || index >= GlsmClientArrayState.MAX_VERTEX_ATTRIBS) {
            return 0;
        }
        GlsmClientArrayState.VaoAttrib attrib = GlsmClientArrayState.current().boundAttribs()[index];
        switch (pname) {
            case 0x8622: // GL_VERTEX_ATTRIB_ARRAY_ENABLED
                return attrib.enabled || (index == 0 && (GlsmEnableState.current().enabled(0x8074)
                        || GlsmEnableState.current().enabled(0x8622))) ? 1 : 0;
            case 0x8623: // GL_VERTEX_ATTRIB_ARRAY_SIZE
                return attrib.size;
            case 0x8624: // GL_VERTEX_ATTRIB_ARRAY_STRIDE
                return attrib.stride;
            case 0x8625: // GL_VERTEX_ATTRIB_ARRAY_TYPE
                return attrib.type;
            case 0x889F: // GL_VERTEX_ATTRIB_ARRAY_BUFFER_BINDING
                return attrib.buffer;
            case 0x886A: // GL_VERTEX_ATTRIB_ARRAY_NORMALIZED
                return attrib.normalized ? 1 : 0;
            case 0x88FD: // GL_VERTEX_ATTRIB_ARRAY_INTEGER
                return attrib.integer ? 1 : 0;
            case 0x88FE: // GL_VERTEX_ATTRIB_ARRAY_DIVISOR
                return attrib.divisor;
            default:
                return 0;
        }
    }

    /** {@code glGetVertexAttribfv/dv} from the transformer's route. */
    static void getVertexAttribFloats(int index, int pname, long out, boolean asDouble) {
        if (out == 0L) {
            return;
        }
        int value = vertexAttribAnswer(index, pname);
        if (asDouble) {
            MemoryUtil.memPutDouble(out, value);
        } else {
            MemoryUtil.memPutFloat(out, value);
        }
    }

    /** {@code glGetVertexAttribPointerv} from the transformer's route. */
    static void getVertexAttribPointer(int index, int pname, long out) {
        if (out == 0L) {
            return;
        }
        long value = pname == 0x8645 && index >= 0 && index < GlsmClientArrayState.MAX_VERTEX_ATTRIBS
                ? GlsmClientArrayState.current().boundAttribs()[index].offset : 0L;
        MemoryUtil.memPutLong(out, value);
    }

    /** {@code glGetVertexAttribiv} from the transformer's route. */
    static void getVertexAttribiv(int index, int pname, long out) {
        if (out == 0L) {
            return;
        }
        MemoryUtil.memPutInt(out, vertexAttribAnswer(index, pname));
    }

}
