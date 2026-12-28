package org.soutalab.facet.glcompat;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * Answers the legacy fixed-function {@code glGet*} pnames that the core-profile driver rejects.
 *
 * <p>Each supported pname carries a descriptor with its canonical type and element count. A query
 * whose declared type differs from the entry point's type is converted to the declared type first
 * and then widened or narrowed, so {@code glGetFloatv(GL_FOG_MODE)} and {@code glGetBooleanv(GL_FOG_MODE)}
 * report the value {@code glGetIntegerv} tracks. Every answer comes from GLSM's tracked state;
 * a descriptor without a tracked answer throws instead of reaching the driver, and a pname without a
 * descriptor is not handled here at all, leaving the caller to forward it.
 */
final class LegacyQueries {

    /** Boolean-valued pname: answered by {@code glGetBoolean}. */
    private static final int BOOL = 1;
    /** Integer-valued pname: answered by {@code glGetInteger}. */
    private static final int INT = 2;
    /** Float-valued pname: answered by {@code glGetFloat}. */
    private static final int FLOAT = 3;
    /** Float-valued pname whose integer conversion is fixed point instead of rounded. */
    private static final int FLOATN = 4;

    private static final int COUNT_SHIFT = 3;

    private LegacyQueries() {}

    /**
     * Returns the descriptor of a legacy pname, or 0 when this class does not answer it. The low three
     * bits hold the type; bits above hold the element count minus one.
     */
    static int desc(int pname) {
        return switch (pname) {
            case GL11.GL_ALPHA_TEST, GL11.GL_AUTO_NORMAL, GL11.GL_COLOR_MATERIAL, GL14.GL_COLOR_SUM, GL11.GL_FOG,
                 GL11.GL_INDEX_LOGIC_OP, GL11.GL_LIGHTING, GL11.GL_LIGHT0, GL11.GL_LIGHT1, GL11.GL_LIGHT2, GL11.GL_LIGHT3,
                 GL11.GL_LIGHT4, GL11.GL_LIGHT5, GL11.GL_LIGHT6, GL11.GL_LIGHT7, GL11.GL_LINE_STIPPLE, GL11.GL_MAP1_COLOR_4,
                 GL11.GL_MAP1_INDEX, GL11.GL_MAP1_NORMAL, GL11.GL_MAP1_TEXTURE_COORD_1, GL11.GL_MAP1_TEXTURE_COORD_2,
                 GL11.GL_MAP1_TEXTURE_COORD_3, GL11.GL_MAP1_TEXTURE_COORD_4, GL11.GL_MAP1_VERTEX_3, GL11.GL_MAP1_VERTEX_4,
                 GL11.GL_MAP2_COLOR_4, GL11.GL_MAP2_INDEX, GL11.GL_MAP2_NORMAL, GL11.GL_MAP2_TEXTURE_COORD_1,
                 GL11.GL_MAP2_TEXTURE_COORD_2, GL11.GL_MAP2_TEXTURE_COORD_3, GL11.GL_MAP2_TEXTURE_COORD_4,
                 GL11.GL_MAP2_VERTEX_3, GL11.GL_MAP2_VERTEX_4, GL11.GL_NORMALIZE, GL11.GL_POINT_SMOOTH,
                 GL11.GL_POLYGON_STIPPLE, GL12.GL_RESCALE_NORMAL, GL11.GL_TEXTURE_1D, GL12.GL_TEXTURE_3D,
                 GL13.GL_TEXTURE_CUBE_MAP, GL11.GL_TEXTURE_GEN_S, GL11.GL_TEXTURE_GEN_T, GL11.GL_TEXTURE_GEN_R,
                 GL11.GL_TEXTURE_GEN_Q, GL11.GL_LIGHT_MODEL_LOCAL_VIEWER, GL11.GL_LIGHT_MODEL_TWO_SIDE,
                 GL11.GL_EDGE_FLAG, GL20.GL_POINT_SPRITE, GL20.GL_VERTEX_PROGRAM_TWO_SIDE -> BOOL;
            case GL11.GL_ALPHA_TEST_FUNC, GL11.GL_LIST_BASE, GL11.GL_MATRIX_MODE, GL11.GL_SHADE_MODEL,
                 GL11.GL_COLOR_MATERIAL_FACE, GL11.GL_COLOR_MATERIAL_PARAMETER, GL12.GL_LIGHT_MODEL_COLOR_CONTROL,
                 GL11.GL_FOG_MODE, GL11.GL_LINE_STIPPLE_PATTERN, GL11.GL_LINE_STIPPLE_REPEAT, GL13.GL_CLIENT_ACTIVE_TEXTURE,
                 GL20.GL_MAX_TEXTURE_COORDS, GL11.GL_RENDER_MODE, GL11.GL_FOG_HINT, GL11.GL_PERSPECTIVE_CORRECTION_HINT,
                 GL11.GL_POINT_SMOOTH_HINT, GL14.GL_GENERATE_MIPMAP_HINT, GL11.GL_LINE_SMOOTH_HINT, GL11.GL_POLYGON_SMOOTH_HINT,
                 GL13.GL_TEXTURE_COMPRESSION_HINT, GL20.GL_FRAGMENT_SHADER_DERIVATIVE_HINT, GL20.GL_POINT_SPRITE_COORD_ORIGIN -> INT;
            case GL11.GL_FOG_DENSITY, GL11.GL_FOG_START, GL11.GL_FOG_END, GL14.GL_POINT_SIZE_MIN, GL14.GL_POINT_SIZE_MAX,
                 GL14.GL_POINT_FADE_THRESHOLD_SIZE, GL11.GL_CURRENT_INDEX, GL14.GL_CURRENT_FOG_COORDINATE -> FLOAT;
            case GL11.GL_ALPHA_TEST_REF -> FLOATN;
            case GL14.GL_POINT_DISTANCE_ATTENUATION -> vec(FLOAT, 3);
            case GL11.GL_DEPTH_RANGE, GL11.GL_LINE_WIDTH_RANGE, GL12.GL_ALIASED_LINE_WIDTH_RANGE,
                 GL11.GL_POINT_SIZE_RANGE, GL12.GL_ALIASED_POINT_SIZE_RANGE -> vec(FLOAT, 2);
            case GL14.GL_BLEND_COLOR, GL11.GL_COLOR_CLEAR_VALUE, GL11.GL_TEXTURE_ENV_COLOR -> vec(FLOATN, 4);
            case GL11.GL_CURRENT_TEXTURE_COORDS -> vec(FLOAT, 4);
            case GL11.GL_MODELVIEW_MATRIX, GL11.GL_PROJECTION_MATRIX, GL11.GL_TEXTURE_MATRIX -> vec(FLOATN, 16);
            case GL11.GL_CURRENT_NORMAL -> vec(FLOATN, 3);
            case GL11.GL_CURRENT_COLOR, GL14.GL_CURRENT_SECONDARY_COLOR, GL11.GL_FOG_COLOR, GL11.GL_LIGHT_MODEL_AMBIENT -> vec(FLOATN, 4);
            default -> 0;
        };
    }

