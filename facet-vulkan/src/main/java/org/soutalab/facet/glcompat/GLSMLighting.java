package org.soutalab.facet.glcompat;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.DisplayListManager;
import org.soutalab.facet.glcompat.stacks.BooleanStateStack;
import org.soutalab.facet.glcompat.stacks.IntegerStateStack;
import org.soutalab.facet.glcompat.stacks.LightModelStateStack;
import org.soutalab.facet.glcompat.DisplayListManager.RecordMode;
import org.soutalab.facet.glcompat.stacks.LightStateStack;
import org.soutalab.facet.glcompat.stacks.MaterialStateStack;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import static org.soutalab.facet.glcompat.GLStateManager.BYPASS_CACHE;
import static org.soutalab.facet.glcompat.GLStateManager.ctx;
import static org.soutalab.facet.glcompat.GLStateManager.glMaterialBack;
import static org.soutalab.facet.glcompat.GLStateManager.glMaterialFront;
import static org.soutalab.facet.glcompat.GLStateManager.isCachingEnabled;
import static org.soutalab.facet.glcompat.GLStateManager.mod;
import static org.soutalab.facet.glcompat.GLStateManager.putLightingInts;
import static org.soutalab.facet.glcompat.GLStateManager.rejectExitCapture;
import static org.soutalab.facet.glcompat.GLSMCurrentAttribs.getColor;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;

public final class GLSMLighting {

    private GLSMLighting() {}

    /**
     * Whether {@code light} names one of the 8 light seats
     * (GL_LIGHT0..GL_LIGHT7, the {@code lightDataStates} array size). An
     * invalid light is GL_INVALID_ENUM with state unchanged; the seats below
     * drop it before recording, so a direct GLSM/GLStateManager caller - or
     * display-list replay of a recorded bad light - cannot index the array
     * out of bounds. The raw-GL router already guards 0x4000..0x4007 the
     * same way; this is the seat-side half of that guard.
     */
    public static boolean validLight(int light) {
        int index = light - GL11.GL_LIGHT0;
        return index >= 0 && index < 8;
    }

    /** Whether {@code light} is a valid 0-based light index (enableLight/disableLight take an index, not a GL enum). */
    public static boolean validLightIndex(int light) {
        return light >= 0 && light < 8;
    }

    /** Components a glLightfv/glLightiv pname carries; 0 for a pname GL does not define. */
    public static int lightParamComponents(int pname) {
        return switch (pname) {
            case GL11.GL_AMBIENT, GL11.GL_DIFFUSE, GL11.GL_SPECULAR, GL11.GL_POSITION -> 4;
            case GL11.GL_SPOT_DIRECTION -> 3;
            case GL11.GL_SPOT_EXPONENT, GL11.GL_SPOT_CUTOFF, GL11.GL_CONSTANT_ATTENUATION,
                    GL11.GL_LINEAR_ATTENUATION, GL11.GL_QUADRATIC_ATTENUATION -> 1;
            default -> 0;
        };
    }

    /** Components a glMaterialfv/glMaterialiv pname carries; 0 for a pname GL does not define. */
    public static int materialParamComponents(int pname) {
        return switch (pname) {
            case GL11.GL_AMBIENT, GL11.GL_DIFFUSE, GL11.GL_SPECULAR, GL11.GL_EMISSION,
                    GL11.GL_AMBIENT_AND_DIFFUSE -> 4;
            case GL11.GL_COLOR_INDEXES -> 3;
            case GL11.GL_SHININESS -> 1;
            default -> 0;
        };
    }

    /** Components a glLightModelfv/glLightModeliv pname carries; 0 for a pname GL does not define. */
    public static int lightModelParamComponents(int pname) {
        return switch (pname) {
            case GL11.GL_LIGHT_MODEL_AMBIENT -> 4;
            case GL11.GL_LIGHT_MODEL_LOCAL_VIEWER, GL11.GL_LIGHT_MODEL_TWO_SIDE,
                    GL12.GL_LIGHT_MODEL_COLOR_CONTROL -> 1;
            default -> 0;
        };
    }

    /** Whether {@code face} names a material face a setter accepts (GL_FRONT, GL_BACK, GL_FRONT_AND_BACK). */
    public static boolean validMaterialFace(int face) {
        return face == GL11.GL_FRONT || face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK;
    }

    /**
     * Components a glGetMaterial pname carries; 0 for a pname the getter
     * does not define. GL_AMBIENT_AND_DIFFUSE is a setter pname only, so
     * it is 0 here even though {@link #materialParamComponents} counts it.
     */
    public static int materialQueryComponents(int pname) {
        return switch (pname) {
            case GL11.GL_AMBIENT, GL11.GL_DIFFUSE, GL11.GL_SPECULAR, GL11.GL_EMISSION -> 4;
            case GL11.GL_COLOR_INDEXES -> 3;
            case GL11.GL_SHININESS -> 1;
            default -> 0;
        };
    }

