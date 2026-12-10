package org.soutalab.facet.glcompat;
/*
 * Converted natively into facet from Actinium's GLSM (Angelica lineage).
 * Original: com.gtnewhorizons.angelica.glsm, Actinium-Dev/Actinium @ ce77eed9.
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

    public static void glBegin(int mode) {
        rejectExitCapture();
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
            // possible fall back to Actinium's immediate-mode VBO tessellation.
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
        return displayListIdAllocator.allocRange(range);
    }

    public static void glDeleteLists(int list, int range) {
        rejectExitCapture();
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
        if (DepthEcho.skipsCall()) return;
            preDrawFFP();
            prepareClientArrays();
            recordGpuCommand(GpuCommandType.DRAW_ARRAYS, mode, counts.length);
            EXECUTOR.multiDrawArrays(mode, firsts, counts);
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
}