    /** Descriptor for a vector pname of the given canonical type and element count. */
    private static int vec(int type, int count) {
        return type | (count - 1) << COUNT_SHIFT;
    }

    private static int type(int desc) {
        return desc & 7;
    }

    private static int count(int desc) {
        return (desc >> COUNT_SHIFT) + 1;
    }

    /** Scale of the driver's fixed-point integer reporting for color components. */
    private static final double COLOR_SCALE = Integer.MAX_VALUE;

    /** Integer conversion of a color component, matching the fixed-point scale the driver reports. */
    static int floatToInt(float value) {
        return (int) (value * COLOR_SCALE);
    }

    /** Integer conversion of a non-color value: rounds to nearest, away from zero on ties. */
    static int lround(float value) {
        final int magnitude = (int) Math.floor(Math.abs(value) + 0.5f);
        return value < 0.0f ? -magnitude : magnitude;
    }

    static int toInt(int type, float value) {
        if (type == FLOATN) {
            return floatToInt(value);
        }
        return lround(value);
    }

    private static FloatBuffer fillScratch(GLContextState glCtx, int pname) {
        glCtx.queryScratch.clear();
        GLSMQueries.glGetFloat(pname, glCtx.queryScratch);
        return glCtx.queryScratch;
    }

    private static IllegalStateException untracked(int pname) {
        return new IllegalStateException("Legacy pname 0x" + Integer.toHexString(pname) + " has a descriptor but no tracked state to answer it");
    }