    /**
     * Records a refused lighting call's error before returning. Setter
     * guards sit after display-list recording (the GLSMDepthStencilAlpha /
     * GLSMRasterizer convention): a COMPILE-only call records the command
     * and returns before its guard, so it reports no error at compile time
     * and replay re-enters the guard and records the error there;
     * COMPILE_AND_EXECUTE records the error at once, and again on replay.
     * Getters are immediate queries, not display-list commands, so a
     * refused getter records unconditionally, including during GL_COMPILE.
     * Either way the guard sits before the cache and the executor, so no
     * state or generation moves in either cache mode. Returning silently
     * made glGetError report GL_NO_ERROR for calls GL errors on.
     */
    private static void recordRefusal() {
        EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
    }

    /** The GL_INVALID_VALUE spelling: a buffer short of the components its pname carries. */
    private static void recordShortBufferRefusal() {
        EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
    }

    /** The GL_INVALID_VALUE spelling for an out-of-range scalar value. */
    private static void recordRangeRefusal() {
        EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
    }

    /**
     * Whether a glGetLight query is refused, recording its error: an
     * invalid light or undefined pname is GL_INVALID_ENUM, a null output
     * pointer with valid enums is GL_INVALID_VALUE (the enum refusal wins
     * when both are wrong, as in the setter guards). Getters are
     * immediate queries, so the error records unconditionally, including
     * during GL_COMPILE, and a refused query writes nothing. The raw
     * hint getters validate through here so every spelling converges.
     */
    public static boolean refuseLightQuery(int light, int pname, boolean pointerPresent) {
        if (!validLight(light) || lightParamComponents(pname) == 0) {
            recordRefusal();
            return true;
        }
        if (!pointerPresent) {
            recordShortBufferRefusal();
            return true;
        }
        return false;
    }

    /**
     * The glGetMaterial spelling of {@link #refuseLightQuery}: the getter
     * faces are GL_FRONT/GL_BACK only (GL_FRONT_AND_BACK is a setter
     * face), and GL_AMBIENT_AND_DIFFUSE is not a getter pname.
     */
    public static boolean refuseMaterialQuery(int face, int pname, boolean pointerPresent) {
        if ((face != GL11.GL_FRONT && face != GL11.GL_BACK) || materialQueryComponents(pname) == 0) {
            recordRefusal();
            return true;
        }
        if (!pointerPresent) {
            recordShortBufferRefusal();
            return true;
        }
        return false;
    }

    /** Whether {@code value} names a GL_LIGHT_MODEL_COLOR_CONTROL setting. */
    public static boolean validColorControl(int value) {
        return value == GL12.GL_SINGLE_COLOR || value == GL12.GL_SEPARATE_SPECULAR_COLOR;
    }

    /**
     * The float spelling: round to nearest, the conversion the state and
     * the query side use, so NaN (rounds to 0) and huge values land
     * outside the enum and are refused.
     */
    public static boolean validColorControl(float value) {
        return validColorControl(Math.round(value));
    }

    /**
     * Whether a 1-component glLight pname carries {@code value} in the
     * range GL defines for it: GL_SPOT_EXPONENT in [0, 128], GL_SPOT_CUTOFF
     * in [0, 90] or exactly 180, the attenuation factors finite and
     * non-negative. The LightState setters already refuse an out-of-range
     * value silently, so state stood -- but the seat recorded no
     * GL_INVALID_VALUE and still bumped the lighting generation for a
     * call that changed nothing, the colour-control shape fixed above.
     * Vector/undefined pnames are not scalar ranges and answer true here;
     * their own guards refuse them.
     */
    public static boolean validLightScalar(int pname, float value) {
        return switch (pname) {
            case GL11.GL_SPOT_EXPONENT -> value >= 0.0f && value <= 128.0f;
            case GL11.GL_SPOT_CUTOFF -> (value >= 0.0f && value <= 90.0f) || value == 180.0f;
            case GL11.GL_CONSTANT_ATTENUATION, GL11.GL_LINEAR_ATTENUATION,
                    GL11.GL_QUADRATIC_ATTENUATION -> value >= 0.0f && Float.isFinite(value);
            default -> true;
        };
    }

    /** Whether {@code value} is a GL_SHININESS GL defines: [0, 128], NaN excluded. */
    public static boolean validShininess(float value) {
        return value >= 0.0f && value <= 128.0f;
    }

    // Component puts, not Vector.get(position, buffer): JOML's buffer
    // write goes through Unsafe at the buffer's native address, which is
    // 0 for a heap buffer, so a valid heap-buffer query segfaulted the
    // JVM instead of answering. Puts answer heap and direct alike.
    private static void putVector(FloatBuffer params, org.joml.Vector4f value) {
        int at = params.position();
        params.put(at, value.x).put(at + 1, value.y).put(at + 2, value.z).put(at + 3, value.w);
    }

    private static void putVector(FloatBuffer params, org.joml.Vector3f value) {
        int at = params.position();
        params.put(at, value.x).put(at + 1, value.y).put(at + 2, value.z);
    }

