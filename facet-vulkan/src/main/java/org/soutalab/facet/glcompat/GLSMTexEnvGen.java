package org.soutalab.facet.glcompat;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import static org.soutalab.facet.glcompat.GLStateManager.handleTexEnvScalar;
import static org.soutalab.facet.glcompat.GLStateManager.mod;
import static org.soutalab.facet.glcompat.GLStateManager.beforeUncapturedStateChange;
import static org.soutalab.facet.glcompat.GLStateManager.ctx;
import static org.soutalab.facet.glcompat.GLStateManager.rejectExitCapture;
import static org.soutalab.facet.glcompat.GLStateManager.glTexParameterf;
import static org.soutalab.facet.glcompat.GLStateManager.isCachingEnabled;
import static org.soutalab.facet.glcompat.GLStateManager.texGenTempPlane;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;
import org.soutalab.facet.glcompat.DisplayListManager.RecordMode;

public final class GLSMTexEnvGen {

    private GLSMTexEnvGen() {}

    // Buffer forms must refuse a short buffer or a non-finite component
    // before touching tracked state: the absolute reads below otherwise
    // throw IndexOutOfBoundsException out of a GL call (after a partial
    // write, for the getters), and a NaN/infinite env colour or texgen
    // plane poisons the recorded state and its mirror. A refused call
    // leaves state and generations unchanged, as GL_INVALID_VALUE does.
    private static boolean finite4(float a, float b, float c, float d) {
        return Float.isFinite(a) && Float.isFinite(b) && Float.isFinite(c) && Float.isFinite(d);
    }

    /**
     * The active texture unit texenv/texgen state belongs to. In
     * single-table mode {@code GlStateManager.setActiveTexture} moves
     * only {@code RenderStateTable}'s unit and cancels the manager
     * body, so the GLSM context unit stays stale (normally 0): deriving
     * from the context filed a scalar write made while unit 1 was
     * active under unit 0, corrupting it, while the caller's
     * {@code NativeTextureEnvironment} mirror (which reads the table)
     * landed on unit 1. Derive from the same source that mirror uses;
     * outside single-table mode the context unit is the one the raw
     * {@code glActiveTexture} route maintains.
     */
    private static int activeUnit() {
        return org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE
                ? org.soutalab.facet.vulkan.lane2.RenderStateTable.current().activeTextureUnit()
                : ctx().activeTextureUnit.getValue();
    }

    /**
     * Aligns the GLSM context unit with {@link #activeUnit()} before
     * the legacy scalar handler, which re-derives its unit (and its
     * mirror unit) from the context. Callers validate first, so a
     * refused call moves neither state nor the unit, and a
     * COMPILE-only recording returns before here: replay syncs to the
     * unit active at replay, as GL applies the call then.
     */
    private static void syncActiveUnit() {
        final int unit = activeUnit();
        if (ctx().activeTextureUnit.getValue() != unit) {
            mod(ctx().activeTextureUnit).setValue(unit);
        }
    }

    private static boolean validCoord(int coord) {
        return coord == GL11.GL_S || coord == GL11.GL_T || coord == GL11.GL_R || coord == GL11.GL_Q;
    }

    // GL_POINT_SPRITE / GL_COORD_REPLACE (GL 2.0): defined texenv forms
    // this seat does not track (GLSMEnable tracks the enable), so they are
    // accepted without error rather than refused as undefined.
    private static final int GL_POINT_SPRITE = 0x8861;
    private static final int GL_COORD_REPLACE = 0x8862;

    /**
     * Records a refused texenv/texgen call's GL error before returning.
     * Setter guards sit after display-list recording (see the setters):
     * a COMPILE-only call records silently and errors on replay, a
     * COMPILE_AND_EXECUTE call errors at once and again on replay.
     * Getters are immediate queries, so their refusals record
     * unconditionally, including during GL_COMPILE. The guards sit
     * before any state, mirror or generation moves, in either cache
     * mode; returning silently made glGetError report GL_NO_ERROR for
     * calls GL errors on. Defined forms this seat does not track
     * (an int-buffer env colour or texgen plane, LOD bias via the
     * buffer form, POINT_SPRITE /
     * COORD_REPLACE) record no error rather than claiming they are
     * undefined.
     *
     * <p>Setters return whether the call was accepted and executed
     * (defined-but-untracked included), so raw/capture routes can mirror
     * into their native seat only for a call this seat accepted; a
     * COMPILE-only recording returns false because nothing executed yet
     * and replay mirrors through this seat.
     */
    private static void recordRefusal(int error) {
        EXECUTOR.recordError(error);
    }

