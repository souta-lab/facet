package org.soutalab.facet.glcompat;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFormatElement.Usage;
import org.soutalab.facet.glcompat.DisplayListManager;
import org.soutalab.facet.glcompat.GLContextState;
import org.soutalab.facet.glcompat.hooks.GLSMHooks;
import org.soutalab.facet.glcompat.stacks.BooleanStateStack;
import org.soutalab.facet.glcompat.stacks.Color4Stack;
import org.soutalab.facet.glcompat.DisplayListManager.RecordMode;
import org.soutalab.facet.glcompat.ffp.ShaderManager;
import org.soutalab.facet.glcompat.recording.ImmediateModeRecorder;
import org.lwjgl.opengl.GL13;

import static org.soutalab.facet.glcompat.GLStateManager.changeColor;
import static org.soutalab.facet.glcompat.GLStateManager.beforeUncapturedStateChange;
import static org.soutalab.facet.glcompat.GLStateManager.changeSecondaryColor;
import static org.soutalab.facet.glcompat.GLStateManager.ctx;
import static org.soutalab.facet.glcompat.GLStateManager.rejectExitCapture;
import static org.soutalab.facet.glcompat.GLStateManager.setLightmapTextureCoords;
import static org.soutalab.facet.glcompat.GLStateManager.ub2f;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;
import static org.soutalab.facet.glcompat.GLStateManager.b2f;

public final class GLSMCurrentAttribs {

    private GLSMCurrentAttribs() {}