    public static void glGetMaterial(int face, int pname, FloatBuffer params) {
        rejectExitCapture();
        // An invalid face (GL_FRONT_AND_BACK included: it is a setter face,
        // not a getter face) or undefined pname is GL_INVALID_ENUM, a null
        // or short buffer GL_INVALID_VALUE, with the buffer untouched
        // either way instead of a throw part-way through the write.
        if (refuseMaterialQuery(face, pname, params != null)) {
            return;
        }
        if (params.remaining() < materialQueryComponents(pname)) {
            recordShortBufferRefusal();
            return;
        }
        final MaterialStateStack state = face == GL11.GL_FRONT ? ctx().frontMaterial : ctx().backMaterial;

        switch (pname) {
            case GL11.GL_AMBIENT -> putVector(params, state.ambient);
            case GL11.GL_DIFFUSE -> putVector(params, state.diffuse);
            case GL11.GL_SPECULAR -> putVector(params, state.specular);
            case GL11.GL_EMISSION -> putVector(params, state.emission);
            case GL11.GL_SHININESS -> params.put(params.position(), state.shininess);
            case GL11.GL_COLOR_INDEXES -> putVector(params, state.colorIndexes);
            default -> recordRefusal();
        }
    }

    public static void glGetMaterial(int face, int pname, IntBuffer params) {
        rejectExitCapture();
        if (refuseMaterialQuery(face, pname, params != null)) {
            return;
        }
        if (params.remaining() < materialQueryComponents(pname)) {
            recordShortBufferRefusal();
            return;
        }
        final FloatBuffer scratch = ctx().queryScratch;
        scratch.clear();
        glGetMaterial(face, pname, scratch);
        putLightingInts(scratch, pname, true, params);
    }

    public static void glGetLight(int light, int pname, FloatBuffer params) {
        rejectExitCapture();
        if (refuseLightQuery(light, pname, params != null)) {
            return;
        }
        if (params.remaining() < lightParamComponents(pname)) {
            recordShortBufferRefusal();
            return;
        }
        final LightStateStack state = ctx().lightDataStates[light - GL11.GL_LIGHT0];
        switch (pname) {
            case GL11.GL_AMBIENT -> putVector(params, state.ambient);
            case GL11.GL_DIFFUSE -> putVector(params, state.diffuse);
            case GL11.GL_SPECULAR -> putVector(params, state.specular);
            case GL11.GL_POSITION -> putVector(params, state.position);
            case GL11.GL_SPOT_DIRECTION -> putVector(params, state.spotDirection);
            case GL11.GL_SPOT_EXPONENT -> params.put(params.position(), state.spotExponent);
            case GL11.GL_SPOT_CUTOFF -> params.put(params.position(), state.spotCutoff);
            case GL11.GL_CONSTANT_ATTENUATION -> params.put(params.position(), state.constantAttenuation);
            case GL11.GL_LINEAR_ATTENUATION -> params.put(params.position(), state.linearAttenuation);
            case GL11.GL_QUADRATIC_ATTENUATION -> params.put(params.position(), state.quadraticAttenuation);
            default -> recordRefusal();
        }
    }

    public static void glGetLight(int light, int pname, IntBuffer params) {
        rejectExitCapture();
        if (refuseLightQuery(light, pname, params != null)) {
            return;
        }
        if (params.remaining() < lightParamComponents(pname)) {
            recordShortBufferRefusal();
            return;
        }
        final FloatBuffer scratch = ctx().queryScratch;
        scratch.clear();
        glGetLight(light, pname, scratch);
        putLightingInts(scratch, pname, false, params);
    }


    /**
     * Integer lighting parameters as the float values the recorded command
     * must replay: colour components are normalized signed integers, every
     * other parameter (shininess, colour indexes, position, spot direction,
     * attenuation, flags, colour control) is its plain float value. Running
     * all of them through {@link #i2f} recorded a shininess of 64 as ~0.5.
     * Reads from the buffer position and restores it.
     */
    private static float[] intParamsToFloats(IntBuffer params, boolean colour) {
        final float[] floatParams = new float[params.remaining()];
        params.mark();
        for (int i = 0; i < floatParams.length; i++) {
            final int value = params.get();
            floatParams[i] = colour ? i2f(value) : (float) value;
        }
        params.reset();
        return floatParams;
    }