    // Mirror an accepted texgen write into the NativeTexGen rendering
    // seat from this seat, so display-list replay (which re-enters only
    // this seat) lands where the immediate hint/capture/mixin routes
    // land; those routes repeat the same mirror after acceptance, which
    // is idempotent. Callers validate first and a COMPILE-only recording
    // returns before here, so a refused or unexecuted call mirrors
    // nothing.
    private static void mirrorTexGenMode(int coord, int mode) {
        org.soutalab.facet.vulkan.NativeTexGen.current().setMode(coord - GL11.GL_S, mode);
    }

    private static void mirrorTexGenPlane(int coord, int pname, float a, float b, float c, float d) {
        org.soutalab.facet.vulkan.NativeTexGen.current().setPlane(coord - GL11.GL_S, pname, a, b, c, d);
    }

    /** The scalar texenv pnames the tracked state stores (colour is buffer-only). */
    private static boolean validTexEnvScalarPname(int pname) {
        return switch (pname) {
            case GL11.GL_TEXTURE_ENV_MODE, GL13.GL_COMBINE_RGB, GL13.GL_COMBINE_ALPHA,
                 GL13.GL_SOURCE0_RGB, GL13.GL_SOURCE1_RGB, GL13.GL_SOURCE2_RGB,
                 GL13.GL_SOURCE0_ALPHA, GL13.GL_SOURCE1_ALPHA, GL13.GL_SOURCE2_ALPHA,
                 GL13.GL_OPERAND0_RGB, GL13.GL_OPERAND1_RGB, GL13.GL_OPERAND2_RGB,
                 GL13.GL_OPERAND0_ALPHA, GL13.GL_OPERAND1_ALPHA, GL13.GL_OPERAND2_ALPHA,
                 GL13.GL_RGB_SCALE, GL11.GL_ALPHA_SCALE -> true;
            default -> false;
        };
    }

    /** The five generation modes GL defines, mirroring TexGenState.setMode. */
    private static boolean validTexGenMode(int mode) {
        return switch (mode) {
            case GL11.GL_EYE_LINEAR, GL11.GL_OBJECT_LINEAR, GL11.GL_SPHERE_MAP,
                 GL13.GL_NORMAL_MAP, GL13.GL_REFLECTION_MAP -> true;
            default -> false;
        };
    }

    /**
     * Whether a float/double generation-mode value names a defined mode
     * exactly. Truncating first accepted GL_EYE_LINEAR + 0.5 as
     * GL_EYE_LINEAR in the tracked state while the raw/capture mirrors
     * rounded it to a different value, with no error either way (the
     * texenv float spelling already refuses this); a non-integral,
     * non-finite or out-of-int-range value is no mode at all.
     */
    private static boolean validTexGenModeValue(float param) {
        return param == (float) (int) param && validTexGenMode((int) param);
    }

    private static boolean validTexGenModeValue(double param) {
        return param == (double) (int) param && validTexGenMode((int) param);
    }

    private static boolean validTexGenPname(int pname) {
        return pname == GL11.GL_TEXTURE_GEN_MODE
                || pname == GL11.GL_OBJECT_PLANE || pname == GL11.GL_EYE_PLANE;
    }


