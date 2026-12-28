package org.soutalab.facet.glcompat;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.core.state.LightStateRegister;
import org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities;
import org.soutalab.facet.glcompat.gtnh.client.renderer.DirectTessellator;
import org.soutalab.facet.glcompat.gtnh.client.renderer.TessellatorManager;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vbo.VBOManager;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vbo.VertexBuffer;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.DefaultVertexFormat;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFlags;
import org.soutalab.facet.glcompat.recording.AccumulatedDraw;
import org.soutalab.facet.glcompat.recording.ImmediateModeRecorder;
import org.soutalab.facet.glcompat.recording.CommandBuffer;
import org.soutalab.facet.glcompat.recording.CommandRecorder;
import org.soutalab.facet.glcompat.recording.CompiledDisplayList;
import org.soutalab.facet.glcompat.recording.DisplayListVBO;
import org.soutalab.facet.glcompat.recording.DisplayListVBOBuilder;
import org.soutalab.facet.glcompat.recording.GLCommand;
import org.soutalab.facet.glcompat.recording.commands.DisplayListCommand;
import org.soutalab.facet.glcompat.recording.commands.IndexedDrawBatch;
import org.soutalab.facet.glcompat.recording.commands.IndexedDrawBatchBuilder;
import org.soutalab.facet.glcompat.recording.commands.IndexedDrawCapture;
import org.soutalab.facet.glcompat.hooks.GLSMConfig;
import org.soutalab.facet.vulkan.GlsmImmediateState;
import org.soutalab.facet.vulkan.PeriodicLog;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;

import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memAddress;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memGetInt;
import static org.soutalab.facet.glcompat.GLStateManager.displayListIdAllocator;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;

/**
 * VBO-based display list emulation with command recording, transform collapsing, and format-based batching.
 *
 * <p><b>Transform Collapsing:</b> Consecutive transforms collapse into single MultMatrix commands,
 * emitted at barriers (draws, CallList, exit). Vertices stay canonical in VBOs. Handles nested
 * display lists correctly and maintains Push/Pop semantics.
 *
 * <p><b>Format-Based Batching:</b> Draws with same vertex format share a VBO via {@link DisplayListVBO}.
 * Consecutive same-transform draws merge.
 * Delta transforms handled via {@link TransformOptimizer}.
 */
public final class DisplayListManager {
    private DisplayListManager() { throw new UnsupportedOperationException(); }

    /**
     * The two {@code angelica.*} display-list debug switches over their raw
     * property values, resolved through the tree's switch grammar
     * ({@link DebugProps}) so {@code =1} and a padded {@code " true "} arm
     * them as asked instead of raw {@code Boolean.getBoolean} silently
     * reading them as off. Unset/unrecognised values stay off.
     */
    static boolean debugSwitch(String raw) {
        return DebugProps.parse(raw, false);
    }
    // -Dangelica.debugDisplayLists: disable transform collapsing and draw merging
    private static final boolean DEBUG_DISPLAY_LISTS = debugSwitch(System.getProperty("angelica.debugDisplayLists"));

    // -Dangelica.logDisplayListCompilation: log compiled display list commands
    private static final boolean LOG_DISPLAY_LIST_COMPILATION;

    static {
        LOG_DISPLAY_LIST_COMPILATION = debugSwitch(System.getProperty("angelica.logDisplayListCompilation"));
        if (LOG_DISPLAY_LIST_COMPILATION) {
            GLStateManager.LOGGER.warn("Display list compilation logging ENABLED (-Dangelica.logDisplayListCompilation=true)");
        }
    }

     private static int currentRenderingList = -1;

    private static final Matrix4f IDENTITY = new Matrix4f();

    public static boolean isIdentity(Matrix4f m) {
        return (m.properties() & Matrix4f.PROPERTY_IDENTITY) != 0 || m.equals(IDENTITY, 1e-6f);
    }

    /** Transform operation types for relative transform tracking. */
    public enum TransformOp { TRANSLATE, SCALE, ROTATE }

    /** Recording mode for display list compilation. */
    public enum RecordMode {
        NONE,               // Not recording
        COMPILE,            // GL_COMPILE: record only, don't execute
        COMPILE_AND_EXECUTE // GL_COMPILE_AND_EXECUTE: record and execute
    }

    // Display list compilation state (current/active context)
    private static int glListMode = 0;
    private static int glListId = -1;
    private static int recordedStatePushes;
    private static long compilationId;
    private static long nextCompilationId;
    private static final Deque<LiveStateScope> liveStateScopes = new ArrayDeque<>();
    private static final DisplayListCommand POP_STATE = GLStateManager::popState;
    private static CommandRecorder currentRecorder = null;  // Null when not recording
    private static volatile Thread recordingThread = null;  // For thread-safety
    private static List<AccumulatedDraw> accumulatedDraws = null;
    private static Matrix4fStack relativeTransform = null;  // Supports push/pop
    /**
     * -- GETTER --
     * Get the current state generation (for draw merging).
     */
    private static int stateGeneration = 0;  // Increments at draw barriers (state commands); used for draw merging
    private static StackTraceElement[] compilationStackTrace = null;  // For logging: captured at glNewList()

    // FACET_DLREC_EMPTY baselines: ImmediateModeRecorder dlrec counter values at the current
    // list's glNewList, so glEndList can attribute conversions to the list that was compiling.
    private static int dlrecBaselineCalls;
    private static int dlrecBaselineNoPosition;
    private static int dlrecBaselineEmpty;
    private static int dlrecBaselineAddress;
    private static int dlrecEmptyPrints;
    private static final int DLREC_EMPTY_PRINT_LIMIT = 16;
    private static int dlrecFormatPrints;
    private static final int DLREC_FORMAT_PRINT_LIMIT = 256;
    private static int dlrecDrawCmdsPrints;
    private static final int DLREC_DRAWCMDS_PRINT_LIMIT = 256;

    // FACET_DLREC_BRIGHT: last packedLastBrightness() value printed per list id at playback,
    // so the line repeats only when the value a list is about to replay under changes.
    // The generic colour in effect at the same replay point rides on the same line
    // (q-facet-v040-1348): a recorded draw without COLOR_BIT is filled from the residual
    // ctx().color exactly as a draw without BRIGHTNESS_BIT is filled from lastBrightness,
    // so the pair (brightness, colour) is the full generic supply a list replays under.
    // A change in either value reprints the line.
    private static final Int2IntMap dlrecBrightLastPrinted = new Int2IntOpenHashMap();
    private static final Int2IntMap dlrecColorLastPrinted = new Int2IntOpenHashMap();
    private static int dlrecBrightPrints;
    private static final int DLREC_BRIGHT_PRINT_LIMIT = 4096;

    // Debug logging: track sources of MULT_MATRIX commands and draw origins; only populated when LOG_DISPLAY_LIST_COMPILATION is true
    private static List<String> pendingTransformOps = null;  // Ops accumulated since last flush
    private static List<List<String>> multMatrixSources = null;  // Source ops for each MULT_MATRIX in raw buffer
    private static List<String> drawRangeSources = null;  // Source type for each DRAW_RANGE in final buffer

    // Nested compilation support - stack of parent contexts
    private static final Deque<CompilationContext> compilationStack = new ArrayDeque<>();

    // Guard the cache with the allocator monitor so each publication or deletion updates both together.
    private static final Int2ObjectMap<CompiledDisplayList> displayListCache = new Int2ObjectOpenHashMap<>();

    /**
     * Compilation context for a single display list being compiled.
     * Used to support nested glNewList() calls (spec-violating but needed for mod compatibility).
     */
    private record CompilationContext(
        int listId,
        int listMode,
        CommandRecorder recorder,
        List<AccumulatedDraw> draws,
        Matrix4fStack transform,
        StackTraceElement[] stackTrace,
        int recordedStatePushes,
        long compilationId,

        // Recorder-loss census baselines (ImmediateModeRecorder dlrec counters at glNewList)
        int dlrecCalls,
        int dlrecNoPosition,
        int dlrecEmpty,
        int dlrecAddress,

        // Debug logging fields (only used when LOG_DISPLAY_LIST_COMPILATION)
        List<String> pendingOps,
        List<List<String>> matrixSources,
        List<String> drawSources
    ) {}

    private record LiveStateScope(long compilationId, int depth) {}