    public static void glMaterial(int face, int pname, FloatBuffer params) {
        // Recorded before validation: a COMPILE-only refusal records the
        // command (only the components present, so a short buffer replays
        // short) and errors on replay, not at compile time. An undefined
        // pname or invalid face is then GL_INVALID_ENUM with state
        // unchanged, and a buffer short of the pname's components is
        // GL_INVALID_VALUE instead of throwing from the executing read;
        // mod()/generation below must not move on a call that changed
        // nothing.
        // Consumers below read params relatively and more than one may run
        // (record + front + back); rewind to the entry position before each
        // so an exact-size native buffer is never read past its end.
        params.mark();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordMaterial(face, pname, params);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!validMaterialFace(face) || materialParamComponents(pname) == 0) {
            recordRefusal();
            return;
        }
        if (params.remaining() < materialParamComponents(pname)) {
            recordShortBufferRefusal();
            return;
        }
        if (pname == GL11.GL_SHININESS && !validShininess(params.get(params.position()))) {
            recordRangeRefusal();
            return;
        }
        ctx().exitCapture.material(face, pname);
        if (face == GL11.GL_FRONT) {
            mod(ctx().frontMaterial);
            params.reset();
            glMaterialFront(pname, params);
        } else if (face == GL11.GL_BACK) {
            mod(ctx().backMaterial);
            params.reset();
            glMaterialBack(pname, params);
        } else if (face == GL11.GL_FRONT_AND_BACK) {
            mod(ctx().frontMaterial);
            mod(ctx().backMaterial);
            params.reset();
            glMaterialFront(pname, params);
            params.reset();
            glMaterialBack(pname, params);
        } else {
            return;
        }
        ctx().lightingGeneration++;
    }

    public static void glMaterial(int face, int pname, IntBuffer params) {
        // Recorded before validation, as in the float form; replay enters
        // that form with the converted floats and refuses there.
        // Consumers below read params relatively and more than one may run
        // (record + front + back); rewind to the entry position before each
        // so an exact-size native buffer is never read past its end.
        params.mark();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            final float[] floatParams = intParamsToFloats(params, pname == GL11.GL_AMBIENT || pname == GL11.GL_DIFFUSE || pname == GL11.GL_SPECULAR
                    || pname == GL11.GL_EMISSION || pname == GL11.GL_AMBIENT_AND_DIFFUSE);
            DisplayListManager.recordMaterial(face, pname, FloatBuffer.wrap(floatParams));
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!validMaterialFace(face) || materialParamComponents(pname) == 0) {
            recordRefusal();
            return;
        }
        if (params.remaining() < materialParamComponents(pname)) {
            recordShortBufferRefusal();
            return;
        }
        if (pname == GL11.GL_SHININESS && !validShininess(params.get(params.position()))) {
            recordRangeRefusal();
            return;
        }
        ctx().exitCapture.material(face, pname);
        if (face == GL11.GL_FRONT) {
            mod(ctx().frontMaterial);
            params.reset();
            glMaterialFront(pname, params);
        } else if (face == GL11.GL_BACK) {
            mod(ctx().backMaterial);
            params.reset();
            glMaterialBack(pname, params);
        } else if (face == GL11.GL_FRONT_AND_BACK) {
            mod(ctx().frontMaterial);
            mod(ctx().backMaterial);
            params.reset();
            glMaterialFront(pname, params);
            params.reset();
            glMaterialBack(pname, params);
        } else {
            return;
        }
        ctx().lightingGeneration++;
    }

    public static void glMaterialf(int face, int pname, float val) {
        rejectExitCapture();
        // It is only valid to call glMaterialf for the GL_SHININESS
        // parameter; any other pname (or an invalid face) is
        // GL_INVALID_ENUM. Recorded before validation, so a COMPILE-only
        // refusal errors on replay, not at compile time.
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordMaterialf(face, pname, val);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!validMaterialFace(face) || pname != GL11.GL_SHININESS) {
            recordRefusal();
            return;
        }
        if (!validShininess(val)) {
            recordRangeRefusal();
            return;
        }

        if (face == GL11.GL_FRONT) {
            mod(ctx().frontMaterial).setShininess(val);
        } else if (face == GL11.GL_BACK) {
            mod(ctx().backMaterial).setShininess(val);
        } else if (face == GL11.GL_FRONT_AND_BACK) {
            mod(ctx().frontMaterial).setShininess(val);
            mod(ctx().backMaterial).setShininess(val);
        } else {
            return;
        }
        ctx().lightingGeneration++;
    }

    public static void glLight(int light, int pname, FloatBuffer params) {
        rejectExitCapture();
        // Recorded before validation, as in glMaterial: a COMPILE-only
        // refusal errors on replay; an invalid light or undefined pname is
        // GL_INVALID_ENUM and a short buffer GL_INVALID_VALUE, with no
        // state or generation movement.
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordLight(light, pname, params);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!validLight(light) || lightParamComponents(pname) == 0) {
            recordRefusal();
            return;
        }
        if (params.remaining() < lightParamComponents(pname)) {
            recordShortBufferRefusal();
            return;
        }
        if (!validLightScalar(pname, params.get(params.position()))) {
            recordRangeRefusal();
            return;
        }
        final LightStateStack lightState = ctx().lightDataStates[light - GL11.GL_LIGHT0];
        mod(lightState);
        switch (pname) {
            case GL11.GL_AMBIENT -> lightState.setAmbient(params);
            case GL11.GL_DIFFUSE -> lightState.setDiffuse(params);
            case GL11.GL_SPECULAR -> lightState.setSpecular(params);
            case GL11.GL_POSITION -> lightState.setPosition(params);
            case GL11.GL_SPOT_DIRECTION -> lightState.setSpotDirection(params);
            case GL11.GL_SPOT_EXPONENT -> lightState.setSpotExponent(params);
            case GL11.GL_SPOT_CUTOFF -> lightState.setSpotCutoff(params);
            case GL11.GL_CONSTANT_ATTENUATION -> lightState.setConstantAttenuation(params);
            case GL11.GL_LINEAR_ATTENUATION -> lightState.setLinearAttenuation(params);
            case GL11.GL_QUADRATIC_ATTENUATION -> lightState.setQuadraticAttenuation(params);
            default -> {}
        }
        ctx().lightingGeneration++;
    }

    public static void glLight(int light, int pname, IntBuffer params) {
        rejectExitCapture();
        // Recorded before validation, as in the float form; replay enters
        // that form with the converted floats and refuses there.
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            final float[] floatParams = intParamsToFloats(params, pname == GL11.GL_AMBIENT || pname == GL11.GL_DIFFUSE || pname == GL11.GL_SPECULAR);
            DisplayListManager.recordLight(light, pname, FloatBuffer.wrap(floatParams));
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!validLight(light) || lightParamComponents(pname) == 0) {
            recordRefusal();
            return;
        }
        if (params.remaining() < lightParamComponents(pname)) {
            recordShortBufferRefusal();
            return;
        }
        if (!validLightScalar(pname, params.get(params.position()))) {
            recordRangeRefusal();
            return;
        }
        final LightStateStack lightState = ctx().lightDataStates[light - GL11.GL_LIGHT0];
        mod(lightState);
        switch (pname) {
            case GL11.GL_AMBIENT -> lightState.setAmbient(params);
            case GL11.GL_DIFFUSE -> lightState.setDiffuse(params);
            case GL11.GL_SPECULAR -> lightState.setSpecular(params);
            case GL11.GL_POSITION -> lightState.setPosition(params);
            case GL11.GL_SPOT_DIRECTION -> lightState.setSpotDirection(params);
            case GL11.GL_SPOT_EXPONENT -> lightState.setSpotExponent(params);
            case GL11.GL_SPOT_CUTOFF -> lightState.setSpotCutoff(params);
            case GL11.GL_CONSTANT_ATTENUATION -> lightState.setConstantAttenuation(params);
            case GL11.GL_LINEAR_ATTENUATION -> lightState.setLinearAttenuation(params);
            case GL11.GL_QUADRATIC_ATTENUATION -> lightState.setQuadraticAttenuation(params);
            default -> {}
        }
        ctx().lightingGeneration++;
    }

    public static void glLightf(int light, int pname, float param) {
        rejectExitCapture();
        // The scalar form only carries the 1-component pnames; a vector or
        // undefined pname (or an invalid light) is GL_INVALID_ENUM.
        // Recorded before validation, so a COMPILE-only refusal errors on
        // replay, not at compile time.
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordLightf(light, pname, param);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!validLight(light) || lightParamComponents(pname) != 1) {
            recordRefusal();
            return;
        }
        if (!validLightScalar(pname, param)) {
            recordRangeRefusal();
            return;
        }
        final LightStateStack lightState = ctx().lightDataStates[light - GL11.GL_LIGHT0];
        mod(lightState);
        switch (pname) {
            case GL11.GL_SPOT_EXPONENT -> lightState.setSpotExponent(param);
            case GL11.GL_SPOT_CUTOFF -> lightState.setSpotCutoff(param);
            case GL11.GL_CONSTANT_ATTENUATION -> lightState.setConstantAttenuation(param);
            case GL11.GL_LINEAR_ATTENUATION -> lightState.setLinearAttenuation(param);
            case GL11.GL_QUADRATIC_ATTENUATION -> lightState.setQuadraticAttenuation(param);
            default -> {}
        }
        ctx().lightingGeneration++;
    }

    public static void glLighti(int light, int pname, int param) {
        rejectExitCapture();
        // Recorded before validation, as in glLightf.
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordLighti(light, pname, param);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!validLight(light) || lightParamComponents(pname) != 1) {
            recordRefusal();
            return;
        }
        if (!validLightScalar(pname, param)) {
            recordRangeRefusal();
            return;
        }
        final LightStateStack lightState = ctx().lightDataStates[light - GL11.GL_LIGHT0];
        mod(lightState);
        switch (pname) {
            case GL11.GL_SPOT_EXPONENT -> lightState.setSpotExponent(param);
            case GL11.GL_SPOT_CUTOFF -> lightState.setSpotCutoff(param);
            case GL11.GL_CONSTANT_ATTENUATION -> lightState.setConstantAttenuation(param);
            case GL11.GL_LINEAR_ATTENUATION -> lightState.setLinearAttenuation(param);
            case GL11.GL_QUADRATIC_ATTENUATION -> lightState.setQuadraticAttenuation(param);
            default -> {
            }
        }
        ctx().lightingGeneration++;
    }

    public static void glLightModel(int pname, FloatBuffer params) {
        rejectExitCapture();
        // Recorded before validation, as in glMaterial. A
        // GL_LIGHT_MODEL_COLOR_CONTROL value that is neither
        // GL_SINGLE_COLOR nor GL_SEPARATE_SPECULAR_COLOR (NaN included) is
        // GL_INVALID_ENUM before mod()/generation can move: the state
        // setter silently refused it while the generation still bumped.
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordLightModel(pname, params);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (lightModelParamComponents(pname) == 0) {
            recordRefusal();
            return;
        }
        if (params.remaining() < lightModelParamComponents(pname)) {
            recordShortBufferRefusal();
            return;
        }
        if (pname == GL12.GL_LIGHT_MODEL_COLOR_CONTROL
                && !validColorControl(params.get(params.position()))) {
            recordRefusal();
            return;
        }
        mod(ctx().lightModel);
        switch (pname) {
            case GL11.GL_LIGHT_MODEL_AMBIENT -> ctx().lightModel.setAmbient(params);
            case GL12.GL_LIGHT_MODEL_COLOR_CONTROL -> ctx().lightModel.setColorControl(params);
            case GL11.GL_LIGHT_MODEL_LOCAL_VIEWER -> ctx().lightModel.setLocalViewer(params);
            case GL11.GL_LIGHT_MODEL_TWO_SIDE -> ctx().lightModel.setTwoSide(params);
            default -> {
            }
        }
        ctx().lightingGeneration++;
    }

    public static void glLightModel(int pname, IntBuffer params) {
        rejectExitCapture();
        // Recorded before validation, as in the float form (colour-control
        // value included); replay enters that form and refuses there.
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            final float[] floatParams = intParamsToFloats(params, pname == GL11.GL_LIGHT_MODEL_AMBIENT);
            DisplayListManager.recordLightModel(pname, FloatBuffer.wrap(floatParams));
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (lightModelParamComponents(pname) == 0) {
            recordRefusal();
            return;
        }
        if (params.remaining() < lightModelParamComponents(pname)) {
            recordShortBufferRefusal();
            return;
        }
        if (pname == GL12.GL_LIGHT_MODEL_COLOR_CONTROL
                && !validColorControl(params.get(params.position()))) {
            recordRefusal();
            return;
        }
        mod(ctx().lightModel);
        switch (pname) {
            case GL11.GL_LIGHT_MODEL_AMBIENT -> ctx().lightModel.setAmbient(params);
            case GL12.GL_LIGHT_MODEL_COLOR_CONTROL -> ctx().lightModel.setColorControl(params);
            case GL11.GL_LIGHT_MODEL_LOCAL_VIEWER -> ctx().lightModel.setLocalViewer(params);
            case GL11.GL_LIGHT_MODEL_TWO_SIDE -> ctx().lightModel.setTwoSide(params);
            default -> {
            }
        }
        ctx().lightingGeneration++;
    }

    public static void glLightModelf(int pname, float param) {
        rejectExitCapture();
        // Recorded before validation; a GL_LIGHT_MODEL_COLOR_CONTROL value
        // outside the two colour controls (NaN included) is
        // GL_INVALID_ENUM before state or generation can move.
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordLightModelf(pname, param);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (lightModelParamComponents(pname) != 1
                || (pname == GL12.GL_LIGHT_MODEL_COLOR_CONTROL && !validColorControl(param))) {
            recordRefusal();
            return;
        }

        if (isCachingEnabled()) {
            mod(ctx().lightModel);
            switch (pname) {
                case GL12.GL_LIGHT_MODEL_COLOR_CONTROL -> ctx().lightModel.setColorControl(param);
                case GL11.GL_LIGHT_MODEL_LOCAL_VIEWER -> ctx().lightModel.setLocalViewer(param);
                case GL11.GL_LIGHT_MODEL_TWO_SIDE -> ctx().lightModel.setTwoSide(param);
                default -> {
                }
            }
            ctx().lightingGeneration++;
        }
    }

    public static void glLightModeli(int pname, int param) {
        rejectExitCapture();
        // Recorded before validation, colour-control value included, as in
        // glLightModelf.
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordLightModeli(pname, param);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (lightModelParamComponents(pname) != 1
                || (pname == GL12.GL_LIGHT_MODEL_COLOR_CONTROL && !validColorControl(param))) {
            recordRefusal();
            return;
        }

        if (isCachingEnabled()) {
            mod(ctx().lightModel);
            switch (pname) {
                case GL12.GL_LIGHT_MODEL_COLOR_CONTROL -> ctx().lightModel.setColorControl(param);
                case GL11.GL_LIGHT_MODEL_LOCAL_VIEWER -> ctx().lightModel.setLocalViewer(param);
                case GL11.GL_LIGHT_MODEL_TWO_SIDE -> ctx().lightModel.setTwoSide(param);
                default -> {
                }
            }
            ctx().lightingGeneration++;
        }
    }

    /** Whether {@code mode} names a material parameter colour tracking can drive. */
    public static boolean validColorMaterialMode(int mode) {
        return mode == GL11.GL_AMBIENT || mode == GL11.GL_DIFFUSE || mode == GL11.GL_SPECULAR
                || mode == GL11.GL_EMISSION || mode == GL11.GL_AMBIENT_AND_DIFFUSE;
    }

    public static void glColorMaterial(int face, int mode) {
        // An invalid face or mode is GL_INVALID_ENUM with state unchanged, the
        // same answer glMaterial gives for an invalid face: storing it left
        // enableColorMaterial tracking nothing (its switches match no case).
        // Recorded before validation, so a COMPILE-only refusal errors on
        // replay and replay refuses the bad pair again instead of
        // installing it.
        final RecordMode recordMode = DisplayListManager.getRecordMode();
        if (recordMode != RecordMode.NONE) {
            DisplayListManager.recordColorMaterial(face, mode);
            if (recordMode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!validMaterialFace(face) || !validColorMaterialMode(mode)) {
            recordRefusal();
            return;
        }
        ctx().exitCapture.write(ExitStateCapture.COLOR_MATERIAL_SETTINGS);
        final boolean caching = isCachingEnabled();
        if (BYPASS_CACHE || !caching || ctx().colorMaterialFace.getValue() != face || ctx().colorMaterialParameter.getValue() != mode) {
            if (caching) {
                mod(ctx().colorMaterialFace).setValue(face);
                mod(ctx().colorMaterialParameter).setValue(mode);
                ctx().lightingGeneration++;
            }
        }
    }

    /**
     * Integer lighting colour component to float: GL maps the most positive
     * representable value to 1.0 and the most negative to -1.0, so 0 stays 0.
     * This is not the shifted vertex-colour rule ((v - MIN) / MAX_UNSIGNED)
     * glColor3i uses; the integer getter (value * Integer.MAX_VALUE) is the
     * inverse of this mapping.
     */
    public static float i2f(int i) { return (float) Math.max(-1.0, i / 2147483647.0); }

    public static void enableLighting() {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordEnable(GL11.GL_LIGHTING);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().lightingState.enable();
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_LIGHTING, true);
        }

    public static void enableLight(int light) {
            if (!validLightIndex(light)) {
                return;
            }
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordEnable(GL11.GL_LIGHT0 + light);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().lightStates[light].enable();
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_LIGHT0 + light, true);
        }

    public static void enableColorMaterial() {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordEnable(GL11.GL_COLOR_MATERIAL);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().colorMaterial.enable();
            ctx().exitCapture.requireMaterialBakeInputs();
            final float r = getColor().getRed();
            final float g = getColor().getGreen();
            final float b = getColor().getBlue();
            final float a = getColor().getAlpha();
            if (ctx().colorMaterialFace.getValue() == GL11.GL_FRONT || ctx().colorMaterialFace.getValue() == GL11.GL_FRONT_AND_BACK) {
                ctx().exitCapture.material(GL11.GL_FRONT, ctx().colorMaterialParameter.getValue());
                switch (ctx().colorMaterialParameter.getValue()) {
                    case GL11.GL_AMBIENT_AND_DIFFUSE -> {
                        ctx().frontMaterial.ambient.set(r, g, b, a);
                        ctx().frontMaterial.diffuse.set(r, g, b, a);
                    }
                    case GL11.GL_AMBIENT -> ctx().frontMaterial.ambient.set(r, g, b, a);
                    case GL11.GL_DIFFUSE -> ctx().frontMaterial.diffuse.set(r, g, b, a);
                    case GL11.GL_SPECULAR -> ctx().frontMaterial.specular.set(r, g, b, a);
                    case GL11.GL_EMISSION -> ctx().frontMaterial.emission.set(r, g, b, a);
                }
            }
            if (ctx().colorMaterialFace.getValue() == GL11.GL_BACK || ctx().colorMaterialFace.getValue() == GL11.GL_FRONT_AND_BACK) {
                ctx().exitCapture.material(GL11.GL_BACK, ctx().colorMaterialParameter.getValue());
                switch (ctx().colorMaterialParameter.getValue()) {
                    case GL11.GL_AMBIENT_AND_DIFFUSE -> {
                        ctx().backMaterial.ambient.set(r, g, b, a);
                        ctx().backMaterial.diffuse.set(r, g, b, a);
                    }
                    case GL11.GL_AMBIENT -> ctx().backMaterial.ambient.set(r, g, b, a);
                    case GL11.GL_DIFFUSE -> ctx().backMaterial.diffuse.set(r, g, b, a);
                    case GL11.GL_SPECULAR -> ctx().backMaterial.specular.set(r, g, b, a);
                    case GL11.GL_EMISSION -> ctx().backMaterial.emission.set(r, g, b, a);
                }
            }
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_COLOR_MATERIAL, true);
        }

    public static void disableColorMaterial() {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordDisable(GL11.GL_COLOR_MATERIAL);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().colorMaterial.disable();
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_COLOR_MATERIAL, false);
        }

    public static void disableLighting() {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordDisable(GL11.GL_LIGHTING);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().lightingState.disable();
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_LIGHTING, false);
        }

    public static void disableLight(int light) {
            if (!validLightIndex(light)) {
                return;
            }
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordDisable(GL11.GL_LIGHT0 + light);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().lightStates[light].disable();
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_LIGHT0 + light, false);
        }

    public static void enableRescaleNormal() {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordEnable(GL12.GL_RESCALE_NORMAL);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().rescaleNormalState.enable();
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL12.GL_RESCALE_NORMAL, true);
        }

    public static void disableRescaleNormal() {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordDisable(GL12.GL_RESCALE_NORMAL);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().rescaleNormalState.disable();
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL12.GL_RESCALE_NORMAL, false);
        }

    public static void glMateriali(int face, int pname, int val) {
            // This will end up no-opping if pname != GL_SHININESS, it is invalid to call this with another pname
            // Command recording happens in glMaterialf
            glMaterialf(face, pname, (float) val);
        }

    public static int getLightingGeneration() {
            return ctx().lightingGeneration;
        }

    public static BooleanStateStack getLightingState() {
            return ctx().lightingState;
        }

    public static BooleanStateStack getRescaleNormalState() {
            return ctx().rescaleNormalState;
        }

    public static BooleanStateStack getNormalizeState() {
            return ctx().normalizeState;
        }

    public static BooleanStateStack[] getLightStates() {
            return ctx().lightStates;
        }

    public static LightStateStack[] getLightDataStates() {
            return ctx().lightDataStates;
        }

    public static BooleanStateStack getColorMaterial() {
            return ctx().colorMaterial;
        }

    public static IntegerStateStack getColorMaterialFace() {
            return ctx().colorMaterialFace;
        }

    public static IntegerStateStack getColorMaterialParameter() {
            return ctx().colorMaterialParameter;
        }

    public static LightModelStateStack getLightModel() {
            return ctx().lightModel;
        }

    public static MaterialStateStack getFrontMaterial() {
            return ctx().frontMaterial;
        }

    public static MaterialStateStack getBackMaterial() {
            return ctx().backMaterial;
        }

    public static void captureLighting(LightingSnapshot out) {
        final GLContextState glCtx = ctx();
        for (int i = 0; i < out.lights.length; i++) {
            out.lightEnabled[i] = glCtx.lightStates[i].isEnabled();
            out.lights[i].set(glCtx.lightDataStates[i]);
        }
        out.lightModel.set(glCtx.lightModel);
        out.frontMaterial.set(glCtx.frontMaterial);
        out.backMaterial.set(glCtx.backMaterial);
        out.colorMaterial = glCtx.colorMaterial.isEnabled();
        out.colorMaterialFace = glCtx.colorMaterialFace.getValue();
        out.colorMaterialParameter = glCtx.colorMaterialParameter.getValue();
        out.normalize = glCtx.normalizeState.isEnabled();
        out.rescaleNormal = glCtx.rescaleNormalState.isEnabled();
    }

    public static void applyLighting(LightingSnapshot in) {
        rejectExitCapture();
        final GLContextState glCtx = ctx();
        boolean changed = false;
        for (int i = 0; i < in.lights.length; i++) {
            glCtx.lightStates[i].setEnabled(in.lightEnabled[i]);
            if (!glCtx.lightDataStates[i].sameAs(in.lights[i])) {
                mod(glCtx.lightDataStates[i]).set(in.lights[i]);
                changed = true;
            }
        }
        if (!glCtx.lightModel.sameAs(in.lightModel)) {
            mod(glCtx.lightModel).set(in.lightModel);
            changed = true;
        }
        if (!glCtx.frontMaterial.sameAs(in.frontMaterial)) {
            mod(glCtx.frontMaterial).set(in.frontMaterial);
            changed = true;
        }
        if (!glCtx.backMaterial.sameAs(in.backMaterial)) {
            mod(glCtx.backMaterial).set(in.backMaterial);
            changed = true;
        }
        if (glCtx.colorMaterialFace.getValue() != in.colorMaterialFace || glCtx.colorMaterialParameter.getValue() != in.colorMaterialParameter) {
            mod(glCtx.colorMaterialFace).setValue(in.colorMaterialFace);
            mod(glCtx.colorMaterialParameter).setValue(in.colorMaterialParameter);
            changed = true;
        }

        glCtx.colorMaterial.setEnabled(in.colorMaterial);
        glCtx.normalizeState.setEnabled(in.normalize);
        glCtx.rescaleNormalState.setEnabled(in.rescaleNormal);
        if (changed) glCtx.lightingGeneration++;
    }
}
