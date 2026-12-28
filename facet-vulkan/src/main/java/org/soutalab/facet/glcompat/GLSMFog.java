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
import org.soutalab.facet.glcompat.stacks.FogStateStack;
import org.joml.Vector3d;
import org.soutalab.facet.glcompat.DisplayListManager.RecordMode;
import org.soutalab.facet.glcompat.hooks.GLSMHooks;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.vulkan.ImmediateFogState;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import static org.soutalab.facet.glcompat.GLStateManager.HAS_MULTIPLE_SET;
import static org.soutalab.facet.glcompat.GLStateManager.beforeUncapturedStateChange;
import static org.soutalab.facet.glcompat.GLStateManager.ctx;
import static org.soutalab.facet.glcompat.GLStateManager.rejectExitCapture;
import static org.soutalab.facet.glcompat.GLStateManager.getFogColor;
import static org.soutalab.facet.glcompat.GLStateManager.getFogMode;
import static org.soutalab.facet.glcompat.GLStateManager.isCachingEnabled;
import static org.soutalab.facet.glcompat.GLStateManager.mod;
import static org.soutalab.facet.glcompat.GLStateManager.BYPASS_CACHE;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;

public final class GLSMFog {

    private GLSMFog() {}

    public static void glFog(int pname, FloatBuffer param) {
        rejectExitCapture();
        // Recorded before validation, the GLSMDepthStencilAlpha /
        // GLSMRasterizer convention: a COMPILE-only call records the
        // command and returns without error, replay re-enters here and
        // records the refusal's error there, and COMPILE_AND_EXECUTE
        // records the error at once. Refused forms: a non-finite fog
        // colour (the shared ImmediateFogState.validColor rule the
        // other two fog stores apply, #3491), a colour buffer short of
        // the four components the executing read takes, an empty scalar
        // buffer, and an undefined pname or invalid scalar value (the
        // validScalar rule glFogf applies). The short/empty forms also
        // threw IndexOutOfBoundsException from the executing read
        // instead of being the GL_INVALID_ENUM / GL_INVALID_VALUE no-op
        // GL makes them; the recorder stores only the components
        // present, so a short buffer replays short and refuses again.
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordFog(pname, param);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (pname == GL11.GL_FOG_COLOR) {
            if (param.remaining() < 4) {
                recordRefusal(GL11.GL_INVALID_VALUE);
                return;
            }
            final int base = param.position();
            if (!ImmediateFogState.validColor(
                    param.get(base), param.get(base + 1), param.get(base + 2), param.get(base + 3))) {
                recordRefusal(GL11.GL_INVALID_VALUE);
                return;
            }
        } else if (param.remaining() < 1) {
            recordRefusal(GL11.GL_INVALID_VALUE);
            return;
        } else if (!validScalar(pname, param.get(param.position()))) {
            recordRefusal(scalarRefusalError(pname, param.get(param.position())));
            return;
        }
        if (HAS_MULTIPLE_SET.contains(pname)) {
            if (pname == GL11.GL_FOG_COLOR && isCachingEnabled()) {
                beforeUncapturedStateChange();
                // Read from the buffer position (the LWJGL pointer) without
                // mutating the caller's position.
                final int base = param.position();
                final float red = param.get(base);
                final float green = param.get(base + 1);
                final float blue = param.get(base + 2);
                final float alpha = param.get(base + 3);

                mod(ctx().fogState);
                ctx().fogState.getFogColor().set(red, green, blue);
                ctx().fogState.setFogAlpha(alpha);
                ctx().fogState.getFogColorBuffer().clear();
                ctx().fogState.getFogColorBuffer().put(red).put(green).put(blue).put(alpha).flip();
                ctx().fragmentGeneration++;
            }
        } else {
            GLSMFog.glFogf(pname, param.get(param.position()));
        }
    }

    public static void glFog(int pname, IntBuffer param) {
        // An empty buffer has no scalar to hand glFogi; the colour form
        // is refused by the float form when short of four components.
        // Recorded as the empty float form first, so a compiled empty
        // call replays empty and records its error there instead of
        // vanishing at compile time.
        if (param.remaining() < 1) {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordFog(pname, FloatBuffer.allocate(0));
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            recordRefusal(GL11.GL_INVALID_VALUE);
            return;
        }
        if (HAS_MULTIPLE_SET.contains(pname)) {
            final FloatBuffer floats = BufferUtils.createFloatBuffer(param.remaining());
            for (int i = param.position(); i < param.limit(); i++) {
                // Integer fog colours are normalized signed integers in
                // [-1, 1], matching the raw capture route (SEM_FOG_IV).
                floats.put((float) Math.max(-1.0, param.get(i) / 2147483647.0));
            }
            floats.flip();
            glFog(pname, floats);
        } else {
            glFogi(pname, param.get(param.position()));
        }
    }