    /**
     * The GL error an undefined scalar texenv value records, or 0 when
     * the value is defined for the pname. Target/pname validity is the
     * caller's check and runs first, so an undefined pname with an
     * undefined value still records GL_INVALID_ENUM for the pname.
     * Enum-valued pnames refuse an undefined value with
     * GL_INVALID_ENUM, as the texgen generation mode already does;
     * the scale pnames accept only 1, 2 and 4 and refuse anything
     * else with GL_INVALID_VALUE. Crossbar sources GL_TEXTURE0..31
     * are defined sources even though the fragment encoder tracks
     * only the first four, so they stay accepted. LOD bias takes any
     * finite value; COORD_REPLACE takes GL_TRUE/GL_FALSE.
     */
    private static int texEnvValueError(int target, int pname, int param) {
        if (target == GL_POINT_SPRITE) {
            return param == GL11.GL_FALSE || param == GL11.GL_TRUE
                    ? 0 : GL11.GL_INVALID_ENUM;
        }
        if (target != GL11.GL_TEXTURE_ENV) {
            return 0;
        }
        return switch (pname) {
            case GL11.GL_TEXTURE_ENV_MODE -> switch (param) {
                case GL11.GL_MODULATE, GL11.GL_DECAL, GL11.GL_BLEND,
                     GL11.GL_REPLACE, GL11.GL_ADD, GL13.GL_COMBINE -> 0;
                default -> GL11.GL_INVALID_ENUM;
            };
            case GL13.GL_COMBINE_RGB -> switch (param) {
                case GL11.GL_REPLACE, GL11.GL_MODULATE, GL11.GL_ADD,
                     GL13.GL_ADD_SIGNED, GL13.GL_INTERPOLATE, GL13.GL_SUBTRACT,
                     GL13.GL_DOT3_RGB, GL13.GL_DOT3_RGBA -> 0;
                default -> GL11.GL_INVALID_ENUM;
            };
            case GL13.GL_COMBINE_ALPHA -> switch (param) {
                case GL11.GL_REPLACE, GL11.GL_MODULATE, GL11.GL_ADD,
                     GL13.GL_ADD_SIGNED, GL13.GL_INTERPOLATE, GL13.GL_SUBTRACT -> 0;
                default -> GL11.GL_INVALID_ENUM;
            };
            case GL13.GL_SOURCE0_RGB, GL13.GL_SOURCE1_RGB, GL13.GL_SOURCE2_RGB,
                 GL13.GL_SOURCE0_ALPHA, GL13.GL_SOURCE1_ALPHA, GL13.GL_SOURCE2_ALPHA ->
                    param == GL11.GL_TEXTURE || param == GL13.GL_CONSTANT
                            || param == GL13.GL_PRIMARY_COLOR || param == GL13.GL_PREVIOUS
                            || (param >= GL13.GL_TEXTURE0 && param <= GL13.GL_TEXTURE0 + 31)
                            ? 0 : GL11.GL_INVALID_ENUM;
            case GL13.GL_OPERAND0_RGB, GL13.GL_OPERAND1_RGB, GL13.GL_OPERAND2_RGB ->
                    switch (param) {
                        case GL11.GL_SRC_COLOR, GL11.GL_ONE_MINUS_SRC_COLOR,
                             GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA -> 0;
                        default -> GL11.GL_INVALID_ENUM;
                    };
            case GL13.GL_OPERAND0_ALPHA, GL13.GL_OPERAND1_ALPHA, GL13.GL_OPERAND2_ALPHA ->
                    param == GL11.GL_SRC_ALPHA || param == GL11.GL_ONE_MINUS_SRC_ALPHA
                            ? 0 : GL11.GL_INVALID_ENUM;
            case GL13.GL_RGB_SCALE, GL11.GL_ALPHA_SCALE ->
                    param == 1 || param == 2 || param == 4 ? 0 : GL11.GL_INVALID_VALUE;
            default -> 0;
        };
    }

    /**
     * Float spelling of {@link #texEnvValueError}: scales keep their
     * float value, and LOD bias takes any finite value. An enum-valued
     * pname (COORD_REPLACE included) must carry an integral float in
     * int range: truncating first accepted GL_MODULATE + 0.5f as
     * GL_MODULATE in the tracked state while the native mirror rounded
     * it to a different value, with no error either way.
     */
    private static int texEnvValueError(int target, int pname, float param) {
        if (target == GL11.GL_TEXTURE_ENV
                && (pname == GL13.GL_RGB_SCALE || pname == GL11.GL_ALPHA_SCALE)) {
            return param == 1.0f || param == 2.0f || param == 4.0f
                    ? 0 : GL11.GL_INVALID_VALUE;
        }
        if (target == GL_POINT_SPRITE) {
            return param == 0.0f || param == 1.0f ? 0 : GL11.GL_INVALID_ENUM;
        }
        if (target == GL11.GL_TEXTURE_ENV && validTexEnvScalarPname(pname)
                && param != (float) (int) param) {
            return GL11.GL_INVALID_ENUM;
        }
        return texEnvValueError(target, pname, (int) param);
    }

