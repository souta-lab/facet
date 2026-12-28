package org.soutalab.facet.glcompat;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.GLContextState;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.glcompat.stacks.MatrixModeStack;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import org.joml.Matrix4fStack;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.glcompat.DisplayListManager.RecordMode;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.joml.Quaternionf;

import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;

import static org.soutalab.facet.glcompat.GLStateManager.LOGGER;
import static org.soutalab.facet.glcompat.GLStateManager.beforeUncapturedStateChange;
import static org.soutalab.facet.glcompat.GLStateManager.bumpMatrixGeneration;
import static org.soutalab.facet.glcompat.GLStateManager.conversionMatrix4d;
import static org.soutalab.facet.glcompat.GLStateManager.conversionMatrix4f;
import static org.soutalab.facet.glcompat.GLStateManager.ctx;
import static org.soutalab.facet.glcompat.GLStateManager.rejectExitCapture;
import static org.soutalab.facet.glcompat.GLStateManager.getMatrixStack;
import static org.soutalab.facet.glcompat.GLStateManager.initConfig;
import static org.soutalab.facet.glcompat.GLStateManager.isCachingEnabled;
import static org.soutalab.facet.glcompat.GLStateManager.mod;
import static org.soutalab.facet.glcompat.GLStateManager.multMatrix;
import static org.soutalab.facet.glcompat.GLStateManager.rotation;
import static org.soutalab.facet.glcompat.GLSMTextures.glGenerateMipmap;
import static org.soutalab.facet.glcompat.GLStateManager.MAT4_STACK_CURR_DEPTH;
import static org.soutalab.facet.glcompat.GLStateManager.glTexImage2D;
import static org.soutalab.facet.glcompat.GLStateManager.gluBuffer;
import static org.soutalab.facet.glcompat.GLStateManager.gluMatrix2;
import static org.soutalab.facet.glcompat.GLStateManager.gluMatrix;
import static org.soutalab.facet.glcompat.GLStateManager.gluVec4;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;

public final class GLSMMatrices {

    /** Sneaky-throw idiom (replaces lombok  in this file). */
    @SuppressWarnings("unchecked")
    static <T extends Throwable> void sneakyThrow(Throwable t) throws T {
        throw (T) t;
    }

    private GLSMMatrices() {}

    /** Absolute changes replace the matrix, so a capture cannot model them as a relative edit. */
    private static void beforeMatrixChange(GLContextState c, boolean absolute) {
        c.exitCapture.matrixChange(absolute);
        if (isUncapturedMatrix(c)) beforeUncapturedStateChange();
    }

    /**
     * Matrices the batches replay themselves: the modelview stack and the texture matrix of unit 0.
     * Projection and every other texture unit change what a queued vertex means, so they flush.
     */
    private static boolean isUncapturedMatrix(GLContextState c) {
        final int mode = c.matrixMode.getMode();
        return mode == GL11.GL_PROJECTION || (mode == GL11.GL_TEXTURE && c.activeTextureUnit.getValue() != 0);
    }

    /** Whether {@code mode} names a matrix stack GL defines for glMatrixMode. */
    public static boolean validMatrixMode(int mode) {
        return mode == GL11.GL_MODELVIEW || mode == GL11.GL_PROJECTION
                || mode == GL11.GL_TEXTURE || mode == GL11.GL_COLOR;
    }

