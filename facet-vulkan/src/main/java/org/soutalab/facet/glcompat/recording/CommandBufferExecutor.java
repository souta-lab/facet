package org.soutalab.facet.glcompat.recording;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.gtnh.client.opengl.UniversalVAO;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFlags;
import org.soutalab.facet.glcompat.DisplayListManager;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.glcompat.recording.commands.DisplayListCommand;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.*;
import org.soutalab.facet.glcompat.GLSMAttribStack;
import org.soutalab.facet.glcompat.GLSMBlend;
import org.soutalab.facet.glcompat.GLSMBuffers;
import org.soutalab.facet.glcompat.GLSMCurrentAttribs;
import org.soutalab.facet.glcompat.GLSMDepthStencilAlpha;
import org.soutalab.facet.glcompat.GLSMDraws;
import org.soutalab.facet.glcompat.GLSMEnable;
import org.soutalab.facet.glcompat.GLSMFog;
import org.soutalab.facet.glcompat.GLSMFramebuffer;
import org.soutalab.facet.glcompat.GLSMLighting;
import org.soutalab.facet.glcompat.GLSMMatrices;
import org.soutalab.facet.glcompat.GLSMPrograms;
import org.soutalab.facet.glcompat.GLSMRasterizer;
import org.soutalab.facet.glcompat.GLSMTexEnvGen;
import org.soutalab.facet.glcompat.GLSMTextures;
import org.soutalab.facet.glcompat.GLSMVertexInput;
import org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry;
import org.soutalab.facet.glcompat.ffp.FfpExtendedAttribs;

/**
 * Executes commands from a CommandBuffer
 */
public final class CommandBufferExecutor {
    private CommandBufferExecutor() {}

    // Static reusable buffer for matrix ops (render thread only, LWJGL2/3 compatible)
    private static final FloatBuffer MATRIX_BUFFER = BufferUtils.createFloatBuffer(16);
    private static final FloatBuffer PARAMS_BUFFER = BufferUtils.createFloatBuffer(4);
    private static final DoubleBuffer PARAMS_DOUBLE_BUFFER = BufferUtils.createDoubleBuffer(4);
    private static final int MAX_DRAW_BUFFERS = 8;
    private static final IntBuffer DRAW_BUFFERS_BUFFER = BufferUtils.createIntBuffer(MAX_DRAW_BUFFERS);

    /**
     * Execute all commands in the buffer.
     *
     * @param buffer position should be at 0, limit at size
     * @param complexObjects e.g. {@code TexImage2DCmd}
     * @param ownedVbos indexed by {@code DrawRange} commands
     * @param compiledDisplayList the list being replayed, used to validate recorded vertex array names
     */
    public static void execute(ByteBuffer buffer, Object[] complexObjects, DisplayListVBO ownedVbos, CompiledDisplayList compiledDisplayList) {
        FfpExtendedAttribs.beginInternalDraw();
        try {
            replay(buffer, complexObjects, ownedVbos, compiledDisplayList);
        } finally {
            FfpExtendedAttribs.endInternalDraw();
        }
    }