    /**
     * Whether a scalar fog parameter is one this seat stores, with a value
     * GL accepts: the shared {@link ImmediateFogState#validParameter} rule
     * (mode one of GL_LINEAR/GL_EXP/GL_EXP2, density finite and
     * non-negative, start/end as given), restricted to the four scalar
     * pnames this seat owns. Callers record the call before this guard,
     * so a compiled refusal replays into the same guard and errors there.
     */
    private static boolean validScalar(int pname, float param) {
        return switch (pname) {
            // The mode is an enum carried in a float: it must name a
            // defined mode exactly. GL_LINEAR + 0.5 truncated to
            // GL_LINEAR in validParameter and landed with GL_NO_ERROR,
            // the texgen/texenv non-integral shape; refuse it instead.
            case GL11.GL_FOG_MODE -> integralEnum(param)
                    && ImmediateFogState.validParameter(pname, param);
            case GL11.GL_FOG_DENSITY, GL11.GL_FOG_START, GL11.GL_FOG_END ->
                    ImmediateFogState.validParameter(pname, param);
            default -> false;
        };
    }

    /** Whether a float-carried enum names its value exactly, with no fraction to truncate. */
    private static boolean integralEnum(float param) {
        return Float.isFinite(param) && param == (float) (int) param;
    }

    /**
     * The GL error a refused scalar fog call records: an undefined pname
     * or an unknown fog mode is GL_INVALID_ENUM, a negative or non-finite
     * density is GL_INVALID_VALUE. GL_FOG_INDEX is a defined fog pname
     * this seat does not store, so refusing it records no error rather
     * than claiming it is undefined; the NV fog-distance pname is the
     * same only for its two defined values (GL_EYE_RADIAL_NV /
     * GL_EYE_PLANE_ABSOLUTE_NV, which the raw owner stores), while any
     * other value is an undefined enum and records GL_INVALID_ENUM.
     */
    private static int scalarRefusalError(int pname, float param) {
        return switch (pname) {
            case GL11.GL_FOG_DENSITY -> GL11.GL_INVALID_VALUE;
            case GL11.GL_FOG_INDEX -> GL11.GL_NO_ERROR;
            // Exact, not truncated: GL_EYE_RADIAL_NV + 0.5 names no
            // defined distance mode, so it is an undefined enum.
            case 0x855A -> param == 0x855B || param == 0x855C
                    ? GL11.GL_NO_ERROR : GL11.GL_INVALID_ENUM;
            default -> GL11.GL_INVALID_ENUM;
        };
    }

    /**
     * Records a refusal's GL error before returning. Every GLSM guard
     * sits after display-list recording, so a COMPILE-only call has
     * already returned without reaching here, replay re-enters the guard
     * and records the error there, and COMPILE_AND_EXECUTE records it at
     * once; the guard still sits before the cache and the executor, so
     * no state moves in either cache mode and replay cannot install the
     * refused value. Returning silently made glGetError report
     * GL_NO_ERROR for calls GL errors on.
     */
    private static void recordRefusal(int error) {
        if (error != GL11.GL_NO_ERROR) {
            EXECUTOR.recordError(error);
        }
    }

    /**
     * The raw/capture scalar route's refusal gate: the capture entry and
     * the hint doors write {@link ImmediateFogState} directly, which
     * silently refuses an invalid parameter, so a raw
     * {@code glFogf(GL_FOG_DENSITY, -1)} reported GL_NO_ERROR while the
     * GLSM seat recorded GL_INVALID_VALUE. Returns {@code true} when the
     * call is refused (the caller must not write), recording the same
     * error the GLSM guard records; a parameter the owner stores --
     * including the NV fog-distance mode this seat does not -- returns
     * {@code false} and the caller's write proceeds unchanged. The raw
     * routes have no display-list recording of their own, so the error
     * records at once rather than on a replay that never happens.
     */
    public static boolean refuseRawScalar(int pname, float param) {
        // The owner's validParameter truncates a float-carried enum, so
        // a non-integral fog/distance mode would land there as the
        // truncated mode; refuse it here with the GLSM seat's error.
        if ((pname == GL11.GL_FOG_MODE || pname == 0x855A) && !integralEnum(param)) {
            recordRefusal(GL11.GL_INVALID_ENUM);
            return true;
        }
        if (ImmediateFogState.validParameter(pname, param)) {
            return false;
        }
        recordRefusal(scalarRefusalError(pname, param));
        return true;
    }