    public static void glMatrixMode(int mode) {
        // GL defines only the four matrix modes above; any other mode is
        // GL_INVALID_ENUM with the current mode unchanged. MatrixMode.setMode
        // already dropped it from the cache, but silently, so glGetError
        // reported GL_NO_ERROR. The display-list command is recorded first
        // and GL_COMPILE returns without an error, so replay re-enters this
        // guard and records GL_INVALID_ENUM there; compile-and-execute
        // records the call and errors at once. The guard sits before the
        // cache, so no mode state moves in either cache mode and replay
        // cannot install the refused mode.
        final GLContextState glCtx = ctx();
        glCtx.exitCapture.write(ExitStateCapture.MATRIX_MODE);
        final RecordMode recordMode = DisplayListManager.getRecordMode();
        if (recordMode != RecordMode.NONE) {
            DisplayListManager.recordMatrixMode(mode);
            DisplayListManager.resetRelativeTransform();  // Mode switch is a barrier - reset delta tracking
            if (recordMode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!validMatrixMode(mode)) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        mod(glCtx.matrixMode).setMode(mode);
    }


    /**
     * Whether the sixteen entries a load/multiply buffer carries are all
     * finite on the float values the stack actually receives (the
     * glRotated convention), reading only the sixteen entries at the
     * buffer position without moving it. A NaN/infinite entry, a finite
     * double that casts to float infinity, or a buffer holding fewer
     * than sixteen entries would write NaN/Infinity into the tracked
     * stack top (or read past the buffer) and bake it into a compiling
     * display list's recorded matrix or collapsed relative transform,
     * poisoning every later draw until pop/loadIdentity — the
     * glRotatef/glTranslatef hole in the two buffer entries. GL defines
     * no error for these inputs, so the refusal is silent, as with
     * glRotatef, and it runs before the exit capture, the recording and
     * the stack, so a refused call moves no state in either cache mode
     * and is not recorded: recording a refused multiply would poison
     * the collapsed relative transform and lose the valid transforms
     * collapsed with it on replay, and a refused load would reset that
     * transform. Huge finite entries stay valid.
     */
    public static boolean finiteMatrix(FloatBuffer m) {
        if (m.remaining() < 16) return false;
        final int position = m.position();
        for (int i = 0; i < 16; i++) {
            if (!Float.isFinite(m.get(position + i))) return false;
        }
        return true;
    }

    /** Double form of {@link #finiteMatrix(FloatBuffer)}, judged on the float cast. */
    public static boolean finiteMatrix(DoubleBuffer m) {
        if (m.remaining() < 16) return false;
        final int position = m.position();
        for (int i = 0; i < 16; i++) {
            if (!Float.isFinite((float) m.get(position + i))) return false;
        }
        return true;
    }

    public static void glLoadMatrix(FloatBuffer m) {
        if (!finiteMatrix(m)) return;
        final GLContextState glCtx = ctx();
        beforeMatrixChange(glCtx, true);
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            final Matrix4f matrix = new Matrix4f().set(m);
            m.rewind();
            DisplayListManager.recordLoadMatrix(matrix);
            DisplayListManager.resetRelativeTransform();
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (isCachingEnabled()) {
            GLStateManager.getMatrixStack(glCtx).set(m);
            bumpMatrixGeneration(glCtx);
        }
    }

    public static void glLoadMatrix(DoubleBuffer m) {
        if (!finiteMatrix(m)) return;
        final GLContextState glCtx = ctx();
        beforeMatrixChange(glCtx, true);
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            conversionMatrix4d.set(m);
            m.rewind();
            final Matrix4f floatMatrix = new Matrix4f();
            floatMatrix.set(conversionMatrix4d);
            DisplayListManager.recordLoadMatrix(floatMatrix);
            DisplayListManager.resetRelativeTransform();
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (isCachingEnabled()) {
            conversionMatrix4d.set(m);
            GLStateManager.getMatrixStack(glCtx).set(conversionMatrix4d);
            bumpMatrixGeneration(glCtx);
        }
    }

    public static void glLoadIdentity() {
        final GLContextState glCtx = ctx();
        beforeMatrixChange(glCtx, true);
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordLoadIdentity();
            DisplayListManager.resetRelativeTransform();
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (isCachingEnabled()) {
            GLStateManager.getMatrixStack(glCtx).identity();
            bumpMatrixGeneration(glCtx);
        }
    }

    /**
     * Whether a translate/scale triple is finite on the float values the
     * stack actually receives (the glRotated convention): a NaN/infinite
     * component, or a finite double that casts to float infinity, would
     * write NaN/Infinity into the tracked stack top and the recorded
     * relative transform, poisoning every later draw until pop/load.
     * GL defines no error for these inputs, so the refusal is silent,
     * as with glRotatef; zero and negative scale factors stay valid.
     */
    public static boolean finiteTransform(float x, float y, float z) {
        return Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z);
    }

    /** Double form of {@link #finiteTransform(float, float, float)}, judged on the float cast. */
    public static boolean finiteTransform(double x, double y, double z) {
        return finiteTransform((float) x, (float) y, (float) z);
    }

