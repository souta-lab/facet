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
import org.soutalab.facet.glcompat.FeedbackManager;
import org.soutalab.facet.glcompat.QuadConverter;
import org.soutalab.facet.glcompat.backend.GLDebugMessageListener;
import org.soutalab.facet.glcompat.recording.CompiledDisplayList;
import java.nio.FloatBuffer;
import org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities;
import org.soutalab.facet.glcompat.gtnh.client.renderer.DirectTessellator;
import org.soutalab.facet.glcompat.DisplayListManager.RecordMode;
import org.soutalab.facet.glcompat.debug.DrawDiagnostics;
import org.soutalab.facet.glcompat.debug.PerfSampler;
import org.soutalab.facet.glcompat.hooks.BatchStateGuard;
import org.soutalab.facet.glcompat.hooks.GpuCommandType;
import org.soutalab.facet.glcompat.ffp.FfpExtendedAttribs;
import org.soutalab.facet.glcompat.ffp.VAOManager;
import org.soutalab.facet.glcompat.recording.CommandRecorder;
import org.soutalab.facet.glcompat.recording.ImmediateModeRecorder;
import org.soutalab.facet.glcompat.recording.commands.IndexedDrawCapture;
import org.soutalab.facet.glcompat.streaming.LineQuads;
import org.soutalab.facet.glcompat.streaming.TessellatorStreamingDrawer;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

import static org.soutalab.facet.glcompat.GLStateManager.ctx;
import static org.soutalab.facet.glcompat.GLStateManager.initConfig;
import static org.soutalab.facet.glcompat.GLStateManager.isVBOBound;
import static org.soutalab.facet.glcompat.GLStateManager.preDrawFFP;
import static org.soutalab.facet.glcompat.GLStateManager.prepareClientArrays;
import static org.soutalab.facet.glcompat.GLStateManager.prepareWideLineEmulation;
import static org.soutalab.facet.glcompat.GLStateManager.recordGpuCommand;
import static org.soutalab.facet.glcompat.GLStateManager.rejectExitCapture;
import static org.soutalab.facet.glcompat.GLStateManager.displayListIdAllocator;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;
import static org.soutalab.facet.glcompat.GLStateManager.FFP_WARN_ON_UNSUPPORTED;
import static org.soutalab.facet.glcompat.GLStateManager.LOGGER;
import static org.soutalab.facet.glcompat.GLStateManager.PIXELTRANSFER_MSG;
import static org.soutalab.facet.glcompat.GLStateManager.selectWarned;
import static org.soutalab.facet.glcompat.GLStateManager.setLineStippleActive;
import static org.soutalab.facet.glcompat.GLStateManager.warnedFFPFunctions;
import static org.soutalab.facet.glcompat.GLStateManager.warnOnce;
import static org.soutalab.facet.glcompat.GLStateManager.wideLineEmulationEnabled;

public final class GLSMDraws {

    private GLSMDraws() {}

    /** Number of draw submissions issued through GLSM. */
    public static long drawCalls;

    /** Whether {@code mode} names a primitive GL defines for glBegin (GL_POINTS..GL_POLYGON). */
    public static boolean validBeginMode(int mode) {
        return mode >= GL11.GL_POINTS && mode <= GL11.GL_POLYGON;
    }

    public static void glBegin(int mode) {
        rejectExitCapture();
        // GL defines only the ten primitive modes above; any other mode is
        // GL_INVALID_ENUM, and a glBegin inside an open glBegin/glEnd pair
        // is GL_INVALID_OPERATION with the open primitive unchanged. The
        // seat previously opened the tessellator for any mode (so a bogus
        // primitive was baked into a compiling display list and drawn on
        // replay), and a nested glBegin reset the tessellator, silently
        // discarding the open primitive's vertices; glGetError reported
        // GL_NO_ERROR for both. The guards sit before the batch guard, the
        // unit-2/3 texcoord flag and the tessellator, so a refused call
        // moves no state. Immediate geometry is captured at compile time
        // rather than recorded as a display-list command, so there is no
        // replay re-entry to defer the error to: a refused glBegin inside
        // GL_COMPILE records its error at once and bakes no draw, instead
        // of baking a primitive replay would draw without an error.
        if (!validBeginMode(mode)) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        if (ImmediateModeRecorder.isDrawing()) {
            EXECUTOR.recordError(GL11.GL_INVALID_OPERATION);
            return;
        }
        final boolean recording = DisplayListManager.isRecording();
        if (!recording) BatchStateGuard.beforeDraw();
        ctx().unit23TexCoordSetDuringDraw = false;
        if (recording) {
            ImmediateModeRecorder.begin(mode);
            return;
        }
        ImmediateModeRecorder.beginLive(mode);
    }

    public static void glEnd() {
        rejectExitCapture();
        // A glEnd with no open glBegin is GL_INVALID_OPERATION and changes
        // nothing; the seat previously let ImmediateModeRecorder.end()
        // throw IllegalStateException out of the GL call (including on the
        // raw capture and hint routes), so a mod's stray glEnd crashed it
        // instead of recording the error GL defines.
        if (!ImmediateModeRecorder.isDrawing()) {
            EXECUTOR.recordError(GL11.GL_INVALID_OPERATION);
            return;
        }
        if (DisplayListManager.isRecording()) {
            final DirectTessellator result = ImmediateModeRecorder.end();
            if (result != null) {
                if (DisplayListManager.isCompileAndExecute() && initConfig != null && initConfig.getDirectDrawer() != null) {
                    DisplayListManager.flushMatrix();
                    final var recorder = DisplayListManager.pauseRecording();
                    if (PerfSampler.isEnabled()) {
                        PerfSampler.count(PerfSampler.Source.DIRECT_COMPILE_EXECUTE);
                    }
                    initConfig.getDirectDrawer().accept(result);
                    DisplayListManager.resumeRecording(recorder);
                }
                DisplayListManager.addImmediateModeDraw(result);
            }
            return;
        }
        final DirectTessellator result = ImmediateModeRecorder.end();
        if (result != null && initConfig != null && initConfig.getDirectDrawer() != null) {
            if (PerfSampler.isEnabled()) {
                PerfSampler.count(PerfSampler.Source.DIRECT_LIVE_IMMEDIATE);
            }
            initConfig.getDirectDrawer().accept(result);
        }
    }