    /**
     * Replays the recorded commands. The recorded attribute layout describes GLSM's own batches rather than the
     * caller's live vertex arrays, so the replay runs with the extended-attribute rebuild disabled.
     */
    private static void replay(ByteBuffer buffer, Object[] complexObjects, DisplayListVBO ownedVbos, CompiledDisplayList compiledDisplayList) {
        long ptr = memAddress(buffer);
        final long end = ptr + buffer.limit();

        while (ptr < end) {
            final int cmd = memGetInt(ptr);
            ptr += 4;

            switch (cmd) {
                case GLCommand.ENABLE -> {
                    GLSMEnable.glEnable(memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.DISABLE -> {
                    GLSMEnable.glDisable(memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.ENABLE_I -> {
                    final int cap = memGetInt(ptr);
                    final int index = memGetInt(ptr + 4);
                    ptr += 8;
                    // The production capture route owns the indexed enable's seats (executor,
                    // flat enable record and scalar index-0 mirrors), so replay and a direct
                    // call leave identical state; GLSMEnable's own recording path still
                    // executes the executor write.
                    DirectGlCaptureEntry.setCapabilityIndexed(cap, index, true);
                }
                case GLCommand.DISABLE_I -> {
                    final int cap = memGetInt(ptr);
                    final int index = memGetInt(ptr + 4);
                    ptr += 8;
                    DirectGlCaptureEntry.setCapabilityIndexed(cap, index, false);
                }
                case GLCommand.CLEAR -> {
                    GLSMFramebuffer.glClear(memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.CLEAR_STENCIL -> {
                    GLSMDepthStencilAlpha.glClearStencil(memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.CULL_FACE -> {
                    GLSMRasterizer.glCullFace(memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.DEPTH_FUNC -> {
                    GLSMDepthStencilAlpha.glDepthFunc(memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.SHADE_MODEL -> {
                    GLSMRasterizer.glShadeModel(memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.LOGIC_OP -> {
                    GLSMBlend.glLogicOp(memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.MATRIX_MODE -> {
                    GLSMMatrices.glMatrixMode(memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.ACTIVE_TEXTURE -> {
                    GLSMTextures.glActiveTexture(memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.USE_PROGRAM -> {
                    GLSMPrograms.glUseProgram(memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.PUSH_ATTRIB -> {
                    GLSMAttribStack.glPushAttrib(memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.POP_ATTRIB -> {
                    GLSMAttribStack.glPopAttrib();
                    ptr += 4; // Skip unused padding
                }
                case GLCommand.LOAD_IDENTITY -> {
                    GLSMMatrices.glLoadIdentity();
                }
                case GLCommand.PUSH_MATRIX -> {
                    GLSMMatrices.glPushMatrix();
                }
                case GLCommand.POP_MATRIX -> {
                    GLSMMatrices.glPopMatrix();
                }
                case GLCommand.STENCIL_MASK -> {
                    GLSMDepthStencilAlpha.glStencilMask(memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.DEPTH_MASK -> {
                    GLSMDepthStencilAlpha.glDepthMask(memGetInt(ptr) != 0);
                    ptr += 4;
                }
                case GLCommand.FRONT_FACE -> {
                    GLSMRasterizer.glFrontFace(memGetInt(ptr));
                    ptr += 4;
                }

                case GLCommand.BIND_TEXTURE -> {
                    final int target = memGetInt(ptr);
                    final int texture = memGetInt(ptr + 4);
                    ptr += 8;
                    GLSMTextures.glBindTexture(target, texture);
                }
                case GLCommand.POLYGON_MODE -> {
                    final int face = memGetInt(ptr);
                    final int mode = memGetInt(ptr + 4);
                    ptr += 8;
                    GLSMRasterizer.glPolygonMode(face, mode);
                }
                case GLCommand.COLOR_MATERIAL -> {
                    final int face = memGetInt(ptr);
                    final int mode = memGetInt(ptr + 4);
                    ptr += 8;
                    GLSMLighting.glColorMaterial(face, mode);
                }
                case GLCommand.LINE_STIPPLE -> {
                    final int factor = memGetInt(ptr);
                    final int pattern = memGetInt(ptr + 4);
                    ptr += 8;
                    GLSMRasterizer.glLineStipple(factor, (short) pattern);
                }
                case GLCommand.STENCIL_MASK_SEPARATE -> {
                    final int face = memGetInt(ptr);
                    final int mask = memGetInt(ptr + 4);
                    ptr += 8;
                    GLSMDepthStencilAlpha.glStencilMaskSeparate(face, mask);
                }
                case GLCommand.FOGI -> {
                    final int pname = memGetInt(ptr);
                    final int param = memGetInt(ptr + 4);
                    ptr += 8;
                    GLSMFog.glFogi(pname, param);
                }
                case GLCommand.HINT -> {
                    final int target = memGetInt(ptr);
                    final int mode = memGetInt(ptr + 4);
                    ptr += 8;
                    GLSMRasterizer.glHint(target, mode);
                }

                case GLCommand.STENCIL_FUNC -> {
                    final int func = memGetInt(ptr);
                    final int ref = memGetInt(ptr + 4);
                    final int mask = memGetInt(ptr + 8);
                    ptr += 12;
                    GLSMDepthStencilAlpha.glStencilFunc(func, ref, mask);
                }
                case GLCommand.STENCIL_OP -> {
                    final int fail = memGetInt(ptr);
                    final int zfail = memGetInt(ptr + 4);
                    final int zpass = memGetInt(ptr + 8);
                    ptr += 12;
                    GLSMDepthStencilAlpha.glStencilOp(fail, zfail, zpass);
                }
                case GLCommand.TEX_PARAMETERI -> {
                    final int target = memGetInt(ptr);
                    final int pname = memGetInt(ptr + 4);
                    final int param = memGetInt(ptr + 8);
                    ptr += 12;
                    GLSMTextures.glTexParameteri(target, pname, param);
                }

                case GLCommand.VIEWPORT -> {
                    final int x = memGetInt(ptr);
                    final int y = memGetInt(ptr + 4);
                    final int width = memGetInt(ptr + 8);
                    final int height = memGetInt(ptr + 12);
                    ptr += 16;
                    GLSMRasterizer.glViewport(x, y, width, height);
                }
                case GLCommand.SCISSOR -> {
                    final int x = memGetInt(ptr);
                    final int y = memGetInt(ptr + 4);
                    final int width = memGetInt(ptr + 8);
                    final int height = memGetInt(ptr + 12);
                    ptr += 16;
                    GLSMRasterizer.glScissor(x, y, width, height);
                }
                case GLCommand.BLEND_FUNC -> {
                    final int srcRgb = memGetInt(ptr);
                    final int dstRgb = memGetInt(ptr + 4);
                    final int srcAlpha = memGetInt(ptr + 8);
                    final int dstAlpha = memGetInt(ptr + 12);
                    ptr += 16;
                    if (srcRgb == srcAlpha && dstRgb == dstAlpha) {
                        GLSMBlend.glBlendFunc(srcRgb, dstRgb);
                    } else {
                        GLStateManager.tryBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
                    }
                }
                case GLCommand.BLEND_EQUATION -> {
                    final int modeRgb = memGetInt(ptr);
                    final int modeAlpha = memGetInt(ptr + 4);
                    ptr += 8;
                    if (modeRgb == modeAlpha) {
                        GLSMBlend.glBlendEquation(modeRgb);
                    } else {
                        GLSMBlend.glBlendEquationSeparate(modeRgb, modeAlpha);
                    }
                }
                case GLCommand.BLEND_FUNC_SEPARATE_I -> {
                    final int buf = memGetInt(ptr);
                    final int srcRgb = memGetInt(ptr + 4);
                    final int dstRgb = memGetInt(ptr + 8);
                    final int srcAlpha = memGetInt(ptr + 12);
                    final int dstAlpha = memGetInt(ptr + 16);
                    ptr += 20;
                    // Same production route as the raw/transformed indexed setter: buffer 0
                    // also mirrors the Lane 2 ledgers, buffers above 0 stay per-buffer.
                    DirectGlCaptureEntry.blendFuncSeparateIndexed(buf, srcRgb, dstRgb, srcAlpha, dstAlpha);
                }
                case GLCommand.PIXEL_STORE_I -> {
                    final int pname = memGetInt(ptr);
                    final int param = memGetInt(ptr + 4);
                    ptr += 8;
                    GLSMTextures.glPixelStorei(pname, param);
                }
                case GLCommand.BIND_MULTI_TEXTURE_EXT -> {
                    final int texunit = memGetInt(ptr);
                    final int target = memGetInt(ptr + 4);
                    final int texture = memGetInt(ptr + 8);
                    ptr += 12;
                    GLSMTextures.glBindMultiTextureEXT(texunit, target, texture);
                }
                case GLCommand.BLEND_EQUATION_SEPARATE_I -> {
                    final int buf = memGetInt(ptr);
                    final int modeRgb = memGetInt(ptr + 4);
                    final int modeAlpha = memGetInt(ptr + 8);
                    ptr += 12;
                    DirectGlCaptureEntry.blendEquationIndexed(buf, modeRgb, modeAlpha);
                }
                case GLCommand.COLOR_MASK -> {
                    final boolean r = memGetInt(ptr) != 0;
                    final boolean g = memGetInt(ptr + 4) != 0;
                    final boolean b = memGetInt(ptr + 8) != 0;
                    final boolean a = memGetInt(ptr + 12) != 0;
                    ptr += 16;
                    GLSMBlend.glColorMask(r, g, b, a);
                }
                case GLCommand.COLOR_MASK_I -> {
                    final int index = memGetInt(ptr);
                    final boolean r = memGetInt(ptr + 4) != 0;
                    final boolean g = memGetInt(ptr + 8) != 0;
                    final boolean b = memGetInt(ptr + 12) != 0;
                    final boolean a = memGetInt(ptr + 16) != 0;
                    ptr += 20;
                    DirectGlCaptureEntry.colorMaskIndexed(index, r, g, b, a);
                }
                case GLCommand.STENCIL_FUNC_SEPARATE -> {
                    final int face = memGetInt(ptr);
                    final int func = memGetInt(ptr + 4);
                    final int ref = memGetInt(ptr + 8);
                    final int mask = memGetInt(ptr + 12);
                    ptr += 16;
                    GLSMDepthStencilAlpha.glStencilFuncSeparate(face, func, ref, mask);
                }
                case GLCommand.STENCIL_OP_SEPARATE -> {
                    final int face = memGetInt(ptr);
                    final int sfail = memGetInt(ptr + 4);
                    final int dpfail = memGetInt(ptr + 8);
                    final int dppass = memGetInt(ptr + 12);
                    ptr += 16;
                    GLSMDepthStencilAlpha.glStencilOpSeparate(face, sfail, dpfail, dppass);
                }

                case GLCommand.POINT_SIZE -> {
                    GLSMRasterizer.glPointSize(memGetFloat(ptr));
                    ptr += 4;
                }
                case GLCommand.LINE_WIDTH -> {
                    GLSMRasterizer.glLineWidth(memGetFloat(ptr));
                    ptr += 4;
                }
                case GLCommand.POLYGON_OFFSET -> {
                    final float factor = memGetFloat(ptr);
                    final float units = memGetFloat(ptr + 4);
                    ptr += 8;
                    GLSMRasterizer.glPolygonOffset(factor, units);
                }
                case GLCommand.POLYGON_OFFSET_CLAMP -> {
                    final float factor = memGetFloat(ptr);
                    final float units = memGetFloat(ptr + 4);
                    final float clamp = memGetFloat(ptr + 8);
                    ptr += 12;
                    GLSMRasterizer.glPolygonOffsetClamp(factor, units, clamp);
                }
                case GLCommand.SAMPLE_COVERAGE -> {
                    final float value = memGetFloat(ptr);
                    final boolean invert = memGetInt(ptr + 4) != 0;
                    ptr += 8;
                    GLSMRasterizer.glSampleCoverage(value, invert);
                }
                case GLCommand.PATCH_PARAMETERI -> {
                    final int pname = memGetInt(ptr);
                    final int value = memGetInt(ptr + 4);
                    ptr += 8;
                    GLSMRasterizer.glPatchParameteri(pname, value);
                }
                case GLCommand.PATCH_PARAMETERFV -> {
                    final int pname = memGetInt(ptr);
                    final int count = memGetInt(ptr + 4);
                    ptr += 8;
                    PARAMS_BUFFER.clear();
                    for (int i = 0; i < count; i++) {
                        PARAMS_BUFFER.put(memGetFloat(ptr));
                        ptr += 4;
                    }
                    PARAMS_BUFFER.flip();
                    GLSMRasterizer.glPatchParameterfv(pname, PARAMS_BUFFER);
                }
                case GLCommand.MIN_SAMPLE_SHADING -> {
                    GLSMRasterizer.glMinSampleShading(memGetFloat(ptr));
                    ptr += 4;
                }
                case GLCommand.PRIMITIVE_BOUNDING_BOX -> {
                    final float[] box = new float[8];
                    for (int i = 0; i < 8; i++) {
                        box[i] = memGetFloat(ptr + i * 4);
                    }
                    ptr += 32;
                    GLSMRasterizer.glPrimitiveBoundingBox(box[0], box[1], box[2], box[3], box[4], box[5], box[6], box[7]);
                }
                case GLCommand.PROVOKING_VERTEX -> {
                    GLSMRasterizer.glProvokingVertex(memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.CLAMP_COLOR -> {
                    final int target = memGetInt(ptr);
                    final int mode = memGetInt(ptr + 4);
                    ptr += 8;
                    GLSMRasterizer.glClampColor(target, mode);
                }
                case GLCommand.COPY_TEX_IMAGE_2D -> {
                    final int target = memGetInt(ptr);
                    final int level = memGetInt(ptr + 4);
                    final int internalFormat = memGetInt(ptr + 8);
                    final int x = memGetInt(ptr + 12);
                    final int y = memGetInt(ptr + 16);
                    final int width = memGetInt(ptr + 20);
                    final int height = memGetInt(ptr + 24);
                    final int border = memGetInt(ptr + 28);
                    ptr += 32;
                    GLSMTextures.glCopyTexImage2D(target, level, internalFormat, x, y, width, height, border);
                }
                case GLCommand.COPY_TEX_SUB_IMAGE_2D -> {
                    final int target = memGetInt(ptr);
                    final int level = memGetInt(ptr + 4);
                    final int xoffset = memGetInt(ptr + 8);
                    final int yoffset = memGetInt(ptr + 12);
                    final int x = memGetInt(ptr + 16);
                    final int y = memGetInt(ptr + 20);
                    final int width = memGetInt(ptr + 24);
                    final int height = memGetInt(ptr + 28);
                    ptr += 32;
                    GLSMTextures.glCopyTexSubImage2D(target, level, xoffset, yoffset, x, y, width, height);
                }
                case GLCommand.COPY_TEX_IMAGE_1D -> {
                    final int target = memGetInt(ptr);
                    final int level = memGetInt(ptr + 4);
                    final int internalFormat = memGetInt(ptr + 8);
                    final int x = memGetInt(ptr + 12);
                    final int y = memGetInt(ptr + 16);
                    final int width = memGetInt(ptr + 20);
                    final int border = memGetInt(ptr + 24);
                    ptr += 28;
                    GLSMTextures.glCopyTexImage1D(target, level, internalFormat, x, y, width, border);
                }
                case GLCommand.COPY_TEX_SUB_IMAGE_1D -> {
                    final int target = memGetInt(ptr);
                    final int level = memGetInt(ptr + 4);
                    final int xoffset = memGetInt(ptr + 8);
                    final int x = memGetInt(ptr + 12);
                    final int y = memGetInt(ptr + 16);
                    final int width = memGetInt(ptr + 20);
                    ptr += 24;
                    GLSMTextures.glCopyTexSubImage1D(target, level, xoffset, x, y, width);
                }
                case GLCommand.TEX_IMAGE_2D_OFFSET -> {
                    final int target = memGetInt(ptr);
                    final int level = memGetInt(ptr + 4);
                    final int internalformat = memGetInt(ptr + 8);
                    final int width = memGetInt(ptr + 12);
                    final int height = memGetInt(ptr + 16);
                    final int border = memGetInt(ptr + 20);
                    final int format = memGetInt(ptr + 24);
                    final int type = memGetInt(ptr + 28);
                    final long offset = ((long) memGetInt(ptr + 32) << 32) | (memGetInt(ptr + 36) & 0xFFFFFFFFL);
                    ptr += 40;
                    GLSMTextures.glTexImage2D(target, level, internalformat, width, height, border, format, type, offset);
                }
                case GLCommand.TEX_SUB_IMAGE_2D_OFFSET -> {
                    final int target = memGetInt(ptr);
                    final int level = memGetInt(ptr + 4);
                    final int xoffset = memGetInt(ptr + 8);
                    final int yoffset = memGetInt(ptr + 12);
                    final int width = memGetInt(ptr + 16);
                    final int height = memGetInt(ptr + 20);
                    final int format = memGetInt(ptr + 24);
                    final int type = memGetInt(ptr + 28);
                    final long offset = ((long) memGetInt(ptr + 32) << 32) | (memGetInt(ptr + 36) & 0xFFFFFFFFL);
                    ptr += 40;
                    GLSMTextures.glTexSubImage2D(target, level, xoffset, yoffset, width, height, format, type, offset);
                }
                case GLCommand.COPY_TEX_SUB_IMAGE_3D -> {
                    final int target = memGetInt(ptr);
                    final int level = memGetInt(ptr + 4);
                    final int xoffset = memGetInt(ptr + 8);
                    final int yoffset = memGetInt(ptr + 12);
                    final int zoffset = memGetInt(ptr + 16);
                    final int x = memGetInt(ptr + 20);
                    final int y = memGetInt(ptr + 24);
                    final int width = memGetInt(ptr + 28);
                    final int height = memGetInt(ptr + 32);
                    ptr += 36;
                    GLSMTextures.glCopyTexSubImage3D(target, level, xoffset, yoffset, zoffset, x, y, width, height);
                }
                case GLCommand.COLOR -> {
                    final float r = memGetFloat(ptr);
                    final float g = memGetFloat(ptr + 4);
                    final float b = memGetFloat(ptr + 8);
                    final float a = memGetFloat(ptr + 12);
                    ptr += 16;
                    GLSMCurrentAttribs.glColor4f(r, g, b, a);
                }
                case GLCommand.SECONDARY_COLOR -> {
                    final float r = memGetFloat(ptr);
                    final float g = memGetFloat(ptr + 4);
                    final float b = memGetFloat(ptr + 8);
                    ptr += 12;
                    GLSMCurrentAttribs.glSecondaryColor3f(r, g, b);
                }
                case GLCommand.CLEAR_COLOR -> {
                    final float r = memGetFloat(ptr);
                    final float g = memGetFloat(ptr + 4);
                    final float b = memGetFloat(ptr + 8);
                    final float a = memGetFloat(ptr + 12);
                    ptr += 16;
                    GLSMBlend.glClearColor(r, g, b, a);
                }
                case GLCommand.CLEAR_DEPTH -> {
                    final double depth = memGetDouble(ptr);
                    ptr += 8;
                    GLSMDepthStencilAlpha.glClearDepth(depth);
                }
                case GLCommand.BLEND_COLOR -> {
                    final float r = memGetFloat(ptr);
                    final float g = memGetFloat(ptr + 4);
                    final float b = memGetFloat(ptr + 8);
                    final float a = memGetFloat(ptr + 12);
                    ptr += 16;
                    GLSMBlend.glBlendColor(r, g, b, a);
                }

                case GLCommand.ALPHA_FUNC -> {
                    final int func = memGetInt(ptr);
                    final float ref = memGetFloat(ptr + 4);
                    ptr += 8;
                    GLSMDepthStencilAlpha.glAlphaFunc(func, ref);
                }
                case GLCommand.FOGF -> {
                    final int pname = memGetInt(ptr);
                    final float param = memGetFloat(ptr + 4);
                    ptr += 8;
                    GLSMFog.glFogf(pname, param);
                }
                case GLCommand.LIGHTF -> {
                    final int light = memGetInt(ptr);
                    final int pname = memGetInt(ptr + 4);
                    final float param = memGetFloat(ptr + 8);
                    ptr += 12;
                    GLSMLighting.glLightf(light, pname, param);
                }
                case GLCommand.LIGHT_MODELF -> {
                    final int pname = memGetInt(ptr);
                    final float param = memGetFloat(ptr + 4);
                    ptr += 8;
                    GLSMLighting.glLightModelf(pname, param);
                }
                case GLCommand.LIGHTI -> {
                    final int light = memGetInt(ptr);
                    final int pname = memGetInt(ptr + 4);
                    final int param = memGetInt(ptr + 8);
                    ptr += 12;
                    GLSMLighting.glLighti(light, pname, param);
                }
                case GLCommand.LIGHT_MODELI -> {
                    final int pname = memGetInt(ptr);
                    final int param = memGetInt(ptr + 4);
                    ptr += 8;
                    GLSMLighting.glLightModeli(pname, param);
                }
                case GLCommand.MATERIALF -> {
                    final int face = memGetInt(ptr);
                    final int pname = memGetInt(ptr + 4);
                    final float param = memGetFloat(ptr + 8);
                    ptr += 12;
                    GLSMLighting.glMaterialf(face, pname, param);
                }
                case GLCommand.TEX_PARAMETERF -> {
                    final int target = memGetInt(ptr);
                    final int pname = memGetInt(ptr + 4);
                    final float param = memGetFloat(ptr + 8);
                    ptr += 12;
                    GLSMTextures.glTexParameterf(target, pname, param);
                }

                case GLCommand.TRANSLATE -> {
                    final double x = memGetDouble(ptr);
                    final double y = memGetDouble(ptr + 8);
                    final double z = memGetDouble(ptr + 16);
                    ptr += 24;
                    GLSMMatrices.glTranslated(x, y, z);
                }
                case GLCommand.ROTATE -> {
                    final double angle = memGetDouble(ptr);
                    final double x = memGetDouble(ptr + 8);
                    final double y = memGetDouble(ptr + 16);
                    final double z = memGetDouble(ptr + 24);
                    ptr += 32;
                    GLSMMatrices.glRotated(angle, x, y, z);
                }
                case GLCommand.SCALE -> {
                    final double x = memGetDouble(ptr);
                    final double y = memGetDouble(ptr + 8);
                    final double z = memGetDouble(ptr + 16);
                    ptr += 24;
                    GLSMMatrices.glScaled(x, y, z);
                }
                case GLCommand.ORTHO -> {
                    final double left = memGetDouble(ptr);
                    final double right = memGetDouble(ptr + 8);
                    final double bottom = memGetDouble(ptr + 16);
                    final double top = memGetDouble(ptr + 24);
                    final double zNear = memGetDouble(ptr + 32);
                    final double zFar = memGetDouble(ptr + 40);
                    ptr += 48;
                    GLSMMatrices.glOrtho(left, right, bottom, top, zNear, zFar);
                }
                case GLCommand.FRUSTUM -> {
                    final double left = memGetDouble(ptr);
                    final double right = memGetDouble(ptr + 8);
                    final double bottom = memGetDouble(ptr + 16);
                    final double top = memGetDouble(ptr + 24);
                    final double zNear = memGetDouble(ptr + 32);
                    final double zFar = memGetDouble(ptr + 40);
                    ptr += 48;
                    GLSMMatrices.glFrustum(left, right, bottom, top, zNear, zFar);
                }

                case GLCommand.MULT_MATRIX -> {
                    // Mode-agnostic: just multiply current matrix
                    MATRIX_BUFFER.clear();
                    for (int i = 0; i < 16; i++) {
                        MATRIX_BUFFER.put(memGetFloat(ptr));
                        ptr += 4;
                    }
                    MATRIX_BUFFER.flip();
                    GLSMMatrices.glMultMatrix(MATRIX_BUFFER);
                }
                case GLCommand.LOAD_MATRIX -> {
                    MATRIX_BUFFER.clear();
                    for (int i = 0; i < 16; i++) {
                        MATRIX_BUFFER.put(memGetFloat(ptr));
                        ptr += 4;
                    }
                    MATRIX_BUFFER.flip();
                    GLSMMatrices.glLoadMatrix(MATRIX_BUFFER);
                }

                case GLCommand.FOG -> {
                    final int pname = memGetInt(ptr);
                    final int count = memGetInt(ptr + 4);
                    ptr += 8;
                    PARAMS_BUFFER.clear();
                    for (int i = 0; i < count; i++) {
                        PARAMS_BUFFER.put(memGetFloat(ptr));
                        ptr += 4;
                    }
                    PARAMS_BUFFER.flip();
                    GLSMFog.glFog(pname, PARAMS_BUFFER);
                }
                case GLCommand.LIGHT -> {
                    final int light = memGetInt(ptr);
                    final int pname = memGetInt(ptr + 4);
                    final int count = memGetInt(ptr + 8);
                    ptr += 12;
                    PARAMS_BUFFER.clear();
                    for (int i = 0; i < count; i++) {
                        PARAMS_BUFFER.put(memGetFloat(ptr));
                        ptr += 4;
                    }
                    PARAMS_BUFFER.flip();
                    GLSMLighting.glLight(light, pname, PARAMS_BUFFER);
                }
                case GLCommand.LIGHT_MODEL -> {
                    final int pname = memGetInt(ptr);
                    final int count = memGetInt(ptr + 4);
                    ptr += 8;
                    PARAMS_BUFFER.clear();
                    for (int i = 0; i < count; i++) {
                        PARAMS_BUFFER.put(memGetFloat(ptr));
                        ptr += 4;
                    }
                    PARAMS_BUFFER.flip();
                    GLSMLighting.glLightModel(pname, PARAMS_BUFFER);
                }
                case GLCommand.MATERIAL -> {
                    final int face = memGetInt(ptr);
                    final int pname = memGetInt(ptr + 4);
                    final int count = memGetInt(ptr + 8);
                    ptr += 12;
                    PARAMS_BUFFER.clear();
                    for (int i = 0; i < count; i++) {
                        PARAMS_BUFFER.put(memGetFloat(ptr));
                        ptr += 4;
                    }
                    PARAMS_BUFFER.flip();
                    GLSMLighting.glMaterial(face, pname, PARAMS_BUFFER);
                }

                case GLCommand.TEXENV_I -> {
                    final int target = memGetInt(ptr);
                    final int pname = memGetInt(ptr + 4);
                    final int param = memGetInt(ptr + 8);
                    ptr += 12;
                    GLSMTexEnvGen.glTexEnvi(target, pname, param);
                }
                case GLCommand.TEXENV_F -> {
                    final int target = memGetInt(ptr);
                    final int pname = memGetInt(ptr + 4);
                    final float param = memGetFloat(ptr + 8);
                    ptr += 12;
                    GLSMTexEnvGen.glTexEnvf(target, pname, param);
                }
                case GLCommand.TEXENV_FV -> {
                    final int target = memGetInt(ptr);
                    final int pname = memGetInt(ptr + 4);
                    final int count = memGetInt(ptr + 8);
                    ptr += 12;
                    PARAMS_BUFFER.clear();
                    for (int i = 0; i < count; i++) {
                        PARAMS_BUFFER.put(memGetFloat(ptr));
                        ptr += 4;
                    }
                    PARAMS_BUFFER.flip();
                    GLSMTexEnvGen.glTexEnv(target, pname, PARAMS_BUFFER);
                }
                case GLCommand.TEXENV_IV -> {
                    final int target = memGetInt(ptr);
                    final int pname = memGetInt(ptr + 4);
                    final int count = memGetInt(ptr + 8);
                    ptr += 12;
                    DRAW_BUFFERS_BUFFER.clear();
                    for (int i = 0; i < count; i++) {
                        DRAW_BUFFERS_BUFFER.put(memGetInt(ptr));
                        ptr += 4;
                    }
                    DRAW_BUFFERS_BUFFER.flip();
                    GLSMTexEnvGen.glTexEnv(target, pname, DRAW_BUFFERS_BUFFER);
                }
                case GLCommand.TEXGEN_I -> {
                    final int coord = memGetInt(ptr);
                    final int pname = memGetInt(ptr + 4);
                    final int param = memGetInt(ptr + 8);
                    ptr += 12;
                    GLSMTexEnvGen.glTexGeni(coord, pname, param);
                }
                case GLCommand.TEXGEN_FV -> {
                    final int coord = memGetInt(ptr);
                    final int pname = memGetInt(ptr + 4);
                    final int count = memGetInt(ptr + 8);
                    ptr += 12;
                    PARAMS_BUFFER.clear();
                    for (int i = 0; i < count; i++) {
                        PARAMS_BUFFER.put(memGetFloat(ptr));
                        ptr += 4;
                    }
                    PARAMS_BUFFER.flip();
                    GLSMTexEnvGen.glTexGen(coord, pname, PARAMS_BUFFER);
                }
                case GLCommand.TEXGEN_DV -> {
                    final int coord = memGetInt(ptr);
                    final int pname = memGetInt(ptr + 4);
                    final int count = memGetInt(ptr + 8);
                    ptr += 12;
                    PARAMS_DOUBLE_BUFFER.clear();
                    for (int i = 0; i < count; i++) {
                        PARAMS_DOUBLE_BUFFER.put(memGetDouble(ptr));
                        ptr += 8;
                    }
                    PARAMS_DOUBLE_BUFFER.flip();
                    GLSMTexEnvGen.glTexGen(coord, pname, PARAMS_DOUBLE_BUFFER);
                }
                case GLCommand.TEXGEN_IV -> {
                    final int coord = memGetInt(ptr);
                    final int pname = memGetInt(ptr + 4);
                    final int count = memGetInt(ptr + 8);
                    ptr += 12;
                    DRAW_BUFFERS_BUFFER.clear();
                    for (int i = 0; i < count; i++) {
                        DRAW_BUFFERS_BUFFER.put(memGetInt(ptr));
                        ptr += 4;
                    }
                    DRAW_BUFFERS_BUFFER.flip();
                    GLSMTexEnvGen.glTexGen(coord, pname, DRAW_BUFFERS_BUFFER);
                }

                case GLCommand.CLIP_PLANE -> {
                    final int plane = memGetInt(ptr);
                    final double a = memGetDouble(ptr + 4);
                    final double b = memGetDouble(ptr + 12);
                    final double c = memGetDouble(ptr + 20);
                    final double d = memGetDouble(ptr + 28);
                    ptr += 36;
                    PARAMS_DOUBLE_BUFFER.clear();
                    PARAMS_DOUBLE_BUFFER.put(a).put(b).put(c).put(d);
                    PARAMS_DOUBLE_BUFFER.flip();
                    GLSMRasterizer.glClipPlane(plane, PARAMS_DOUBLE_BUFFER);
                }

                case GLCommand.DRAW_RANGE -> {
                    final int vboIndex = memGetInt(ptr);
                    ptr += 4;
                    ownedVbos.render(vboIndex);
                }
                case GLCommand.DRAW_RANGE_RESTORE -> {
                    // Draw VBO range then restore GL current state from last vertex attributes
                    final int vboIndex = memGetInt(ptr);
                    final int flags = memGetInt(ptr + 4);

                    ownedVbos.render(vboIndex);

                    if ((flags & VertexFlags.COLOR_BIT) != 0) {
                        final int color = memGetInt(ptr + 8);
                        final byte a = (byte) ((color >> 24) & 0xFF);
                        final byte b = (byte) ((color >> 16) & 0xFF);
                        final byte g = (byte) ((color >> 8) & 0xFF);
                        final byte r = (byte) ((color & 0xFF));
                        GLSMCurrentAttribs.glColor4ub(r, g, b, a);
                    }
                    if ((flags & VertexFlags.NORMAL_BIT) != 0) {
                        final int normal = memGetInt(ptr + 12);
                        float nx = (byte)(normal)       / 127.0f;
                        float ny = (byte)(normal >> 8)  / 127.0f;
                        float nz = (byte)(normal >> 16) / 127.0f;
                        GLSMCurrentAttribs.glNormal3f(nx, ny, nz);
                    }
                    if ((flags & VertexFlags.TEXTURE_BIT) != 0) {
                        final float s = memGetFloat(ptr + 16);
                        final float t = memGetFloat(ptr + 20);
                        GLSMCurrentAttribs.glTexCoord2f(s, t);
                    }
                    ptr += 24;  // Skip full command size (28 - 4 for cmd already read)
                }
                case GLCommand.CALL_LIST -> {
                    final int listId = memGetInt(ptr);
                    ptr += 4;
                    DisplayListManager.glCallList(listId);
                }
                case GLCommand.DRAW_BUFFER -> {
                    GLSMFramebuffer.glDrawBuffer(memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.READ_BUFFER -> {
                    GLSMFramebuffer.glReadBuffer(memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.DRAW_BUFFERS -> {
                    // The true count goes to the seat, which refuses an
                    // over-long or negative list on count alone; only
                    // the eight recorded slots are read here.
                    final int count = memGetInt(ptr);
                    ptr += 4;
                    DRAW_BUFFERS_BUFFER.clear();
                    final int slots = Math.max(0, Math.min(count, MAX_DRAW_BUFFERS));
                    for (int i = 0; i < slots; i++) {
                        DRAW_BUFFERS_BUFFER.put(memGetInt(ptr + i * 4));
                    }
                    DRAW_BUFFERS_BUFFER.flip();
                    ptr += 4 * MAX_DRAW_BUFFERS;
                    GLSMFramebuffer.glDrawBuffers(count, DRAW_BUFFERS_BUFFER);
                }
                case GLCommand.DRAW_ARRAYS -> {
                    GLSMDraws.glDrawArrays(memGetInt(ptr), memGetInt(ptr + 4), memGetInt(ptr + 8));
                    ptr += 12;
                }
                case GLCommand.BIND_VBO -> {
                    GLSMBuffers.glBindBuffer(GL15.GL_ARRAY_BUFFER, memGetInt(ptr));
                    ptr += 4;
                }
                case GLCommand.BIND_VAO -> {
                    final int vao = memGetInt(ptr);
                    ptr += 4;
                    if (compiledDisplayList.replaysVertexArrayBind(vao)) GLSMVertexInput.glBindVertexArray(vao);
                }

                case GLCommand.COMPLEX_REF -> {
                    final int index = memGetInt(ptr);
                    ptr += 4;
                    ((DisplayListCommand) complexObjects[index]).execute();
                }

                default -> throw new IllegalStateException("Unknown command opcode: " + cmd);
            }
        }
    }
}
