package org.soutalab.facet.glcompat.capture;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.glcompat.GLSMAttribStack;
import org.soutalab.facet.glcompat.GLSMBlend;
import org.soutalab.facet.glcompat.GLSMBuffers;
import org.soutalab.facet.glcompat.GLSMDepthStencilAlpha;
import org.soutalab.facet.glcompat.GLSMDraws;
import org.soutalab.facet.glcompat.GLSMFramebuffer;
import org.soutalab.facet.glcompat.GLSMLighting;
import org.soutalab.facet.glcompat.GLSMMatrices;
import org.soutalab.facet.glcompat.GLSMPrograms;
import org.soutalab.facet.glcompat.GLSMQueries;
import org.soutalab.facet.glcompat.GLSMRasterizer;
import org.soutalab.facet.glcompat.GLSMTextures;
import org.soutalab.facet.glcompat.GLSMVertexInput;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.vulkan.FacetBackend;
import org.soutalab.facet.vulkan.FacetBackends;
import org.soutalab.facet.vulkan.GlsmClientArrayState;
import org.soutalab.facet.vulkan.NativeGeometryBuffer;
import org.soutalab.facet.vulkan.lane2.RenderStateTable;

/**
 * The {@code SEM_NOOP} name router split out of {@link DirectGlCaptureEntry} (issue #449).
 *
 * <p>Pure structural split, no behaviour change: the direct routes, the legacy name switch
 * and the counted refusal for unimplemented arrivals move here verbatim, and
 * {@link DirectGlCaptureEntry} retains thin delegating wrappers for the dispatch call and
 * the public arrival counter. The shared marshalling helpers stay on the entry, widened to
 * package-private for this router.
 */
final class DirectGlCaptureNoopRouter {

    private DirectGlCaptureNoopRouter() {
    }

    // ---- the SEM_NOOP name router -------------------------------------------------------------
    //
    // The table's no-op block registers its rows with a rough all-pointer signature, because the
    // old stub discarded the arguments. The values that survive that marshalling are the integer
    // and pointer arguments (floats and doubles travel in other registers and never reach the
    // slots), so this router sends exactly the integer/pointer/no-argument names to their
    // converter destinations - draws, program lifecycle, attrib pointers, FBO composition, the
    // attrib stack, sampler and buffer bindings - and leaves the float-carrying names as counted
    // arrivals, which is the answer the old stub gave them too. The exception is a row that
    // declares its real float signature (glAlphaFunc, like glPointSize's real row); its route
    // reads the reference bits. Transformed callers are not affected either way: they reach the
    // same GLSM* destinations through the hint doors with exact values.

    static final java.util.Map<String, java.util.function.Consumer<long[]>> DIRECT_ROUTES = buildDirectRoutes();

    private static java.util.Map<String, java.util.function.Consumer<long[]>> buildDirectRoutes() {
        java.util.Map<String, java.util.function.Consumer<long[]>> routes =
                new java.util.HashMap<>(DirectGlCaptureDirectRoutes.ROUTES);
        routes.put("glAlphaFunc", c -> routeAlphaFunc((int) c[0], DirectGlCaptureEntry.f(c[1])));
        return java.util.Collections.unmodifiableMap(routes);
    }

    private static void routeAlphaFunc(int func, float reference) {
        GLSMDepthStencilAlpha.glAlphaFunc(func, reference);
        if (!GLSMDepthStencilAlpha.isComparisonFunc(func) || Float.isNaN(reference)) {
            return;
        }
        FacetBackend backend = FacetBackends.current();
        if (backend != null) backend.setAlphaFunc(func, reference);
        if (RenderStateTable.SINGLE_TABLE) {
            RenderStateTable.current().setAlphaFunc(func, reference);
        }
        DirectGlCaptureEntry.noteAlphaFunc(func, reference);
    }

    /** {@return whether {@code name} carries a direct route in this router}. */
    static boolean hasDirectRoute(String name) {
        return DIRECT_ROUTES.containsKey(name);
    }