    /** First element of a vector pname's tracked answer, through the scratch buffer. */
    private static float firstVectorElement(GLContextState glCtx, int pname) {
        return fillScratch(glCtx, pname).get(0);
    }

    static int getInteger(GLContextState glCtx, int pname, int desc) {
        final int type = type(desc);
        if (count(desc) > 1) {
            return toInt(type, firstVectorElement(glCtx, pname));
        }
        if (type == BOOL) {
            return GLSMQueries.glGetBoolean(pname) ? GL11.GL_TRUE : GL11.GL_FALSE;
        }
        if (type == FLOAT) {
            return lround(GLSMQueries.glGetFloat(pname));
        }
        if (type == FLOATN) {
            return floatToInt(GLSMQueries.glGetFloat(pname));
        }
        throw untracked(pname);
    }

    static float getFloat(GLContextState glCtx, int pname, int desc) {
        if (count(desc) > 1) {
            return firstVectorElement(glCtx, pname);
        }
        final int type = type(desc);
        if (type == BOOL) {
            return GLSMQueries.glGetBoolean(pname) ? 1.0f : 0.0f;
        }
        if (type == INT) {
            return GLSMQueries.glGetInteger(pname);
        }
        throw untracked(pname);
    }

    static boolean getBoolean(GLContextState glCtx, int pname, int desc) {
        if (count(desc) > 1) {
            return firstVectorElement(glCtx, pname) != 0.0f;
        }
        final int type = type(desc);
        if (type == INT) {
            return GLSMQueries.glGetInteger(pname) != 0;
        }
        if (type == FLOAT || type == FLOATN) {
            return GLSMQueries.glGetFloat(pname) != 0.0f;
        }
        throw untracked(pname);
    }

    /**
     * Writes the vector at the buffer's current position, capped at the elements remaining
     * there; returns false when the pname is not handled here. A buffer shorter than the
     * pname's width takes the prefix that fits, as the array flavour below and the bypass
     * tracker's vector answers already do: writing the whole width regardless threw
     * {@code IndexOutOfBoundsException} after partially overwriting the caller's buffer, so
     * the same query answered, capped, or crashed depending on the cache mode and spelling.
     */
    static boolean getIntegerv(GLContextState glCtx, int pname, IntBuffer params) {
        final int desc = desc(pname);
        if (desc == 0) return false;
        final int pos = params.position();
        writeInts(fillScratch(glCtx, pname), type(desc),
                Math.min(count(desc), params.remaining()), params, pos);
        return true;
    }

    /**
     * Array flavour of {@link #getIntegerv(GLContextState, int, IntBuffer)}: writes from index 0 and stops
     * at the end of {@code params}, so a short caller array leaves the elements past its length untouched
     * by the query. Returns false when the pname is not handled here.
     */
    static boolean getIntegerv(GLContextState glCtx, int pname, int[] params) {
        final int desc = desc(pname);
        if (desc == 0) return false;
        writeInts(fillScratch(glCtx, pname), type(desc), Math.min(count(desc), params.length), params);
        return true;
    }

    /**
     * Writes the vector at the buffer's current position, capped at the elements remaining
     * there, for the same reason as {@link #getIntegerv(GLContextState, int, IntBuffer)};
     * returns false when the pname is not handled here.
     */
    static boolean getBooleanv(GLContextState glCtx, int pname, ByteBuffer params) {
        final int desc = desc(pname);
        if (desc == 0) return false;
        final int pos = params.position();
        writeBooleans(fillScratch(glCtx, pname),
                Math.min(count(desc), params.remaining()), params, pos);
        return true;
    }

    private static void writeInts(FloatBuffer scratch, int type, int count, IntBuffer params, int pos) {
        for (int i = 0; i < count; i++) {
            params.put(pos + i, toInt(type, scratch.get(i)));
        }
    }

    private static void writeInts(FloatBuffer scratch, int type, int count, int[] params) {
        for (int i = 0; i < count; i++) {
            params[i] = toInt(type, scratch.get(i));
        }
    }

    private static void writeBooleans(FloatBuffer scratch, int count, ByteBuffer params, int pos) {
        for (int i = 0; i < count; i++) {
            params.put(pos + i, (byte) (scratch.get(i) != 0.0f ? GL11.GL_TRUE : GL11.GL_FALSE));
        }
    }
}