    public static boolean glTexEnvi(int target, int pname, int param) {
        // Recorded before validation, as in GLSMDepthStencilAlpha: a
        // COMPILE-only refusal replays into the guard and errors there.
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordTexEnvi(target, pname, param);
            if (mode == RecordMode.COMPILE) {
                return false;
            }
        }
        if (!validTexEnvScalar(target, pname)) {
            recordRefusal(GL11.GL_INVALID_ENUM);
            return false;
        }
        final int valueError = texEnvValueError(target, pname, param);
        if (valueError != 0) {
            recordRefusal(valueError);
            return false;
        }
        if (target != GL_POINT_SPRITE) {
            syncActiveUnit();
            handleTexEnvScalar(target, pname, param);
        }
        return true;
    }

    public static boolean glTexEnvf(int target, int pname, float param) {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordTexEnvf(target, pname, param);
                if (mode == RecordMode.COMPILE) {
                    return false;
                }
            }
            if (!validTexEnvScalar(target, pname)) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return false;
            }
            if (!Float.isFinite(param)) {
                recordRefusal(GL11.GL_INVALID_VALUE);
                return false;
            }
            final int valueError = texEnvValueError(target, pname, param);
            if (valueError != 0) {
                recordRefusal(valueError);
                return false;
            }
            if (target != GL_POINT_SPRITE) {
                syncActiveUnit();
                handleTexEnvScalar(target, pname, param);
            }
            return true;
        }

    private static boolean validTexEnvScalar(int target, int pname) {
        if (target == GL14.GL_TEXTURE_FILTER_CONTROL) {
            return pname == GL14.GL_TEXTURE_LOD_BIAS;
        }
        if (target == GL_POINT_SPRITE) {
            return pname == GL_COORD_REPLACE;
        }
        return target == GL11.GL_TEXTURE_ENV && validTexEnvScalarPname(pname);
    }

    /** Components a buffer texenv call carries, or 0 for an undefined target/pname pair. */
    private static int texEnvBufferComponents(int target, int pname) {
        if (target == GL11.GL_TEXTURE_ENV && pname == GL11.GL_TEXTURE_ENV_COLOR) {
            return 4;
        }
        return validTexEnvScalar(target, pname) ? 1 : 0;
    }

    /** Components a buffer texgen call carries, or 0 for an undefined coord/pname pair. */
    private static int texGenBufferComponents(int coord, int pname) {
        if (!validCoord(coord) || !validTexGenPname(pname)) {
            return 0;
        }
        return pname == GL11.GL_TEXTURE_GEN_MODE ? 1 : 4;
    }

    public static boolean glTexEnv(int target, int pname, FloatBuffer params) {
        rejectExitCapture();
            // Recorded before validation (only the components present, so
            // a short buffer replays short); COMPILE returns without
            // error, replay re-enters the guards below.
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordTexEnv(target, pname, params);
                if (mode == RecordMode.COMPILE) {
                    return false;
                }
            }
            final int components = texEnvBufferComponents(target, pname);
            if (components == 0) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return false;
            }
            if (params.remaining() < components) {
                recordRefusal(GL11.GL_INVALID_VALUE);
                return false;
            }
            if (pname != GL11.GL_TEXTURE_ENV_COLOR) {
                final float value = params.get(params.position());
                if (!Float.isFinite(value)) {
                    recordRefusal(GL11.GL_INVALID_VALUE);
                    return false;
                }
                final int valueError = texEnvValueError(target, pname, value);
                if (valueError != 0) {
                    recordRefusal(valueError);
                    return false;
                }
            }
            if (target == GL11.GL_TEXTURE_ENV && pname == GL11.GL_TEXTURE_ENV_COLOR) {
                final int pos = params.position();
                if (!finite4(params.get(pos), params.get(pos + 1), params.get(pos + 2), params.get(pos + 3))) {
                    recordRefusal(GL11.GL_INVALID_VALUE);
                    return false;
                }
                beforeUncapturedStateChange();
                final int unit = activeUnit();
                final var envState = ctx().textures.getTexEnvState(unit);
                envState.beforeModify();
                envState.envColorR = params.get(pos);
                envState.envColorG = params.get(pos + 1);
                envState.envColorB = params.get(pos + 2);
                envState.envColorA = params.get(pos + 3);
                ctx().fragmentGeneration++;
                // Mirror into the store model replay reads (#3655), on the stub's active unit.
                org.soutalab.facet.vulkan.NativeTextureEnvironment.current().color(unit, target, pname,
                        envState.envColorR, envState.envColorG, envState.envColorB, envState.envColorA);
                return true;
            }
            if (target == GL11.GL_TEXTURE_ENV) {
                // Scalar pnames through a float buffer land like the
                // int-buffer and scalar forms (GLSM state plus the
                // NativeTextureEnvironment mirror in handleTexEnvScalar),
                // so display-list replay of TEXENV_FV mirrors too; a
                // non-finite component refuses as glTexEnvf does.
                final float value = params.get(params.position());
                if (!Float.isFinite(value)) {
                    recordRefusal(GL11.GL_INVALID_VALUE);
                    return false;
                }
                syncActiveUnit();
                handleTexEnvScalar(target, pname, value);
            }
            // LOD bias via the float-buffer form and POINT_SPRITE /
            // COORD_REPLACE are defined forms this seat does not track:
            // accepted without error, like the int-buffer LOD bias.
            return true;
        }

    public static boolean glTexEnv(int target, int pname, IntBuffer params) {
        rejectExitCapture();
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordTexEnv(target, pname, params);
                if (mode == RecordMode.COMPILE) {
                    return false;
                }
            }
            final int components = texEnvBufferComponents(target, pname);
            if (components == 0) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return false;
            }
            if (params.remaining() < components) {
                recordRefusal(GL11.GL_INVALID_VALUE);
                return false;
            }
            if (pname != GL11.GL_TEXTURE_ENV_COLOR) {
                final int valueError = texEnvValueError(target, pname,
                        params.get(params.position()));
                if (valueError != 0) {
                    recordRefusal(valueError);
                    return false;
                }
            }
            if (target == GL11.GL_TEXTURE_ENV && pname != GL11.GL_TEXTURE_ENV_COLOR) {
                syncActiveUnit();
                handleTexEnvScalar(target, pname, (float) params.get(params.position()));
            }
            // Int-buffer env colour, LOD bias and COORD_REPLACE are
            // defined forms this seat does not track: no error.
            return true;
        }

    public static float glGetTexEnvf(int target, int pname) {
            return (float) glGetTexEnvi(target, pname);
        }

    public static int glGetTexEnvi(int target, int pname) {
        rejectExitCapture();
            if (target == GL14.GL_TEXTURE_FILTER_CONTROL && pname == GL14.GL_TEXTURE_LOD_BIAS) return 0;
            if (target == GL_POINT_SPRITE && pname == GL_COORD_REPLACE) return 0;
            if (target != GL11.GL_TEXTURE_ENV || !validTexEnvScalarPname(pname)) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return 0;
            }

            final var envState = ctx().textures.getTexEnvState(activeUnit());
            return switch (pname) {
                case GL11.GL_TEXTURE_ENV_MODE -> envState.mode;
                case GL13.GL_COMBINE_RGB -> envState.combineRgb;
                case GL13.GL_COMBINE_ALPHA -> envState.combineAlpha;
                case GL13.GL_SOURCE0_RGB -> envState.sourceRgb[0];
                case GL13.GL_SOURCE1_RGB -> envState.sourceRgb[1];
                case GL13.GL_SOURCE2_RGB -> envState.sourceRgb[2];
                case GL13.GL_SOURCE0_ALPHA -> envState.sourceAlpha[0];
                case GL13.GL_SOURCE1_ALPHA -> envState.sourceAlpha[1];
                case GL13.GL_SOURCE2_ALPHA -> envState.sourceAlpha[2];
                case GL13.GL_OPERAND0_RGB -> envState.operandRgb[0];
                case GL13.GL_OPERAND1_RGB -> envState.operandRgb[1];
                case GL13.GL_OPERAND2_RGB -> envState.operandRgb[2];
                case GL13.GL_OPERAND0_ALPHA -> envState.operandAlpha[0];
                case GL13.GL_OPERAND1_ALPHA -> envState.operandAlpha[1];
                case GL13.GL_OPERAND2_ALPHA -> envState.operandAlpha[2];
                case GL13.GL_RGB_SCALE -> (int) envState.scaleRgb;
                case GL11.GL_ALPHA_SCALE -> (int) envState.scaleAlpha;
                default -> 0;
            };
        }

    public static boolean glGetTexEnv(int target, int pname, IntBuffer params) {
        rejectExitCapture();
            final int components = texEnvBufferComponents(target, pname);
            if (components == 0) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return false;
            }
            if (params.remaining() < components) {
                recordRefusal(GL11.GL_INVALID_VALUE);
                return false;
            }
            if (target == GL14.GL_TEXTURE_FILTER_CONTROL) {
                // Defined but untracked: validate the one component
                // first, then answer the same 0 the scalar getter does.
                params.put(params.position(), 0);
                return true;
            }
            if (target == GL_POINT_SPRITE) {
                params.put(params.position(), 0);
                return true;
            }
            if (pname == GL11.GL_TEXTURE_ENV_COLOR) {
                final var envState = ctx().textures.getTexEnvState(activeUnit());
                params.put(params.position(), (int) (envState.envColorR * 2147483647.0f));
                params.put(params.position() + 1, (int) (envState.envColorG * 2147483647.0f));
                params.put(params.position() + 2, (int) (envState.envColorB * 2147483647.0f));
                params.put(params.position() + 3, (int) (envState.envColorA * 2147483647.0f));
            } else {
                params.put(params.position(), glGetTexEnvi(target, pname));
            }
            return true;
        }

    public static boolean glGetTexEnv(int target, int pname, FloatBuffer params) {
        rejectExitCapture();
            final int components = texEnvBufferComponents(target, pname);
            if (components == 0) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return false;
            }
            if (params.remaining() < components) {
                recordRefusal(GL11.GL_INVALID_VALUE);
                return false;
            }
            if (target == GL14.GL_TEXTURE_FILTER_CONTROL) {
                params.put(params.position(), 0.0f);
                return true;
            }
            if (target == GL_POINT_SPRITE) {
                params.put(params.position(), 0.0f);
                return true;
            }
            if (pname == GL11.GL_TEXTURE_ENV_COLOR) {
                final var envState = ctx().textures.getTexEnvState(activeUnit());
                params.put(params.position(), envState.envColorR);
                params.put(params.position() + 1, envState.envColorG);
                params.put(params.position() + 2, envState.envColorB);
                params.put(params.position() + 3, envState.envColorA);
            } else {
                params.put(params.position(), (float) glGetTexEnvi(target, pname));
            }
            return true;
        }

    public static boolean glTexGeni(int coord, int pname, int param) {
            // Recorded before validation, as in the texenv setters; the
            // float/double scalar forms record through this int form,
            // which is the value this seat executes for them.
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordTexGeni(coord, pname, param);
                if (mode == RecordMode.COMPILE) {
                    return false;
                }
            }
            if (!validCoord(coord) || pname != GL11.GL_TEXTURE_GEN_MODE || !validTexGenMode(param)) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return false;
            }
            return executeTexGenMode(coord, param);
        }

    /** Applies a validated generation mode: mirror, then tracked state. */
    private static boolean executeTexGenMode(int coord, int param) {
            mirrorTexGenMode(coord, param);
            beforeUncapturedStateChange();
            if (!isCachingEnabled()) return true;
            final int unit = activeUnit();
            if (ctx().textures.getTexGenState(unit).setMode(coord, param)) {
                ctx().texGenGeneration++;
            }
            return true;
        }

    public static boolean glTexGenf(int coord, int pname, float param) {
            // Single-float form only valid for GL_TEXTURE_GEN_MODE, and
            // the value must name the mode exactly: recording goes
            // through the int command (there is no float scalar texgen
            // display-list command), so a non-integral mode records 0 --
            // no mode -- and replay refuses it with the same
            // GL_INVALID_ENUM instead of executing the truncated mode.
            // Compile-only stays silent; compile-and-execute errors at
            // once and again on replay. Nothing mirrors or moves on a
            // refusal, so the rounding raw/capture mirrors (which run
            // only on acceptance) cannot desync from the tracked state.
            final boolean integral = param == (float) (int) param;
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordTexGeni(coord, pname, integral ? (int) param : 0);
                if (mode == RecordMode.COMPILE) {
                    return false;
                }
            }
            if (!validCoord(coord) || pname != GL11.GL_TEXTURE_GEN_MODE
                    || !validTexGenModeValue(param)) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return false;
            }
            return executeTexGenMode(coord, (int) param);
        }

    public static boolean glTexGend(int coord, int pname, double param) {
            // Double spelling of glTexGenf, judged the same way.
            final boolean integral = param == (double) (int) param;
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordTexGeni(coord, pname, integral ? (int) param : 0);
                if (mode == RecordMode.COMPILE) {
                    return false;
                }
            }
            if (!validCoord(coord) || pname != GL11.GL_TEXTURE_GEN_MODE
                    || !validTexGenModeValue(param)) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return false;
            }
            return executeTexGenMode(coord, (int) param);
        }

    public static boolean glTexGen(int coord, int pname, FloatBuffer params) {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordTexGen(coord, pname, params);
                if (mode == RecordMode.COMPILE) {
                    return false;
                }
            }
            if (!validCoord(coord) || !validTexGenPname(pname)) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return false;
            }
            if (pname == GL11.GL_TEXTURE_GEN_MODE) {
                if (params.remaining() < 1) {
                    recordRefusal(GL11.GL_INVALID_VALUE);
                    return false;
                }
                if (!validTexGenModeValue(params.get(params.position()))) {
                    recordRefusal(GL11.GL_INVALID_ENUM);
                    return false;
                }
            } else {
                final int p0 = params.position();
                if (params.remaining() < 4
                        || !finite4(params.get(p0), params.get(p0 + 1), params.get(p0 + 2), params.get(p0 + 3))) {
                    recordRefusal(GL11.GL_INVALID_VALUE);
                    return false;
                }
            }
            if (pname == GL11.GL_TEXTURE_GEN_MODE) {
                mirrorTexGenMode(coord, (int) params.get(params.position()));
            } else {
                final int p0 = params.position();
                mirrorTexGenPlane(coord, pname, params.get(p0), params.get(p0 + 1),
                        params.get(p0 + 2), params.get(p0 + 3));
            }
            beforeUncapturedStateChange();
            if (!isCachingEnabled()) return true;
            final int unit = activeUnit();
            final var texGenState = ctx().textures.getTexGenState(unit);
            final int pos = params.position();
            switch (pname) {
                case GL11.GL_TEXTURE_GEN_MODE -> {
                    if (texGenState.setMode(coord, (int) params.get(pos))) {
                        ctx().texGenGeneration++;
                    }
                }
                case GL11.GL_OBJECT_PLANE -> {
                    texGenTempPlane[0] = params.get(pos);
                    texGenTempPlane[1] = params.get(pos + 1);
                    texGenTempPlane[2] = params.get(pos + 2);
                    texGenTempPlane[3] = params.get(pos + 3);
                    texGenState.setObjectPlane(coord, texGenTempPlane);
                    ctx().texGenGeneration++;
                }
                case GL11.GL_EYE_PLANE -> {
                    texGenTempPlane[0] = params.get(pos);
                    texGenTempPlane[1] = params.get(pos + 1);
                    texGenTempPlane[2] = params.get(pos + 2);
                    texGenTempPlane[3] = params.get(pos + 3);
                    texGenState.setEyePlane(coord, texGenTempPlane, ctx().modelViewMatrix);
                    ctx().texGenGeneration++;
                }
            }
            return true;
        }

    public static boolean glTexGen(int coord, int pname, DoubleBuffer params) {
            final int pos = params.position();
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordTexGen(coord, pname, params);
                if (mode == RecordMode.COMPILE) {
                    return false;
                }
            }
            if (!validCoord(coord) || !validTexGenPname(pname)) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return false;
            }
            if (pname == GL11.GL_TEXTURE_GEN_MODE) {
                if (params.remaining() < 1) {
                    recordRefusal(GL11.GL_INVALID_VALUE);
                    return false;
                }
                if (!validTexGenModeValue(params.get(pos))) {
                    recordRefusal(GL11.GL_INVALID_ENUM);
                    return false;
                }
            } else {
                if (params.remaining() < 4
                        || !finite4((float) params.get(pos), (float) params.get(pos + 1),
                                (float) params.get(pos + 2), (float) params.get(pos + 3))) {
                    recordRefusal(GL11.GL_INVALID_VALUE);
                    return false;
                }
            }
            if (pname == GL11.GL_TEXTURE_GEN_MODE) {
                mirrorTexGenMode(coord, (int) params.get(pos));
            } else {
                mirrorTexGenPlane(coord, pname, (float) params.get(pos), (float) params.get(pos + 1),
                        (float) params.get(pos + 2), (float) params.get(pos + 3));
            }
            beforeUncapturedStateChange();
            if (!isCachingEnabled()) return true;
            final int unit = activeUnit();
            final var texGenState = ctx().textures.getTexGenState(unit);
            switch (pname) {
                case GL11.GL_TEXTURE_GEN_MODE -> {
                    // Mode needs only the one component the guard checked;
                    // reading plane components here threw on a valid
                    // one-to-three-element mode buffer.
                    if (texGenState.setMode(coord, (int) params.get(pos))) {
                        ctx().texGenGeneration++;
                    }
                }
                case GL11.GL_OBJECT_PLANE -> {
                    texGenTempPlane[0] = (float) params.get(pos);
                    texGenTempPlane[1] = (float) params.get(pos + 1);
                    texGenTempPlane[2] = (float) params.get(pos + 2);
                    texGenTempPlane[3] = (float) params.get(pos + 3);
                    texGenState.setObjectPlane(coord, texGenTempPlane);
                    ctx().texGenGeneration++;
                }
                case GL11.GL_EYE_PLANE -> {
                    texGenTempPlane[0] = (float) params.get(pos);
                    texGenTempPlane[1] = (float) params.get(pos + 1);
                    texGenTempPlane[2] = (float) params.get(pos + 2);
                    texGenTempPlane[3] = (float) params.get(pos + 3);
                    texGenState.setEyePlane(coord, texGenTempPlane, ctx().modelViewMatrix);
                    ctx().texGenGeneration++;
                }
            }
            return true;
        }

    public static boolean glTexGen(int coord, int pname, IntBuffer params) {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordTexGen(coord, pname, params);
                if (mode == RecordMode.COMPILE) {
                    return false;
                }
            }
            final int components = texGenBufferComponents(coord, pname);
            if (components == 0) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return false;
            }
            if (params.remaining() < components) {
                recordRefusal(GL11.GL_INVALID_VALUE);
                return false;
            }
            // The int-buffer plane form is defined GL this seat does not track.
            if (pname != GL11.GL_TEXTURE_GEN_MODE) return true;
            if (!validTexGenMode(params.get(params.position()))) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return false;
            }
            mirrorTexGenMode(coord, params.get(params.position()));
            beforeUncapturedStateChange();
            if (!isCachingEnabled()) return true;
            final int unit = activeUnit();
            if (ctx().textures.getTexGenState(unit).setMode(coord, params.get(params.position()))) {
                ctx().texGenGeneration++;
            }
            return true;
        }

    public static int glGetTexGeni(int coord, int pname) {
        rejectExitCapture();
            if (!validCoord(coord) || pname != GL11.GL_TEXTURE_GEN_MODE) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return 0;
            }
            return ctx().textures.getTexGenState(activeUnit()).getMode(coord);
        }

    public static float glGetTexGenf(int coord, int pname) {
            return (float) glGetTexGeni(coord, pname);
        }

    public static double glGetTexGend(int coord, int pname) {
            return glGetTexGeni(coord, pname);
        }

    public static boolean glGetTexGen(int coord, int pname, IntBuffer params) {
            if (!validCoord(coord) || !validTexGenPname(pname)) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return false;
            }
            if (params.remaining() < (pname == GL11.GL_TEXTURE_GEN_MODE ? 1 : 4)) {
                recordRefusal(GL11.GL_INVALID_VALUE);
                return false;
            }
            // The int-buffer plane form is defined GL this seat does not track.
            if (pname == GL11.GL_TEXTURE_GEN_MODE) {
                params.put(params.position(), glGetTexGeni(coord, pname));
            }
            return true;
        }

    public static boolean glGetTexGen(int coord, int pname, FloatBuffer params) {
        rejectExitCapture();
            if (!validCoord(coord) || !validTexGenPname(pname)) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return false;
            }
            if (params.remaining() < (pname == GL11.GL_TEXTURE_GEN_MODE ? 1 : 4)) {
                recordRefusal(GL11.GL_INVALID_VALUE);
                return false;
            }
            final var state = ctx().textures.getTexGenState(activeUnit());
            if (pname == GL11.GL_TEXTURE_GEN_MODE) {
                params.put(params.position(), (float) state.getMode(coord));
            } else if (pname == GL11.GL_OBJECT_PLANE) {
                final float[] plane = state.getObjectPlane(coord);
                params.put(params.position(), plane[0]);
                params.put(params.position() + 1, plane[1]);
                params.put(params.position() + 2, plane[2]);
                params.put(params.position() + 3, plane[3]);
            } else if (pname == GL11.GL_EYE_PLANE) {
                final float[] plane = state.getEyePlane(coord);
                params.put(params.position(), plane[0]);
                params.put(params.position() + 1, plane[1]);
                params.put(params.position() + 2, plane[2]);
                params.put(params.position() + 3, plane[3]);
            }
            return true;
        }

    public static boolean glGetTexGen(int coord, int pname, DoubleBuffer params) {
        rejectExitCapture();
            if (!validCoord(coord) || !validTexGenPname(pname)) {
                recordRefusal(GL11.GL_INVALID_ENUM);
                return false;
            }
            if (params.remaining() < (pname == GL11.GL_TEXTURE_GEN_MODE ? 1 : 4)) {
                recordRefusal(GL11.GL_INVALID_VALUE);
                return false;
            }
            final var state = ctx().textures.getTexGenState(activeUnit());
            if (pname == GL11.GL_TEXTURE_GEN_MODE) {
                params.put(params.position(), state.getMode(coord));
            } else if (pname == GL11.GL_OBJECT_PLANE) {
                final float[] plane = state.getObjectPlane(coord);
                params.put(params.position(), plane[0]);
                params.put(params.position() + 1, plane[1]);
                params.put(params.position() + 2, plane[2]);
                params.put(params.position() + 3, plane[3]);
            } else if (pname == GL11.GL_EYE_PLANE) {
                final float[] plane = state.getEyePlane(coord);
                params.put(params.position(), plane[0]);
                params.put(params.position() + 1, plane[1]);
                params.put(params.position() + 2, plane[2]);
                params.put(params.position() + 3, plane[3]);
            }
            return true;
        }
}
