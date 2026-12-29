package org.soutalab.facet.glcompat;

import org.soutalab.facet.glcompat.dsa.DSAARB;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An undefined filter/wrap value is GL_INVALID_ENUM with the texture
 * parameter unchanged. Recording it overwrote the cached filter/wrap, so
 * glGetTexParameteri answered a refused value back.
 */
class GLSMTexParameterEnumContractTest {

    private static final int GL_TEXTURE0 = 0x84C0;
    private static final int GL_TEXTURE_2D = 0x0DE1;
    private static final int GL_TEXTURE_MAG_FILTER = 0x2800;
    private static final int GL_TEXTURE_MIN_FILTER = 0x2801;
    private static final int GL_TEXTURE_WRAP_S = 0x2802;
    private static final int GL_TEXTURE_WRAP_T = 0x2803;
    private static final int GL_TEXTURE_WRAP_R = 0x8072;
    private static final int GL_TEXTURE_3D = 0x806F;
    private static final int GL_CLAMP = 0x2900;
    private static final int GL_NEAREST = 0x2600;
    private static final int GL_LINEAR = 0x2601;
    private static final int GL_NEAREST_MIPMAP_LINEAR = 0x2702;
    private static final int GL_REPEAT = 0x2901;
    private static final int GL_CLAMP_TO_EDGE = 0x812F;
    private static final int BOGUS = 0x1234;

