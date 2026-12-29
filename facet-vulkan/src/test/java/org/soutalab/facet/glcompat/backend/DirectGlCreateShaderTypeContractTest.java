package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The glCreateShader type contract: GL defines exactly six shader types
 * (vertex, fragment, geometry, tessellation control, tessellation
 * evaluation, compute); any other type is GL_INVALID_ENUM, creates no
 * object and returns 0. The store recorded any type and handed back a
 * live id, so the GL_SHADER_TYPE query answered a refused type back and
 * the mistake only surfaced at link time as an unsupported stage.
 */
class DirectGlCreateShaderTypeContractTest {

    private static final int GL_FRAGMENT_SHADER = 0x8B30;
    private static final int GL_VERTEX_SHADER = 0x8B31;
    private static final int GL_GEOMETRY_SHADER = 0x8DD9;
    private static final int GL_TESS_EVALUATION_SHADER = 0x8E87;
    private static final int GL_TESS_CONTROL_SHADER = 0x8E88;
    private static final int GL_COMPUTE_SHADER = 0x91B9;
    private static final int GL_SHADER_TYPE = 0x8B4F;

    @Test
    void undefinedShaderTypeCreatesNoObject() {
        DirectGlProgramStore store = new DirectGlRuntime().programStore;
        assertEquals(0, store.createShader(0), "0 is not a shader type");
        assertEquals(0, store.createShader(0x1234), "an undefined enum is not a shader type");
        assertFalse(store.isShader(0), "no object was created for a refused type");
        int vertex = store.createShader(GL_VERTEX_SHADER);
        assertEquals(1, vertex, "a refused type allocates no id from the shared name space");
        assertTrue(store.isShader(vertex));
    }

    @Test
    void everyDefinedShaderTypeStillCreates() {
        DirectGlProgramStore store = new DirectGlRuntime().programStore;
        int[] types = {
            GL_VERTEX_SHADER, GL_FRAGMENT_SHADER, GL_GEOMETRY_SHADER,
            GL_TESS_CONTROL_SHADER, GL_TESS_EVALUATION_SHADER, GL_COMPUTE_SHADER
        };
        for (int type : types) {
            int shader = store.createShader(type);
            assertTrue(shader != 0, "defined type 0x" + Integer.toHexString(type) + " creates");
            assertTrue(store.isShader(shader));
            assertEquals(type, store.getShaderi(shader, GL_SHADER_TYPE),
                    "GL_SHADER_TYPE answers the created type");
        }
    }
}