    static long route(DirectGlCaptureEntry entry, GlFn fn, long[] c) {
        java.util.function.Consumer<long[]> direct = DIRECT_ROUTES.get(fn.name);
        if (direct != null) {
            direct.accept(c);
            return 0L;
        }
        switch (fn.name) {
            // draws (integer + pointer arguments)
            case "glDrawElements":
                GLSMDraws.glDrawElements((int) c[0], (int) c[1], (int) c[2], c[3]);
                return 0L;
            case "glDrawRangeElements":
                GLSMDraws.glDrawRangeElements((int) c[0], (int) c[1], (int) c[2], (int) c[3], (int) c[4], c[5]);
                return 0L;
            case "glDrawElementsInstanced":
                GLSMDraws.glDrawElementsInstanced((int) c[0], (int) c[1], (int) c[2], c[3], (int) c[4]);
                return 0L;
            case "glDrawArraysInstanced":
                GLSMDraws.glDrawArraysInstanced((int) c[0], (int) c[1], (int) c[2], (int) c[3]);
                return 0L;
            case "glDrawElementsBaseVertex":
                GLSMDraws.glDrawElementsBaseVertex((int) c[0], (int) c[1], (int) c[2], c[3], (int) c[4]);
                return 0L;
            case "glDrawRangeElementsBaseVertex":
                GLSMDraws.glDrawRangeElementsBaseVertex((int) c[0], (int) c[1], (int) c[2], (int) c[3],
                        (int) c[4], c[5], (int) c[6]);
                return 0L;
            case "glMultiDrawArrays": {
                int drawcount = (int) c[3];
                if (c[1] != 0L && c[2] != 0L && drawcount > 0) {
                    // #1822 next86: refill the shared marshalling scratch pair (see
                    // DirectGlCaptureEntry) instead of allocating a pair per call.
                    DirectGlCaptureEntry.MultiDrawScratch scratch =
                            DirectGlCaptureEntry.facet$multiDrawScratch(drawcount);
                    DirectGlCaptureEntry.facet$fillMultiDrawArrays(
                            c[1], c[2], drawcount, scratch.firsts, scratch.counts);
                    GLSMDraws.glMultiDrawArrays((int) c[0], scratch.firsts, scratch.counts, drawcount);
                }
                return 0L;
            }
            case "glMultiDrawElementsBaseVertex":
                GLSMDraws.glMultiDrawElementsBaseVertex((int) c[0], c[1], (int) c[2], c[3], (int) c[4], c[5]);
                return 0L;
            case "glPrimitiveRestartIndex":
                GLSMDraws.glPrimitiveRestartIndex((int) c[0]);
                return 0L;
            case "glFlush":
                GLSMDraws.glFlush();
                return 0L;
            case "glFinish":
                GLSMDraws.glFinish();
                return 0L;
            // program lifecycle and uniforms with integer/pointer payloads
            case "glAttachShader": case "glAttachObjectARB":
                GLSMPrograms.glAttachShader((int) c[0], (int) c[1]);
                return 0L;
            case "glDetachShader": case "glDetachObjectARB":
                GLSMPrograms.glDetachShader((int) c[0], (int) c[1]);
                return 0L;
            case "glCompileShader": case "glCompileShaderARB":
                GLSMPrograms.glCompileShader((int) c[0]);
                return 0L;
            case "glLinkProgram": case "glLinkProgramARB":
                GLSMPrograms.glLinkProgram((int) c[0]);
                return 0L;
            case "glValidateProgram": case "glValidateProgramARB":
                GLSMPrograms.glValidateProgram((int) c[0]);
                return 0L;
            case "glShaderSource": case "glShaderSourceARB":
                GLSMPrograms.nglShaderSource((int) c[0], (int) c[1], c[2], c[3]);
                return 0L;
            case "glUniform1i": case "glUniform1iARB":
                GLSMPrograms.glUniform1i((int) c[0], (int) c[1]);
                return 0L;
            case "glUniform2i": case "glUniform2iARB":
                GLSMPrograms.glUniform2i((int) c[0], (int) c[1], (int) c[2]);
                return 0L;
            case "glUniform3i":
                GLSMPrograms.glUniform3i((int) c[0], (int) c[1], (int) c[2], (int) c[3]);
                return 0L;
            case "glUniformMatrix2fv": case "glUniformMatrix2fvARB":
                if (c[3] != 0L) {
                    GLSMPrograms.glUniformMatrix2((int) c[0], c[2] != 0L,
                            MemoryUtil.memFloatBuffer(c[3], (int) c[1] * 4));
                }
                return 0L;
            case "glUniformMatrix3fv": case "glUniformMatrix3fvARB":
                if (c[3] != 0L) {
                    GLSMPrograms.glUniformMatrix3((int) c[0], c[2] != 0L,
                            MemoryUtil.memFloatBuffer(c[3], (int) c[1] * 9));
                }
                return 0L;
            case "glUniformMatrix4fv": case "glUniformMatrix4fvARB":
                if (c[3] != 0L) {
                    GLSMPrograms.glUniformMatrix4((int) c[0], c[2] != 0L,
                            MemoryUtil.memFloatBuffer(c[3], (int) c[1] * 16));
                }
                return 0L;
            case "glBindAttribLocation":
                GLSMPrograms.glBindAttribLocation((int) c[0], (int) c[1], DirectGlCaptureEntry.cString(c[2]));
                return 0L;
            case "glBindFragDataLocation":
                GLSMPrograms.glBindFragDataLocation((int) c[0], (int) c[1], DirectGlCaptureEntry.cString(c[2]));
                return 0L;
            case "glUniformBlockBinding":
                GLSMPrograms.glUniformBlockBinding((int) c[0], (int) c[1], (int) c[2]);
                return 0L;
            // vertex input
            case "glEnableVertexAttribArray": case "glEnableVertexAttribArrayARB":
                DirectGlCaptureEntry.recordVertexAttribEnabled((int) c[0], true);
                GLSMVertexInput.glEnableVertexAttribArray((int) c[0]);
                return 0L;
            case "glDisableVertexAttribArray": case "glDisableVertexAttribArrayARB":
                DirectGlCaptureEntry.recordVertexAttribEnabled((int) c[0], false);
                GLSMVertexInput.glDisableVertexAttribArray((int) c[0]);
                return 0L;
            case "glVertexAttribPointer": case "glVertexAttribPointerARB": {
                DirectGlCaptureEntry.recordVertexAttribPointer((int) c[0], (int) c[1], (int) c[2], c[3] != 0L, (int) c[4], c[5]);
                final ByteBuffer client = DirectGlCaptureEntry.resolveClientArrayPointer(c[5]);
                if (client != null) {
                    GLSMVertexInput.glVertexAttribPointer((int) c[0], (int) c[1], (int) c[2], c[3] != 0L,
                            (int) c[4], client);
                } else {
                    GLSMVertexInput.glVertexAttribPointer((int) c[0], (int) c[1], (int) c[2], c[3] != 0L,
                            (int) c[4], c[5]);
                }
                return 0L;
            }
            case "glVertexAttribDivisor": {
                int index = (int) c[0];
                int divisor = (int) c[1];
                if (index >= 0 && index < GlsmClientArrayState.MAX_VERTEX_ATTRIBS) {
                    GlsmClientArrayState.current().boundAttribs()[index].divisor = divisor;
                }
                GLSMVertexInput.glVertexAttribDivisor(index, divisor);
                return 0L;
            }
            case "glTexCoordPointer": {
                GlsmClientArrayState.current().setClientPointer(0x8078, (int) c[0], (int) c[1], (int) c[2], c[3],
                        NativeGeometryBuffer.boundId());
                final ByteBuffer client = DirectGlCaptureEntry.resolveClientArrayPointer(c[3]);
                if (client != null) {
                    GLSMVertexInput.glTexCoordPointer((int) c[0], (int) c[1], (int) c[2], client);
                } else {
                    GLSMVertexInput.glTexCoordPointer((int) c[0], (int) c[1], (int) c[2], c[3]);
                }
                return 0L;
            }
            case "glColorPointer": {
                GlsmClientArrayState.current().setClientPointer(0x8076, (int) c[0], (int) c[1], (int) c[2], c[3],
                        NativeGeometryBuffer.boundId());
                final ByteBuffer client = DirectGlCaptureEntry.resolveClientArrayPointer(c[3]);
                if (client != null) {
                    GLSMVertexInput.glColorPointer((int) c[0], (int) c[1], (int) c[2], client);
                } else {
                    GLSMVertexInput.glColorPointer((int) c[0], (int) c[1], (int) c[2], c[3]);
                }
                return 0L;
            }
            case "glNormalPointer": {
                GlsmClientArrayState.current().setClientPointer(0x8075, 3, (int) c[0], (int) c[1], c[2],
                        NativeGeometryBuffer.boundId());
                final ByteBuffer client = DirectGlCaptureEntry.resolveClientArrayPointer(c[2]);
                if (client != null) {
                    GLSMVertexInput.glNormalPointer((int) c[0], (int) c[1], client);
                } else {
                    GLSMVertexInput.glNormalPointer((int) c[0], (int) c[1], c[2]);
                }
                return 0L;
            }
            case "glEdgeFlagPointer":
                GLSMVertexInput.glEdgeFlagPointer((int) c[0], c[1]);
                return 0L;
            case "glSecondaryColorPointer":
                GLSMVertexInput.glSecondaryColorPointer((int) c[0], (int) c[1], (int) c[2], c[3]);
                return 0L;
            case "glFogCoordPointer":
                GLSMVertexInput.glFogCoordPointer((int) c[0], (int) c[1], c[2]);
                return 0L;
            // buffers
            case "glBindBufferBase":
                GLSMBuffers.glBindBufferBase((int) c[0], (int) c[1], (int) c[2]);
                return 0L;
            case "glBindBufferRange":
                GLSMBuffers.glBindBufferRange((int) c[0], (int) c[1], (int) c[2], c[3], c[4]);
                return 0L;
            case "glCopyBufferSubData":
                GLSMBuffers.glCopyBufferSubData((int) c[0], (int) c[1], c[2], c[3], c[4]);
                return 0L;
            case "glGetBufferSubData":
                if (c[3] != 0L) {
                    GLSMBuffers.glGetBufferSubData((int) c[0], c[1], DirectGlCaptureEntry.bytes(c[3], (int) c[2]));
                }
                return 0L;
            case "glFlushMappedBufferRange":
                GLSMBuffers.glFlushMappedBufferRange((int) c[0], c[1], c[2]);
                return 0L;
            case "glFlushMappedNamedBufferRange":
                GLSMBuffers.glFlushMappedNamedBufferRange((int) c[0], c[1], c[2]);
                return 0L;
            case "glWaitSync":
                GLSMBuffers.glWaitSync(c[0], (int) c[1], c[2]);
                return 0L;
            // framebuffers and renderbuffers
            case "glBindRenderbuffer": case "glBindRenderbufferEXT": case "glBindRenderbufferARB":
                GLSMFramebuffer.glBindRenderbuffer((int) c[0], (int) c[1]);
                return 0L;
            case "glFramebufferTexture2D": case "glFramebufferTexture2DEXT": case "glFramebufferTexture2DARB":
                GLSMFramebuffer.glFramebufferTexture2D((int) c[0], (int) c[1], (int) c[2], (int) c[3], (int) c[4]);
                DirectGlCaptureEntry.recordFramebufferTextureAttach((int) c[0], (int) c[1], (int) c[2], (int) c[3], (int) c[4]);
                return 0L;
            case "glFramebufferTexture1D":
                GLSMFramebuffer.glFramebufferTexture1D((int) c[0], (int) c[1], (int) c[2], (int) c[3], (int) c[4]);
                DirectGlCaptureEntry.recordFramebufferTextureAttach((int) c[0], (int) c[1], (int) c[2], (int) c[3], (int) c[4]);
                return 0L;
            case "glFramebufferTexture3D":
                GLSMFramebuffer.glFramebufferTexture3D((int) c[0], (int) c[1], (int) c[2], (int) c[3],
                        (int) c[4], (int) c[5]);
                DirectGlCaptureEntry.recordFramebufferTextureAttach((int) c[0], (int) c[1], (int) c[2], (int) c[3], (int) c[4]);
                return 0L;
            case "glFramebufferTextureLayer":
                GLSMFramebuffer.glFramebufferTextureLayer((int) c[0], (int) c[1], (int) c[2], (int) c[3], (int) c[4]);
                DirectGlCaptureEntry.recordFramebufferTextureAttach((int) c[0], (int) c[1], 0x0DE1 /* GL_TEXTURE_2D */,
                        (int) c[2], (int) c[3]);
                return 0L;
            case "glFramebufferTexture":
                GLSMFramebuffer.glFramebufferTexture2D((int) c[0], (int) c[1], 0x0DE1 /* GL_TEXTURE_2D */,
                        (int) c[2], (int) c[3]);
                DirectGlCaptureEntry.recordFramebufferTextureAttach((int) c[0], (int) c[1], 0x0DE1 /* GL_TEXTURE_2D */,
                        (int) c[2], (int) c[3]);
                return 0L;
            case "glFramebufferRenderbuffer": case "glFramebufferRenderbufferEXT": case "glFramebufferRenderbufferARB":
                GLSMFramebuffer.glFramebufferRenderbuffer((int) c[0], (int) c[1], (int) c[2], (int) c[3]);
                return 0L;
            case "glNamedFramebufferRenderbuffer":
                GLSMFramebuffer.glNamedFramebufferRenderbuffer((int) c[0], (int) c[1], (int) c[2], (int) c[3]);
                return 0L;
            case "glRenderbufferStorage": case "glRenderbufferStorageEXT": case "glRenderbufferStorageARB":
                GLSMFramebuffer.glRenderbufferStorage((int) c[0], (int) c[1], (int) c[2], (int) c[3]);
                return 0L;
            case "glRenderbufferStorageMultisample":
                GLSMFramebuffer.glRenderbufferStorageMultisample((int) c[0], (int) c[1], (int) c[2],
                        (int) c[3], (int) c[4]);
                return 0L;
            case "glDrawBuffer":
                GLSMFramebuffer.glDrawBuffer((int) c[0]);
                return 0L;
            case "glNamedFramebufferDrawBuffer":
                GLSMFramebuffer.glNamedFramebufferDrawBuffer((int) c[0], (int) c[1]);
                return 0L;
            case "glDrawBuffers": {
                final int count = (int) c[0];
                if (count < 0 || count > 8) {
                    // Refused on count alone (GL_INVALID_VALUE at the
                    // seat): the raw list is not read, and a negative
                    // count must not reach memIntBuffer. Recording
                    // keeps the true count, so a compiled list
                    // refuses on replay instead of applying a
                    // clamped eight-entry prefix.
                    GLSMFramebuffer.glDrawBuffers(count, java.nio.IntBuffer.allocate(0));
                } else if (c[1] != 0L) {
                    GLSMFramebuffer.glDrawBuffers(MemoryUtil.memIntBuffer(c[1], count));
                }
                return 0L;
            }
            case "glReadBuffer":
                GLSMFramebuffer.glReadBuffer((int) c[0]);
                return 0L;
            // textures
            case "glGenerateMipmap": case "glGenerateMipmapEXT": case "glGenerateMipmapARB":
                GLSMTextures.glGenerateMipmap((int) c[0]);
                return 0L;
            case "glBindSampler":
                GLSMTextures.glBindSampler((int) c[0], (int) c[1]);
                return 0L;
            case "glBindTextureUnit":
                GLSMTextures.glBindTextureUnit((int) c[0], (int) c[1]);
                return 0L;
            case "glGetTexImage":
                entry.serveGetTexImage((int) c[0], (int) c[1], (int) c[2], (int) c[3], c[4]);
                return 0L;
            case "glSamplerParameteri":
                GLSMTextures.glSamplerParameteri((int) c[0], (int) c[1], (int) c[2]);
                return 0L;
            case "glSamplerParameterf":
                GLSMTextures.glSamplerParameterf((int) c[0], (int) c[1], DirectGlCaptureEntry.f(c[2]));
                return 0L;
            case "glSamplerParameteriv": case "glSamplerParameterIiv": case "glSamplerParameterIuiv":
                if (c[2] != 0L) {
                    int n = (int) c[1] == 0x1004 ? 4 : 1;
                    int[] values = GLSMTextures.facet$samplerIntScratch();
                    for (int i = 0; i < n; i++) values[i] = MemoryUtil.memGetInt(c[2] + 4L * i);
                    GLSMTextures.glSamplerParameteriv((int) c[0], (int) c[1], values);
                }
                return 0L;
            case "glSamplerParameterfv":
                if (c[2] != 0L) {
                    int n = (int) c[1] == 0x1004 ? 4 : 1;
                    float[] values = GLSMTextures.facet$samplerFloatScratch();
                    for (int i = 0; i < n; i++) values[i] = MemoryUtil.memGetFloat(c[2] + 4L * i);
                    GLSMTextures.glSamplerParameterfv((int) c[0], (int) c[1], values);
                }
                return 0L;
            case "glTexSubImage1D":
                GLSMTextures.glTexSubImage1D((int) c[0], (int) c[1], (int) c[2], (int) c[3], (int) c[4],
                        (int) c[5], DirectGlCaptureEntry.uploadPixels(c[6], DirectGlCaptureEntry.texBytes((int) c[4], (int) c[5], (int) c[3], 1)));
                return 0L;
            case "glCompressedTexSubImage2D":
                GLStateManager.glCompressedTexSubImage2D((int) c[0], (int) c[1], (int) c[2],
                        (int) c[3], (int) c[4], (int) c[5], (int) c[6],
                        DirectGlCaptureEntry.uploadPixels(c[8], (int) c[7]));
                return 0L;
            case "glTexSubImage3D":
                GLSMTextures.glTexSubImage3D((int) c[0], (int) c[1], (int) c[2], (int) c[3], (int) c[4],
                        (int) c[5], (int) c[6], (int) c[7], (int) c[8], (int) c[9],
                        DirectGlCaptureEntry.uploadPixels(c[10], DirectGlCaptureEntry.texSubImage3DBytes(c)));
                return 0L;
            case "glGenerateTextureMipmap":
                GLStateManager.glGenerateTextureMipmap((int) c[0]);
                return 0L;
            case "glGetCompressedTexImage": {
                int target = (int) c[0];
                int level = (int) c[1];
                int span = DirectGlExecutor.EXECUTOR.compressedTexLevelSize(target, level);
                ByteBuffer buf = (span > 0 && c[2] != 0L) ? MemoryUtil.memByteBuffer(c[2], span) : null;
                GLStateManager.glGetCompressedTexImage(target, level, buf);
                return 0L;
            }
            // fixed-function state with integer payloads
            case "glDepthMask":
                GLSMDepthStencilAlpha.glDepthMask(c[0] != 0L);
                return 0L;
            case "glDepthFunc":
                GLSMDepthStencilAlpha.glDepthFunc((int) c[0]);
                return 0L;
            case "glStencilFunc":
                GLSMDepthStencilAlpha.glStencilFunc((int) c[0], (int) c[1], (int) c[2]);
                return 0L;
            case "glStencilFuncSeparate":
                GLSMDepthStencilAlpha.glStencilFuncSeparate((int) c[0], (int) c[1], (int) c[2], (int) c[3]);
                return 0L;
            case "glStencilOp":
                GLSMDepthStencilAlpha.glStencilOp((int) c[0], (int) c[1], (int) c[2]);
                return 0L;
            case "glStencilOpSeparate":
                GLSMDepthStencilAlpha.glStencilOpSeparate((int) c[0], (int) c[1], (int) c[2], (int) c[3]);
                return 0L;
            case "glStencilMask":
                GLSMDepthStencilAlpha.glStencilMask((int) c[0]);
                return 0L;
            case "glStencilMaskSeparate":
                GLSMDepthStencilAlpha.glStencilMaskSeparate((int) c[0], (int) c[1]);
                return 0L;
            case "glLogicOp":
                GLSMBlend.glLogicOp((int) c[0]);
                return 0L;
            case "glPolygonMode":
                GLSMRasterizer.glPolygonMode((int) c[0], (int) c[1]);
                return 0L;
            case "glHint":
                GLSMRasterizer.glHint((int) c[0], (int) c[1]);
                return 0L;
            case "glShadeModel":
                GLSMRasterizer.glShadeModel((int) c[0]);
                return 0L;
            case "glLineStipple":
                GLSMRasterizer.glLineStipple((int) c[0], (short) c[1]);
                return 0L;
            // Raw lighting scalar setters (e99): the GLSMLighting seats existed and the
            // mirrored GlStateManager path wrote them, but these names sat in the no-op
            // table with no route here and in the transformer's VOID_NOOPS, so a mod
            // setting spot/attenuation/material/light-model state straight through GL11
            // silently kept whichever value the last mirrored call left. No route-level
            // guard: a bad light/face/pname goes to the seat, which records
            // GL_INVALID_ENUM (and the display-list command) exactly as the GLSM
            // spelling does, instead of vanishing here with GL_NO_ERROR.
            case "glLightf":
                GLSMLighting.glLightf((int) c[0], (int) c[1], DirectGlCaptureEntry.f(c[2]));
                return 0L;
            case "glLighti":
                GLSMLighting.glLighti((int) c[0], (int) c[1], (int) c[2]);
                return 0L;
            case "glLightModelf":
                GLSMLighting.glLightModelf((int) c[0], DirectGlCaptureEntry.f(c[1]));
                return 0L;
            case "glLightModeli":
                GLSMLighting.glLightModeli((int) c[0], (int) c[1]);
                return 0L;
            case "glColorMaterial":
                GLSMLighting.glColorMaterial((int) c[0], (int) c[1]);
                return 0L;
            case "glMaterialf":
                GLSMLighting.glMaterialf((int) c[0], (int) c[1], DirectGlCaptureEntry.f(c[2]));
                return 0L;
            case "glMateriali":
                GLSMLighting.glMateriali((int) c[0], (int) c[1], (int) c[2]);
                return 0L;
            // Raw lighting vector setters (q-1201): same seats as the scalar forms
            // above; the vector names sat in the no-op table, so a mod setting
            // light/material/light-model vectors straight through GL11 never
            // reached them. glLightfv/glLightModelfv join here too: their hint
            // route only mirrored position/diffuse/ambient to the backend, so
            // every other pname was dropped. No route-level guard either: an
            // undefined pname (component count 0) or a null pointer reaches the
            // seat as an empty buffer, which records GL_INVALID_ENUM /
            // GL_INVALID_VALUE there instead of vanishing with GL_NO_ERROR;
            // a bad light/face with a real pointer is refused by the seat
            // without reading past the pname's components.
            case "glLightfv": {
                int n = GLSMLighting.lightParamComponents((int) c[1]);
                GLSMLighting.glLight((int) c[0], (int) c[1],
                        n > 0 && c[2] != 0L ? MemoryUtil.memFloatBuffer(c[2], n) : FloatBuffer.allocate(0));
                return 0L;
            }
            case "glLightiv": {
                int n = GLSMLighting.lightParamComponents((int) c[1]);
                GLSMLighting.glLight((int) c[0], (int) c[1],
                        n > 0 && c[2] != 0L ? MemoryUtil.memIntBuffer(c[2], n) : IntBuffer.allocate(0));
                return 0L;
            }
            case "glMaterialfv": {
                int n = GLSMLighting.materialParamComponents((int) c[1]);
                GLSMLighting.glMaterial((int) c[0], (int) c[1],
                        n > 0 && c[2] != 0L ? MemoryUtil.memFloatBuffer(c[2], n) : FloatBuffer.allocate(0));
                return 0L;
            }
            case "glMaterialiv": {
                int n = GLSMLighting.materialParamComponents((int) c[1]);
                GLSMLighting.glMaterial((int) c[0], (int) c[1],
                        n > 0 && c[2] != 0L ? MemoryUtil.memIntBuffer(c[2], n) : IntBuffer.allocate(0));
                return 0L;
            }
            case "glLightModelfv": {
                int n = GLSMLighting.lightModelParamComponents((int) c[0]);
                GLSMLighting.glLightModel((int) c[0],
                        n > 0 && c[1] != 0L ? MemoryUtil.memFloatBuffer(c[1], n) : FloatBuffer.allocate(0));
                return 0L;
            }
            case "glLightModeliv": {
                int n = GLSMLighting.lightModelParamComponents((int) c[0]);
                GLSMLighting.glLightModel((int) c[0],
                        n > 0 && c[1] != 0L ? MemoryUtil.memIntBuffer(c[1], n) : IntBuffer.allocate(0));
                return 0L;
            }
            case "glClipPlane":
                // A null equation pointer converges on the GLSM guard as an
                // empty buffer instead of being dropped here, so an
                // undefined plane still records GL_INVALID_ENUM and a
                // defined one records GL_INVALID_VALUE.
                GLSMRasterizer.glClipPlane((int) c[0],
                        c[1] != 0L ? MemoryUtil.memDoubleBuffer(c[1], 4) : DoubleBuffer.allocate(0));
                return 0L;
            case "glLoadIdentity":
                GLSMMatrices.glLoadIdentity();
                return 0L;
            case "glPushMatrix":
                GLSMMatrices.glPushMatrix();
                return 0L;
            case "glPopMatrix":
                GLSMMatrices.glPopMatrix();
                return 0L;
            case "glPushAttrib":
                GLSMAttribStack.glPushAttrib((int) c[0]);
                return 0L;
            case "glPopAttrib":
                GLSMAttribStack.glPopAttrib();
                return 0L;
            case "glPushClientAttrib":
                GLSMAttribStack.glPushClientAttrib((int) c[0]);
                return 0L;
            case "glPopClientAttrib":
                GLSMAttribStack.glPopClientAttrib();
                return 0L;
            // queries
            case "glBeginQuery": case "glBeginQueryARB":
                GLSMQueries.glBeginQuery((int) c[0], (int) c[1]);
                return 0L;
            case "glEndQuery": case "glEndQueryARB":
                GLSMQueries.glEndQuery((int) c[0]);
                return 0L;
            default:
                // Counted refusal for unimplemented SEM_NOOP arrivals (R-83 A 22 disposition):
                // every unimplemented name that reaches this default branch is counted by name.
                UNIMPLEMENTED_NOOP_ARRIVALS.computeIfAbsent(fn.name, k -> new java.util.concurrent.atomic.LongAdder())
                        .increment();
                return 0L;
        }
    }

    /** Per-name counter of unimplemented {@code SEM_NOOP} arrivals (R-83 A 22 counted refusal). */
    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.LongAdder>
            UNIMPLEMENTED_NOOP_ARRIVALS = new java.util.concurrent.ConcurrentHashMap<>();

    /** Returns how many unimplemented {@code SEM_NOOP} calls arrived for {@code name}. */
    public static long unimplementedNoopArrivals(String name) {
        java.util.concurrent.atomic.LongAdder adder = UNIMPLEMENTED_NOOP_ARRIVALS.get(name);
        return adder == null ? 0L : adder.sum();
    }
}