    public static void glTranslatef(float x, float y, float z) {
        if (!finiteTransform(x, y, z)) {
            // Record first, then refuse (the glOrtho placement): a refused
            // call compiled into a list is recorded as the raw TRANSLATE
            // command so replay re-enters this guard and refuses again,
            // instead of baking NaN/Infinity into the relative transform.
            // The guard sits before beforeMatrixChange, so no stack,
            // generation or exit-capture state moves.
            final RecordMode recordMode = DisplayListManager.getRecordMode();
            if (recordMode != RecordMode.NONE) {
                DisplayListManager.recordTranslate(x, y, z);
            }
            return;
        }
        final GLContextState glCtx = ctx();
        beforeMatrixChange(glCtx, false);
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.updateRelativeTransform(x, y, z, DisplayListManager.TransformOp.TRANSLATE, null);
            if (mode == RecordMode.COMPILE) return;
        }
        if (isCachingEnabled()) {
            GLStateManager.getMatrixStack(glCtx).translate(x, y, z);
            bumpMatrixGeneration(glCtx);
        }
    }

    public static void glTranslated(double x, double y, double z) {
        if (!finiteTransform(x, y, z)) {
            final RecordMode recordMode = DisplayListManager.getRecordMode();
            if (recordMode != RecordMode.NONE) {
                DisplayListManager.recordTranslate(x, y, z);
            }
            return;
        }
        final GLContextState glCtx = ctx();
        beforeMatrixChange(glCtx, false);
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.updateRelativeTransform((float) x, (float) y, (float) z, DisplayListManager.TransformOp.TRANSLATE, null);
            if (mode == RecordMode.COMPILE) return;
        }
        if (isCachingEnabled()) {
            GLStateManager.getMatrixStack(glCtx).translate((float) x, (float) y, (float) z);
            bumpMatrixGeneration(glCtx);
        }
    }

    public static void glScalef(float x, float y, float z) {
        if (!finiteTransform(x, y, z)) {
            // Record first, then refuse, as with glTranslatef above.
            final RecordMode recordMode = DisplayListManager.getRecordMode();
            if (recordMode != RecordMode.NONE) {
                DisplayListManager.recordScale(x, y, z);
            }
            return;
        }
        final GLContextState glCtx = ctx();
        beforeMatrixChange(glCtx, false);
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.updateRelativeTransform(x, y, z, DisplayListManager.TransformOp.SCALE, null);
            if (mode == RecordMode.COMPILE) return;
        }
        if (isCachingEnabled()) {
            GLStateManager.getMatrixStack(glCtx).scale(x, y, z);
            bumpMatrixGeneration(glCtx);
        }
    }

    public static void glScaled(double x, double y, double z) {
        if (!finiteTransform(x, y, z)) {
            final RecordMode recordMode = DisplayListManager.getRecordMode();
            if (recordMode != RecordMode.NONE) {
                DisplayListManager.recordScale(x, y, z);
            }
            return;
        }
        final GLContextState glCtx = ctx();
        beforeMatrixChange(glCtx, false);
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.updateRelativeTransform((float) x, (float) y, (float) z, DisplayListManager.TransformOp.SCALE, null);
            if (mode == RecordMode.COMPILE) return;
        }
        if (isCachingEnabled()) {
            GLStateManager.getMatrixStack(glCtx).scale((float) x, (float) y, (float) z);
            bumpMatrixGeneration(glCtx);
        }
    }

    public static void glMultMatrix(FloatBuffer floatBuffer) {
        if (!finiteMatrix(floatBuffer)) return;
        final GLContextState glCtx = ctx();
        beforeMatrixChange(glCtx, false);
        multMatrix.set(floatBuffer);
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.updateRelativeTransform(multMatrix);
            if (mode == RecordMode.COMPILE) return;
        }
        if (isCachingEnabled()) {
            GLStateManager.getMatrixStack(glCtx).mul(multMatrix);
            bumpMatrixGeneration(glCtx);
        }
    }

    public static void glMultMatrix(DoubleBuffer matrix) {
        if (!finiteMatrix(matrix)) return;
        final GLContextState glCtx = ctx();
        beforeMatrixChange(glCtx, false);
        conversionMatrix4d.set(matrix);
        conversionMatrix4f.set(conversionMatrix4d);
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.updateRelativeTransform(conversionMatrix4f);
            if (mode == RecordMode.COMPILE) return;
        }
        if (isCachingEnabled()) {
            GLStateManager.getMatrixStack(glCtx).mul(conversionMatrix4f);
            bumpMatrixGeneration(glCtx);
        }
    }

    public static void glRotatef(float angle, float x, float y, float z) {
        // A non-finite angle/axis (or a finite axis whose squared length overflows,
        // which normalizes to a zero axis) would write NaN/garbage into the tracked
        // stack top and the recorded relative transform; refuse it like the zero axis.
        if (!Float.isFinite(angle) || !Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) return;
        final float lenSq = x * x + y * y + z * z;
        if (lenSq == 0.0f || !Float.isFinite(lenSq)) return;
        final GLContextState glCtx = ctx();
        beforeMatrixChange(glCtx, false);
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            rotation.set(x, y, z).normalize();
            DisplayListManager.updateRelativeTransform(angle, 0, 0, DisplayListManager.TransformOp.ROTATE, rotation);
            if (mode == RecordMode.COMPILE) return;
        }
        if (isCachingEnabled()) {
            rotation.set(x, y, z).normalize();
            GLStateManager.getMatrixStack(glCtx).rotate((float) Math.toRadians(angle), rotation);
            bumpMatrixGeneration(glCtx);
        }
    }

    public static void glRotated(double angle, double x, double y, double z) {
        // Same refusal as glRotatef, judged on the float values the stack actually
        // receives: a finite double can still cast to infinity, and a tiny axis can
        // cast to the zero axis whose normalize is NaN.
        if (!Double.isFinite(angle) || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return;
        if (!Float.isFinite((float) angle) || !Float.isFinite((float) x)
                || !Float.isFinite((float) y) || !Float.isFinite((float) z)) return;
        final float fx = (float) x, fy = (float) y, fz = (float) z;
        final float lenSq = fx * fx + fy * fy + fz * fz;
        if (lenSq == 0.0f || !Float.isFinite(lenSq)) return;
        final GLContextState glCtx = ctx();
        beforeMatrixChange(glCtx, false);
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            rotation.set((float) x, (float) y, (float) z).normalize();
            DisplayListManager.updateRelativeTransform((float) angle, 0, 0, DisplayListManager.TransformOp.ROTATE, rotation);
            if (mode == RecordMode.COMPILE) return;
        }
        if (isCachingEnabled()) {
            rotation.set((float) x, (float) y, (float) z).normalize();
            GLStateManager.getMatrixStack(glCtx).rotate((float) Math.toRadians(angle), rotation);
            bumpMatrixGeneration(glCtx);
        }
    }

    /**
     * Whether {@code glOrtho} defines a matrix for these planes, judged on
     * the float values the stack actually receives (the glRotated
     * convention): GL makes equal left/right, bottom/top or near/far
     * planes GL_INVALID_VALUE, and a non-finite plane (or a finite double
     * that casts to infinity, or two distinct doubles that cast to the
     * same float) would write Inf/NaN into the tracked stack.
     */
    public static boolean validOrtho(double left, double right, double bottom, double top,
                                     double zNear, double zFar) {
        final float l = (float) left, r = (float) right, b = (float) bottom, t = (float) top;
        final float n = (float) zNear, f = (float) zFar;
        return Float.isFinite(l) && Float.isFinite(r) && Float.isFinite(b) && Float.isFinite(t)
                && Float.isFinite(n) && Float.isFinite(f)
                && l != r && b != t && n != f;
    }

    /**
     * Whether {@code glFrustum} defines a matrix for these planes, judged
     * as {@link #validOrtho}: GL additionally makes a non-positive near or
     * far plane GL_INVALID_VALUE.
     */
    public static boolean validFrustum(double left, double right, double bottom, double top,
                                       double zNear, double zFar) {
        return validOrtho(left, right, bottom, top, zNear, zFar)
                && (float) zNear > 0.0f && (float) zFar > 0.0f;
    }

    public static void glOrtho(double left, double right, double bottom, double top, double zNear, double zFar) {
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (!validOrtho(left, right, bottom, top, zNear, zFar)) {
            // Record first, then validate (the #6947 convention): a refused
            // call compiled into a list is recorded as the raw ORTHO command
            // so replay re-enters this guard and records GL_INVALID_VALUE,
            // instead of baking an Inf/NaN matrix into the relative
            // transform; compile-and-execute errors at once and again on
            // replay. The guard sits before beforeMatrixChange, so no
            // stack, generation or exit-capture state moves.
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordOrtho(left, right, bottom, top, zNear, zFar);
                if (mode == RecordMode.COMPILE) return;
            }
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        final GLContextState glCtx = ctx();
        beforeMatrixChange(glCtx, false);
        if (mode != RecordMode.NONE) {
            DisplayListManager.updateRelativeTransformOrtho(left, right, bottom, top, zNear, zFar);
            if (mode == RecordMode.COMPILE) return;
        }
        if (isCachingEnabled()) {
            GLStateManager.getMatrixStack(glCtx).ortho((float) left, (float) right, (float) bottom, (float) top, (float) zNear, (float) zFar);
            bumpMatrixGeneration(glCtx);
        }
    }

    public static void glFrustum(double left, double right, double bottom, double top, double zNear, double zFar) {
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (!validFrustum(left, right, bottom, top, zNear, zFar)) {
            // Record first, then validate, as with glOrtho above.
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordFrustum(left, right, bottom, top, zNear, zFar);
                if (mode == RecordMode.COMPILE) return;
            }
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        final GLContextState glCtx = ctx();
        beforeMatrixChange(glCtx, false);
        if (mode != RecordMode.NONE) {
            DisplayListManager.updateRelativeTransformFrustum(left, right, bottom, top, zNear, zFar);
            if (mode == RecordMode.COMPILE) return;
        }
        if (isCachingEnabled()) {
            GLStateManager.getMatrixStack(glCtx).frustum((float) left, (float) right, (float) bottom, (float) top, (float) zNear, (float) zFar);
            bumpMatrixGeneration(glCtx);
        }
    }

    public static void glPushMatrix() {
        final GLContextState glCtx = ctx();
        glCtx.exitCapture.pushMatrix();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordPushMatrix();
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (isCachingEnabled()) {
            try {
                GLStateManager.getMatrixStack(glCtx).pushMatrix();
            } catch (IllegalStateException ignored) {
                // A push on a full stack is GL_STACK_OVERFLOW with the stack
                // unchanged; swallowing it silently made glGetError report
                // GL_NO_ERROR. This catch is only reached when the call
                // executes (a compiling list returns above, and replay
                // re-executes the recorded push), so the error is recorded
                // unconditionally here.
                EXECUTOR.recordError(GL11.GL_STACK_OVERFLOW);
                glCtx.exitCapture.reject();
                if (initConfig != null && initConfig.isLwjglDebug()) LOGGER.warn("Matrix stack overflow ", new Throwable());
            }
        }
    }

    public static void glPopMatrix() {
        final GLContextState glCtx = ctx();
        glCtx.exitCapture.popMatrix();
        if (isUncapturedMatrix(glCtx)) beforeUncapturedStateChange();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordPopMatrix();
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (isCachingEnabled()) {
            try {
                GLStateManager.getMatrixStack(glCtx).popMatrix();
                bumpMatrixGeneration(glCtx);
            } catch (IllegalStateException ignored) {
                // A pop on a stack holding only its base matrix is
                // GL_STACK_UNDERFLOW with the stack (and the generation,
                // bumped only on success above) unchanged; swallowing it
                // silently made glGetError report GL_NO_ERROR. As with the
                // push catch, this is only reached on execution, never
                // while merely compiling.
                EXECUTOR.recordError(GL11.GL_STACK_UNDERFLOW);
                glCtx.exitCapture.reject();
                if (initConfig != null && initConfig.isLwjglDebug()) LOGGER.warn("Matrix stack underflow ", new Throwable());
            }
        }
    }

    public static void glScalef(double x, double y, double z) {
        glScaled(x, y, z);
    }

    public static void glTranslatef(double x, double y, double z) {
        glTranslated(x, y, z);
    }

    /**
     * Double-precision angle form of {@link #glRotatef(float, float, float, float)}.
     *
     * <p>The GLSM redirector rewrites vanilla {@code GlStateManager.rotate} calls to this class by
     * method name while preserving the caller's descriptor. HBM's Nuclear Tech (Community Edition)
     * calls the {@code rotate(double, float, float, float)} overload from its tile entity item
     * renderers (issue #64); without this overload the rewritten call resolved to nothing and the
     * game crashed with {@code NoSuchMethodError}.</p>
     */
    public static void glRotatef(double angle, float x, float y, float z) {
        glRotatef((float) angle, x, y, z);
    }

    public static void glRotatef(Quaternionf quaternion) {
        if (!Float.isFinite(quaternion.x) || !Float.isFinite(quaternion.y)
                || !Float.isFinite(quaternion.z) || !Float.isFinite(quaternion.w)) return;
        float x = quaternion.x;
        float y = quaternion.y;
        float z = quaternion.z;
        float w = quaternion.w;
        // Finite components can still overflow the constructed entries (products
        // past Float.MAX_VALUE, or Infinity - Infinity); glMultMatrix does not
        // validate them, so refuse before any state moves if one is non-finite.
        float m00 = 1.0F - 2.0F * y * y - 2.0F * z * z;
        float m01 = 2.0F * x * y + 2.0F * w * z;
        float m02 = 2.0F * x * z - 2.0F * w * y;
        float m10 = 2.0F * x * y - 2.0F * w * z;
        float m11 = 1.0F - 2.0F * x * x - 2.0F * z * z;
        float m12 = 2.0F * y * z + 2.0F * w * x;
        float m20 = 2.0F * x * z + 2.0F * w * y;
        float m21 = 2.0F * y * z - 2.0F * w * x;
        float m22 = 1.0F - 2.0F * x * x - 2.0F * y * y;
        if (!Float.isFinite(m00) || !Float.isFinite(m01) || !Float.isFinite(m02)
                || !Float.isFinite(m10) || !Float.isFinite(m11) || !Float.isFinite(m12)
                || !Float.isFinite(m20) || !Float.isFinite(m21) || !Float.isFinite(m22)) return;
        FloatBuffer buffer = BufferUtils.createFloatBuffer(16);
        buffer.put(m00);
        buffer.put(m01);
        buffer.put(m02);
        buffer.put(0.0F);
        buffer.put(m10);
        buffer.put(m11);
        buffer.put(m12);
        buffer.put(0.0F);
        buffer.put(m20);
        buffer.put(m21);
        buffer.put(m22);
        buffer.put(0.0F);
        buffer.put(0.0F);
        buffer.put(0.0F);
        buffer.put(0.0F);
        buffer.put(1.0F);
        buffer.flip();
        glMultMatrix(buffer);
    }

        public static int getMatrixStackDepth(Matrix4fStack stack) {
            // JOML's curr is 0-based (0 = no pushes), but OpenGL starts at 1 (base matrix counts)
            try {
                return (int) MAT4_STACK_CURR_DEPTH.invokeExact(stack) + 1;
            } catch (Throwable t) {
                // sneaky-throw (was lombok ): propagate unwrapped
                GLSMMatrices.<RuntimeException>sneakyThrow(t);
                throw new AssertionError(t);
            }
        }

    public static void setModelViewMatrix(Matrix4fc m) {
            final GLContextState glCtx = ctx();
            glCtx.exitCapture.matrixChange(GL11.GL_MODELVIEW, 0, true);
            if (isCachingEnabled()) {
                glCtx.modelViewMatrix.set(m);
                glCtx.mvGeneration++;
            }
        }

    public static void setTextureMatrix(int unit, Matrix4fc m) {
            final GLContextState glCtx = ctx();
            glCtx.exitCapture.matrixChange(GL11.GL_TEXTURE, unit, true);
            if (unit != 0) beforeUncapturedStateChange();
            if (isCachingEnabled()) {
                glCtx.textures.getTextureUnitMatrix(unit).set(m);
                glCtx.texMatrixGeneration++;
            }
        }

    public static void setProjectionMatrix(Matrix4fc m) {
        rejectExitCapture();
            final GLContextState glCtx = ctx();
            glCtx.exitCapture.matrixChange(GL11.GL_PROJECTION, 0, true);
            if (isCachingEnabled()) {
                glCtx.projectionMatrix.set(m);
                glCtx.projGeneration++;
            }
        }

    public static void applyMultMatrix(Matrix4f multMatrix) {
            final GLContextState glCtx = ctx();
            beforeMatrixChange(glCtx, false);
            if (isCachingEnabled()) {
                GLStateManager.getMatrixStack(glCtx).mul(multMatrix);
                bumpMatrixGeneration(glCtx);
            }
        }

    public static void gluPerspective(float fovy, float aspect, float zNear, float zFar) {
            gluMatrix.identity().perspective((float) Math.toRadians(fovy), aspect, zNear, zFar);
            gluMatrix.get(0, gluBuffer);
            GLSMMatrices.glMultMatrix(gluBuffer);
        }

    public static void gluLookAt(float eyex, float eyey, float eyez, float centerx, float centery, float centerz, float upx, float upy, float upz) {
            gluMatrix.identity().lookAt(eyex, eyey, eyez, centerx, centery, centerz, upx, upy, upz);
            gluMatrix.get(0, gluBuffer);
            GLSMMatrices.glMultMatrix(gluBuffer);
        }

    public static void gluOrtho2D(float left, float right, float bottom, float top) {
            GLSMMatrices.glOrtho(left, right, bottom, top, -1.0, 1.0);
        }

    public static void gluPickMatrix(float x, float y, float deltaX, float deltaY, IntBuffer viewport) {
        rejectExitCapture();
            if (deltaX <= 0 || deltaY <= 0) return;
            GLSMMatrices.glTranslatef(
                    (viewport.get(viewport.position() + 2) - 2 * (x - viewport.get(viewport.position() + 0))) / deltaX,
                    (viewport.get(viewport.position() + 3) - 2 * (y - viewport.get(viewport.position() + 1))) / deltaY,
                    0);
            GLSMMatrices.glScalef(viewport.get(viewport.position() + 2) / deltaX, viewport.get(viewport.position() + 3) / deltaY, 1.0f);
        }

    public static int gluBuild2DMipmaps(int target, int components, int width, int height, int format, int type, ByteBuffer data) {
            if (width < 1 || height < 1) return 100901 /* GLU_INVALID_VALUE */;
            glTexImage2D(target, 0, components, width, height, 0, format, type, data);
            glGenerateMipmap(target);
            return 0;
        }

    public static String gluErrorString(int errorCode) {
            return switch (errorCode) {
                case 100900 /* GLU_INVALID_ENUM */ -> "Invalid enum (glu)";
                case 100901 /* GLU_INVALID_VALUE */ -> "Invalid value (glu)";
                case 100902 /* GLU_OUT_OF_MEMORY */ -> "Out of memory (glu)";
                case GL11.GL_NO_ERROR -> "No error";
                case GL11.GL_INVALID_ENUM -> "Invalid enum";
                case GL11.GL_INVALID_VALUE -> "Invalid value";
                case GL11.GL_INVALID_OPERATION -> "Invalid operation";
                case GL11.GL_OUT_OF_MEMORY -> "Out of memory";
                default -> "Unknown error: " + errorCode;
            };
        }

    public static boolean gluUnProject(float winx, float winy, float winz, FloatBuffer modelMatrix, FloatBuffer projMatrix, IntBuffer viewport, FloatBuffer obj_pos) {
            gluMatrix.set(projMatrix).mul(gluMatrix2.set(modelMatrix));
            if (Math.abs(gluMatrix.determinant()) < 1.0e-10f) return false;
            gluMatrix.invert(gluMatrix);

            float ndcX = (winx - viewport.get(viewport.position())) / viewport.get(viewport.position() + 2) * 2.0f - 1.0f;
            float ndcY = (winy - viewport.get(viewport.position() + 1)) / viewport.get(viewport.position() + 3) * 2.0f - 1.0f;
            float ndcZ = winz * 2.0f - 1.0f;

            gluVec4.set(ndcX, ndcY, ndcZ, 1.0f);
            gluMatrix.transform(gluVec4);
            if (gluVec4.w == 0.0f) return false;

            float invW = 1.0f / gluVec4.w;
            obj_pos.put(obj_pos.position(), gluVec4.x * invW);
            obj_pos.put(obj_pos.position() + 1, gluVec4.y * invW);
            obj_pos.put(obj_pos.position() + 2, gluVec4.z * invW);
            return true;
        }

    public static int getMvGeneration() {
            return ctx().mvGeneration;
        }

    public static int getProjGeneration() {
            return ctx().projGeneration;
        }

    public static int getTexMatrixGeneration() {
            return ctx().texMatrixGeneration;
        }

    public static MatrixModeStack getMatrixMode() {
            return ctx().matrixMode;
        }

    public static Matrix4fStack getModelViewMatrix() {
            return ctx().modelViewMatrix;
        }

    public static Matrix4fStack getProjectionMatrix() {
            return ctx().projectionMatrix;
        }

    public static Matrix4fStack getMatrixStack() {
        return GLStateManager.getMatrixStack(ctx());
    }
}
