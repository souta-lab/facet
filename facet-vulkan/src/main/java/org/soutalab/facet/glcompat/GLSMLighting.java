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

    public static void glGetMaterial(int face, int pname, FloatBuffer params) {
        rejectExitCapture();
        // An invalid face (GL_FRONT_AND_BACK included: it is a setter face,
        // not a getter face) is GL_INVALID_ENUM with the buffer untouched.
        if (face != GL11.GL_FRONT && face != GL11.GL_BACK) {
            return;
        }
        final MaterialStateStack state = face == GL11.GL_FRONT ? ctx().frontMaterial : ctx().backMaterial;

        switch (pname) {
            case GL11.GL_AMBIENT -> state.ambient.get(params.position(), params);
            case GL11.GL_DIFFUSE -> state.diffuse.get(params.position(), params);
            case GL11.GL_SPECULAR -> state.specular.get(params.position(), params);
            case GL11.GL_EMISSION -> state.emission.get(params.position(), params);
            case GL11.GL_SHININESS -> params.put(params.position(), state.shininess);
            case GL11.GL_COLOR_INDEXES -> state.colorIndexes.get(params.position(), params);
            default -> {
            }
        }
    }

    public static void glGetMaterial(int face, int pname, IntBuffer params) {
        if (face != GL11.GL_FRONT && face != GL11.GL_BACK) {
            return;
        }
        final FloatBuffer scratch = ctx().queryScratch;
        scratch.clear();
        glGetMaterial(face, pname, scratch);
        putLightingInts(scratch, pname, true, params);
    }

    public static void glGetLight(int light, int pname, FloatBuffer params) {
        rejectExitCapture();
        if (!validLight(light)) {
            return;
        }
        final LightStateStack state = ctx().lightDataStates[light - GL11.GL_LIGHT0];
        switch (pname) {
            case GL11.GL_AMBIENT -> state.ambient.get(params.position(), params);
            case GL11.GL_DIFFUSE -> state.diffuse.get(params.position(), params);
            case GL11.GL_SPECULAR -> state.specular.get(params.position(), params);
            case GL11.GL_POSITION -> state.position.get(params.position(), params);
            case GL11.GL_SPOT_DIRECTION -> state.spotDirection.get(params.position(), params);
            case GL11.GL_SPOT_EXPONENT -> params.put(params.position(), state.spotExponent);
            case GL11.GL_SPOT_CUTOFF -> params.put(params.position(), state.spotCutoff);
            case GL11.GL_CONSTANT_ATTENUATION -> params.put(params.position(), state.constantAttenuation);
            case GL11.GL_LINEAR_ATTENUATION -> params.put(params.position(), state.linearAttenuation);
            case GL11.GL_QUADRATIC_ATTENUATION -> params.put(params.position(), state.quadraticAttenuation);
            default -> {
            }
        }
    }

    public static void glGetLight(int light, int pname, IntBuffer params) {
        if (!validLight(light)) {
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
        if (!validMaterialFace(face)) {
            return;
        }
        // Consumers below read params relatively and more than one may run
        // (record + front + back); rewind to the entry position before each
        // so an exact-size native buffer is never read past its end.
        params.mark();
        ctx().exitCapture.material(face, pname);
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordMaterial(face, pname, params);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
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
        if (!validMaterialFace(face)) {
            return;
        }
        // Consumers below read params relatively and more than one may run
        // (record + front + back); rewind to the entry position before each
        // so an exact-size native buffer is never read past its end.
        params.mark();
        ctx().exitCapture.material(face, pname);
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            final float[] floatParams = intParamsToFloats(params, pname == GL11.GL_AMBIENT || pname == GL11.GL_DIFFUSE || pname == GL11.GL_SPECULAR
                    || pname == GL11.GL_EMISSION || pname == GL11.GL_AMBIENT_AND_DIFFUSE);
            DisplayListManager.recordMaterial(face, pname, FloatBuffer.wrap(floatParams));
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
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
        if (!validMaterialFace(face)) {
            return;
        }
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordMaterialf(face, pname, val);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (pname != GL11.GL_SHININESS) {
            // it is only valid to call glMaterialf for the GL_SHININESS parameter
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
        if (!validLight(light)) {
            return;
        }
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordLight(light, pname, params);
            if (mode == RecordMode.COMPILE) {
                return;
            }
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
        if (!validLight(light)) {
            return;
        }
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            final float[] floatParams = intParamsToFloats(params, pname == GL11.GL_AMBIENT || pname == GL11.GL_DIFFUSE || pname == GL11.GL_SPECULAR);
            DisplayListManager.recordLight(light, pname, FloatBuffer.wrap(floatParams));
            if (mode == RecordMode.COMPILE) {
                return;
            }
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
        if (!validLight(light)) {
            return;
        }
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordLightf(light, pname, param);
            if (mode == RecordMode.COMPILE) {
                return;
            }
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
        if (!validLight(light)) {
            return;
        }
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordLighti(light, pname, param);
            if (mode == RecordMode.COMPILE) {
                return;
            }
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
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordLightModel(pname, params);
            if (mode == RecordMode.COMPILE) {
                return;
            }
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
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            final float[] floatParams = intParamsToFloats(params, pname == GL11.GL_LIGHT_MODEL_AMBIENT);
            DisplayListManager.recordLightModel(pname, FloatBuffer.wrap(floatParams));
            if (mode == RecordMode.COMPILE) {
                return;
            }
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
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordLightModelf(pname, param);
            if (mode == RecordMode.COMPILE) {
                return;
            }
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
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordLightModeli(pname, param);
            if (mode == RecordMode.COMPILE) {
                return;
            }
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
        // same answer glMaterial gives for an invalid face. Storing it left
        // enableColorMaterial tracking nothing (its switches match no case),
        // and recording it made display-list replay install the bad pair again.
        if (!validMaterialFace(face) || !validColorMaterialMode(mode)) {
            return;
        }
        ctx().exitCapture.write(ExitStateCapture.COLOR_MATERIAL_SETTINGS);
        final RecordMode recordMode = DisplayListManager.getRecordMode();
        if (recordMode != RecordMode.NONE) {
            DisplayListManager.recordColorMaterial(face, mode);
            if (recordMode == RecordMode.COMPILE) {
                return;
            }
        }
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