    public static RecordMode getRecordMode() {
        if (currentRecorder == null || Thread.currentThread() != recordingThread) {
            return RecordMode.NONE;
        }
        return glListMode == GL11.GL_COMPILE_AND_EXECUTE ? RecordMode.COMPILE_AND_EXECUTE : RecordMode.COMPILE;
    }

    /** True only for the thread that started recording. */
    public static boolean isRecording() {
        return currentRecorder != null && Thread.currentThread() == recordingThread;
    }

    public static boolean isCompileAndExecute() {
        return glListMode == GL11.GL_COMPILE_AND_EXECUTE;
    }

    public static CommandRecorder pauseRecording() {
        final CommandRecorder r = currentRecorder;
        currentRecorder = null;
        return r;
    }

    public static void resumeRecording(CommandRecorder r) {
        currentRecorder = r;
    }

    /**
     * Emit accumulated transform as MultMatrix if non-identity, then reset.
     */
    public static void flushMatrix() {
        if (relativeTransform == null || isIdentity(relativeTransform)) {
            // Clear pending ops even if we don't emit - they were no-ops (identity)
            if (pendingTransformOps != null) {
                pendingTransformOps.clear();
            }
            return;
        }


        // Save pending transform ops for logging (before we clear them)
        if (multMatrixSources != null && pendingTransformOps != null) {
            if (pendingTransformOps.isEmpty()) {
                GLStateManager.LOGGER.warn("flushMatrix: non-identity transform with no tracked ops");
                multMatrixSources.add(Collections.singletonList("(unknown source)"));
            } else {
                multMatrixSources.add(new ArrayList<>(pendingTransformOps));
            }
            pendingTransformOps.clear();
        }

        if (currentRecorder != null) {
            currentRecorder.recordMultMatrix(relativeTransform);
            stateGeneration++;
        }

        // Reset to identity - we're now synchronized with GL
        relativeTransform.identity();

    }

    public static void matrixBarrier() {
        flushMatrix();
    }

    public static int getRecordingListId() {
        // GL_LIST_INDEX is 0 when no list is being compiled (the capture
        // and hint query routes already answer 0); the internal -1 idle
        // sentinel must not leak through the GLSM query.
        return glListMode == 0 ? 0 : glListId;
    }

    public static int getListMode() {
        return glListMode;
    }

    public static int getCommandCount() {
        return currentRecorder != null ? currentRecorder.getCommandCount() : 0;
    }

    public static void trackDrawRangeSource(String source) {
        if (drawRangeSources != null) {
            drawRangeSources.add(source);
        }
    }

    // Draw barriers: state commands that prevent draw merging
    static void drawBarrier() {
        stateGeneration++;
    }