    public static void glNormal3f(float nx, float ny, float nz) {
        ShaderManager.setCurrentNormal(nx, ny, nz);
        if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
            ImmediateModeRecorder.setNormal(nx, ny, nz);
            return;
        }
        ctx().dirtyNormalAttrib = true;
    }

    public static void glEdgeFlag(boolean flag) {
        // Edge flags are removed in the core profile and have no vertex-format equivalent; the value is
        // tracked so glGetBoolean(GL_EDGE_FLAG) and the GL_CURRENT_BIT attribute group keep answering.
        // A display list being compiled records the call, so the enclosing state stays untouched.
        if (DisplayListManager.getRecordMode() == RecordMode.COMPILE) return;
        ctx().edgeFlagState.setEnabled(flag);
    }

    public static void glIndexd(double index) {
        if (DisplayListManager.getRecordMode() == RecordMode.COMPILE) return;
        ctx().currentIndex = (float) index;
    }

    public static void glIndexf(float index) {
        if (DisplayListManager.getRecordMode() == RecordMode.COMPILE) return;
        ctx().currentIndex = index;
    }

    public static void glIndexi(int index) {
        if (DisplayListManager.getRecordMode() == RecordMode.COMPILE) return;
        ctx().currentIndex = index;
    }

    public static void glIndexs(short index) {
        if (DisplayListManager.getRecordMode() == RecordMode.COMPILE) return;
        ctx().currentIndex = index;
    }

    public static void glIndexub(byte index) {
        if (DisplayListManager.getRecordMode() == RecordMode.COMPILE) return;
        ctx().currentIndex = index & 0xFF;
    }

    public static void glFogCoordf(float coord) {
        if (DisplayListManager.getRecordMode() == RecordMode.COMPILE) return;
        ctx().currentFogCoordinate = coord;
    }

    public static void glFogCoordd(double coord) {
        if (DisplayListManager.getRecordMode() == RecordMode.COMPILE) return;
        ctx().currentFogCoordinate = (float) coord;
    }

    public static void glColor4f(float red, float green, float blue, float alpha) {
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordColor(red, green, blue, alpha);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        changeColor(red, green, blue, alpha);
    }

    public static void glColor4ub(byte red, byte green, byte blue, byte alpha) {
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordColor(ub2f(red), ub2f(green), ub2f(blue), ub2f(alpha));
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        changeColor(ub2f(red), ub2f(green), ub2f(blue), ub2f(alpha));
    }

    public static void glSecondaryColor3f(float red, float green, float blue) {
        rejectExitCapture();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordSecondaryColor(red, green, blue);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        changeSecondaryColor(red, green, blue);
    }

    /**
     * The {@code glTexCoord*} family writes the current coordinate of the <em>client</em> active texture unit
     * ({@code glClientActiveTexture}), not always unit 0. Routing every spelling through the same branch
     * {@link #glMultiTexCoord2f} uses keeps a mod that selects unit 1 and then calls {@code glTexCoord2f} from
     * landing its lightmap coordinate in the primary UV pair (and vice versa). Unit 0 keeps the exact
     * pre-existing behaviour, so callers that never touch the client unit are unaffected.
     */
    private static void dispatchTexCoord(float s, float t, float r, float q) {
        final int unit = ctx().clientActiveTextureUnit;
        if (unit == 0) {
            if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
                ImmediateModeRecorder.setTexCoord(s, t);
                return;
            }
            ShaderManager.setCurrentTexCoord(s, t, r, q);
            ctx().dirtyTexCoordAttrib = true;
        } else if (unit == 1) {
            if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
                ImmediateModeRecorder.setLightmapCoord(s, t);
                return;
            }
            setLightmapTextureCoords(GL13.GL_TEXTURE1, s, t);
        } else if (unit >= 2 && unit < 4) {
            if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
                ctx().unit23TexCoordSetDuringDraw = true;
            }
            beforeUncapturedStateChange();
            ShaderManager.setCurrentTexCoord(unit, s, t, r, q);
        } else {
            ctx().exitCapture.reject();
        }
    }

    public static void glTexCoord2f(float s, float t) {
        dispatchTexCoord(s, t, 0.0f, 1.0f);
    }

    public static void glTexCoord4f(float s, float t, float r, float q) {
        dispatchTexCoord(s, t, r, q);
    }

    public static void glVertexAttrib2f(int index, float v0, float v1) {
        EXECUTOR.vertexAttrib2f(index, v0, v1);
    }

    public static void glVertexAttrib2s(int index, short v0, short v1) {
        EXECUTOR.vertexAttrib2f(index, v0, v1);
    }

    public static void glVertexAttrib4f(int index, float v0, float v1, float v2, float v3) {
        beforeUncapturedStateChange();
        EXECUTOR.vertexAttrib4f(index, v0, v1, v2, v3);
    }

    // The remaining scalar spellings of the generic-attribute family. GL fills the unnamed
    // components from (0, 0, 0, 1), which the executor's 2f/3f/4f writes already apply, so
    // each spelling narrows to the matching write; the normalised unsigned-byte form divides
    // by 255, which is the whole of its semantics.
    public static void glVertexAttrib1f(int index, float v0) {
        EXECUTOR.vertexAttrib2f(index, v0, 0.0f);
    }

    public static void glVertexAttrib1s(int index, short v0) {
        glVertexAttrib1f(index, v0);
    }

    public static void glVertexAttrib1d(int index, double v0) {
        glVertexAttrib1f(index, (float) v0);
    }

    public static void glVertexAttrib2d(int index, double v0, double v1) {
        EXECUTOR.vertexAttrib2f(index, (float) v0, (float) v1);
    }

    public static void glVertexAttrib3s(int index, short v0, short v1, short v2) {
        EXECUTOR.vertexAttrib3f(index, v0, v1, v2);
    }

    public static void glVertexAttrib3d(int index, double v0, double v1, double v2) {
        EXECUTOR.vertexAttrib3f(index, (float) v0, (float) v1, (float) v2);
    }

    public static void glVertexAttrib4s(int index, short v0, short v1, short v2, short v3) {
        glVertexAttrib4f(index, v0, v1, v2, v3);
    }

    public static void glVertexAttrib4d(int index, double v0, double v1, double v2, double v3) {
        glVertexAttrib4f(index, (float) v0, (float) v1, (float) v2, (float) v3);
    }

    public static void glVertexAttrib4Nub(int index, byte v0, byte v1, byte v2, byte v3) {
        glVertexAttrib4f(index, (v0 & 0xFF) / 255.0f, (v1 & 0xFF) / 255.0f,
                (v2 & 0xFF) / 255.0f, (v3 & 0xFF) / 255.0f);
    }

    public static void glMultiTexCoord2f(int target, float s, float t) {
        if (target == GL13.GL_TEXTURE0) {
            if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
                ImmediateModeRecorder.setTexCoord(s, t);
                return;
            }
            ShaderManager.setCurrentTexCoord(s, t, 0.0f, 1.0f);
            ctx().dirtyTexCoordAttrib = true;
        } else if (target == GL13.GL_TEXTURE1) {
            if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
                ImmediateModeRecorder.setLightmapCoord(s, t);
                return;
            }
            setLightmapTextureCoords(target, s, t);
        } else {
            final int unit = target - GL13.GL_TEXTURE0;
            if (unit >= 2 && unit < 4) {
                if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
                    ctx().unit23TexCoordSetDuringDraw = true;
                }
                beforeUncapturedStateChange();
                ShaderManager.setCurrentTexCoord(unit, s, t, 0.0f, 1.0f);
            } else {
                ctx().exitCapture.reject();
            }
        }
    }

    public static void glColor4f(float red, float green, float blue) {
        GLSMCurrentAttribs.glColor4f(red, green, blue, 1.0F);
    }

    public static void setOverlayColor(float r, float g, float b, float a) {
            final GLContextState glCtx = ctx();
            glCtx.exitCapture.write(ExitStateCapture.OVERLAY_COLOR);
            if (r == glCtx.overlayR && g == glCtx.overlayG && b == glCtx.overlayB && a == glCtx.overlayA) return;
            glCtx.overlayR = r; glCtx.overlayG = g; glCtx.overlayB = b; glCtx.overlayA = a;
            glCtx.fragmentGeneration++;
        }

    public static void setShaderColor(float r, float g, float b, float a) {
            final GLContextState glCtx = ctx();
            glCtx.exitCapture.write(ExitStateCapture.SHADER_COLOR);
            if (r == glCtx.shaderColorR && g == glCtx.shaderColorG && b == glCtx.shaderColorB && a == glCtx.shaderColorA) return;
            glCtx.shaderColorR = r; glCtx.shaderColorG = g; glCtx.shaderColorB = b; glCtx.shaderColorA = a;
        }

    public static boolean consumeUnit23TexCoordSetDuringDraw() {
            final GLContextState glCtx = ctx();
            final boolean v = glCtx.unit23TexCoordSetDuringDraw;
            glCtx.unit23TexCoordSetDuringDraw = false;
            return v;
        }

    public static boolean consumeUnit23TexCoordSetDuringDraw(GLContextState glCtx) {
        boolean v = glCtx.unit23TexCoordSetDuringDraw;
        glCtx.unit23TexCoordSetDuringDraw = false;
        return v;
    }

    public static void forceAttribDefaultsDirty() {
            final GLContextState glCtx = ctx();
            glCtx.dirtyNormalAttrib = true;
            glCtx.dirtyTexCoordAttrib = true;
        }

    public static void flushDeferredVertexAttribs() {
            final GLContextState glCtx = ctx();
            EXECUTOR.vertexAttrib4f(Usage.COLOR.getAttributeLocation(), glCtx.color.getRed(), glCtx.color.getGreen(), glCtx.color.getBlue(), glCtx.color.getAlpha());
            glCtx.dirtyColorAttrib = false;
            EXECUTOR.vertexAttrib4f(Usage.SECONDARY_UV.getAttributeLocation(), glCtx.lastBrightnessX, glCtx.lastBrightnessY, 0.0f, 1.0f);
            glCtx.dirtyLightmapAttrib = false;
            if (glCtx.dirtyNormalAttrib) {
                final var n = ShaderManager.getCurrentNormal();
                EXECUTOR.vertexAttrib3f(Usage.NORMAL.getAttributeLocation(), n.x, n.y, n.z);
                glCtx.dirtyNormalAttrib = false;
            }
            if (glCtx.dirtyTexCoordAttrib) {
                final var tc = ShaderManager.getCurrentTexCoord();
                EXECUTOR.vertexAttrib4f(Usage.PRIMARY_UV.getAttributeLocation(), tc.x, tc.y, tc.z, tc.w);
                glCtx.dirtyTexCoordAttrib = false;
            }
        }

    public static void glNormal3b(byte nx, byte ny, byte nz) {
            final float fnx = b2f(nx), fny = b2f(ny), fnz = b2f(nz);
            ShaderManager.setCurrentNormal(fnx, fny, fnz);
            if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
                ImmediateModeRecorder.setNormal(fnx, fny, fnz);
                return;
            }
            ctx().dirtyNormalAttrib = true;
        }

    public static void glNormal3d(double nx, double ny, double nz) {
            final float fnx = (float) nx, fny = (float) ny, fnz = (float) nz;
            ShaderManager.setCurrentNormal(fnx, fny, fnz);
            if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
                ImmediateModeRecorder.setNormal(fnx, fny, fnz);
                return;
            }
            ctx().dirtyNormalAttrib = true;
        }

    public static void glNormal3i(int nx, int ny, int nz) {
            final float fnx = nx / 2147483647.0f, fny = ny / 2147483647.0f, fnz = nz / 2147483647.0f;
            ShaderManager.setCurrentNormal(fnx, fny, fnz);
            if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
                ImmediateModeRecorder.setNormal(fnx, fny, fnz);
                return;
            }
            ctx().dirtyNormalAttrib = true;
        }

    public static void glColor4d(double red, double green, double blue, double alpha) {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordColor((float) red, (float) green, (float) blue, (float) alpha);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            changeColor((float) red, (float) green, (float) blue, (float) alpha);
        }

    public static void glColor4b(byte red, byte green, byte blue, byte alpha) {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordColor(b2f(red), b2f(green), b2f(blue), b2f(alpha));
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            changeColor(b2f(red), b2f(green), b2f(blue), b2f(alpha));
        }

    public static void glColor3f(float red, float green, float blue) {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordColor(red, green, blue, 1.0F);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            changeColor(red, green, blue, 1.0F);
        }

    public static void glColor3d(double red, double green, double blue) {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordColor((float) red, (float) green, (float) blue, 1.0F);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            changeColor((float) red, (float) green, (float) blue, 1.0F);
        }

    public static void glColor3b(byte red, byte green, byte blue) {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordColor(b2f(red), b2f(green), b2f(blue), 1.0F);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            changeColor(b2f(red), b2f(green), b2f(blue), 1.0F);
        }

    public static void glColor3ub(byte red, byte green, byte blue) {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordColor(ub2f(red), ub2f(green), ub2f(blue), 1.0F);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            changeColor(ub2f(red), ub2f(green), ub2f(blue), 1.0F);
        }

    public static void glSecondaryColor3d(double red, double green, double blue) {
            glSecondaryColor3f((float) red, (float) green, (float) blue);
        }

    public static void glSecondaryColor3b(byte red, byte green, byte blue) {
            glSecondaryColor3f(b2f(red), b2f(green), b2f(blue));
        }

    public static void glSecondaryColor3ub(byte red, byte green, byte blue) {
            glSecondaryColor3f(ub2f(red), ub2f(green), ub2f(blue));
        }

    // The short/int widths (e139, q-1215 remainder): the signed spellings map through the same
    // shifted rule b2f/i2f use for the byte/int colour families ((v - MIN) / MAX_UNSIGNED), the
    // unsigned spellings through the plain unsigned scale ub2f uses. Every one funnels into the
    // float seat above, so display-list recording and the colour-sum mirror see one value.
    public static void glSecondaryColor3s(short red, short green, short blue) {
            glSecondaryColor3f(s2f(red), s2f(green), s2f(blue));
        }

    public static void glSecondaryColor3us(short red, short green, short blue) {
            glSecondaryColor3f(us2f(red), us2f(green), us2f(blue));
        }

    public static void glSecondaryColor3i(int red, int green, int blue) {
            glSecondaryColor3f(i2f(red), i2f(green), i2f(blue));
        }

    public static void glSecondaryColor3ui(int red, int green, int blue) {
            glSecondaryColor3f(ui2f(red), ui2f(green), ui2f(blue));
        }

    private static float s2f(short value) {
            return ((value - Short.MIN_VALUE) & 0xFFFF) / 65535.0F;
        }

    private static float us2f(short value) {
            return (value & 0xFFFF) / 65535.0F;
        }

    private static float i2f(int value) {
            return (float) (((value - Integer.MIN_VALUE) & 0xFFFFFFFFL) / 4294967295.0);
        }

    private static float ui2f(int value) {
            return (float) ((value & 0xFFFFFFFFL) / 4294967295.0);
        }

    public static void glTexCoord1f(float s) {
            dispatchTexCoord(s, 0.0f, 0.0f, 1.0f);
        }

    public static void glTexCoord1d(double s) {
            dispatchTexCoord((float) s, 0.0f, 0.0f, 1.0f);
        }

    public static void glTexCoord2d(double s, double t) {
            dispatchTexCoord((float) s, (float) t, 0.0f, 1.0f);
        }

    public static void glTexCoord3f(float s, float t, float r) {
            dispatchTexCoord(s, t, r, 1.0f);
        }

    public static void glTexCoord3d(double s, double t, double r) {
            dispatchTexCoord((float) s, (float) t, (float) r, 1.0f);
        }

    public static void glTexCoord4d(double s, double t, double r, double q) {
            dispatchTexCoord((float) s, (float) t, (float) r, (float) q);
        }

    public static void glVertexAttrib3f(int index, float v0, float v1, float v2) {
            EXECUTOR.vertexAttrib3f(index, v0, v1, v2);
        }

    public static void glMultiTexCoord2d(int target, double s, double t) {
            glMultiTexCoord2f(target, (float) s, (float) t);
        }

    public static void glMultiTexCoord2s(int target, short s, short t) {
            glMultiTexCoord2f(target, s, t);
        }

    public static void setLightmapTextureCoords(int unit, float x, float y) {
            if (unit == GL13.GL_TEXTURE1) {
                final GLContextState glCtx = ctx();
                glCtx.exitCapture.write(ExitStateCapture.LIGHTMAP);
                glCtx.lastBrightnessX = x;
                glCtx.lastBrightnessY = y;
                glCtx.dirtyLightmapAttrib = true;
                // #1130: mods calling GL13.glMultiTexCoord2f / GL11.glTexCoord2f (unit 1) or
                // ExitStateCapture restore bypass OpenGlHelper.setLightmapTextureCoords, so forward
                // the pair to the active backend here as well.
                org.soutalab.facet.vulkan.FacetBackend backend = org.soutalab.facet.vulkan.FacetBackends.current();
                if (backend != null) {
                    backend.setLightmapCoords(x, y);
                }
            }
        }

    public static float getOverlayR() {
            return ctx().overlayR;
        }

    public static float getOverlayG() {
            return ctx().overlayG;
        }

    public static float getOverlayB() {
            return ctx().overlayB;
        }

    public static float getOverlayA() {
            return ctx().overlayA;
        }

    public static float getShaderColorR() {
            return ctx().shaderColorR;
        }

    public static float getShaderColorG() {
            return ctx().shaderColorG;
        }

    public static float getShaderColorB() {
            return ctx().shaderColorB;
        }

    public static float getShaderColorA() {
            return ctx().shaderColorA;
        }

    public static Color4Stack getColor() {
            return ctx().color;
        }

    public static Color4Stack getSecondaryColor() {
            return ctx().secondaryColor;
        }

    public static BooleanStateStack getColorSumState() {
            return ctx().colorSumState;
        }
}