    @Test
    void undefinedFilterAndWrapValuesLeaveTheParameterUnchanged() {
        GLSMTextures.glActiveTexture(GL_TEXTURE0);
        int tex = GLSMTextures.glGenTextures();
        try {
            GLSMTextures.glBindTexture(GL_TEXTURE_2D, tex);
            GLSMTextures.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            GLSMTextures.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            GLSMTextures.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT);
            GLSMTextures.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

            GLSMTextures.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, BOGUS);
            // A mipmap filter is defined for minification only.
            GLSMTextures.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST_MIPMAP_LINEAR);
            GLSMTextures.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, BOGUS);
            GLSMTextures.glTexParameterf(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, BOGUS);

            assertEquals(GL_LINEAR, GLSMTextures.glGetTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER));
            assertEquals(GL_NEAREST, GLSMTextures.glGetTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER));
            assertEquals(GL_REPEAT, GLSMTextures.glGetTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S));
            assertEquals(GL_CLAMP_TO_EDGE, GLSMTextures.glGetTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T));

            // Defined values still land, mipmap minification included.
            GLSMTextures.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_LINEAR);
            assertEquals(GL_NEAREST_MIPMAP_LINEAR,
                    GLSMTextures.glGetTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER));
        } finally {
            GLSMTextures.glBindTexture(GL_TEXTURE_2D, 0);
            GLSMTextures.glDeleteTextures(tex);
        }
    }

    @Test
    void validEnumTableCoversOnlyTheEnumPnames() {
        assertTrue(GLSMTextures.validTexParameterEnum(GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_LINEAR));
        assertFalse(GLSMTextures.validTexParameterEnum(GL_TEXTURE_MAG_FILTER, GL_NEAREST_MIPMAP_LINEAR));
        assertFalse(GLSMTextures.validTexParameterEnum(GL_TEXTURE_WRAP_S, BOGUS));
        // A numeric pname is not this seat's to refuse.
        assertTrue(GLSMTextures.validTexParameterEnum(0x813C, -3));
    }

    /**
     * The DSA routes must refuse the same undefined enums: the scalar cache
     * helpers returned true for every non-2D target and for every float, and
     * the vector wrappers called the executor directly, so an invalid wrap
     * was recorded for 3D textures and through glTextureParameterf/iv/fv.
     * WRAP_R is not in the 2D cache, so its query answers from the executor
     * record these routes write.
     */
    @Test
    void dsaRoutesRefuseUndefinedEnumValues() {
        int tex = GLSMTextures.glCreateTextures(GL_TEXTURE_3D);
        try {
            DSAARB dsa = new DSAARB();
            GLStateManager.glTextureParameteri(tex, GL_TEXTURE_WRAP_R, GL_REPEAT);
            assertEquals(GL_REPEAT, dsa.getTexParameteri(tex, GL_TEXTURE_3D, GL_TEXTURE_WRAP_R));

            GLStateManager.glTextureParameteri(tex, GL_TEXTURE_WRAP_R, BOGUS);
            assertEquals(GL_REPEAT, dsa.getTexParameteri(tex, GL_TEXTURE_3D, GL_TEXTURE_WRAP_R),
                    "scalar DSA int route recorded an undefined wrap mode");

            GLStateManager.glTextureParameterf(tex, GL_TEXTURE_WRAP_R, BOGUS);
            assertEquals(GL_REPEAT, dsa.getTexParameteri(tex, GL_TEXTURE_3D, GL_TEXTURE_WRAP_R),
                    "scalar DSA float route recorded an undefined wrap mode");

            GLStateManager.glTextureParameteriv(tex, GL_TEXTURE_WRAP_R, new int[]{BOGUS});
            assertEquals(GL_REPEAT, dsa.getTexParameteri(tex, GL_TEXTURE_3D, GL_TEXTURE_WRAP_R),
                    "vector DSA int route recorded an undefined wrap mode");

            GLStateManager.glTextureParameterfv(tex, GL_TEXTURE_WRAP_R, new float[]{BOGUS});
            assertEquals(GL_REPEAT, dsa.getTexParameteri(tex, GL_TEXTURE_3D, GL_TEXTURE_WRAP_R),
                    "vector DSA float route recorded an undefined wrap mode");

            GLStateManager.glTextureParameterIiv(tex, GL_TEXTURE_WRAP_R, new int[]{BOGUS});
            assertEquals(GL_REPEAT, dsa.getTexParameteri(tex, GL_TEXTURE_3D, GL_TEXTURE_WRAP_R),
                    "vector DSA Iiv route recorded an undefined wrap mode");

            // Defined values still land on every route, legacy GL_CLAMP included.
            GLStateManager.glTextureParameteriv(tex, GL_TEXTURE_WRAP_R, new int[]{GL_CLAMP});
            assertEquals(GL_CLAMP_TO_EDGE, dsa.getTexParameteri(tex, GL_TEXTURE_3D, GL_TEXTURE_WRAP_R));
            GLStateManager.glTextureParameteriv(tex, GL_TEXTURE_WRAP_R, new int[]{GL_REPEAT});
            assertEquals(GL_REPEAT, dsa.getTexParameteri(tex, GL_TEXTURE_3D, GL_TEXTURE_WRAP_R));

            // Empty vector forms are no-ops, never a throw.
            GLStateManager.glTextureParameteriv(tex, GL_TEXTURE_WRAP_R, new int[0]);
            GLStateManager.glTextureParameterfv(tex, GL_TEXTURE_WRAP_R, new float[0]);
            assertEquals(GL_REPEAT, dsa.getTexParameteri(tex, GL_TEXTURE_3D, GL_TEXTURE_WRAP_R));
        } finally {
            GLSMTextures.glDeleteTextures(tex);
        }
    }

    @Test
    void cacheHelpersRefuseUndefinedEnumsForEveryTargetAndForm() {
        assertFalse(GLSMTextures.updateTexParameteriCache(GL_TEXTURE_3D, 0, GL_TEXTURE_WRAP_S, BOGUS));
        assertTrue(GLSMTextures.updateTexParameteriCache(GL_TEXTURE_3D, 0, GL_TEXTURE_WRAP_S, GL_REPEAT));
        assertFalse(GLSMTextures.updateTexParameterfCache(GL_TEXTURE_2D, 0, GL_TEXTURE_WRAP_S, BOGUS));
        assertFalse(GLSMTextures.updateTexParameterfCache(GL_TEXTURE_3D, 0, GL_TEXTURE_WRAP_S, BOGUS));
        assertTrue(GLSMTextures.updateTexParameterfCache(GL_TEXTURE_2D, 0, GL_TEXTURE_WRAP_S, GL_REPEAT));
        // A numeric pname stays untouched by the enum guard.
        assertTrue(GLSMTextures.updateTexParameterfCache(GL_TEXTURE_2D, 0, 0x813C, -3f));
    }
}