    /** The raw/capture colour form of {@link #refuseRawScalar}. */
    public static boolean refuseRawColor(float red, float green, float blue, float alpha) {
        if (ImmediateFogState.validColor(red, green, blue, alpha)) {
            return false;
        }
        recordRefusal(GL11.GL_INVALID_VALUE);
        return true;
    }

    public static void glFogf(int pname, float param) {
        rejectExitCapture();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordFogf(pname, param);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!validScalar(pname, param)) {
            recordRefusal(scalarRefusalError(pname, param));
            return;
        }
        if (isCachingEnabled()) {
            boolean changed = true;
            switch (pname) {
                case GL11.GL_FOG_DENSITY -> {
                    if (ctx().fogState.getDensity() != param) {
                        beforeUncapturedStateChange();
                        mod(ctx().fogState).setDensity(param);
                        ctx().fragmentGeneration++;
                    }
                }
                case GL11.GL_FOG_START -> {
                    if (ctx().fogState.getStart() != param) {
                        beforeUncapturedStateChange();
                        mod(ctx().fogState).setStart(param);
                        ctx().fragmentGeneration++;
                    }
                }
                case GL11.GL_FOG_END -> {
                    if (ctx().fogState.getEnd() != param) {
                        beforeUncapturedStateChange();
                        mod(ctx().fogState).setEnd(param);
                        ctx().fragmentGeneration++;
                    }
                }
                case GL11.GL_FOG_MODE -> {
                    if (ctx().fogState.getFogMode() != (int) param) {
                        beforeUncapturedStateChange();
                        mod(ctx().fogState).setFogMode((int) param);
                        ctx().fragmentGeneration++;
                    }
                }
                default -> changed = false;
            }
        }
    }

    public static void glFogi(int pname, int param) {
        rejectExitCapture();
        // The integer form accepts the same scalar pnames as glFogf, with
        // the integer converted to float; only the mode used to land, so
        // glFogi(GL_FOG_DENSITY, 2) was silently dropped.
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordFogi(pname, param);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!validScalar(pname, param)) {
            recordRefusal(scalarRefusalError(pname, param));
            return;
        }
        if (isCachingEnabled()) {
            boolean changed = true;
            switch (pname) {
                case GL11.GL_FOG_MODE -> {
                    if (ctx().fogState.getFogMode() != param) {
                        beforeUncapturedStateChange();
                        mod(ctx().fogState).setFogMode(param);
                        ctx().fragmentGeneration++;
                    }
                }
                case GL11.GL_FOG_DENSITY -> {
                    if (ctx().fogState.getDensity() != param) {
                        beforeUncapturedStateChange();
                        mod(ctx().fogState).setDensity(param);
                        ctx().fragmentGeneration++;
                    }
                }
                case GL11.GL_FOG_START -> {
                    if (ctx().fogState.getStart() != param) {
                        beforeUncapturedStateChange();
                        mod(ctx().fogState).setStart(param);
                        ctx().fragmentGeneration++;
                    }
                }
                case GL11.GL_FOG_END -> {
                    if (ctx().fogState.getEnd() != param) {
                        beforeUncapturedStateChange();
                        mod(ctx().fogState).setEnd(param);
                        ctx().fragmentGeneration++;
                    }
                }
                default -> changed = false;
            }
        }
    }

    public static void enableFog() {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordEnable(GL11.GL_FOG);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().fogMode.enable();
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_FOG, true);
        }

    public static void disableFog() {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordDisable(GL11.GL_FOG);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().fogMode.disable();
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_FOG, false);
        }

    public static Vector3d getFogColor() {
            return ctx().fogState.getFogColor();
        }

    public static void fogColor(float red, float green, float blue, float alpha) {
        rejectExitCapture();
        // Same non-finite refusal as the buffer form above.
        if (!ImmediateFogState.validColor(red, green, blue, alpha)) {
            return;
        }
            final boolean caching = isCachingEnabled();
            if (BYPASS_CACHE || !caching || red != ctx().fogState.getFogColor().x || green != ctx().fogState.getFogColor().y || blue != ctx().fogState.getFogColor().z || alpha != ctx().fogState.getFogAlpha()) {
                beforeUncapturedStateChange();
                if (caching) {
                    mod(ctx().fogState);
                    ctx().fogState.getFogColor().set(red, green, blue);
                    ctx().fogState.setFogAlpha(alpha);
                    ctx().fogState.getFogColorBuffer().clear();
                    ctx().fogState.getFogColorBuffer().put(red).put(green).put(blue).put(alpha).flip();
                    ctx().fragmentGeneration++;
                }
            }
        }

    public static FogStateStack getFogState() {
            return ctx().fogState;
        }

    public static float getFogAlpha() {
        return ctx().fogState.getFogAlpha();
    }

    public static BooleanStateStack getFogMode() {
            return ctx().fogMode;
        }
}