    public static void recordEnable(int cap) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordEnable(cap);
    }

    public static void recordDisable(int cap) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordDisable(cap);
    }

    public static void recordEnablei(int cap, int index) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordEnablei(cap, index);
    }

    public static void recordDisablei(int cap, int index) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordDisablei(cap, index);
    }

    // Clear commands sit between draws in list order: they clear the buffer (or set the value a
    // later clear uses), so a merged draw range must not move across them and replay either before
    // or after the clear in the wrong order.

    public static void recordClear(int mask) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordClear(mask);
    }

    public static void recordClearColor(float r, float g, float b, float a) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordClearColor(r, g, b, a);
    }

    public static void recordClearDepth(double depth) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordClearDepth(depth);
    }

    public static void recordClearStencil(int s) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordClearStencil(s);
    }

    public static void recordBlendColor(float r, float g, float b, float a) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordBlendColor(r, g, b, a);
    }

    public static void recordColor(float r, float g, float b, float a) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordColor(r, g, b, a);
        if (ImmediateModeRecorder.isDrawing()) {
            ImmediateModeRecorder.setColor(r, g, b, a);
        }
    }

    public static void recordSecondaryColor(float r, float g, float b) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordSecondaryColor(r, g, b);
    }

    public static void recordColorMask(boolean r, boolean g, boolean b, boolean a) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordColorMask(r, g, b, a);
    }

    public static void recordColorMaski(int index, boolean r, boolean g, boolean b, boolean a) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordColorMaski(index, r, g, b, a);
    }

    public static void recordDepthMask(boolean flag) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordDepthMask(flag);
    }

    public static void recordFrontFace(int mode) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordFrontFace(mode);
    }

    public static void recordDepthFunc(int func) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordDepthFunc(func);
    }

    public static void recordBlendFunc(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordBlendFunc(srcRgb, dstRgb, srcAlpha, dstAlpha);
    }

    public static void recordBlendFuncSeparatei(int buf, int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordBlendFuncSeparatei(buf, srcRgb, dstRgb, srcAlpha, dstAlpha);
    }

    public static void recordBlendEquation(int modeRgb, int modeAlpha) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordBlendEquation(modeRgb, modeAlpha);
    }

    public static void recordPixelStorei(int pname, int param) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordPixelStorei(pname, param);
    }

    public static void recordBindMultiTextureEXT(int texunit, int target, int texture) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordBindMultiTextureEXT(texunit, target, texture);
    }

    public static void recordBlendEquationSeparatei(int buf, int modeRgb, int modeAlpha) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordBlendEquationSeparatei(buf, modeRgb, modeAlpha);
    }

    public static void recordAlphaFunc(int func, float ref) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordAlphaFunc(func, ref);
    }

    public static void recordCullFace(int mode) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordCullFace(mode);
    }

    public static void recordShadeModel(int mode) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordShadeModel(mode);
    }

    public static void recordBindTexture(int target, int texture) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordBindTexture(target, texture);
    }

    public static void recordTexParameteri(int target, int pname, int param) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordTexParameteri(target, pname, param);
    }

    public static void recordTexParameterf(int target, int pname, float param) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordTexParameterf(target, pname, param);
    }

    public static void recordMatrixMode(int mode) {
        if (currentRecorder == null) return;
        matrixBarrier();
        currentRecorder.recordMatrixMode(mode);
    }

    public static void recordPushMatrix() {
        if (currentRecorder == null) return;
        // The pending delta must be flushed before the push is recorded.
        flushMatrix();
        currentRecorder.recordPushMatrix();
    }

    public static void recordPopMatrix() {
        if (currentRecorder == null) return;
        // The pending delta must be flushed before the pop is recorded.
        flushMatrix();
        currentRecorder.recordPopMatrix();
    }

    /**
     * Records a refused glOrtho as the raw ORTHO command (valid calls bake
     * into the relative transform instead), so replay re-enters the GLSM
     * guard and records GL_INVALID_VALUE there. The pending delta flushes
     * first, keeping list order.
     */
    public static void recordOrtho(double left, double right, double bottom, double top,
                                   double zNear, double zFar) {
        if (currentRecorder == null) return;
        flushMatrix();
        currentRecorder.recordOrtho(left, right, bottom, top, zNear, zFar);
    }

    /**
     * Records a refused glTranslate as the raw TRANSLATE command (valid
     * calls bake into the relative transform instead), so replay
     * re-enters the GLSM guard and refuses again. The pending delta
     * flushes first, keeping list order.
     */
    public static void recordTranslate(double x, double y, double z) {
        if (currentRecorder == null) return;
        flushMatrix();
        currentRecorder.recordTranslate(x, y, z);
    }

    /** The glScale twin of {@link #recordTranslate}. */
    public static void recordScale(double x, double y, double z) {
        if (currentRecorder == null) return;
        flushMatrix();
        currentRecorder.recordScale(x, y, z);
    }

    /** The glFrustum twin of {@link #recordOrtho}. */
    public static void recordFrustum(double left, double right, double bottom, double top,
                                     double zNear, double zFar) {
        if (currentRecorder == null) return;
        flushMatrix();
        currentRecorder.recordFrustum(left, right, bottom, top, zNear, zFar);
    }

    public static void recordViewport(int x, int y, int width, int height) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordViewport(x, y, width, height);
    }

    public static void recordScissor(int x, int y, int width, int height) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordScissor(x, y, width, height);
    }

    public static void recordPointSize(float size) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordPointSize(size);
    }

    public static void recordLineWidth(float width) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordLineWidth(width);
    }

    public static void recordLineStipple(int factor, int pattern) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordLineStipple(factor, pattern);
    }

    public static void recordPolygonOffset(float factor, float units) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordPolygonOffset(factor, units);
    }

    public static void recordPolygonOffsetClamp(float factor, float units, float clamp) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordPolygonOffsetClamp(factor, units, clamp);
    }

    public static void recordSampleCoverage(float value, boolean invert) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordSampleCoverage(value, invert);
    }

    public static void recordPatchParameteri(int pname, int value) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordPatchParameteri(pname, value);
    }

    public static void recordPatchParameterfv(int pname, java.nio.FloatBuffer params) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordPatchParameterfv(pname, params);
    }

    public static void recordMinSampleShading(float value) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordMinSampleShading(value);
    }

    public static void recordPrimitiveBoundingBox(float minX, float minY, float minZ, float minW,
                                                  float maxX, float maxY, float maxZ, float maxW) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordPrimitiveBoundingBox(minX, minY, minZ, minW, maxX, maxY, maxZ, maxW);
    }

    public static void recordProvokingVertex(int mode) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordProvokingVertex(mode);
    }

    public static void recordClampColor(int target, int mode) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordClampColor(target, mode);
    }

    public static void recordCopyTexImage2D(int target, int level, int internalFormat, int x, int y, int width, int height, int border) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordCopyTexImage2D(target, level, internalFormat, x, y, width, height, border);
    }

    public static void recordCopyTexSubImage2D(int target, int level, int xoffset, int yoffset, int x, int y, int width, int height) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordCopyTexSubImage2D(target, level, xoffset, yoffset, x, y, width, height);
    }

    public static void recordCopyTexImage1D(int target, int level, int internalFormat, int x, int y, int width, int border) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordCopyTexImage1D(target, level, internalFormat, x, y, width, border);
    }

    public static void recordCopyTexSubImage1D(int target, int level, int xoffset, int x, int y, int width) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordCopyTexSubImage1D(target, level, xoffset, x, y, width);
    }

    public static void recordCopyTexSubImage3D(int target, int level, int xoffset, int yoffset, int zoffset, int x, int y, int width, int height) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordCopyTexSubImage3D(target, level, xoffset, yoffset, zoffset, x, y, width, height);
    }

    public static void recordTexImage2DOffset(int target, int level, int internalformat, int width, int height, int border, int format, int type, long offset) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordTexImage2DOffset(target, level, internalformat, width, height, border, format, type, offset);
    }

    public static void recordTexSubImage2DOffset(int target, int level, int xoffset, int yoffset, int width, int height, int format, int type, long offset) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordTexSubImage2DOffset(target, level, xoffset, yoffset, width, height, format, type, offset);
    }

    public static void recordPolygonMode(int face, int mode) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordPolygonMode(face, mode);
    }

    public static void recordColorMaterial(int face, int mode) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordColorMaterial(face, mode);
    }

    public static void recordLogicOp(int opcode) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordLogicOp(opcode);
    }

    public static void recordActiveTexture(int texture) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordActiveTexture(texture);
    }

    public static void recordUseProgram(int program) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordUseProgram(program);
    }

    // PushAttrib saves state but doesn't change it - not a draw barrier
    public static void recordPushAttrib(int mask) {
        if (currentRecorder == null) return;
        currentRecorder.recordPushAttrib(mask);
    }

    // PopAttrib restores potentially any state - draw barrier
    public static void recordPopAttrib() {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordPopAttrib();
    }

    public static int virtualStateDepth(RecordMode mode) {
        return mode == RecordMode.COMPILE ? recordedStatePushes : 0;
    }

    public static void recordPushState(StateSet set) {
        currentRecorder.recordComplexCommand(set.pushCommand);
        recordedStatePushes++;
    }

    public static void liveStatePushed(int depth) {
        liveStateScopes.push(new LiveStateScope(compilationId, depth));
    }

    public static void liveStatePopped(int depth) {
        if (Thread.currentThread() != recordingThread) return;
        final LiveStateScope scope = liveStateScopes.peek();
        if (scope != null && scope.depth() == depth) {
            liveStateScopes.pop();
        }
    }

    private static boolean hasLiveStateScope() {
        final LiveStateScope scope = liveStateScopes.peek();
        return scope != null && scope.compilationId() == compilationId;
    }

    public static boolean recordPopStateIfPending() {
        if (recordedStatePushes > 0) {
            drawBarrier();
            currentRecorder.recordComplexCommand(POP_STATE);
            recordedStatePushes--;
            return true;
        }
        return false;
    }

    public static void recordFogf(int pname, float param) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordFogf(pname, param);
    }

    public static void recordFogi(int pname, int param) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordFogi(pname, param);
    }

    public static void recordHint(int target, int mode) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordHint(target, mode);
    }

    public static void recordFog(int pname, java.nio.FloatBuffer params) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordFog(pname, params);
    }

    public static void recordLightf(int light, int pname, float param) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordLightf(light, pname, param);
    }

    public static void recordLighti(int light, int pname, int param) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordLighti(light, pname, param);
    }

    public static void recordLight(int light, int pname, java.nio.FloatBuffer params) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordLight(light, pname, params);
    }

    public static void recordLightModelf(int pname, float param) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordLightModelf(pname, param);
    }

    public static void recordLightModeli(int pname, int param) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordLightModeli(pname, param);
    }

    public static void recordLightModel(int pname, java.nio.FloatBuffer params) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordLightModel(pname, params);
    }

    public static void recordMaterialf(int face, int pname, float val) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordMaterialf(face, pname, val);
    }

    public static void recordMaterial(int face, int pname, java.nio.FloatBuffer params) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordMaterial(face, pname, params);
    }

    public static void recordTexEnvi(int target, int pname, int param) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordTexEnvi(target, pname, param);
    }

    public static void recordTexEnvf(int target, int pname, float param) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordTexEnvf(target, pname, param);
    }

    public static void recordTexEnv(int target, int pname, java.nio.FloatBuffer params) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordTexEnv(target, pname, params);
    }

    public static void recordTexEnv(int target, int pname, java.nio.IntBuffer params) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordTexEnv(target, pname, params);
    }

    public static void recordTexGeni(int coord, int pname, int param) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordTexGeni(coord, pname, param);
    }

    public static void recordTexGen(int coord, int pname, java.nio.FloatBuffer params) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordTexGen(coord, pname, params);
    }

    public static void recordTexGen(int coord, int pname, java.nio.DoubleBuffer params) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordTexGen(coord, pname, params);
    }

    public static void recordTexGen(int coord, int pname, java.nio.IntBuffer params) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordTexGen(coord, pname, params);
    }

    public static void recordClipPlane(int plane, double a, double b, double c, double d) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordClipPlane(plane, a, b, c, d);
    }

    public static void recordStencilFunc(int func, int ref, int mask) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordStencilFunc(func, ref, mask);
    }

    public static void recordStencilFuncSeparate(int face, int func, int ref, int mask) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordStencilFuncSeparate(face, func, ref, mask);
    }

    public static void recordStencilOp(int fail, int zfail, int zpass) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordStencilOp(fail, zfail, zpass);
    }

    public static void recordStencilOpSeparate(int face, int sfail, int dpfail, int dppass) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordStencilOpSeparate(face, sfail, dpfail, dppass);
    }

    public static void recordStencilMask(int mask) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordStencilMask(mask);
    }

    public static void recordStencilMaskSeparate(int face, int mask) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordStencilMaskSeparate(face, mask);
    }

    public static void recordCallList(int listId) {
        if (currentRecorder == null) return;
        matrixBarrier();  // Matrix barrier: nested list has own transforms
        drawBarrier();    // Nested list draws/state execute between surrounding draws
        currentRecorder.recordCallList(listId);
    }

    public static void recordDrawBuffer(int mode) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordDrawBuffer(mode);
    }

    public static void recordReadBuffer(int mode) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordReadBuffer(mode);
    }

    public static void recordDrawBuffers(int count, int buf) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordDrawBuffers(count, buf);
    }

    public static void recordDrawBuffers(int count, java.nio.IntBuffer bufs) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordDrawBuffers(count, bufs);
    }

    // Complex commands (texture uploads and other resource-affecting operations) change state or
    // resource contents between draws, so they close the pending draw merge. The state-preserving
    // push/pop commands in this class record directly through CommandRecorder to stay non-barriers.
    public static void recordComplexCommand(DisplayListCommand cmd) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordComplexCommand(cmd);
    }

    /**
     * Records a Java-side state command. Like any complex command it changes state for the draws
     * that follow it, so it closes the pending draw merge.
     */
    public static void recordStateCommand(DisplayListCommand cmd) {
        recordComplexCommand(cmd);
    }

    /** Records a state command only when the same command is not already the tail of the stream. */
    public static void recordStateCommandIfChanged(DisplayListCommand cmd) {
        if (!currentRecorder.isLastCommand(cmd)) {
            recordStateCommand(cmd);
        }
    }

    public static void recordLoadMatrix(Matrix4f matrix) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordLoadMatrix(matrix);
    }

    public static void recordLoadIdentity() {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordLoadIdentity();
    }

    public static void recordDrawArrays(int mode, int start, int count) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordDrawArrays(mode, start, count);
    }

    /**
     * Record a baked indexed draw. The capture already owns the vertex/index data read
     * back at record time; only its placeholder enters the command stream, so replay
     * never touches the source VBO/EBO/VAO again. Acts as a draw barrier and flushes
     * any pending transform so the draw replays at the right matrix state.
     */
    public static void recordIndexedDrawCapture(IndexedDrawCapture capture) {
        if (currentRecorder == null) return;
        drawBarrier();
        matrixBarrier();
        currentRecorder.recordIndexedDrawCapture(capture);
    }

    public static void recordBindVBO(int vbo) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordBindVBO(vbo);
    }

    public static void recordBindVAO(int vao) {
        if (currentRecorder == null) return;
        drawBarrier();
        currentRecorder.recordBindVAO(vao);
    }

    /**
     * Add an immediate mode draw to the current display list compilation.
     * Called by GLSMDraws.glEnd() when immediate mode geometry is ready.
     *
     * <p>This method captures the current transform and command position, creating
     * an AccumulatedDraw that will be interleaved correctly with other commands
     * during display list playback.
     *
     */
    public static void addImmediateModeDraw(DirectTessellator tessellator) {
        if (!tessellator.isEmpty()) {
            addAccumulatedDraw(tessellator, tessellator.getVertexFormat() != DefaultVertexFormat.POSITION);
        }
        tessellator.reset();
    }

    private static void applyTransformOp(Matrix4f m, float x, float y, float z, TransformOp op, Vector3f axis) {
        switch (op) {
            case TRANSLATE -> m.translate(x, y, z);
            case SCALE -> m.scale(x, y, z);
            case ROTATE -> { if (axis != null) m.rotate((float) Math.toRadians(x), axis); }
        }
    }

    public static void updateRelativeTransform(float x, float y, float z, TransformOp op, Vector3f rotationAxis) {
        if (relativeTransform == null) return;

        if (DEBUG_DISPLAY_LISTS) {
            final Matrix4f singleTransform = new Matrix4f();
            applyTransformOp(singleTransform, x, y, z, op, rotationAxis);
            if (currentRecorder != null) currentRecorder.recordMultMatrix(singleTransform);
            return;
        }

        applyTransformOp(relativeTransform, x, y, z, op, rotationAxis);

        if (pendingTransformOps != null) {
            final String log = switch (op) {
                case TRANSLATE -> String.format("glTranslatef(%.4f, %.4f, %.4f)", x, y, z);
                case SCALE -> String.format("glScalef(%.4f, %.4f, %.4f)", x, y, z);
                case ROTATE -> rotationAxis != null ? String.format("glRotatef(%.4f, %.4f, %.4f, %.4f)", x, rotationAxis.x, rotationAxis.y, rotationAxis.z) : null;
            };
            if (log != null) pendingTransformOps.add(log);
        }
    }

    /**
     * Update the relative transform with a matrix multiplication during display list compilation.
     * Called by GLSMMatrices.glMultMatrix().
     *
     * <p>In normal mode: accumulates transforms, emits collapsed MultMatrix at barriers.
     * <p>In debug mode: emits MultMatrix immediately (no collapsing).
     */
    public static void updateRelativeTransform(Matrix4f matrix) {
        if (relativeTransform == null) {
            return;
        }

        if (DEBUG_DISPLAY_LISTS) {
            if (currentRecorder != null) {
                currentRecorder.recordMultMatrix(matrix);
            }
            return;
        }

        relativeTransform.mul(matrix);

        if (pendingTransformOps != null) {
            pendingTransformOps.add("glMultMatrixf(...)");
        }
    }

    // Reusable matrix for ortho/frustum computation
    private static final Matrix4f orthoFrustumTemp = new Matrix4f();

    public static void updateRelativeTransformOrtho(double left, double right, double bottom, double top, double zNear, double zFar) {
        if (relativeTransform == null) return;

        orthoFrustumTemp.identity().ortho((float) left, (float) right, (float) bottom, (float) top, (float) zNear, (float) zFar);

        if (DEBUG_DISPLAY_LISTS) {
            if (currentRecorder != null) currentRecorder.recordMultMatrix(orthoFrustumTemp);
            if (glListMode == GL11.GL_COMPILE_AND_EXECUTE) {
                GLStateManager.getMatrixStack().mul(orthoFrustumTemp);
            }
            return;
        }

        relativeTransform.mul(orthoFrustumTemp);
        if (pendingTransformOps != null) {
            pendingTransformOps.add(String.format("glOrtho(%.4f, %.4f, %.4f, %.4f, %.4f, %.4f)", left, right, bottom, top, zNear, zFar));
        }
    }

    public static void updateRelativeTransformFrustum(double left, double right, double bottom, double top, double zNear, double zFar) {
        if (relativeTransform == null) return;

        orthoFrustumTemp.identity().frustum((float) left, (float) right, (float) bottom, (float) top, (float) zNear, (float) zFar);

        if (DEBUG_DISPLAY_LISTS) {
            if (currentRecorder != null) currentRecorder.recordMultMatrix(orthoFrustumTemp);
            if (glListMode == GL11.GL_COMPILE_AND_EXECUTE) {
                GLStateManager.getMatrixStack().mul(orthoFrustumTemp);
            }
            return;
        }

        relativeTransform.mul(orthoFrustumTemp);
        if (pendingTransformOps != null) {
            pendingTransformOps.add(String.format("glFrustum(%.4f, %.4f, %.4f, %.4f, %.4f, %.4f)", left, right, bottom, top, zNear, zFar));
        }
    }

    /**
     * Called by GLSMMatrices.glLoadMatrix() - after loading an absolute matrix,
     * subsequent transforms are relative to that loaded matrix (i.e., start from identity).
     */
    public static void resetRelativeTransform() {
        if (relativeTransform == null) {
            return;
        }
        relativeTransform.identity();
    }

    /**
     * Checks both DisplayListManager's cache and VBOManager for GTNHLib compatibility.
     */
    public static boolean displayListExists(int list) {
        if (getDisplayList(list) != null) {
            return true;
        }
        // Check VBOManager for GTNHLib compatibility (negative IDs)
        if (list < -1) {
            return VBOManager.get(list) != null;
        }
        return false;
    }

    public static CompiledDisplayList getDisplayList(int list) {
        synchronized (displayListIdAllocator) {
            return displayListCache.get(list);
        }
    }

    /**
     * Publishes the compiling-list id to the shared register (G2-07, NEON ruling
     * 2026-11-28): the non-terrain lane reads only the register, so the display-list
     * open/close owners - this manager for the direct-GL path - are its only writers.
     * A no-op until the frame owner attaches the register to the dispatcher.
     */
    private static void publishCompilingListId(int listId) {
        LightStateRegister register = DirectGlDispatcher.register();
        if (register != null) {
            register.setCompilingListId(listId);
        }
    }

    /** Whether the current glEndList body reached its context-restore point. */
    private static boolean endListRestored;

    /**
     * Supports nested glNewList() calls (spec-violating but needed for mod compatibility).
     *   GL_COMPILE: Commands are recorded only (not executed), GLSM cache unchanged
     *   GL_COMPILE_AND_EXECUTE: Commands are recorded AND executed (GLSM cache updated)
     */
    public static void glNewList(int list, int mode) {
        // Validate before any compilation state moves: an undefined mode
        // is GL_INVALID_ENUM and a name of zero is GL_INVALID_VALUE, and
        // neither opens a list. This manager is the seat every route
        // converges on (GLSMDraws, the capture SEM_NEW_LIST dispatch, the
        // hint and FacetModelCapture), so a refused call records its
        // error here, leaves any enclosing compilation untouched, and
        // the commands that follow execute (or record into the enclosing
        // list) instead of being swallowed by a phantom compile that
        // stored under name 0 or treated an undefined mode as GL_COMPILE.
        // A negative name keeps its existing behaviour: as an unsigned
        // GL name it is not zero, and the internal cache keys it as-is.
        if (mode != GL11.GL_COMPILE && mode != GL11.GL_COMPILE_AND_EXECUTE) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        if (list == 0) {
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        final boolean isNested = glListMode > 0;

        if (isNested) {
            // Nested display list compilation violates OpenGL spec, but some of our optimizations require it
            final CompilationContext parentContext = new CompilationContext(
                glListId, glListMode, currentRecorder, accumulatedDraws, relativeTransform,
                compilationStackTrace, recordedStatePushes, compilationId,
                dlrecBaselineCalls, dlrecBaselineNoPosition, dlrecBaselineEmpty, dlrecBaselineAddress,
                pendingTransformOps, multMatrixSources, drawRangeSources
            );
            compilationStack.push(parentContext);
        }

        dlrecBaselineCalls = ImmediateModeRecorder.dlrecProcessCalls();
        dlrecBaselineNoPosition = ImmediateModeRecorder.dlrecNullNoPosition();
        dlrecBaselineEmpty = ImmediateModeRecorder.dlrecNullEmpty();
        dlrecBaselineAddress = ImmediateModeRecorder.dlrecAddressAttribsRead();

        glListId = list;
        glListMode = mode;
        recordingThread = Thread.currentThread();
        currentRecorder = new CommandRecorder();
        accumulatedDraws = new ArrayList<>(16);   // Fewer draws than commands typically
        relativeTransform = new Matrix4fStack(GLStateManager.MAX_MODELVIEW_STACK_DEPTH);
        stateGeneration = 0;
        recordedStatePushes = 0;
        compilationId = ++nextCompilationId;
        compilationStackTrace = LOG_DISPLAY_LIST_COMPILATION ? Thread.currentThread().getStackTrace() : null;

        if (LOG_DISPLAY_LIST_COMPILATION) {
            pendingTransformOps = new ArrayList<>();
            multMatrixSources = new ArrayList<>();
            drawRangeSources = new ArrayList<>();
        } else {
            pendingTransformOps = null;
            multMatrixSources = null;
            drawRangeSources = null;
        }

        TessellatorManager.startCapturingDirect((tessellator) -> {
            if (!tessellator.isEmpty()) {
                addAccumulatedDraw(tessellator, false);
            }
            return true;
        });

        // The register publish completes before glNewList returns to its caller, so a
        // batch the list's first draws produce already sees the compilation in progress.
        // A name of zero is not a list (GL_INVALID_VALUE) and is never registered.
        if (list > 0) {
            publishCompilingListId(list);
            // Snapshot the caller's current colour: a GL_COMPILE list records its colour
            // commands instead of executing them, so the colour current when glEndList
            // returns must still be the caller's, not the list's last recorded one
            // (harvested from 0.3, commit c08d23f5e). This manager is the one seat every
            // compile entry converges on - the GLSM path (GLSMDraws), the transformer
            // hint and FacetModelCapture all open and close through here - and the
            // state's own guard drops a second snapshot for the same compile.
            GlsmImmediateState.current().saveForCompile();
        }
    }

    /**
     * End display list compilation and build optimized/unoptimized versions.
     * <p>
     * The register's compiling-list id is restored in a finally around the body: the
     * restored outer list's id when nested, 0 at the outermost level - and the restore
     * publish lands even when the body throws, so a failed glEndList cannot wedge the
     * register at a non-zero id and block the non-terrain lane's immediate path for
     * the rest of the session (G2-07, NEON ruling 2026-11-28).
     */
    public static void glEndList() {
        if (glListMode == 0) {
            // No list is open (including after a refused glNewList):
            // GL_INVALID_OPERATION, and no state moves. Throwing out of
            // a GL call crashed the caller for a sequence GL only errors
            // on, and the hint/model-capture close routes already clear
            // their own slot in a finally around this seat.
            EXECUTOR.recordError(GL11.GL_INVALID_OPERATION);
            return;
        }
        // The mode of the list being closed, read before the body restores the parent
        // context: only GL_COMPILE owes the caller its pre-compile colour back.
        // GL_COMPILE_AND_EXECUTE recorded and executed, so its colour legitimately
        // stays current (the exception the spec names; 0.3, commit c08d23f5e).
        final int endingMode = glListMode;
        endListRestored = false;
        try {
            glEndListBody();
        } finally {
            if (endingMode == GL11.GL_COMPILE) {
                GlsmImmediateState.current().restoreFromCompile();
            } else {
                // The snapshot is consumed either way, so a COMPILE_AND_EXECUTE compile
                // cannot leave a stale one blocking the next compile's save.
                GlsmImmediateState.current().discardCompileSave();
            }
            if (endListRestored) {
                publishCompilingListId(glListMode == 0 ? 0 : glListId);
            } else {
                publishCompilingListId(compilationStack.isEmpty() ? 0
                        : compilationStack.peek().listId);
            }
        }
    }

    private static void glEndListBody() {
        flushMatrix();
        final boolean isNested = !compilationStack.isEmpty();

        // Works for both root and nested lists
        TessellatorManager.stopCapturingDirect();

        boolean unbalancedStatePush = false;
        while (recordPopStateIfPending()) unbalancedStatePush = true;
        while (hasLiveStateScope()) {
            GLStateManager.popState();
        }
        if (unbalancedStatePush) {
            GLStateManager.warnOnce("unbalanced-state-push", "Display list {} ended with unpopped internal state pushes - closing them", glListId);
        }

        final CompiledDisplayList compiled;
        final CommandBuffer rawCommandBuffer = currentRecorder.getBuffer();
        final boolean hasCommands = !rawCommandBuffer.isEmpty();
        final boolean hasDraws = accumulatedDraws != null && !accumulatedDraws.isEmpty();

        // FACET_DLREC_EMPTY: client-array draws were handed to the recorder while this list
        // compiled, yet the list stored no draw at all - the silent shape shared by the 0.3
        // line's two losses of this family (14c9ee397: list registration and the uploader
        // hook) and by the address-form recorder gap. Name it as it happens, with the
        // recorder's own account of why the conversions came back empty, so a leg separates
        // "never recorded" from "recorded but not drawn" without reading pixels.
        final int dlrecCalls = ImmediateModeRecorder.dlrecProcessCalls() - dlrecBaselineCalls;
        if (dlrecCalls > 0 && !hasDraws && currentRecorder.getIndexedDraws().isEmpty()
                && dlrecEmptyPrints < DLREC_EMPTY_PRINT_LIMIT) {
            dlrecEmptyPrints++;
            System.out.println("[Facet] FACET_DLREC_EMPTY list=" + glListId
                + " drawCalls=" + dlrecCalls
                + " nullNoPosition=" + (ImmediateModeRecorder.dlrecNullNoPosition() - dlrecBaselineNoPosition)
                + " nullEmpty=" + (ImmediateModeRecorder.dlrecNullEmpty() - dlrecBaselineEmpty)
                + " addressAttribs=" + (ImmediateModeRecorder.dlrecAddressAttribsRead() - dlrecBaselineAddress));
        }

        // FACET_DLREC_FORMAT: the vertex-format flags of this list's recorded draws, read at
        // glEndList. A recorded draw without BRIGHTNESS_BIT carries no per-vertex lightmap
        // coordinate, so playback fills location 3 from the residual global lastBrightness
        // (GLSMConfig.packedLastBrightness) instead of the drawn entity's own brightness.
        // This one reading separates that playback-supply seat (play-report item 30, branch
        // B-a) from brightness baked in at record time (B-b: BRIGHTNESS_BIT present).
        if (hasDraws && PeriodicLog.enabled() && dlrecFormatPrints < DLREC_FORMAT_PRINT_LIMIT) {
            dlrecFormatPrints++;
            int tex = 0, color = 0, normal = 0, bright = 0;
            for (AccumulatedDraw draw : accumulatedDraws) {
                final int flags = draw.format.getVertexFlags();
                if ((flags & VertexFlags.TEXTURE_BIT) != 0) tex++;
                if ((flags & VertexFlags.COLOR_BIT) != 0) color++;
                if ((flags & VertexFlags.NORMAL_BIT) != 0) normal++;
                if ((flags & VertexFlags.BRIGHTNESS_BIT) != 0) bright++;
            }
            System.out.println("[Facet] FACET_DLREC_FORMAT list=" + glListId
                + " draws=" + accumulatedDraws.size()
                + " tex=" + tex + " color=" + color + " normal=" + normal + " bright=" + bright);
        }

        if (hasCommands || hasDraws) {
            // Build the baked VBOs for the accumulated draws. This generates buffers and
            // uploads their contents, so pause recording to keep the GL setup out of the
            // compiled list - executed now, the uploads land in the resource store the
            // playback VAOs read (the indexed build below takes the same precaution).
            final DisplayListVBO compiledBuffers;
            {
                final CommandRecorder pausedForBuffers = pauseRecording();
                try {
                    compiledBuffers = new DisplayListVBOBuilder().addDraws(accumulatedDraws).build();
                } finally {
                    resumeRecording(pausedForBuffers);
                }
            }

            final CommandBuffer finalBuffer = new CommandBuffer();
            CommandBufferBuilder.buildFromRawBuffer(rawCommandBuffer, accumulatedDraws, finalBuffer);

            // Build the shared VAO/VBO/EBO triples for baked indexed draws. This binds
            // VAOs, so pause recording to keep the GL setup out of the compiled list.
            final IndexedDrawBatchBuilder indexedBuilder = currentRecorder.getIndexedDraws();
            final List<IndexedDrawBatch> indexedBatches;
            if (indexedBuilder.isEmpty()) {
                indexedBatches = Collections.emptyList();
            } else {
                final CommandRecorder paused = pauseRecording();
                try {
                    indexedBatches = indexedBuilder.build();
                } finally {
                    resumeRecording(paused);
                }
            }

            // Free the recorder (and its buffer) after optimization; also releases the
            // captures' CPU-side vertex/index buffers (already uploaded by build()).
            currentRecorder.free();

            compiled = new CompiledDisplayList(finalBuffer.toBuffer(), finalBuffer.getComplexObjects(), compiledBuffers, indexedBatches, GLStateManager.ctx());
        } else {
            if (currentRecorder != null) {
                currentRecorder.free();
            }
            // Empty display list - per OpenGL spec, still valid after glNewList/glEndList
            compiled = CompiledDisplayList.EMPTY;
        }
        final CompiledDisplayList previous;
        synchronized (displayListIdAllocator) {
            displayListIdAllocator.reserve(glListId);
            previous = displayListCache.put(glListId, compiled);
        }
        if (previous != null && previous != CompiledDisplayList.EMPTY && previous != compiled) {
            previous.delete();
        }

        // FACET_DLREC_DRAWCMDS: for every list whose compilation handed client-array draws
        // to the recorder, report what the compiled list actually stored, read from the
        // finished CompiledDisplayList at glEndList: baked draw commands (DRAW_RANGE),
        // immediate draw commands (DRAW_ARRAYS) and indexed batches, alongside the
        // recorder's conversion account (calls in, null returns by reason). This is the
        // per-list reading the GVCR2/Flan's discrimination leg (GVCR2-GUN-2026-12-07 §6)
        // pairs with the presented dump: drawCmds=0 with nullNoPosition>0 convicts the
        // record side (B1); drawCmds>0 with a background-only presentation convicts
        // playback (B2). FACET_DLREC_EMPTY covers only the stored-nothing case and
        // FACET_DLREC_FORMAT only the accumulated-draw formats, so neither gives the
        // compiled buffer's own draw-command count for the recorded case.
        // The drawCmds total must span every geometry-draw command the buffer can
        // store - DRAW_RANGE, DRAW_RANGE_RESTORE and DRAW_ARRAYS (q-facet-v040-0958).
        // DRAW_RANGE_RESTORE is a real VBO-range draw (it restores GL current state
        // after itself), so a list whose draws were all stored in RESTORE form would
        // otherwise read drawCmds=0 here and falsely convict the record side (B1)
        // for what is a playback-side fact. DRAW_BUFFER/DRAW_BUFFERS only select
        // draw buffers and are not geometry draws, so they stay out of the total.
        if (dlrecCalls > 0 && PeriodicLog.enabled() && dlrecDrawCmdsPrints < DLREC_DRAWCMDS_PRINT_LIMIT) {
            dlrecDrawCmdsPrints++;
            final Int2IntMap counts = compiled.getCommandCounts();
            System.out.println("[Facet] FACET_DLREC_DRAWCMDS list=" + glListId
                + " drawCalls=" + dlrecCalls
                + " nullNoPosition=" + (ImmediateModeRecorder.dlrecNullNoPosition() - dlrecBaselineNoPosition)
                + " nullEmpty=" + (ImmediateModeRecorder.dlrecNullEmpty() - dlrecBaselineEmpty)
                + " addressAttribs=" + (ImmediateModeRecorder.dlrecAddressAttribsRead() - dlrecBaselineAddress)
                + " draws=" + (accumulatedDraws == null ? 0 : accumulatedDraws.size())
                + " drawRange=" + counts.get(GLCommand.DRAW_RANGE)
                + " drawRangeRestore=" + counts.get(GLCommand.DRAW_RANGE_RESTORE)
                + " drawArrays=" + counts.get(GLCommand.DRAW_ARRAYS)
                + " drawCmds=" + (counts.get(GLCommand.DRAW_RANGE)
                    + counts.get(GLCommand.DRAW_RANGE_RESTORE)
                    + counts.get(GLCommand.DRAW_ARRAYS))
                + " indexedBatches=" + compiled.getIndexedBatches().size());
        }

        // Log compilation details if enabled (before context restoration changes glListId)
        if (LOG_DISPLAY_LIST_COMPILATION) {
            logCompiledDisplayList(glListId, compiled, compilationStackTrace);
        }

        if (isNested) {
            final CompilationContext parentContext = compilationStack.pop();

            glListId = parentContext.listId;
            glListMode = parentContext.listMode;
            currentRecorder = parentContext.recorder;
            accumulatedDraws = parentContext.draws;
            relativeTransform = parentContext.transform;
            compilationStackTrace = parentContext.stackTrace;
            recordedStatePushes = parentContext.recordedStatePushes;
            compilationId = parentContext.compilationId;
            dlrecBaselineCalls = parentContext.dlrecCalls;
            dlrecBaselineNoPosition = parentContext.dlrecNoPosition;
            dlrecBaselineEmpty = parentContext.dlrecEmpty;
            dlrecBaselineAddress = parentContext.dlrecAddress;
            pendingTransformOps = parentContext.pendingOps;
            multMatrixSources = parentContext.matrixSources;
            drawRangeSources = parentContext.drawSources;

            // Note: TessellatorManager callback stack was popped by stopCompiling()
            // Parent's COMPILING callback is now active again
        } else {
            resetCompilationState();
        }
        endListRestored = true;
    }

    private static void resetCompilationState() {
        currentRecorder = null;
        recordingThread = null;
        accumulatedDraws = null;
        relativeTransform = null;
        compilationStackTrace = null;
        pendingTransformOps = null;
        multMatrixSources = null;
        drawRangeSources = null;
        glListId = -1;
        glListMode = 0;
        recordedStatePushes = 0;
        compilationId = 0;
    }

    /**
     * Discards an open compilation and restores the state it was started from. Every capture level is released so
     * later compilations do not inherit this one, and the state pushed by the list is popped.
     */
    public static synchronized void abortCompilation() {
        if (recordingThread != null && recordingThread != Thread.currentThread()) {
            throw new IllegalStateException("Cannot abort another thread's display list compilation");
        }
        if (glListMode == 0 && compilationStack.isEmpty()) {
            return;
        }

        final int levels = compilationStack.size() + (glListMode != 0 ? 1 : 0);
        for (int i = 0; i < levels; i++) {
            TessellatorManager.stopCapturingDirect();
        }

        closeAbortedStateScopes();

        if (currentRecorder != null) {
            currentRecorder.free();
        }
        for (CompilationContext ctx : compilationStack) {
            if (ctx.recorder() != null) {
                ctx.recorder().free();
            }
        }
        compilationStack.clear();
        resetCompilationState();
        // An aborted compilation is closed for good: the register must not keep
        // naming a list nobody is compiling any more.
        publishCompilingListId(0);
    }

    /**
     * Pops the state pushed by every aborted level. Scopes stack LIFO across nested lists and
     * {@link #hasLiveStateScope()} only recognises the compilation id of the current level, so each level selects its
     * id before its scopes are drained, from the innermost list outward.
     */
    private static void closeAbortedStateScopes() {
        while (hasLiveStateScope()) {
            GLStateManager.popState();
        }
        for (CompilationContext level : compilationStack) {
            compilationId = level.compilationId();
            while (hasLiveStateScope()) {
                GLStateManager.popState();
            }
        }
    }

    /** Frame-boundary recovery: closes a list that a caller left open, so the next frame records from a clean state. */
    public static void abortIfLeaked() {
        if (Thread.currentThread() == recordingThread && (glListMode != 0 || !compilationStack.isEmpty())) {
            GLStateManager.warnOnce("frame-leak", "Display list {} left open across a frame boundary - aborting to recover", glListId);
            abortCompilation();
        }
    }

    private static void addAccumulatedDraw(DirectTessellator tessellator, boolean copyLast) {
        // Flush any pending transform first: the emitted MultMatrix is part of this draw's state
        // and must sit ahead of the draw, so the draw's command index starts after that flush.
        matrixBarrier();
        final int cmdIndex = getCommandCount();

        if (accumulatedDraws.isEmpty()) {
            accumulatedDraws.add(
                new AccumulatedDraw(
                    tessellator, cmdIndex, stateGeneration, copyLast
                )
            );
            return;
        }

        final AccumulatedDraw previous = accumulatedDraws.get(accumulatedDraws.size() - 1);
        if (previous.format == tessellator.getVertexFormat() && previous.stateGeneration == stateGeneration) {
            previous.mergeDraw(tessellator, copyLast);
            return;
        }

        accumulatedDraws.add(
            new AccumulatedDraw(tessellator, cmdIndex, stateGeneration, copyLast)
        );
    }

    /** Quantises a generic colour component for change detection in FACET_DLREC_BRIGHT. */
    private static int clampColorByte(float component) {
        return Math.max(0, Math.min(255, Math.round(component * 255.0f)));
    }

    /** Returns true if {@code glCallList(list)} will record or replay any commands. */
    public static boolean hasExecutableWork(int list) {
        return currentRecorder != null || getDisplayList(list) != null;
    }

    public static void glCallList(int list) {
        if (currentRecorder != null) {
            recordCallList(list);

            if (getListMode() != GL11.GL_COMPILE) {
                // Don't record the GL calls, we already recorded glCallList
                final CommandRecorder recorder = currentRecorder;
                currentRecorder = null;

                executeDisplayList(list);

                currentRecorder = recorder;
            }
            return;
        }

        executeDisplayList(list);
    }

    private static void executeDisplayList(int list) {
        final CompiledDisplayList compiled = getDisplayList(list);
        if (compiled != null) {
            // FACET_DLREC_BRIGHT: the packedLastBrightness() value in effect at the moment
            // this list replays, paired with the list id. Playback of a list whose recorded
            // draws carry no BRIGHTNESS_BIT fills the lightmap attribute from this residual
            // global (TessellatorStreamingDrawer), so pairing it with the list id at the
            // replay point is what separates "the gun replayed under a stale/night
            // brightness" from "the gun's own brightness was baked wrong" (play-report
            // item 29(b)/30; FACET_DLREC_FORMAT reads the record-time side of the pair).
            // Printed only when the value for this list changes, capped like the other
            // FACET_DLREC_* instruments. Opt-in (PeriodicLog, default off): a fading item changes its colour every frame.
            if (PeriodicLog.enabled() && dlrecBrightPrints < DLREC_BRIGHT_PRINT_LIMIT) {
                final int packed = GLSMConfig.packedLastBrightness();
                final var genericColor = GLStateManager.ctx().color;
                final int packedColor = (clampColorByte(genericColor.getAlpha()) << 24)
                    | (clampColorByte(genericColor.getRed()) << 16)
                    | (clampColorByte(genericColor.getGreen()) << 8)
                    | clampColorByte(genericColor.getBlue());
                if (!dlrecBrightLastPrinted.containsKey(list)
                        || dlrecBrightLastPrinted.get(list) != packed
                        || !dlrecColorLastPrinted.containsKey(list)
                        || dlrecColorLastPrinted.get(list) != packedColor) {
                    dlrecBrightLastPrinted.put(list, packed);
                    dlrecColorLastPrinted.put(list, packedColor);
                    dlrecBrightPrints++;
                    System.out.println("[Facet] FACET_DLREC_BRIGHT list=" + list
                        + " packed=" + packed
                        + " x=" + (packed & 0xFFFF)
                        + " y=" + ((packed >> 16) & 0xFFFF)
                        + " colorR=" + genericColor.getRed()
                        + " colorG=" + genericColor.getGreen()
                        + " colorB=" + genericColor.getBlue()
                        + " colorA=" + genericColor.getAlpha());
                }
            }
            final int prevList = currentRenderingList;
            currentRenderingList = list;
            compiled.render();
            currentRenderingList = prevList;
            return;
        }

        // Fall back to VBOManager or legacy display list
        if (list < 0) {
            // Negative IDs are VBOManager space (entity models, etc.)
            final VertexBuffer vbo = VBOManager.get(list);
            if (vbo != null) {
                vbo.render();
            }
            // Per OpenGL spec: if list is undefined, glCallList has no effect
        }
        // An uncached positive-ID list = no-op (per OpenGL spec)
    }

    /**
     * Delete display lists and free their VBO resources.
     */
    public static void glDeleteLists(int list, int range) {
        if (range <= 0) return;
        final long end = Math.min((long) list + range, (long) Integer.MAX_VALUE + 1);
        final List<CompiledDisplayList> removed = new ArrayList<>();
        synchronized (displayListIdAllocator) {
            if (end - list <= displayListCache.size()) {
                for (long id = list; id < end; id++) {
                    final CompiledDisplayList compiled = displayListCache.remove((int) id);
                    if (compiled != null && compiled != CompiledDisplayList.EMPTY) removed.add(compiled);
                }
            } else {
                final var entries = displayListCache.int2ObjectEntrySet().iterator();
                while (entries.hasNext()) {
                    final var entry = entries.next();
                    final int id = entry.getIntKey();
                    if (id >= list && id < end) {
                        final CompiledDisplayList compiled = entry.getValue();
                        entries.remove();
                        if (compiled != CompiledDisplayList.EMPTY) removed.add(compiled);
                    }
                }
            }
            final int firstPositive = Math.max(list, 1);
            if (firstPositive < end) {
                displayListIdAllocator.freeRange(firstPositive, (int) (end - firstPositive));
            }
        }
        removed.forEach(CompiledDisplayList::delete);
    }

    public static void logCompiledDisplayList(int listId, CompiledDisplayList compiled, StackTraceElement[] stackTrace) {
        GLStateManager.LOGGER.debug(getCompiledDisplayListString(listId, compiled, stackTrace));
    }

    public static String getCompiledDisplayListString(int listId, CompiledDisplayList compiled, StackTraceElement[] stackTrace) {
        final StringBuilder sb = new StringBuilder();
        sb.append("\n========== Display List Compiled: ID=").append(listId).append(" ==========\n");

        sb.append("Source: ").append(identifySourceFromStackTrace(stackTrace)).append("\n");

        if (compiled == CompiledDisplayList.EMPTY) {
            sb.append("Contents: EMPTY (no commands or draws)\n");
        } else {
            final ByteBuffer buffer = compiled.getCommandBuffer();
            if (buffer == null || buffer.limit() == 0) {
                sb.append("Contents: No commands\n");
            } else {
                sb.append("Commands (").append(buffer.limit()).append(" bytes):\n");
                dumpCommandBuffer(buffer, compiled.getComplexObjects(), sb);
            }
        }

        sb.append("\nFull Stack Trace:\n");
        if (stackTrace != null) {
            for (StackTraceElement element : stackTrace) {
                sb.append("  at ").append(element.toString()).append("\n");
            }
        } else {
            sb.append("  (not captured)\n");
        }

        sb.append("========== End Display List ").append(listId).append(" ==========\n");
        return sb.toString();
    }

    private static String identifySourceFromStackTrace(StackTraceElement[] stackTrace) {
        if (stackTrace == null || stackTrace.length == 0) {
            return "Unknown (no stack trace)";
        }

        for (StackTraceElement element : stackTrace) {
            final String className = element.getClassName();

            // Skip Java/LWJGL/Angelica/Minecraft internals
            if (className.startsWith("java.") || className.startsWith("sun.") ||
                className.startsWith("jdk.") ||
                className.startsWith("org.lwjgl.") ||
                className.startsWith("com.gtnewhorizons.angelica.") ||
                className.startsWith("org.soutalab.facet.glcompat.gtnh.") ||
                className.startsWith("net.minecraft.") ||
                className.startsWith("net.minecraftforge.") ||
                className.contains("GLStateManager") ||
                className.contains("GradleStart") ||
                className.contains("launchwrapper") ||
                className.contains("retrofuturabootstrap")) {
                continue;
            }

            final String modGuess = guessModFromClassName(className);
            return modGuess + " (" + element.getClassName() + "." + element.getMethodName() +
                   ":" + element.getLineNumber() + ")";
        }

        // Fallback: return the first non-internal frame with class info
        for (StackTraceElement element : stackTrace) {
            final String className = element.getClassName();
            if (!className.startsWith("java.") && !className.startsWith("sun.") && !className.startsWith("jdk.")) {
                return guessModFromClassName(className) + " (" + element + ")";
            }
        }
        return "Unknown";
    }

    // Package-private for the contract test.
    static String guessModFromClassName(String className) {
        final String lc = className.toLowerCase();

        // Common mod package patterns (use lowercase for matching)
        if (lc.contains("buildcraft")) return "BuildCraft";
        if (lc.contains("cofh")) return "CoFH/ThermalExpansion";
        if (lc.contains(".ic2.") || lc.startsWith("ic2.")) return "IndustrialCraft2";
        if (lc.contains("gregtech")) return "GregTech";
        if (lc.contains("thaumcraft")) return "Thaumcraft";
        if (lc.contains("forestry")) return "Forestry";
        if (lc.contains("appeng") || lc.contains(".ae2.")) return "Applied Energistics 2";
        if (lc.contains("enderio") || lc.contains("crazypants.ender")) return "EnderIO";
        if (lc.contains("mekanism")) return "Mekanism";
        if (lc.contains("tconstruct")) return "Tinkers Construct";
        if (lc.contains("chisel")) return "Chisel";
        if (lc.contains("opencomputers") || lc.contains("li.cil.oc")) return "OpenComputers";
        if (lc.contains("computercraft") || lc.contains("dan200.computer")) return "ComputerCraft";
        if (lc.contains("railcraft")) return "Railcraft";
        if (lc.contains("projectred") || lc.contains("mrtjpcore")) return "Project Red";
        if (lc.contains("botania")) return "Botania";
        if (lc.contains("extrautil")) return "ExtraUtilities";
        if (lc.contains("openblocks")) return "OpenBlocks";
        if (lc.contains("carpenters")) return "Carpenters Blocks";
        if (lc.contains("biomesoplenty")) return "Biomes O Plenty";
        if (lc.contains("natura")) return "Natura";
        if (lc.contains("twilightforest")) return "Twilight Forest";
        if (lc.contains("immersive")) return "Immersive Engineering";
        if (lc.contains("galacticraft")) return "Galacticraft";
        if (lc.contains("draconicevolution")) return "Draconic Evolution";
        if (lc.contains("net.minecraft")) return "Minecraft";

        // Extract first 2 package segments as fallback, from bounds
        // instead of splitting the whole name. split("\\.") drops
        // trailing empty segments, so a second segment exists only
        // when a non-dot character follows the first dot; the result
        // is then the text up to the second dot, or the whole name
        // when there is none.
        final int firstDot = className.indexOf('.');
        if (firstDot >= 0) {
            int end = className.length();
            while (end > firstDot + 1 && className.charAt(end - 1) == '.') {
                end--;
            }
            if (end > firstDot + 1) {
                final int secondDot = className.indexOf('.', firstDot + 1);
                return secondDot >= 0 ? className.substring(0, secondDot) : className;
            }
        }
        return className;
    }

    private static void dumpCommandBuffer(ByteBuffer buffer, Object[] complexObjects, StringBuilder sb) {
        if (buffer == null) return;

        final long basePtr = memAddress(buffer);
        long ptr = basePtr;
        final long end = basePtr + buffer.limit();
        int cmdNum = 0;
        int drawRangeIdx = 0;   // Index into drawRangeSources for source tracking

        while (ptr < end) {
            final int opcode = memGetInt(ptr);
            final String cmdName = GLCommand.getName(opcode);
            sb.append("  ").append(cmdNum++).append(": ").append(cmdName);

            switch (opcode) {
                case GLCommand.ENABLE, GLCommand.DISABLE -> {
                    final int cap = memGetInt(ptr + 4);
                    sb.append("(").append(GLDebug.getCapabilityName(cap)).append(")");
                }
                case GLCommand.BIND_TEXTURE -> {
                    final int target = memGetInt(ptr + 4);
                    final int texture = memGetInt(ptr + 8);
                    sb.append("(target=").append(target).append(", texture=").append(texture).append(")");
                }
                case GLCommand.DRAW_RANGE -> {
                    final int vboIdx = memGetInt(ptr + 4);
                    sb.append("(vbo=").append(vboIdx).append(")");
                    if (drawRangeSources != null && drawRangeIdx < drawRangeSources.size()) {
                        sb.append(" [from: ").append(drawRangeSources.get(drawRangeIdx)).append("]");
                    }
                    drawRangeIdx++;
                }
                case GLCommand.DRAW_RANGE_RESTORE -> {
                    final int vboIdx = memGetInt(ptr + 4);
                    final int start = memGetInt(ptr + 8);
                    final int count = memGetInt(ptr + 12);
                    final int brightness = memGetInt(ptr + 16);
                    sb.append("(vbo=").append(vboIdx).append(", start=").append(start)
                        .append(", count=").append(count).append(", brightness=").append(brightness != 0).append(")");
                    if (drawRangeSources != null && drawRangeIdx < drawRangeSources.size()) {
                        sb.append(" [from: ").append(drawRangeSources.get(drawRangeIdx)).append("]");
                    }
                    drawRangeIdx++;
                }
                case GLCommand.MULT_MATRIX, GLCommand.LOAD_MATRIX -> {
                    sb.append("(");
                    for (int i = 0; i < 16; i++) {
                        float value = MemoryUtilities.memGetFloat(ptr + 4 + i * 4);
                        sb.append(i == 0 ? value : ", " + value);
                    }
                    sb.append(")");
                }
                case GLCommand.COLOR -> {
                    final float r = Float.intBitsToFloat(memGetInt(ptr + 4));
                    final float g = Float.intBitsToFloat(memGetInt(ptr + 8));
                    final float b = Float.intBitsToFloat(memGetInt(ptr + 12));
                    final float a = Float.intBitsToFloat(memGetInt(ptr + 16));
                    sb.append("(").append(r).append(", ").append(g).append(", ").append(b).append(", ").append(a).append(")");
                }
                case GLCommand.DEPTH_MASK -> {
                    final int flag = memGetInt(ptr + 4);
                    sb.append("(").append(flag != 0).append(")");
                }
                case GLCommand.BLEND_FUNC -> {
                    final int srcRgb = memGetInt(ptr + 4);
                    final int dstRgb = memGetInt(ptr + 8);
                    final int srcAlpha = memGetInt(ptr + 12);
                    final int dstAlpha = memGetInt(ptr + 16);
                    sb.append("(srcRgb=").append(srcRgb).append(", dstRgb=").append(dstRgb)
                      .append(", srcAlpha=").append(srcAlpha).append(", dstAlpha=").append(dstAlpha).append(")");
                }
                case GLCommand.CALL_LIST -> {
                    final int calledList = memGetInt(ptr + 4);
                    sb.append("(").append(calledList).append(")");
                }
                case GLCommand.MATRIX_MODE -> {
                    final int mode = memGetInt(ptr + 4);
                    sb.append("(").append(mode == GL11.GL_MODELVIEW ? "MODELVIEW" : mode == GL11.GL_PROJECTION ? "PROJECTION" : mode).append(")");
                }
                case GLCommand.COMPLEX_REF -> {
                    final int idx = memGetInt(ptr + 4);
                    final Object obj = complexObjects != null && idx < complexObjects.length ? complexObjects[idx] : null;
                    sb.append("(idx=").append(idx).append(", type=").append(obj != null ? obj.getClass().getSimpleName() : "null").append(")");
                }
            }
            ptr += GLCommand.getCommandSize(opcode, ptr);
            sb.append("\n");
        }
    }


    // -- explicit accessors (delomboked during the S4 native conversion) --
    public static int getCurrentRenderingList() { return currentRenderingList; }
    public static int getStateGeneration() { return stateGeneration; }
}