    public static void glVertex2f(float x, float y) {
        if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
            ImmediateModeRecorder.vertex(x, y, 0.0f);
        }
    }

    public static void glVertex3f(float x, float y, float z) {
        if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
            ImmediateModeRecorder.vertex(x, y, z);
        }
    }

    public static void glDrawElements(int mode, ByteBuffer indices) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
        drawCalls++;
        CommandRecorder savedRecorder = null;
        final RecordMode recordMode = DisplayListManager.getRecordMode();
        if (recordMode != RecordMode.NONE) {
            final IndexedDrawCapture capture = IndexedDrawCapture.createFromClientIndices(mode, indices.remaining(), GL11.GL_UNSIGNED_BYTE, MemoryUtilities.memAddress(indices), indices.remaining());
            if (capture != null) {
                DisplayListManager.recordIndexedDrawCapture(capture);
            }
            if (recordMode == RecordMode.COMPILE) {
                return;
            }
            savedRecorder = DisplayListManager.pauseRecording();
        } else if (FeedbackManager.isFeedbackMode()) {
            FeedbackManager.processDrawElements(mode, indices);
            return;
        }
        try {
            prepareWideLineEmulation(mode);
            if (widensLineDraw(mode, indices.remaining())) {
                drawLinesAsQuads(ctx(), ImmediateModeRecorder.processDrawElementsFromAttribs(mode, indices.remaining(), GL11.GL_UNSIGNED_BYTE, MemoryUtilities.memAddress(indices)));
                return;
            }
            preDrawFFP();
            prepareClientArrays();
            DrawDiagnostics.logDrawElements("byte-buffer", mode, indices.remaining(), GL11.GL_UNSIGNED_BYTE, -1L);
            recordGpuCommand(GpuCommandType.DRAW_ELEMENTS, mode, indices.remaining());
            EXECUTOR.drawElements(mode, indices);
        } finally {
            if (savedRecorder != null) {
                DisplayListManager.resumeRecording(savedRecorder);
            }
        }
    }

    public static void glDrawElements(int mode, IntBuffer indices) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
        drawCalls++;
        CommandRecorder savedRecorder = null;
        final RecordMode recordMode = DisplayListManager.getRecordMode();
        if (recordMode != RecordMode.NONE) {
            final IndexedDrawCapture capture = IndexedDrawCapture.createFromClientIndices(mode, indices.remaining(), GL11.GL_UNSIGNED_INT, MemoryUtilities.memAddress(indices), (long) indices.remaining() << 2);
            if (capture != null) {
                DisplayListManager.recordIndexedDrawCapture(capture);
            }
            if (recordMode == RecordMode.COMPILE) {
                return;
            }
            savedRecorder = DisplayListManager.pauseRecording();
        } else if (FeedbackManager.isFeedbackMode()) {
            FeedbackManager.processDrawElements(mode, indices);
            return;
        }
        try {
            prepareWideLineEmulation(mode);
            if (widensLineDraw(mode, indices.remaining())) {
                drawLinesAsQuads(ctx(), ImmediateModeRecorder.processDrawElementsFromAttribs(mode, indices.remaining(), GL11.GL_UNSIGNED_INT, MemoryUtilities.memAddress(indices)));
                return;
            }
            preDrawFFP();
            prepareClientArrays();
            DrawDiagnostics.logDrawElements("int-buffer", mode, indices.remaining(), GL11.GL_UNSIGNED_INT, -1L);
            recordGpuCommand(GpuCommandType.DRAW_ELEMENTS, mode, indices.remaining());
            if (mode == GL11.GL_QUADS) {
                QuadConverter.drawQuadElementsAsTriangles(indices);
            } else {
                EXECUTOR.drawElements(mode, indices);
            }
        } finally {
            if (savedRecorder != null) {
                DisplayListManager.resumeRecording(savedRecorder);
            }
        }
    }

    public static void glDrawElements(int mode, ShortBuffer indices) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
        drawCalls++;
        CommandRecorder savedRecorder = null;
        final RecordMode recordMode = DisplayListManager.getRecordMode();
        if (recordMode != RecordMode.NONE) {
            final IndexedDrawCapture capture = IndexedDrawCapture.createFromClientIndices(mode, indices.remaining(), GL11.GL_UNSIGNED_SHORT, MemoryUtilities.memAddress(indices), (long) indices.remaining() << 1);
            if (capture != null) {
                DisplayListManager.recordIndexedDrawCapture(capture);
            }
            if (recordMode == RecordMode.COMPILE) {
                return;
            }
            savedRecorder = DisplayListManager.pauseRecording();
        } else if (FeedbackManager.isFeedbackMode()) {
            FeedbackManager.processDrawElements(mode, indices);
            return;
        }
        try {
            prepareWideLineEmulation(mode);
            if (widensLineDraw(mode, indices.remaining())) {
                drawLinesAsQuads(ctx(), ImmediateModeRecorder.processDrawElementsFromAttribs(mode, indices.remaining(), GL11.GL_UNSIGNED_SHORT, MemoryUtilities.memAddress(indices)));
                return;
            }
            preDrawFFP();
            prepareClientArrays();
            DrawDiagnostics.logDrawElements("short-buffer", mode, indices.remaining(), GL11.GL_UNSIGNED_SHORT, -1L);
            recordGpuCommand(GpuCommandType.DRAW_ELEMENTS, mode, indices.remaining());
            if (mode == GL11.GL_QUADS) {
                QuadConverter.drawQuadElementsAsTriangles(indices);
            } else {
                EXECUTOR.drawElements(mode, indices);
            }
        } finally {
            if (savedRecorder != null) {
                DisplayListManager.resumeRecording(savedRecorder);
            }
        }
    }

    public static void glDrawElements(int mode, int count, int type, ByteBuffer indices) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
        drawCalls++;
        CommandRecorder savedRecorder = null;
        final RecordMode recordMode = DisplayListManager.getRecordMode();
        if (recordMode != RecordMode.NONE) {
            final IndexedDrawCapture capture = IndexedDrawCapture.createFromClientIndices(mode, count, type, MemoryUtilities.memAddress(indices), indices.remaining());
            if (capture != null) {
                DisplayListManager.recordIndexedDrawCapture(capture);
            }
            if (recordMode == RecordMode.COMPILE) {
                return;
            }
            savedRecorder = DisplayListManager.pauseRecording();
        } else if (FeedbackManager.isFeedbackMode()) {
            FeedbackManager.processDrawElements(mode, count, type, indices);
            return;
        }
        try {
            prepareWideLineEmulation(mode);
            if (widensLineDraw(mode, count)) {
                drawLinesAsQuads(ctx(), ImmediateModeRecorder.processDrawElementsFromAttribs(mode, count, type, MemoryUtilities.memAddress(indices)));
                return;
            }
            preDrawFFP();
            prepareClientArrays();
            DrawDiagnostics.logDrawElements("typed-byte-buffer", mode, count, type, -1L);
            recordGpuCommand(GpuCommandType.DRAW_ELEMENTS, mode, count);
            if (mode == GL11.GL_QUADS) {
                QuadConverter.drawQuadElementsAsTriangles(count, type, indices);
            } else {
                EXECUTOR.drawElements(mode, count, type, indices);
            }
        } finally {
            if (savedRecorder != null) {
                DisplayListManager.resumeRecording(savedRecorder);
            }
        }
    }

    public static void glDrawElements(int mode, int count, ByteBuffer indices) {
        GLSMDraws.glDrawElements(mode, count, GL11.GL_UNSIGNED_BYTE, indices);
    }

    public static void glDrawElements(int mode, int indices_count, int type, long indices_buffer_offset) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
        drawCalls++;
        CommandRecorder savedRecorder = null;
        final RecordMode recordMode = DisplayListManager.getRecordMode();
        if (recordMode != RecordMode.NONE) {
            // A VAO is always bound post-init (glBindVertexArray(0) redirects to the default
            // VAO), so EBO-backed draws are baked via IndexedDrawCapture. When baking is not
            // possible fall back to the immediate-mode VBO tessellation.
            final IndexedDrawCapture capture = IndexedDrawCapture.create(mode, indices_count, type, indices_buffer_offset, ctx().vaos.boundEBO);
            if (capture != null) {
                DisplayListManager.recordIndexedDrawCapture(capture);
            } else if (isVBOBound() || ctx().vaos.hasVBOBoundAttrib()) {
                final DirectTessellator result = ImmediateModeRecorder.processDrawElementsFromVBO(mode, indices_count, type, indices_buffer_offset, ctx().vaos.boundEBO);
                if (result != null) {
                    DisplayListManager.addImmediateModeDraw(result);
                }
            }
            if (recordMode == RecordMode.COMPILE) {
                return;
            }
            savedRecorder = DisplayListManager.pauseRecording();
        } else if (FeedbackManager.isFeedbackMode()) {
            FeedbackManager.processDrawElements(mode, indices_count, type, indices_buffer_offset);
            return;
        }
        try {
            prepareWideLineEmulation(mode);
            if (widensLineDraw(mode, indices_count)) {
                drawLinesAsQuads(ctx(), lineElementsFromBuffer(mode, indices_count, type, indices_buffer_offset));
                return;
            }
            final boolean ffpExt = FfpExtendedAttribs.maybeBindIndexed(ctx(), mode, indices_count, type, indices_buffer_offset);
            try {
                preDrawFFP();
                prepareClientArrays();
                DrawDiagnostics.logDrawElements("ebo-offset", mode, indices_count, type, indices_buffer_offset);
                recordGpuCommand(GpuCommandType.DRAW_ELEMENTS, mode, indices_count);
                if (mode == GL11.GL_QUADS) {
                    QuadConverter.drawQuadElementsAsTriangles(indices_count, type, indices_buffer_offset);
                } else {
                    EXECUTOR.drawElements(mode, indices_count, type, indices_buffer_offset);
                }
            } finally {
                if (ffpExt) FfpExtendedAttribs.unbind();
            }
        } finally {
            if (savedRecorder != null) {
                DisplayListManager.resumeRecording(savedRecorder);
            }
        }
    }

    public static void glDrawArrays(int mode, int first, int count) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
        drawCalls++;
        CommandRecorder savedRecorder = null;
        final RecordMode recordMode = DisplayListManager.getRecordMode();
        if (recordMode != RecordMode.NONE) {
            final DirectTessellator result = ImmediateModeRecorder.processDrawArraysFromAttribs(mode, first, count);
            if (result != null) {
                DisplayListManager.addImmediateModeDraw(result);
            }
            if (recordMode == RecordMode.COMPILE) {
                return;
            }
            savedRecorder = DisplayListManager.pauseRecording();
        } else if (FeedbackManager.isFeedbackMode()) {
            FeedbackManager.processDrawArrays(mode, first, count);
            return;
        }
        try {
            prepareWideLineEmulation(mode);
            if (widensLineDraw(mode, count)) {
                drawLinesAsQuads(ctx(), ImmediateModeRecorder.processDrawArraysFromAttribs(mode, first, count));
                return;
            }
            final boolean ffpExt = FfpExtendedAttribs.maybeBind(ctx(), mode, first, count);
            try {
                preDrawFFP();
                prepareClientArrays(first, count);
                DrawDiagnostics.logDrawArrays("draw-arrays", mode, first, count);
                recordGpuCommand(GpuCommandType.DRAW_ARRAYS, mode, count);
                if (mode == GL11.GL_QUADS) {
                    QuadConverter.drawQuadsAsTriangles(first, count);
                } else if (mode == GL11.GL_QUAD_STRIP) {
                    EXECUTOR.drawArrays(GL11.GL_TRIANGLE_STRIP, first, count & ~1);
                } else if (mode == GL11.GL_POLYGON) {
                    EXECUTOR.drawArrays(GL11.GL_TRIANGLE_FAN, first, count);
                } else {
                    EXECUTOR.drawArrays(mode, first, count);
                }
            } finally {
                if (ffpExt) FfpExtendedAttribs.unbind();
            }
        } finally {
            if (savedRecorder != null) DisplayListManager.resumeRecording(savedRecorder);
        }
    }

    public static void glNewList(int list, int mode) {
        rejectExitCapture();
        DisplayListManager.glNewList(list, mode);
    }

    public static void glEndList() {
        rejectExitCapture();
        DisplayListManager.glEndList();
    }

    public static int glGenLists(int range) {
        rejectExitCapture();
        // GL_INVALID_VALUE if range is negative; a range of zero generates
        // nothing and returns 0 with no error. Neither moves the allocator.
        if (range < 0) {
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return 0;
        }
        if (range == 0) {
            return 0;
        }
        return displayListIdAllocator.allocRange(range);
    }

    public static void glDeleteLists(int list, int range) {
        rejectExitCapture();
        // GL_INVALID_VALUE if range is negative, and no list is deleted; a
        // range of zero deletes nothing with no error.
        if (range < 0) {
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        if (range == 0) {
            return;
        }
        DisplayListManager.glDeleteLists(list, range);
    }

    public static void glCallList(int list) {
        rejectExitCapture();
        if (!DisplayListManager.isRecording()) BatchStateGuard.beforeDraw();
        if (!GLDebug.isActive()) {
            DisplayListManager.glCallList(list);
            return;
        }
        GLDebug.pushGroup("glCallList ", list);
        try {
            DisplayListManager.glCallList(list);
        } finally {
            GLDebug.popGroup();
        }
    }

    public static void glDebugMessageCallback(Object callback) {
        EXECUTOR.debugMessageCallback(GLDebug.adaptDebugCallback(callback), 0L);
    }

    public static int glRenderMode(int mode) {
        rejectExitCapture();
        return FeedbackManager.glRenderMode(mode);
    }

    public static boolean displayListExists(int list) {
            return DisplayListManager.displayListExists(list);
        }

    public static void glPixelTransferf(int pname, float param) {
            guardUnsupportedFFP("glPixelTransfer", PIXELTRANSFER_MSG);
        }

    public static void glPixelTransferi(int pname, int param) {
            guardUnsupportedFFP("glPixelTransfer", PIXELTRANSFER_MSG);
        }

    private static final String RASTERPOS_MSG = "glRasterPos is not available in GL 3.3 core profile.";

    public static void glRasterPos2f(float x, float y) { guardUnsupportedFFP("glRasterPos", RASTERPOS_MSG); }
    public static void glRasterPos2d(double x, double y) { guardUnsupportedFFP("glRasterPos", RASTERPOS_MSG); }
    public static void glRasterPos2i(int x, int y) { guardUnsupportedFFP("glRasterPos", RASTERPOS_MSG); }
    public static void glRasterPos3f(float x, float y, float z) { guardUnsupportedFFP("glRasterPos", RASTERPOS_MSG); }
    public static void glRasterPos3d(double x, double y, double z) { guardUnsupportedFFP("glRasterPos", RASTERPOS_MSG); }
    public static void glRasterPos3i(int x, int y, int z) { guardUnsupportedFFP("glRasterPos", RASTERPOS_MSG); }
    public static void glRasterPos4f(float x, float y, float z, float w) { guardUnsupportedFFP("glRasterPos", RASTERPOS_MSG); }
    public static void glRasterPos4d(double x, double y, double z, double w) { guardUnsupportedFFP("glRasterPos", RASTERPOS_MSG); }
    public static void glRasterPos4i(int x, int y, int z, int w) { guardUnsupportedFFP("glRasterPos", RASTERPOS_MSG); }

    // glWindowPos* is the window-space sibling of glRasterPos (e228 census): no raster
    // position exists in this engine, so the same guard refusal answers by name instead
    // of the counted fallback silently dropping a mod's bitmap/text placement.
    private static final String WINDOWPOS_MSG = "glWindowPos is not available in GL 3.3 core profile.";

    public static void glWindowPos2d(double x, double y) { guardUnsupportedFFP("glWindowPos", WINDOWPOS_MSG); }
    public static void glWindowPos2f(float x, float y) { guardUnsupportedFFP("glWindowPos", WINDOWPOS_MSG); }
    public static void glWindowPos2i(int x, int y) { guardUnsupportedFFP("glWindowPos", WINDOWPOS_MSG); }
    public static void glWindowPos2s(short x, short y) { guardUnsupportedFFP("glWindowPos", WINDOWPOS_MSG); }
    public static void glWindowPos3d(double x, double y, double z) { guardUnsupportedFFP("glWindowPos", WINDOWPOS_MSG); }
    public static void glWindowPos3f(float x, float y, float z) { guardUnsupportedFFP("glWindowPos", WINDOWPOS_MSG); }
    public static void glWindowPos3i(int x, int y, int z) { guardUnsupportedFFP("glWindowPos", WINDOWPOS_MSG); }
    public static void glWindowPos3s(short x, short y, short z) { guardUnsupportedFFP("glWindowPos", WINDOWPOS_MSG); }
    public static void glWindowPos2dv(long address) { guardUnsupportedFFP("glWindowPos", WINDOWPOS_MSG); }
    public static void glWindowPos2fv(long address) { guardUnsupportedFFP("glWindowPos", WINDOWPOS_MSG); }
    public static void glWindowPos2iv(long address) { guardUnsupportedFFP("glWindowPos", WINDOWPOS_MSG); }
    public static void glWindowPos2sv(long address) { guardUnsupportedFFP("glWindowPos", WINDOWPOS_MSG); }
    public static void glWindowPos3dv(long address) { guardUnsupportedFFP("glWindowPos", WINDOWPOS_MSG); }
    public static void glWindowPos3fv(long address) { guardUnsupportedFFP("glWindowPos", WINDOWPOS_MSG); }
    public static void glWindowPos3iv(long address) { guardUnsupportedFFP("glWindowPos", WINDOWPOS_MSG); }
    public static void glWindowPos3sv(long address) { guardUnsupportedFFP("glWindowPos", WINDOWPOS_MSG); }

    // Conditional rendering (e228 census): occlusion-query-gated drawing has no seat in
    // this engine; refusing by name beats silently drawing (or silently not drawing)
    // everything between begin and end.
    public static void glBeginConditionalRender(int id, int mode) {
        guardUnsupportedFFP("glBeginConditionalRender",
                "Conditional rendering is not available in this engine.");
    }

    public static void glEndConditionalRender() {
        guardUnsupportedFFP("glEndConditionalRender",
                "Conditional rendering is not available in this engine.");
    }

    // glReleaseShaderCompiler is a resource hint: this engine retains no shader
    // compiler between compilations, so the honest seat is an explicit no-op
    // rather than a refusal (e228 census).
    public static void glReleaseShaderCompiler() {
    }

    // Texture-view / multisample-image / APPLE vertex-array-range remainder (e232 census):
    // none of these has a seat in this engine (no texture views, no multisample texture
    // images, no client-memory vertex ranges), so each refuses by name instead of
    // vanishing into the counted fallback and leaving a mod believing it took effect.
    public static void glTextureView(int texture, int target, int origtexture, int internalformat,
            int minlevel, int numlevels, int minlayer, int numlayers) {
        guardUnsupportedFFP("glTextureView", "Texture views are not available in this engine.");
    }

    public static void glTexImage2DMultisample(int target, int samples, int internalformat,
            int width, int height, boolean fixedsamplelocations) {
        guardUnsupportedFFP("glTexImage2DMultisample",
                "Multisample texture images are not available in this engine.");
    }

    public static void glVertexArrayRangeAPPLE(int size, long pointer) {
        guardUnsupportedFFP("glVertexArrayRangeAPPLE",
                "Client-memory vertex array ranges are not available in this engine.");
    }

    public static void glVertexArrayRangeEXT(int size, long pointer) {
        guardUnsupportedFFP("glVertexArrayRangeEXT",
                "Client-memory vertex array ranges are not available in this engine.");
    }

    public static void glFlushVertexArrayRangeAPPLE(int length, long pointer) {
        guardUnsupportedFFP("glFlushVertexArrayRangeAPPLE",
                "Client-memory vertex array ranges are not available in this engine.");
    }

    public static void glFlushVertexArrayRangeEXT(int length, long pointer) {
        guardUnsupportedFFP("glFlushVertexArrayRangeEXT",
                "Client-memory vertex array ranges are not available in this engine.");
    }

    public static void glClientStorageAPPLE(int pname) {
        guardUnsupportedFFP("glClientStorageAPPLE",
                "Client storage hints are not available in this engine.");
    }

    public static void glDrawElementArrayAPPLE(int mode, int first, int count) {
        guardUnsupportedFFP("glDrawElementArrayAPPLE",
                "APPLE element-array draws are not available in this engine.");
    }

    public static void glDrawRangeElementArrayAPPLE(int mode, int start, int end, int first, int count) {
        guardUnsupportedFFP("glDrawRangeElementArrayAPPLE",
                "APPLE element-array draws are not available in this engine.");
    }

    public static void glMultiDrawElementArrayAPPLE(int mode, long first, long count, int primcount) {
        guardUnsupportedFFP("glMultiDrawElementArrayAPPLE",
                "APPLE element-array draws are not available in this engine.");
    }

    public static void glMultiDrawRangeElementArrayAPPLE(int mode, int start, int end,
            long first, long count, int primcount) {
        guardUnsupportedFFP("glMultiDrawRangeElementArrayAPPLE",
                "APPLE element-array draws are not available in this engine.");
    }

    public static void glVertexAttribLPointer(int index, int size, int type, boolean normalized,
            int stride, long pointer) {
        guardUnsupportedFFP("glVertexAttribLPointer",
                "Double-precision vertex attrib pointers are not available in this engine.");
    }

    /**
     * {@code glArrayElement}: emit the vertex the enabled client arrays hold at {@code index}
     * into the open immediate block (e200). Before this seat the raw call had no route at all,
     * so a mod building a primitive vertex-by-vertex from its arrays lost every vertex silently.
     * Outside glBegin/glEnd (and display-list recording) GL makes the call an error; like the
     * glVertex* seats, it then emits nothing.
     */
    public static void glArrayElement(int index) {
        if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
            ImmediateModeRecorder.arrayElement(index);
        }
    }

    static boolean guardUnsupportedFFP(String function, String explanation) {
            if (!FFP_WARN_ON_UNSUPPORTED) {
                throw new UnsupportedOperationException(function + ": " + explanation);
            }
            if (warnedFFPFunctions.add(function)) {
                LOGGER.warn("{}: {}", function, explanation, new Throwable("Stack trace"));
            }
            return true;
        }

    public static void glVertex2i(int x, int y) {
            if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
                ImmediateModeRecorder.vertex((float) x, (float) y, 0.0f);
            }
        }

    public static void glVertex2d(double x, double y) {
            if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
                ImmediateModeRecorder.vertex((float) x, (float) y, 0.0f);
            }
        }

    public static void glVertex3d(double x, double y, double z) {
            if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
                ImmediateModeRecorder.vertex((float) x, (float) y, (float) z);
            }
        }

    public static void glVertex3i(int x, int y, int z) {
            if (DisplayListManager.isRecording() || ImmediateModeRecorder.isDrawing()) {
                ImmediateModeRecorder.vertex((float) x, (float) y, (float) z);
            }
        }

    public static void preDraw(int drawMode) {
            prepareWideLineEmulation(drawMode);
            preDrawFFP();
            prepareClientArrays();
        }

    public static void preDraw() {
            setLineStippleActive(false);
            preDrawFFP();
            prepareClientArrays();
        }

    public static void glMultiDrawElementsIndirect(int mode, int type, long indirect, int drawcount, int stride) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
        drawCalls += drawcount;
            preDrawFFP();
            prepareClientArrays();
            recordGpuCommand(GpuCommandType.DRAW_ELEMENTS, mode, drawcount);
            EXECUTOR.multiDrawElementsIndirect(mode, type, indirect, drawcount, stride);
        }

    public static void glMultiDrawArraysIndirect(int mode, long indirect, int drawcount, int stride) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
        drawCalls += drawcount;
            preDrawFFP();
            prepareClientArrays();
            recordGpuCommand(GpuCommandType.DRAW_ARRAYS, mode, drawcount);
            EXECUTOR.multiDrawArraysIndirect(mode, indirect, drawcount, stride);
        }

    public static void glMultiDrawElementsBaseVertex(int mode, long pCount, int type, long pIndices, int drawcount, long pBaseVertex) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
        drawCalls += drawcount;
            preDrawFFP();
            prepareClientArrays();
            recordGpuCommand(GpuCommandType.DRAW_ELEMENTS, mode, drawcount);
            EXECUTOR.multiDrawElementsBaseVertex(mode, pCount, type, pIndices, drawcount, pBaseVertex);
        }

    public static void glDrawElementsBaseVertex(int mode, int count, int type, long indices, int basevertex) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
        drawCalls++;
            preDrawFFP();
            prepareClientArrays();
            recordGpuCommand(GpuCommandType.DRAW_ELEMENTS, mode, count);
            EXECUTOR.drawElementsBaseVertex(mode, count, type, indices, basevertex);
        }

    public static void glDrawElementsInstanced(int mode, int count, int type, long indices, int primcount) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
        drawCalls++;
            warnIfInstancedWideLines(mode);
            preDrawFFP();
            prepareClientArrays();
            recordGpuCommand(GpuCommandType.DRAW_ELEMENTS, mode, count);
            EXECUTOR.drawElementsInstanced(mode, count, type, indices, primcount);
        }

    public static void glDrawArraysInstanced(int mode, int first, int count, int primcount) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
        drawCalls++;
            prepareWideLineEmulation(mode);
            warnIfInstancedWideLines(mode);
            preDrawFFP();
            prepareClientArrays(first, count);
            recordGpuCommand(GpuCommandType.DRAW_ARRAYS, mode, count);
            if (mode == GL11.GL_QUADS) {
                QuadConverter.drawQuadsAsTrianglesInstanced(first, count, primcount);
            } else if (mode == GL11.GL_QUAD_STRIP) {
                EXECUTOR.drawArraysInstanced(GL11.GL_TRIANGLE_STRIP, first, count & ~1, primcount);
            } else if (mode == GL11.GL_POLYGON) {
                EXECUTOR.drawArraysInstanced(GL11.GL_TRIANGLE_FAN, first, count, primcount);
            } else {
                EXECUTOR.drawArraysInstanced(mode, first, count, primcount);
            }
        }

    public static void glDrawRangeElements(int mode, int start, int end, int count, int type, long indices) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
            prepareWideLineEmulation(mode);
            if (widensLineDraw(mode, count)) {
                drawLinesAsQuads(ctx(), lineElementsFromBuffer(mode, count, type, indices));
                return;
            }
            preDrawFFP();
            prepareClientArrays();
            recordGpuCommand(GpuCommandType.DRAW_ELEMENTS, mode, count);
            EXECUTOR.drawRangeElements(mode, start, end, count, type, indices);
        }

    public static void glDrawRangeElementsBaseVertex(int mode, int start, int end, int count, int type, long indices, int baseVertex) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
            preDrawFFP();
            prepareClientArrays();
            recordGpuCommand(GpuCommandType.DRAW_ELEMENTS, mode, count);
            EXECUTOR.drawRangeElementsBaseVertex(mode, start, end, count, type, indices, baseVertex);
        }

    public static void glMultiDrawArrays(int mode, IntBuffer firsts, IntBuffer counts) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
            prepareWideLineEmulation(mode);
            if (LineQuads.isLineMode(mode) && ffpWidensLineQuads()) {
                // Each range is its own line primitive; widening them as one draw would join the ranges
                for (int i = firsts.position(); i < firsts.limit(); i++) {
                    final int count = counts.get(counts.position() + i - firsts.position());
                    if (LineQuads.segmentCount(mode, count) == 0) continue;
                    drawLinesAsQuads(ctx(), ImmediateModeRecorder.processDrawArraysFromAttribs(mode, firsts.get(i), count));
                }
                return;
            }
            preDrawFFP();
            prepareClientArrays();
            recordGpuCommand(GpuCommandType.DRAW_ARRAYS, mode, counts.remaining());
            EXECUTOR.multiDrawArrays(mode, firsts, counts);
        }

    public static void glMultiDrawArrays(int mode, int[] firsts, int[] counts) {
        glMultiDrawArrays(mode, firsts, counts, Math.min(firsts.length, counts.length));
        }

    /** Count-explicit form (#1822 next86): only the first {@code drawcount} pairs are live,
     *  so callers may pass a shared scratch pair longer than the live range. */
    public static void glMultiDrawArrays(int mode, int[] firsts, int[] counts, int drawcount) {
        if (DepthEcho.skipsCall()) return;
            preDrawFFP();
            prepareClientArrays();
            recordGpuCommand(GpuCommandType.DRAW_ARRAYS, mode, drawcount);
            EXECUTOR.multiDrawArrays(mode, firsts, counts, drawcount);
        }

    public static void glPrimitiveRestartIndex(int index) {
        rejectExitCapture();
            EXECUTOR.primitiveRestartIndex(index);
        }

    public static boolean glIsList(int list) {
        rejectExitCapture();
        return displayListIdAllocator.isAllocated(list);
    }

    public static CompiledDisplayList getDisplayList(int list) {
            return DisplayListManager.getDisplayList(list);
        }

    public static int getListMode() {
            return DisplayListManager.getListMode();
        }

    public static void glFlush() {
        rejectExitCapture();
            EXECUTOR.flush();
        }

    public static void glFinish() {
        rejectExitCapture();
            EXECUTOR.finish();
        }

    public static void glMultiDrawArraysIndirectCount(int mode, long indirect, long drawcount, int maxdrawcount, int stride) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
            preDrawFFP();
            prepareClientArrays();
            recordGpuCommand(GpuCommandType.DRAW_ARRAYS, mode, maxdrawcount);
            EXECUTOR.multiDrawArraysIndirectCount(mode, indirect, drawcount, maxdrawcount, stride);
        }

    public static void glMultiDrawElementsIndirectCount(int mode, int type, long indirect, long drawcount, int maxdrawcount, int stride) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
            preDrawFFP();
            prepareClientArrays();
            recordGpuCommand(GpuCommandType.DRAW_ELEMENTS, mode, maxdrawcount);
            EXECUTOR.multiDrawElementsIndirectCount(mode, type, indirect, drawcount, maxdrawcount, stride);
        }

    public static void glCallLists(IntBuffer lists) {
            while (lists.hasRemaining()) {
                final int listId = lists.get() + ctx().listBase;
                glCallList(listId);
            }
        }

    public static void glCallLists(ShortBuffer lists) {
            while (lists.hasRemaining()) {
                final int listId = (lists.get() & 0xFFFF) + ctx().listBase;
                glCallList(listId);
            }
        }

    public static void glCallLists(ByteBuffer lists) {
            while (lists.hasRemaining()) {
                final int listId = (lists.get() & 0xFF) + ctx().listBase;
                glCallList(listId);
            }
        }

    /** Upper bound on one glCallLists run: a malformed count must not stall the render thread. */
    private static final int MAX_CALL_LIST_NAMES = 1 << 16;

    /**
     * The pointer form of {@code glCallLists}: decodes every GL name type at the caller's
     * address, including the 2/3/4-byte forms where each byte is one list offset, and calls
     * each name against the current list base. Shared by the capture entry's dispatch and
     * the transformer hint doors (E4-b2 ruling: display lists have this one seat).
     */
    public static void glCallLists(int count, int type, long address) {
        if (count <= 0 || address == 0L) {
            return;
        }
        // The count is caller data; a bogus one loops for as long as it says. Replaying the
        // first 64 Ki names is bounded work and still draws what a legitimate batch of that
        // size would (harvested from 0.3, commit 8f73bdcdf).
        if (count > MAX_CALL_LIST_NAMES) {
            count = MAX_CALL_LIST_NAMES;
        }
        if (type == 0x1407 || type == 0x1408 || type == 0x1409) { // GL_2_BYTES / GL_3_BYTES / GL_4_BYTES
            int group = type - 0x1405;
            for (int index = 0; index < count; index++) {
                for (int byteIndex = 0; byteIndex < group; byteIndex++) {
                    int offset = org.lwjgl.system.MemoryUtil.memGetByte(
                            address + (long) index * group + byteIndex) & 0xFF;
                    glCallList(ctx().listBase + offset);
                }
            }
            return;
        }
        for (int i = 0; i < count; i++) {
            int offset;
            switch (type) {
                case 0x1400: offset = org.lwjgl.system.MemoryUtil.memGetByte(address + i); break; // GL_BYTE
                case 0x1401: offset = org.lwjgl.system.MemoryUtil.memGetByte(address + i) & 0xFF; break; // GL_UNSIGNED_BYTE
                case 0x1402: offset = org.lwjgl.system.MemoryUtil.memGetShort(address + (long) i * 2L); break; // GL_SHORT
                case 0x1403: offset = org.lwjgl.system.MemoryUtil.memGetShort(address + (long) i * 2L) & 0xFFFF; break;
                case 0x1404: // GL_INT
                case 0x1405: offset = org.lwjgl.system.MemoryUtil.memGetInt(address + (long) i * 4L); break; // GL_UNSIGNED_INT
                case 0x1406: offset = (int) org.lwjgl.system.MemoryUtil.memGetFloat(address + (long) i * 4L); break; // GL_FLOAT
                default: return;
            }
            glCallList(ctx().listBase + offset);
        }
    }

    public static void glListBase(int base) {
        rejectExitCapture();
            ctx().listBase = base;
        }

    public static void nglMultiDrawElementsBaseVertex(int mode, long count, int type, long indices, int primcount, long basevertex) {
        rejectExitCapture();
        if (DepthEcho.skipsCall()) return;
            EXECUTOR.multiDrawElementsBaseVertex(mode, count, type, indices, primcount, basevertex);
        }

    public static void glObjectLabel(int identifier, int name, CharSequence label) { EXECUTOR.objectLabel(identifier, name, label); }

    public static String glGetObjectLabel(int identifier, int name, int bufSize) { rejectExitCapture(); return EXECUTOR.getObjectLabel(identifier, name); }

    public static boolean ffpWidensLineQuads() {
        final GLContextState glCtx = ctx();
        return wideLineEmulationEnabled && glCtx.activeProgram == 0 && glCtx.lineState.getWidth() > 1.0f
            && !DisplayListManager.isRecording();
    }

    private static boolean widensLineDraw(int mode, int count) {
        return LineQuads.isLineMode(mode) && LineQuads.segmentCount(mode, count) > 0 && ffpWidensLineQuads();
    }

    /**
     * Widens a line draw by expanding it into quads and streaming them through the FFP program. The draw path
     * leaves the VAO and array buffer bound, so both are restored before control returns to the caller.
     */
    private static void drawLinesAsQuads(GLContextState glCtx, DirectTessellator lines) {
        if (lines == null) return;
        if (readsBufferObject(glCtx.vaos)) {
            warnOnce("line-readback", "Wide GL_LINES drawn from a buffer object; widening them reads the buffer back, which waits for the GPU");
        }
        final int vao = glCtx.boundVAO;
        final int vbo = glCtx.boundVBO;
        TessellatorStreamingDrawer.drawDirect(lines);
        GLSMVertexInput.glBindVertexArray(vao);
        GLSMBuffers.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
    }

    /** Reads an index range out of the bound element buffer so the indexed line draw can be expanded. */
    private static DirectTessellator lineElementsFromBuffer(int mode, int count, int type, long offset) {
        if (ctx().vaos.boundEBO == 0) return null;
        final ByteBuffer indices = MemoryUtilities.memAlloc(count * GLTypes.sizeBytes(type));
        try {
            GLSMBuffers.glGetBufferSubData(GL15.GL_ELEMENT_ARRAY_BUFFER, offset, indices);
            return ImmediateModeRecorder.processDrawElementsFromAttribs(mode, count, type, MemoryUtilities.memAddress0(indices));
        } finally {
            MemoryUtilities.memFree(indices);
        }
    }

    private static void warnIfInstancedWideLines(int mode) {
        if (LineQuads.isLineMode(mode) && ffpWidensLineQuads()) {
            warnOnce("instanced-wide-lines", "Instanced wide GL_LINES are not widened and draw 1 px wide");
        }
    }

    private static boolean readsBufferObject(VAOManager vaos) {
        for (int i = 0; i < VAOManager.MAX_ATTRIBS; i++) {
            final VAOManager.Attrib attrib = vaos.attrib(i);
            if (attrib != null && attrib.enabled && attrib.vboId != 0) return true;
        }
        return false;
    }

    public static boolean isContinuousDraw(int drawMode) {
        return drawMode == GL11.GL_TRIANGLE_STRIP || drawMode == GL11.GL_TRIANGLE_FAN
            || drawMode == GL11.GL_LINE_STRIP || drawMode == GL11.GL_LINE_LOOP
            || drawMode == GL11.GL_QUAD_STRIP || drawMode == GL11.GL_POLYGON;
    }

    public static void preDraw(GLContextState glCtx, int drawMode) {
        prepareWideLineEmulation(drawMode);
        glCtx.ffp.preDraw();
        prepareClientArrays();
    }

    public static void glPushDebugGroup(int source, int id, CharSequence message) { EXECUTOR.pushDebugGroup(source, id, message); }

    public static void glPopDebugGroup() { EXECUTOR.popDebugGroup(); }

    public static void glDebugMessageInsert(int source, int type, int id, int severity, CharSequence buf) { EXECUTOR.debugMessageInsert(source, type, id, severity, buf); }

    public static void glDebugMessageControl(int source, int type, int severity, IntBuffer ids, boolean enabled) { EXECUTOR.debugMessageControl(source, type, severity, ids, enabled); }

    public static int glGetDebugMessageLog(int count, IntBuffer sources, IntBuffer types, IntBuffer ids, IntBuffer severities, IntBuffer lengths, ByteBuffer messageLog) {
        rejectExitCapture();
            return EXECUTOR.getDebugMessageLog(count, sources, types, ids, severities, lengths, messageLog);
        }

    public static void registerDebugMessageListener(GLDebugMessageListener listener, long userParam) {
            EXECUTOR.debugMessageCallback(listener, userParam);
        }

    public static void glAccum(int op, float value) {
            guardUnsupportedFFP("glAccum", "The accumulation buffer is not available in GL 3.3 core profile.");
        }

    // Transform-feedback varying declaration (q-1267, e205 getter remainder):
    // this engine has no transform-feedback capture, so declaring varyings for
    // capture is refused by name like the capture verbs themselves, instead
    // of vanishing into the transformer's counted fallback.
    public static void glTransformFeedbackVaryings(int program, CharSequence[] varyings, int bufferMode) {
        guardUnsupportedFFP("glTransformFeedbackVaryings",
                "Transform feedback capture is not available in this engine.");
    }

    // ARB_imaging family (e229 census): no seat and no raw route existed, so a raw
    // glColorTable/glConvolution*/glHistogram/glMinmax call fell into the counted
    // fallback and the imaging state silently vanished. The imaging pipeline is
    // fixed-function pixel processing with no counterpart in the converter, so the
    // honest form is the same guard glAccum/evaluators use: warn once (or throw when
    // FFP_WARN_ON_UNSUPPORTED is off), never a silent no-op that looks supported.
    // Parameter queries additionally answer 0 (no table/filter exists), so a caller
    // that continues after the warning reads a defined value, not stale buffer bytes.
    private static final String IMAGING_MSG =
            "ARB_imaging (color table / convolution / histogram / minmax) is not available in GL 3.3 core profile.";

    public static void glColorTable(int target, int internalformat, int width, int format, int type, java.nio.ByteBuffer data) {
        guardUnsupportedFFP("glColorTable", IMAGING_MSG);
    }

    public static void glColorSubTable(int target, int start, int count, int format, int type, java.nio.ByteBuffer data) {
        guardUnsupportedFFP("glColorSubTable", IMAGING_MSG);
    }

    public static void glCopyColorTable(int target, int internalformat, int x, int y, int width) {
        guardUnsupportedFFP("glCopyColorTable", IMAGING_MSG);
    }

    public static void glCopyColorSubTable(int target, int start, int x, int y, int width) {
        guardUnsupportedFFP("glCopyColorSubTable", IMAGING_MSG);
    }

    public static void glGetColorTable(int target, int format, int type, java.nio.ByteBuffer data) {
        guardUnsupportedFFP("glGetColorTable", IMAGING_MSG);
    }

    public static void glGetColorTableParameteriv(int target, int pname, java.nio.IntBuffer params) {
        guardUnsupportedFFP("glGetColorTableParameteriv", IMAGING_MSG);
        if (params != null && params.hasRemaining()) params.put(params.position(), 0);
    }

    public static void glGetColorTableParameterfv(int target, int pname, java.nio.FloatBuffer params) {
        guardUnsupportedFFP("glGetColorTableParameterfv", IMAGING_MSG);
        if (params != null && params.hasRemaining()) params.put(params.position(), 0.0f);
    }

    public static void glConvolutionFilter1D(int target, int internalformat, int width, int format, int type, java.nio.ByteBuffer image) {
        guardUnsupportedFFP("glConvolutionFilter1D", IMAGING_MSG);
    }

    public static void glConvolutionFilter2D(int target, int internalformat, int width, int height, int format, int type, java.nio.ByteBuffer image) {
        guardUnsupportedFFP("glConvolutionFilter2D", IMAGING_MSG);
    }

    public static void glConvolutionParameterf(int target, int pname, float param) {
        guardUnsupportedFFP("glConvolutionParameterf", IMAGING_MSG);
    }

    public static void glConvolutionParameteri(int target, int pname, int param) {
        guardUnsupportedFFP("glConvolutionParameteri", IMAGING_MSG);
    }

    public static void glConvolutionParameterfv(int target, int pname, java.nio.FloatBuffer params) {
        guardUnsupportedFFP("glConvolutionParameterfv", IMAGING_MSG);
    }

    public static void glConvolutionParameteriv(int target, int pname, java.nio.IntBuffer params) {
        guardUnsupportedFFP("glConvolutionParameteriv", IMAGING_MSG);
    }

    public static void glCopyConvolutionFilter1D(int target, int internalformat, int x, int y, int width) {
        guardUnsupportedFFP("glCopyConvolutionFilter1D", IMAGING_MSG);
    }

    public static void glCopyConvolutionFilter2D(int target, int internalformat, int x, int y, int width, int height) {
        guardUnsupportedFFP("glCopyConvolutionFilter2D", IMAGING_MSG);
    }

    public static void glGetConvolutionFilter(int target, int format, int type, java.nio.ByteBuffer image) {
        guardUnsupportedFFP("glGetConvolutionFilter", IMAGING_MSG);
    }

    public static void glGetConvolutionParameterfv(int target, int pname, java.nio.FloatBuffer params) {
        guardUnsupportedFFP("glGetConvolutionParameterfv", IMAGING_MSG);
        if (params != null && params.hasRemaining()) params.put(params.position(), 0.0f);
    }

    public static void glGetConvolutionParameteriv(int target, int pname, java.nio.IntBuffer params) {
        guardUnsupportedFFP("glGetConvolutionParameteriv", IMAGING_MSG);
        if (params != null && params.hasRemaining()) params.put(params.position(), 0);
    }

    public static void glSeparableFilter2D(int target, int internalformat, int width, int height, int format, int type, java.nio.ByteBuffer row, java.nio.ByteBuffer column) {
        guardUnsupportedFFP("glSeparableFilter2D", IMAGING_MSG);
    }

    public static void glGetSeparableFilter(int target, int format, int type, java.nio.ByteBuffer row, java.nio.ByteBuffer column, java.nio.ByteBuffer span) {
        guardUnsupportedFFP("glGetSeparableFilter", IMAGING_MSG);
    }

    public static void glHistogram(int target, int width, int internalformat, boolean sink) {
        guardUnsupportedFFP("glHistogram", IMAGING_MSG);
    }

    public static void glResetHistogram(int target) {
        guardUnsupportedFFP("glResetHistogram", IMAGING_MSG);
    }

    public static void glGetHistogram(int target, boolean reset, int format, int type, java.nio.ByteBuffer values) {
        guardUnsupportedFFP("glGetHistogram", IMAGING_MSG);
    }

    public static void glGetHistogramParameterfv(int target, int pname, java.nio.FloatBuffer params) {
        guardUnsupportedFFP("glGetHistogramParameterfv", IMAGING_MSG);
        if (params != null && params.hasRemaining()) params.put(params.position(), 0.0f);
    }

    public static void glGetHistogramParameteriv(int target, int pname, java.nio.IntBuffer params) {
        guardUnsupportedFFP("glGetHistogramParameteriv", IMAGING_MSG);
        if (params != null && params.hasRemaining()) params.put(params.position(), 0);
    }

    public static void glMinmax(int target, int internalformat, boolean sink) {
        guardUnsupportedFFP("glMinmax", IMAGING_MSG);
    }

    public static void glResetMinmax(int target) {
        guardUnsupportedFFP("glResetMinmax", IMAGING_MSG);
    }

    public static void glGetMinmax(int target, boolean reset, int format, int type, java.nio.ByteBuffer values) {
        guardUnsupportedFFP("glGetMinmax", IMAGING_MSG);
    }

    public static void glGetMinmaxParameterfv(int target, int pname, java.nio.FloatBuffer params) {
        guardUnsupportedFFP("glGetMinmaxParameterfv", IMAGING_MSG);
        if (params != null && params.hasRemaining()) params.put(params.position(), 0.0f);
    }

    public static void glGetMinmaxParameteriv(int target, int pname, java.nio.IntBuffer params) {
        guardUnsupportedFFP("glGetMinmaxParameteriv", IMAGING_MSG);
        if (params != null && params.hasRemaining()) params.put(params.position(), 0);
    }

    // Transform feedback and separable-program pipelines (e205 census): the
    // gen/create/delete/is names already had generic routes, but every verb
    // that uses the objects fell into the transformer's counted fallback and
    // vanished silently. This engine has no transform-feedback capture and no
    // separable-program execution, so the honest seat is the guard refusal
    // glRasterPos/glAccum already give (warn once, throw in strict mode):
    // a mod capturing vertices or drawing through a pipeline is told by name
    // instead of rendering a silently wrong picture. The bind calls only
    // record the bound name in a ledger, so a later verb (and a census) can
    // see which object was in play; they do not claim capture happened.
    private static int boundTransformFeedback;
    private static int boundProgramPipeline;

    public static void glBindTransformFeedback(int target, int id) {
        boundTransformFeedback = id;
    }

    public static int boundTransformFeedback() {
        return boundTransformFeedback;
    }

    public static void glBeginTransformFeedback(int primitiveMode) {
        guardUnsupportedFFP("glBeginTransformFeedback",
                "Transform feedback capture is not available in this engine.");
    }

    public static void glEndTransformFeedback() {
        guardUnsupportedFFP("glEndTransformFeedback",
                "Transform feedback capture is not available in this engine.");
    }

    public static void glPauseTransformFeedback() {
        guardUnsupportedFFP("glPauseTransformFeedback",
                "Transform feedback capture is not available in this engine.");
    }

    public static void glResumeTransformFeedback() {
        guardUnsupportedFFP("glResumeTransformFeedback",
                "Transform feedback capture is not available in this engine.");
    }

    public static void glDrawTransformFeedback(int mode, int id) {
        guardUnsupportedFFP("glDrawTransformFeedback",
                "Transform feedback capture is not available in this engine.");
    }

    public static void glDrawTransformFeedbackStream(int mode, int id, int stream) {
        guardUnsupportedFFP("glDrawTransformFeedbackStream",
                "Transform feedback capture is not available in this engine.");
    }

    public static void glDrawTransformFeedbackInstanced(int mode, int id, int instanceCount) {
        guardUnsupportedFFP("glDrawTransformFeedbackInstanced",
                "Transform feedback capture is not available in this engine.");
    }

    public static void glDrawTransformFeedbackStreamInstanced(int mode, int id, int stream,
            int instanceCount) {
        guardUnsupportedFFP("glDrawTransformFeedbackStreamInstanced",
                "Transform feedback capture is not available in this engine.");
    }

    public static void glBindProgramPipeline(int pipeline) {
        boundProgramPipeline = pipeline;
    }

    public static int boundProgramPipeline() {
        return boundProgramPipeline;
    }

    public static void glUseProgramStages(int pipeline, int stages, int program) {
        guardUnsupportedFFP("glUseProgramStages",
                "Separable program pipelines are not available in this engine.");
    }

    public static void glActiveShaderProgram(int pipeline, int program) {
        guardUnsupportedFFP("glActiveShaderProgram",
                "Separable program pipelines are not available in this engine.");
    }

    public static void glValidateProgramPipeline(int pipeline) {
        guardUnsupportedFFP("glValidateProgramPipeline",
                "Separable program pipelines are not available in this engine.");
    }

    // Evaluator family (e194 census): no seat and no raw route existed, so a raw
    // GL11 glMap*/glEval* call fell into the counted fallback and the geometry it
    // would have generated vanished silently. Evaluators are fixed-function
    // Bernstein generation with no counterpart in the converter, so the honest
    // form is the same guard glAccum/glRasterPos use: warn once (or throw when
    // FFP_WARN_ON_UNSUPPORTED is off), never a silent no-op that looks supported.
    private static final String EVALUATOR_MSG =
            "GL evaluators (glMap/glEval) are not available in GL 3.3 core profile.";

    public static void glMap1d(int target, double u1, double u2, int stride, int order,
            java.nio.DoubleBuffer points) { guardUnsupportedFFP("glMap1d", EVALUATOR_MSG); }

    public static void glMap1f(int target, float u1, float u2, int stride, int order,
            java.nio.FloatBuffer points) { guardUnsupportedFFP("glMap1f", EVALUATOR_MSG); }

    public static void glMap2d(int target, double u1, double u2, int ustride, int uorder,
            double v1, double v2, int vstride, int vorder, java.nio.DoubleBuffer points) {
        guardUnsupportedFFP("glMap2d", EVALUATOR_MSG);
    }

    public static void glMap2f(int target, float u1, float u2, int ustride, int uorder,
            float v1, float v2, int vstride, int vorder, java.nio.FloatBuffer points) {
        guardUnsupportedFFP("glMap2f", EVALUATOR_MSG);
    }

    public static void glMapGrid1d(int un, double u1, double u2) {
        guardUnsupportedFFP("glMapGrid1d", EVALUATOR_MSG);
    }

    public static void glMapGrid1f(int un, float u1, float u2) {
        guardUnsupportedFFP("glMapGrid1f", EVALUATOR_MSG);
    }

    public static void glMapGrid2d(int un, double u1, double u2, int vn, double v1, double v2) {
        guardUnsupportedFFP("glMapGrid2d", EVALUATOR_MSG);
    }

    public static void glMapGrid2f(int un, float u1, float u2, int vn, float v1, float v2) {
        guardUnsupportedFFP("glMapGrid2f", EVALUATOR_MSG);
    }

    public static void glEvalCoord1d(double u) { guardUnsupportedFFP("glEvalCoord1d", EVALUATOR_MSG); }

    public static void glEvalCoord1f(float u) { guardUnsupportedFFP("glEvalCoord1f", EVALUATOR_MSG); }

    public static void glEvalCoord2d(double u, double v) {
        guardUnsupportedFFP("glEvalCoord2d", EVALUATOR_MSG);
    }

    public static void glEvalCoord2f(float u, float v) {
        guardUnsupportedFFP("glEvalCoord2f", EVALUATOR_MSG);
    }

    public static void glEvalMesh1(int mode, int i1, int i2) {
        guardUnsupportedFFP("glEvalMesh1", EVALUATOR_MSG);
    }

    public static void glEvalMesh2(int mode, int i1, int i2, int j1, int j2) {
        guardUnsupportedFFP("glEvalMesh2", EVALUATOR_MSG);
    }

    public static void glEvalPoint1(int i) { guardUnsupportedFFP("glEvalPoint1", EVALUATOR_MSG); }

    public static void glEvalPoint2(int i, int j) { guardUnsupportedFFP("glEvalPoint2", EVALUATOR_MSG); }

    // Texture residency (e194 census): prioritisation is an advisory hint about
    // paging that the Vulkan side does not perform, so ignoring it is
    // spec-correct; every texture is resident by construction, so the query
    // answers true and fills the residence bytes with GL_TRUE.
    public static void glPrioritizeTextures(java.nio.IntBuffer textures,
            java.nio.FloatBuffer priorities) {
        }

    public static boolean glAreTexturesResident(java.nio.IntBuffer textures,
            java.nio.ByteBuffer residences) {
        if (residences != null) {
            for (int i = residences.position(); i < residences.limit(); i++) {
                residences.put(i, (byte) 1);
            }
        }
        return true;
    }

    // The pixel/accumulation remainder (e173): these had no seat at all, so a raw
    // GL11 call fell into the transformer's counted fallback and vanished silently,
    // unlike glAccum/glPixelTransfer above which at least guard. Same guard form:
    // none of these exist in GL 3.3 core, and a mod relying on them must hear so
    // once instead of drawing into the void.
    public static void glClearAccum(float red, float green, float blue, float alpha) {
            guardUnsupportedFFP("glClearAccum", "The accumulation buffer is not available in GL 3.3 core profile.");
        }

    public static void glPixelZoom(float xfactor, float yfactor) {
            guardUnsupportedFFP("glPixelZoom", PIXELTRANSFER_MSG);
        }

    public static void glPixelMapfv(int map, int mapsize, long values) {
            guardUnsupportedFFP("glPixelMap", PIXELTRANSFER_MSG);
        }

    public static void glPixelMapuiv(int map, int mapsize, long values) {
            guardUnsupportedFFP("glPixelMap", PIXELTRANSFER_MSG);
        }

    public static void glPixelMapusv(int map, int mapsize, long values) {
            guardUnsupportedFFP("glPixelMap", PIXELTRANSFER_MSG);
        }

    public static void glCopyPixels(int x, int y, int width, int height, int type) {
            guardUnsupportedFFP("glCopyPixels", "glCopyPixels is not available in GL 3.3 core profile.");
        }

    public static void glDrawPixels(int width, int height, int format, int type, long pixels) {
            guardUnsupportedFFP("glDrawPixels", "glDrawPixels is not available in GL 3.3 core profile.");
        }

    public static void glBitmap(int width, int height, float xorig, float yorig,
            float xmove, float ymove, long bitmap) {
            guardUnsupportedFFP("glBitmap", "glBitmap is not available in GL 3.3 core profile.");
        }

    public static void glLockArraysEXT(int first, int count) {
            guardUnsupportedFFP("glLockArraysEXT", "EXT_compiled_vertex_array is not available in GL 3.3 core profile.");
        }

    public static void glUnlockArraysEXT() {
            guardUnsupportedFFP("glUnlockArraysEXT", "EXT_compiled_vertex_array is not available in GL 3.3 core profile.");
        }

    public static void glFeedbackBuffer(int type, FloatBuffer buffer) {
        rejectExitCapture();
            FeedbackManager.glFeedbackBuffer(type, buffer);
        }

    public static void glPassThrough(float token) {
        rejectExitCapture();
            FeedbackManager.glPassThrough(token);
        }

    public static void glSelectBuffer(IntBuffer buffer) {
        rejectExitCapture();
            if (!selectWarned) {
                LOGGER.warn("glSelectBuffer: selection mode not emulated");
                selectWarned = true;
            }
        }

    // The name stack is a deliberate stub, accepted as such (ruling 2026-12-02,
    // F7-F12-CONNECT): the stack only has meaning in GL_SELECT render mode, selection
    // is not emulated anywhere in the converter (see glSelectBuffer above), and there
    // is no Facet-side counterpart a name could be recorded into. The four stay no-ops
    // on purpose - do not "connect" them to invented state. Pinned by
    // NameStackDeliberateStubContractTest.

    public static void glInitNames() { /* no-op: ignored outside GL_SELECT */ }

    public static void glPushName(int name) { /* no-op */ }

    public static void glPopName() { /* no-op */ }

    public static void glLoadName(int name) { /* no-op */ }

    public static void glBitmap(int width, int height, float xorig, float yorig,
            float xmove, float ymove, java.nio.ByteBuffer bitmap) {
            guardUnsupportedFFP("glBitmap", "glBitmap is not available in GL 3.3 core profile.");
        }

    public static void glDrawPixels(int width, int height, int format, int type,
            java.nio.Buffer pixels) {
            guardUnsupportedFFP("glDrawPixels",
                    "glDrawPixels is not available in GL 3.3 core profile.");
        }
    public static void glInvalidateBufferData(int buffer) {
        }

    public static void glInvalidateBufferSubData(int buffer, long offset, long length) {
        }

    public static void glInvalidateTexImage(int texture, int level) {
        }

    public static void glInvalidateFramebuffer(int target, int numAttachments, long attachments) {
        }

    public static void glInvalidateTexSubImage(int texture, int level, int xoffset, int yoffset,
            int zoffset, int width, int height, int depth) {
        }

    public static void glInvalidateSubFramebuffer(int target, int numAttachments, long attachments,
            int x, int y, int width, int height) {
        }

}
