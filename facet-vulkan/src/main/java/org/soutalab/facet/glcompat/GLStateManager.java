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
import org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities;
import org.soutalab.facet.glcompat.gtnh.bytebuf.Pointer;
import org.soutalab.facet.glcompat.gtnh.client.renderer.stacks.IStateStack;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFlags;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFormatElement.Usage;
import org.soutalab.facet.glcompat.DisplayListManager.RecordMode;
import org.soutalab.facet.glcompat.hooks.BatchStateGuard;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.glcompat.backend.GLDebugMessageListener;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.glcompat.debug.PerfSampler;
import org.soutalab.facet.glcompat.debug.GpuCheckpointTracker;
import org.soutalab.facet.glcompat.ffp.ShaderManager;
import org.soutalab.facet.glcompat.ffp.InstancedAttribs;
import org.soutalab.facet.glcompat.hooks.DeferredAlphaHandler;
import org.soutalab.facet.glcompat.hooks.DeferredBlendHandler;
import org.soutalab.facet.glcompat.hooks.DeferredDepthColorHandler;
import org.soutalab.facet.glcompat.hooks.GLSMConfig;
import org.soutalab.facet.glcompat.hooks.GLSMHooks;
import org.soutalab.facet.glcompat.hooks.GLSMInitConfig;
import org.soutalab.facet.glcompat.hooks.GpuCommandRecorder;
import org.soutalab.facet.glcompat.hooks.ImmediateExtendedAttribHandler;
import org.soutalab.facet.glcompat.hooks.GpuCommandPhase;
import org.soutalab.facet.glcompat.hooks.GpuCommandType;
import org.soutalab.facet.glcompat.recording.CompiledDisplayList;
import org.soutalab.facet.glcompat.recording.ImmediateModeRecorder;
import org.soutalab.facet.glcompat.stacks.AlphaStateStack;
import org.soutalab.facet.glcompat.stacks.BlendStateStack;
import org.soutalab.facet.glcompat.stacks.BooleanStateStack;
import org.soutalab.facet.glcompat.stacks.Color4Stack;
import org.soutalab.facet.glcompat.stacks.ColorMaskStack;
import org.soutalab.facet.glcompat.stacks.CowDispatch;
import org.soutalab.facet.glcompat.stacks.CowStateStack;
import org.soutalab.facet.glcompat.stacks.DepthStateStack;
import org.soutalab.facet.glcompat.stacks.FogStateStack;
import org.soutalab.facet.glcompat.stacks.IntegerStateStack;
import org.soutalab.facet.glcompat.stacks.LightModelStateStack;
import org.soutalab.facet.glcompat.stacks.LightStateStack;
import org.soutalab.facet.glcompat.stacks.LineStateStack;
import org.soutalab.facet.glcompat.stacks.MaterialStateStack;
import org.soutalab.facet.glcompat.stacks.MatrixModeStack;
import org.soutalab.facet.glcompat.stacks.PointStateStack;
import org.soutalab.facet.glcompat.stacks.PolygonStateStack;
import org.soutalab.facet.glcompat.stacks.RetainedState;
import org.soutalab.facet.glcompat.stacks.ScissorStateStack;
import org.soutalab.facet.glcompat.stacks.StackIdAllocator;
import org.soutalab.facet.glcompat.stacks.StencilStateStack;
import org.soutalab.facet.glcompat.stacks.TextureUnitBooleanStateStack;
import org.soutalab.facet.glcompat.stacks.Vec3fStack;
import org.soutalab.facet.glcompat.stacks.TextureBindingStack;
import org.soutalab.facet.glcompat.stacks.Vec4fStack;
import org.soutalab.facet.glcompat.stacks.ViewPortStateStack;
import org.soutalab.facet.glcompat.states.AlphaState;
import org.soutalab.facet.glcompat.states.BlendState;
import org.soutalab.facet.glcompat.states.ClipPlaneState;
import org.soutalab.facet.glcompat.states.Color4;
import org.soutalab.facet.glcompat.states.ImageUnitArray;
import org.soutalab.facet.glcompat.states.MaterialState;
import org.soutalab.facet.glcompat.states.ImageUnitBinding;
import org.soutalab.facet.glcompat.states.PixelStoreState;
import org.soutalab.facet.glcompat.states.TextureBinding;
import org.soutalab.facet.glcompat.states.TexEnvState;
import org.soutalab.facet.glcompat.states.TextureUnitArray;
import org.soutalab.facet.glcompat.texture.TextureStaging;
import org.soutalab.facet.glcompat.streaming.LineQuads;
import org.soutalab.facet.glcompat.ffp.VAOManager;
import org.soutalab.facet.glcompat.ffp.VertexKey;
import org.soutalab.facet.glcompat.streaming.StreamingVaos;
import org.soutalab.facet.glcompat.texture.TextureInfo;
import org.soutalab.facet.glcompat.texture.TextureInfoCache;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Matrix4fStack;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.BufferUtils;

import org.lwjgl.opengl.ARBShaderObjects;
import org.lwjgl.opengl.EXTTextureFilterAnisotropic;
import org.lwjgl.opengl.GLUtil;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;
import org.lwjgl.system.Callback;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.io.PrintStream;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.ShortBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

import static org.soutalab.facet.glcompat.Vendor.AMD;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;
import static org.soutalab.facet.glcompat.Vendor.INTEL;
import static org.soutalab.facet.glcompat.Vendor.MESA;
import static org.soutalab.facet.glcompat.Vendor.NVIDIA;

/**
 * OpenGL State Manager - Provides cached state tracking and management for Backend Renderer Actions
 *   IMPORTANT NOTE: Do NOT call open gl directly, route everything through {@link DirectGlExecutor#EXECUTOR}
 *
 * <p><b>Initialization order matters:</b> several static initializers in this class issue GL
 * queries (MAX_CLIP_PLANES, MAX_TEXTURE_UNITS, ...), so the class must not be touched until a
 * GL context exists and is current. Loading it earlier either crashes with "No current
 * context" or silently caches invalid values. Once the context is up, call
 * {@link #initialize(GLSMInitConfig)} to set up the runtime state.</p>
 */
@SuppressWarnings("unused") // Used in ASM
public class GLStateManager {

    public static void beginExitCapture(ExitState result) { ctx().exitCapture.begin(result); }
    public static boolean finishExitCapture(ExitState result) { return ctx().exitCapture.finish(result); }
    public static boolean canApplyExitState(ExitState result) { return ctx().exitCapture.canApply(result); }
    public static void applyExitState(ExitState result) { ctx().exitCapture.apply(result); }
    public static void cancelExitCapture() { ctx().exitCapture.cancel(); }
    public static boolean suspendExitCapture() {
        if (!ExitStateCapture.anyOpen()) return false;
        ctx().exitCapture.suspend();
        return true;
    }
    public static void resumeExitCapture(boolean suspended) { if (suspended) ctx().exitCapture.resume(); }
    public static void requireExitDrawState(boolean materialFromState) {
        if (ExitStateCapture.anyOpen()) ctx().exitCapture.requireDrawState(materialFromState);
    }
    public static void requireExitVertexDefaults(boolean normal, boolean texCoord, boolean color, boolean lightmap) {
        if (ExitStateCapture.anyOpen()) ctx().exitCapture.requireVertexDefaults(normal, texCoord, color, lightmap);
    }
    public static void finishExitTextureFilterSave() { ctx().exitCapture.finishTextureFilterSave(); }
    public static void finishExitTextureFilterRestore() { ctx().exitCapture.finishTextureFilterRestore(); }
    public static void failExitTextureFilter() { ctx().exitCapture.failTextureFilter(); }
    public static void requireExitTextureFilter(int texture, boolean nearest) {
        if (ExitStateCapture.anyOpen()) ctx().exitCapture.requireTextureFilter(texture, nearest);
    }
    public static int getExitPolygonOffsetWrites() { return ExitStateCapture.anyOpen() ? ctx().exitCapture.polygonOffsetWrites() : 0; }

    public static void recordExitCapability(GLContextState context, int cap, int unit) {
        if (context != null) context.exitCapture.capability(cap, unit);
    }

    public static void recordExitNormal() {
        if (ExitStateCapture.anyOpen()) ctx().exitCapture.write(ExitStateCapture.NORMAL);
    }

    public static void recordExitTexCoord(int unit) {
        if (!ExitStateCapture.anyOpen()) return;
        final ExitStateCapture capture = ctx().exitCapture;
        if (unit == 0) capture.write(ExitStateCapture.TEXCOORD);
        else capture.reject();
    }

    static void rejectExitCapture() {
        if (ExitStateCapture.anyOpen()) ctx().exitCapture.reject();
    }

    static void recordExitTextureBind(int target, int unit) {
        if (ExitStateCapture.anyOpen()) recordExitTextureBind(ctx(), target, unit);
    }

    static void recordExitTextureBind(GLContextState glCtx, int target, int unit) {
        final ExitStateCapture capture = glCtx.exitCapture;
        if (target == GL11.GL_TEXTURE_2D && unit == 0) capture.write(ExitStateCapture.TEXTURE_BINDING);
        else capture.reject();
    }

    /**
     * Called before a state change the batched TESR path cannot replay per draw, so a batch that is
     * still open has to be flushed first.
     *
     * <p>State the batch does capture (blend function, depth test, alpha test, texture binding on
     * unit 0, modelview) needs no guard; everything else does, otherwise the queued vertices would
     * be drawn under state that belongs to the next draw.</p>
     */
    public static void beforeUncapturedStateChange() {
        rejectExitCapture();
        if (BatchStateGuard.isSuspended()) return;
        if (DisplayListManager.getRecordMode() == RecordMode.COMPILE) return;
        // No drain installed (the steady modpack case): beforeChange would only
        // re-check suspension, thread and record mode inside run() and return.
        // The generation bump is the part attrib-stack restore actually reads,
        // so it stays unconditional on this path.
        if (BatchStateGuard.hasFlush()) BatchStateGuard.beforeChange();
        ctx().batchStateGeneration++;
    }

    /**
     * Guard for capability toggles the batch does not record per draw: fog, scissor, stencil,
     * colour logic, colour sum, rasterizer discard, multisampling and clip planes.
     */
    public static void beforeUncapturedCapabilityChange(int cap) {
        if (cap == GL11.GL_FOG || cap == GL11.GL_SCISSOR_TEST || cap == GL11.GL_STENCIL_TEST
            || cap == GL11.GL_COLOR_LOGIC_OP || cap == GL14.GL_COLOR_SUM || cap == GL30.GL_RASTERIZER_DISCARD
            || cap == GL13.GL_SAMPLE_ALPHA_TO_COVERAGE || cap == GL13.GL_SAMPLE_ALPHA_TO_ONE || cap == GL13.GL_SAMPLE_COVERAGE
            || ClipPlaneBooleanState.isClipPlane(cap)) {
            beforeUncapturedStateChange();
        }
    }

    /**
     * Guard for per-texture-unit capabilities. Enabling {@code GL_TEXTURE_2D} on units 0 and 1 is
     * part of the captured draw state, everything else is not.
     */
    public static void beforeUncapturedTextureUnitChange(int cap, int unit) {
        if (cap == GL11.GL_TEXTURE_2D && unit <= 1) return;
        beforeUncapturedStateChange();
    }

    public static final Logger LOGGER = LogManager.getLogger("GLSM");
    private static final Set<String> WARN_ONCE = ConcurrentHashMap.newKeySet();

    public static void warnOnce(String key, String fmt, Object... args) {
        if (!WARN_ONCE.add(key)) return;
        LOGGER.warn(fmt, args);
    }

    // Thread Checking - must be early in static init order so isMainThread() works for state initialization
     private static final Thread MainThread = Thread.currentThread();

    public static boolean isMainThread() {
        return Thread.currentThread() == MainThread;
    }

    /**
     * Records the entity, block entity and item ids of the draw being prepared. The ids only change at entity
     * boundaries; the streaming drawer turns the recorded runs into one attribute value per vertex.
     */
    public static void setEntityIds(int entity, int blockEntity, int item) {
        if (!isMainThread()) return;
        final GLContextState glCtx = ctx();
        final long ids = InstancedAttribs.packEntityInfo(entity, blockEntity, item);
        if (ids == glCtx.entityIds) return;
        // Multi-entity id runs are recorded by the tessellator owner through
        // TessellatorEntityIds.onIdsChanged(ITessellatorData, ...); this entry point
        // only tracks the current packed ids (single-entity draws read them via
        // flushEntityIds). The pack executor wires its tessellator in S5.
        glCtx.entityIds = ids;
        glCtx.dirtyEntityIdsAttrib = true;
    }

    /**
     * Writes the recorded ids as the per-vertex attribute for draws that do not carry them in their buffer.
     * Such draws cover a single entity, so the current value applies to every vertex.
     */
    public static void flushEntityIds(GLContextState glCtx) {
        if (!glCtx.dirtyEntityIdsAttrib || glCtx.activeProgram == 0) return;
        final ImmediateExtendedAttribHandler handler = GLSMHooks.immediateExtendedHandler;
        if (handler == null || !handler.wantsEntityIds()) return;
        final long ids = glCtx.entityIds;
        EXECUTOR.vertexAttrib4f(ImmediateExtendedAttribHandler.LOC_ENTITY_IDS,
            InstancedAttribs.normalizedId(ids, 0), InstancedAttribs.normalizedId(ids, 16),
            InstancedAttribs.normalizedId(ids, 32), 0.0f);
        glCtx.dirtyEntityIdsAttrib = false;
    }

     static GLSMInitConfig initConfig;

    public static GlCapabilities capabilities = GlCapabilities.EMULATED_GL33;

    static final CopyOnWriteArrayList<GLContextState> registeredContexts = new CopyOnWriteArrayList<>();
    private static volatile GLContextState primaryContext;
    private static GLContextState mainCtx;
    private static final ThreadLocal<GLContextState> tlWorkerContext = new ThreadLocal<>();
    private static final ThreadLocal<Long> tlBoundContextHandle = new ThreadLocal<>();
    private static final IdentityHashMap<Object, GLContextState> drawableContexts = new IdentityHashMap<>();
    private static volatile boolean workerContextsActive;
    private static int workerContextCount;

    /**
     * Sets how many samples the fixed-function fragment shader takes per atlas texel. Only powers of two up to
     * sixteen are meaningful; anything else is a caller bug.
     *
     * @return the previous setting, so the caller can restore it
     */
    public static int setTextureSupersamplingSamples(int samples) {
        if (samples < 1 || samples > 16 || (samples & (samples - 1)) != 0) {
            throw new IllegalArgumentException("Texture supersampling requires 1, 2, 4, 8, or 16 samples");
        }
        final GLContextState glCtx = ctx();
        final int previous = glCtx.textureSupersamplingSamples;
        if (previous != samples) {
            beforeUncapturedStateChange();
            glCtx.textureSupersamplingSamples = samples;
        }
        return previous;
    }

    /** Records the texel gutter of an atlas so the fragment shader can keep sampling inside a sprite. */
    public static void markTextureAsAtlas(int texture, int gutter) {
        if (texture <= 0) return;
        final TextureInfo info = TextureInfoCache.INSTANCE.getInfo(texture);
        if (info.getAtlasGutter() != gutter) {
            beforeUncapturedStateChange();
            info.setAtlasGutter(gutter);
        }
    }

    public static GLContextState ctx() {
        if (Thread.currentThread() == MainThread) {
            final GLContextState current = mainCtx;
            return current != null ? current : (mainCtx = primaryContext());
        }
        if (!workerContextsActive) return primaryContext();
        final GLContextState current = tlWorkerContext.get();
        return current != null ? current : primaryContext();
    }

    static GLContextState primaryContext() {
        GLContextState primary = primaryContext;
        if (primary != null) return primary;
        synchronized (GLStateManager.class) {
            primary = primaryContext;
            if (primary == null) {
                primary = createContext(created -> primaryContext = created);
            }
        }
        return primary;
    }

    private static GLContextState newContext() {
        synchronized (GLStateManager.class) {
            return createContext(created -> {});
        }
    }

    /**
     * Creates, registers and initializes one context; caller holds the class lock.
     * {@code publish} runs after construction and before registration/init, so the
     * primary context is visible through its field while {@code init()} runs.
     */
    private static GLContextState createContext(Consumer<GLContextState> publish) {
        StackIdAllocator.beginContext();
        try {
            final GLContextState created = new GLContextState();
            publish.accept(created);
            registeredContexts.add(created);
            created.init();
            return created;
        } finally {
            StackIdAllocator.endContext();
        }
    }

    private static void requireContextToken(Object contextToken) {
        if (contextToken == null) throw new IllegalArgumentException("contextToken must not be null");
    }

    /** Seeds a fresh drawable context's viewport/scissor from the current context's size. */
    private static void seedViewportFromCurrent(GLContextState target) {
        if (!target.viewportInitialized) {
            final int width = ctx().viewportState.width;
            final int height = ctx().viewportState.height;
            target.viewportState.setViewPort(0, 0, width, height);
            target.scissorState.setScissor(0, 0, width, height);
            target.viewportInitialized = true;
        }
    }

    /** Records the bound native handle and replays state when the thread binding moved. */
    private static void finishBind(long nativeHandle, GLContextState target) {
        tlBoundContextHandle.set(nativeHandle);
        if (bindThreadContext(target)) replayStateToBackend();
    }

    private static boolean bindThreadContext(GLContextState target) {
        final GLContextState previous = tlWorkerContext.get();
        if (Thread.currentThread() == MainThread) mainCtx = target;
        if (previous == target) return false;
        synchronized (GLStateManager.class) {
            if (previous == null) workerContextCount++;
            if (target == null) workerContextCount--;
            workerContextsActive = workerContextCount != 0;
        }
        if (target == null) tlWorkerContext.remove();
        else tlWorkerContext.set(target);
        return true;
    }

    static GLContextState enterWorkerContext() {
        if (tlWorkerContext.get() != null) {
            throw new IllegalStateException("Thread " + Thread.currentThread() + " already has a GL context");
        }
        final GLContextState created = newContext();
        if (EXECUTOR.hasContext()) initializeDrawableResources(created);
        bindThreadContext(created);
        return created;
    }

    static void exitWorkerContext() {
        final GLContextState current = tlWorkerContext.get();
        if (current != null) {
            registeredContexts.remove(current);
            bindThreadContext(null);
        }
    }

    private static GLContextState contextFor(Object drawable) {
        synchronized (GLStateManager.class) {
            GLContextState state = drawableContexts.get(drawable);
            if (state == null) {
                state = newContext();
                drawableContexts.put(drawable, state);
            }
            return state;
        }
    }

    /**
     * The {@code angelica.disableGlCache} switch over its raw property value,
     * resolved through the tree's switch grammar ({@link DebugProps}) so
     * {@code =1} and a padded {@code " true "} bypass the GL state cache as
     * asked instead of raw {@code Boolean.parseBoolean} silently reading them
     * as off and leaving the cache on. Unset/unrecognised values stay off.
     */
    static boolean disableGlCache(String raw) {
        return DebugProps.parse(raw, false);
    }

    public static boolean BYPASS_CACHE = disableGlCache(System.getProperty("angelica.disableGlCache"));
    // Software stack depths for FFP emulation
    public static final int MAX_ATTRIB_STACK_DEPTH = 32;
    public static final int RETAINED_SLOT = MAX_ATTRIB_STACK_DEPTH;
    public static final int STATE_SLOTS = MAX_ATTRIB_STACK_DEPTH + 1;
    public static final int MAX_MODELVIEW_STACK_DEPTH = 32 + 2;
    public static final int MAX_PROJECTION_STACK_DEPTH = 4;
    public static final int MAX_TEXTURE_STACK_DEPTH = 4;
    public static final int MAX_COLOR_STACK_DEPTH = 4;
    public static final int MAX_CLIP_PLANES = 8;
    /**
     * Indexed uniform and shader storage buffer binding slots tracked per context. Queries beyond this range are
     * answered by the driver.
     */
    public static final int INDEXED_BUFFER_SLOTS = 64;
    public static final int MAX_TEXTURE_UNITS = EXECUTOR.getInteger(GL20.GL_MAX_TEXTURE_IMAGE_UNITS);
    /** Fixed-function texture units the FFP shader consumes; larger unit counts fall back to the core profile. */
    public static final int MAX_LEGACY_TEXTURE_UNITS = Math.min(VertexKey.MAX_UNITS, MAX_TEXTURE_UNITS);
    /** Client-side texture coordinate units: every accepted unit owns a conventional texture coordinate slot. */
    public static final int MAX_TEXTURE_COORDS = Math.min(VAOManager.TEX_COORD_UNITS, MAX_TEXTURE_UNITS);

    public static final GLFeatureSet HAS_MULTIPLE_SET = new GLFeatureSet();

    /** Widest GL state query GLSM answers into a caller-provided array (a 4x4 matrix). */
    static final int ARRAY_QUERY_SCRATCH_SIZE = 16;

    /**
     * Direct-memory scratch for the array query overloads. The backend hands the buffer straight to the
     * driver, so these must not be heap buffers: a heap buffer has no stable native address, and the
     * driver then writes through a null pointer.
     */
    private static final IntBuffer ARRAY_QUERY_INT_SCRATCH = BufferUtils.createIntBuffer(ARRAY_QUERY_SCRATCH_SIZE);
    static final FloatBuffer ARRAY_QUERY_FLOAT_SCRATCH = BufferUtils.createFloatBuffer(ARRAY_QUERY_SCRATCH_SIZE);

    // Generation counters for FFP uniform dirty tracking. Bumped when the corresponding GLSM state changes.
    // Per-matrix-mode generation counters — avoids re-uploading all matrices when only one mode changed

    // Deferred vertex attribute upload flags — set when state changes, flushed before draw

    /** Flush deferred vertex attribute uploads. Called before draw to ensure default attrib values are current. */

    public static Vec3fStack getNormalStack() {
        return ctx().normalStack;
    }

    public static Vec4fStack getTexCoordStack() {
        return ctx().texCoordStack;
    }

    public static ShaderManager getFfp() {
        return ctx().ffp;
    }

    public static VAOManager getVaoManager() {
        return ctx().vaos;
    }

    public static VAOManager.Attrib getVertexAttrib(int index) {
        return ctx().vaos.attrib(index);
    }

    public static StreamingVaos getStreamingVaos() {
        return ctx().streamingVaos;
    }

    public static float getLastBrightnessX() {
        return ctx().lastBrightnessX;
    }

    public static float getLastBrightnessY() {
        return ctx().lastBrightnessY;
    }

    // Highest texture unit index that has ever had a non-zero binding; limits onDeleteTexture scan range
    // Lock guard for texture bind callback (prevents recursion from RenderSystem.bindTextureToUnit)
    static boolean lockBindCallback;

     private static Vendor VENDOR;

    // This setting varies depending on driver, so it gets queried at runtime
    public static int DEFAULT_DRAW_BUFFER = 0x0405; // GL_BACK
    /**
     * Largest point size the driver accepts, queried once at init. Read through {@link #maxPointSize()} so a
     * caller that runs before {@code init} still sees a real value instead of the initial NaN.
     */
    private static float maxPointSize = Float.NaN;

    private static Thread CurrentThread = MainThread;
      private static boolean runningSplash = true;

    private static volatile boolean splashComplete = false;
    // Set by markSplashComplete(): the next frame on the owning context must re-seed the
    // driver with the full cached state (see DirectGlExecutor.onFrameBegin / replayStateToBackend).
    private static volatile boolean stateSeedPending = false;

    public static boolean takeStateSeedPending() {
        final boolean pending = stateSeedPending;
        stateSeedPending = false;
        return pending;
    }
      private static Thread drawableGLHolder = MainThread;
     private static Object drawableGL = null;
    private static Object displayContextToken;
    /** Token standing for the primary (display) context when a caller passes none. */
    public static final Object DISPLAY_TOKEN = new Object();
    private static long displayContextHandle;
    private static long boundDisplayContextHandle;

    public static boolean isCachingEnabled() {
        if (splashComplete) return true;
        return Thread.currentThread() == drawableGLHolder || tlWorkerContext.get() != null;
    }

    /**
     * Whether the splash phase is over. Past that point only one GL context
     * exists, so state access no longer needs locking.
     */
    public static boolean isSplashComplete() {
        return splashComplete;
    }


    static final String TEXTURE = "texture";
    static final String TEXTURE_RENAMED = "gtexture";


    static <T extends CowStateStack<?>> T mod(T stack) {
        stack.beforeModify();
        return stack;
    }

    // Line width range queried at init from GL_ALIASED_LINE_WIDTH_RANGE
    static float lineWidthMin = 1.0f;
    static float lineWidthMax = 1.0f;
    // The driver cannot draw wide lines (Mesa forward-compat), so FFP widens them from LineQuads in the vertex shader
    public static boolean wideLineEmulationEnabled = false;
    /**
     * Set per draw call: true when the current draw is a line primitive with GL_LINE_STIPPLE
     * enabled. Read by {@link org.soutalab.facet.glcompat.ffp.VertexKey} and
     * {@link org.soutalab.facet.glcompat.ffp.FragmentKey}; also switches the provoking
     * vertex convention so flat varyings come from each segment's first vertex.
     */
    public static boolean lineStippleActive = false;

    static final MethodHandle MAT4_STACK_CURR_DEPTH = lookupMatrixStackCurrDepth();

    private static MethodHandle lookupMatrixStackCurrDepth() {
        try {
            final Field curr = Matrix4fStack.class.getDeclaredField("curr");
            curr.setAccessible(true);
            return MethodHandles.lookup().unreflectGetter(curr);
        } catch (NoSuchFieldException | IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }
    public static int getDefaultVAO() {
        return ctx().defaultVAO;
    }

    public static void reset() {
        final GLContextState glCtx = ctx();
        glCtx.exitCapture.cancel();
        runningSplash = true;
        glCtx.attribDepth = 0;
        glCtx.retainedOwner = null;
        Arrays.fill(glCtx.attribSets, null);
        Arrays.fill(glCtx.modifiedCount, 0);

        for (IStateStack<?> stack : glCtx.allStacks) {
            ((CowStateStack<?>) stack).drain();
        }

        glCtx.modelViewMatrix.clear();
        glCtx.projectionMatrix.clear();
        glCtx.vaos.reset(glCtx.boundVAO);
    }


    public static class GLFeatureSet extends IntOpenHashSet {

        private static final long serialVersionUID = 8558779940775721010L;

        public GLFeatureSet addFeature(int feature) {
            super.add(feature);
            return this;
        }

    }

    public static void initialize(GLSMInitConfig config) {
        applyInitConfig(config);
        preInit(config.getDisplayWidth(), config.getDisplayHeight());
        init(config.getPostInitCallback());
    }

    /**
     * Applies the host integration config without touching the GL context. {@link #initialize} calls
     * this first; the SDL integration harness uses it directly because that environment cannot resolve
     * the LWJGL2 capability shim that {@code preInit} needs.
     */
    static void applyInitConfig(GLSMInitConfig config) {
        initConfig = config;
    }

    /**
     * Installs the immediate-mode direct drawer on the host config without touching the GL
     * context (the C1(b) wiring seat, DECODERS ruling as disposed by ruling item 25 section
     * 3.2): when no config exists yet, a drawer-only config is applied; when a config exists
     * without a drawer, it is rebuilt with every other host setting preserved and only the
     * drawer filled in. Idempotent: a config that already carries a drawer is left untouched.
     */
    public static void installDirectDrawer(java.util.function.Consumer<org.soutalab.facet.glcompat.gtnh.client.renderer.DirectTessellator> drawer) {
        final GLSMInitConfig config = initConfig;
        if (config != null && config.getDirectDrawer() != null) {
            return;
        }
        if (config == null) {
            applyInitConfig(GLSMInitConfig.builder().directDrawer(drawer).build());
            return;
        }
        applyInitConfig(GLSMInitConfig.builder()
                .lwjglDebug(config.isLwjglDebug())
                .noErrorChecks(config.isNoErrorChecks())
                .streamingUploadStrategy(config.getStreamingUploadStrategy())
                .framebufferSupported(config.isFramebufferSupported())
                .fboEnabled(config.isFboEnabled())
                .directDrawer(drawer)
                .streamingDrawerDestroy(config.getStreamingDrawerDestroy())
                .displaySize(config.getDisplayWidth(), config.getDisplayHeight())
                .postInitCallback(config.getPostInitCallback())
                .gpuCommandRecorder(config.getGpuCommandRecorder())
                .build());
    }

    static void recordGpuCommand(GpuCommandType type, int operand0, int operand1) {
        recordGpuCommand(type, GpuCommandPhase.ISSUED, operand0, operand1);
    }

    static void recordGpuCommand(GpuCommandType type, GpuCommandPhase phase, int operand0, int operand1) {
        final GLSMInitConfig config = initConfig;
        if (config == null) {
            return;
        }
        final GpuCommandRecorder recorder = config.getGpuCommandRecorder();
        if (recorder != null) {
            final boolean cacheTrusted = isGpuDiagnosticCacheTrusted();
            recorder.record(
                type,
                phase,
                GpuCommandDiagnostics.trustedValue(cacheTrusted, ctx().activeProgram),
                GpuCommandDiagnostics.trustedValue(cacheTrusted, ctx().drawFramebuffer),
                operand0,
                operand1
            );
        }
    }

    /**
     * Polls prior GPU fences without waiting and inserts a completion checkpoint for a submitted command.
     *
     * @param type command or semantic pass boundary associated with the checkpoint
     */
    public static void gpuCheckpoint(GpuCommandType type) {
        final GLSMInitConfig config = initConfig;
        if (config == null) {
            return;
        }
        final GpuCommandRecorder recorder = config.getGpuCommandRecorder();
        if (recorder != null) {
            GpuCheckpointTracker.checkpoint(recorder, type.code());
        }
    }

    static int packDimensions(int width, int height) {
        return (width & 0xFFFF) << 16 | height & 0xFFFF;
    }

    static int getBoundTextureForGpuDiagnostics() {
        if (!hasGpuCommandRecorder() || !isGpuDiagnosticCacheTrusted()) {
            return GpuCommandDiagnostics.UNKNOWN;
        }
        return getBoundTexture();
    }

    /**
     * Reports whether a recorder is installed, which is the precondition for every command-metadata value the upload
     * paths compute. Skipping the probe when diagnostics are off also keeps them independent of the capability facade,
     * which the SDL integration harness cannot load.
     */
    private static boolean hasGpuCommandRecorder() {
        final GLSMInitConfig config = initConfig;
        return config != null && config.getGpuCommandRecorder() != null;
    }

    static boolean isGpuDiagnosticCacheTrusted() {
        return GpuCommandDiagnostics.isCacheTrusted(
            isCachingEnabled(),
            BYPASS_CACHE,
            capabilities,
            capabilities
        );
    }

    /** Multi-value pnames answered from tracked state, registered into {@link #HAS_MULTIPLE_SET} by {@link #preInit}. */
    private static final int[] MULTI_VALUE_PNAMES = {
        GL11.GL_ACCUM_CLEAR_VALUE, GL14.GL_BLEND_COLOR, GL11.GL_COLOR_CLEAR_VALUE, GL11.GL_COLOR_WRITEMASK,
        GL11.GL_CURRENT_COLOR, GL11.GL_CURRENT_NORMAL, GL11.GL_CURRENT_RASTER_COLOR, GL11.GL_CURRENT_RASTER_POSITION,
        GL11.GL_CURRENT_RASTER_TEXTURE_COORDS, GL11.GL_CURRENT_TEXTURE_COORDS, GL11.GL_DEPTH_RANGE, GL14.GL_POINT_DISTANCE_ATTENUATION,
        GL11.GL_FOG_COLOR, GL11.GL_LIGHT_MODEL_AMBIENT, GL11.GL_LINE_WIDTH_RANGE, GL11.GL_MAP1_GRID_DOMAIN,
        GL11.GL_MAP2_GRID_DOMAIN, GL11.GL_MAP2_GRID_SEGMENTS, GL11.GL_MAX_VIEWPORT_DIMS, GL11.GL_MODELVIEW_MATRIX,
        GL11.GL_POINT_SIZE_RANGE, GL11.GL_POLYGON_MODE, GL11.GL_PROJECTION_MATRIX, GL11.GL_SCISSOR_BOX,
        GL11.GL_TEXTURE_ENV_COLOR, GL11.GL_TEXTURE_MATRIX, GL11.GL_VIEWPORT,
    };

    static void preInit(int displayWidth, int displayHeight) {
        capabilities = GlCapabilities.EMULATED_GL33;
        for (final int pname : MULTI_VALUE_PNAMES) {
            HAS_MULTIPLE_SET.addFeature(pname);
        }

        if (displayWidth > 0 && displayHeight > 0) {
            // After Display.create(), viewport is (0, 0, width, height)
            mod(ctx().viewportState).setViewPort(0, 0, displayWidth, displayHeight);
            mod(ctx().scissorState).setScissor(0, 0, displayWidth, displayHeight);
        }
    }

    static void init(Runnable initCallback) {
        RenderSystem.initRenderer();

        DEFAULT_DRAW_BUFFER = EXECUTOR.getInteger(GL11.GL_DRAW_BUFFER);

        final String glVendor = EXECUTOR.getString(GL11.GL_VENDOR);
        // Locale.ROOT: the vendor names are ASCII, and a locale-sensitive
        // lowercase misses them (tr-TR turns "Intel" into "ıntel"), filing
        // every vendor as UNKNOWN (MO-3).
        VENDOR = Vendor.getVendor(glVendor.toLowerCase(Locale.ROOT));

        // Keep the driver aligned with the cached all-ones defaults. The driver clamps these masks to the
        // stencil width of whichever framebuffer is current when a draw occurs.
        EXECUTOR.stencilFunc(ctx().stencilState.getFuncFront(), ctx().stencilState.getRefFront(), ctx().stencilState.getValueMaskFront());
        EXECUTOR.stencilMask(ctx().stencilState.getWriteMaskFront());

        final FloatBuffer lwRange = BufferUtils.createFloatBuffer(16);
        EXECUTOR.getFloat(GL12.GL_ALIASED_LINE_WIDTH_RANGE, lwRange);
        lineWidthMin = lwRange.get(0);
        lineWidthMax = lwRange.get(1);
        final float queriedMax = lineWidthMax;
        probeAcceptedLineWidthMax(queriedMax);
        wideLineEmulationEnabled = lineWidthMax <= 1.0f;
        if (wideLineEmulationEnabled) {
            LOGGER.info("GL line width: aliased range [{}, {}], probe at {} rejected, native [{}, {}], line quads widen ({}, {}]", lineWidthMin, queriedMax, queriedMax, lineWidthMin, lineWidthMax, lineWidthMax, queriedMax);
        } else {
            LOGGER.info("GL line width: aliased range [{}, {}], probe at {} accepted, native [{}, {}]", lineWidthMin, queriedMax, queriedMax, lineWidthMin, lineWidthMax);
        }

        // Sync default vertex attribs with GLSM cache initial values.
        EXECUTOR.vertexAttrib4f(1, 1.0f, 1.0f, 1.0f, 1.0f);    // COLOR = white
        EXECUTOR.vertexAttrib3f(4, 0.0f, 0.0f, 1.0f);          // NORMAL = +Z

        if (BYPASS_CACHE) {
            LOGGER.info("GLStateManager cache bypassed");
        }
        initDebugOutputIfRequested();

        final GLContextState glCtx = ctx();
        glCtx.defaultVAO = EXECUTOR.genVertexArrays();
        displayContextHandle = EXECUTOR.getContextHandle();
        if (boundDisplayContextHandle == 0) boundDisplayContextHandle = displayContextHandle;
        EXECUTOR.bindVertexArray(glCtx.defaultVAO);
        glCtx.boundVAO = glCtx.defaultVAO;
        glCtx.vaos.init(glCtx.defaultVAO);
        if (initCallback != null) {
            initCallback.run();
        }

        maxPointSize();

        // Drain any pending GL errors from initialization. In core profile, some legacy queries may generate GL_INVALID_ENUM. The splash thread inherits the
        // DrawableGL context and its error state, so stale errors here would cause SplashProgress.checkGLError() to fail.
        drainInitErrors();
    }

    /** Clears the pending GL error queue without logging; the probe paths poll it as a verdict channel. */
    private static void drainGlErrors() {
        while (EXECUTOR.getError() != GL11.GL_NO_ERROR) {}
    }

    private static void drainInitErrors() {
        int err;
        while ((err = EXECUTOR.getError()) != 0) {
            LOGGER.debug("Drained GL error 0x{} during init", Integer.toHexString(err));
        }
    }

    /**
     * Narrows {@link #lineWidthMax} to the widest line width the driver actually accepts when the
     * queried range claims more than 1.0 (Mesa forward-compat rejects wider), restoring 1.0 after.
     */
    private static void probeAcceptedLineWidthMax(float queriedMax) {
        if (lineWidthMax <= 1.0f) {
            return;
        }
        drainGlErrors();
        if (!lineWidthAccepted(lineWidthMax)) {
            // Bisect [1.0, queriedMax] for the widest width the driver takes.
            float lo = 1.0f, hi = queriedMax;
            while (hi - lo > 0.01f) {
                final float mid = (lo + hi) * 0.5f;
                if (lineWidthAccepted(mid)) {
                    lo = mid;
                } else {
                    hi = mid;
                }
            }
            lineWidthMax = lo;
        }
        EXECUTOR.lineWidth(1.0f);
        drainGlErrors();
    }

    private static boolean lineWidthAccepted(float width) {
        drainGlErrors();
        EXECUTOR.lineWidth(width);
        return EXECUTOR.getError() == GL11.GL_NO_ERROR;
    }

    private static void initDebugOutputIfRequested() {
        if (initConfig == null || !(initConfig.isLwjglDebug() || CaptureGate.enabledAtStartup())) {
            return;
        }
        if (initConfig.isLwjglDebug()) {
            LOGGER.info("LWJGL debug context requested; installing synchronous high-severity driver output");
            GLDebug.setupDebugMessageCallback();
        }
        GLDebug.initDebugState();
        GLDebug.debugMessage("Facet Debug Annotator Initialized");
    }

    public static void assertMainThread() {
        if (Thread.currentThread() != CurrentThread && !runningSplash) {
            LOGGER.info("Call from not the Current Thread! - " + Thread.currentThread().getName() + " Current thread: " + CurrentThread.getName());
        }
    }

    public static void requireContext(String call) {
        if (Thread.currentThread() == MainThread || Thread.currentThread() == drawableGLHolder
            || tlWorkerContext.get() != null) return;
        throw new IllegalStateException(call + " on thread " + Thread.currentThread().getName() + ", which has no GL context");
    }

    public static boolean shouldBypassCache() {
        // Bypass cache when not using the main DrawableGL context
        return BYPASS_CACHE || !isCachingEnabled();
    }

    /**
     * Returns true if we should use DSA for texture operations. DSA relies on cached texture bindings, which aren't tracked when caching is disabled. Also,
     * proxy textures are special query textures that shouldn't use DSA.
     */
    static boolean shouldUseDSA(int target) {
        if (!isCachingEnabled()) return false;
        // Proxy textures are for capability queries, not real textures
        return target != GL11.GL_PROXY_TEXTURE_1D && target != GL11.GL_PROXY_TEXTURE_2D && target != GL12.GL_PROXY_TEXTURE_3D;
    }


    /**
     * Whether the pname is an enable capability tracked by {@link #glIsEnabled}. Compatibility
     * GL allows querying enable caps through glGetInteger/glGetFloat, but the core-profile
     * backend rejects them; legacy mods (e.g. OreLib OpenGlState, issue #41) query caps this
     * way, so the glGet* variants answer from tracked state instead of forwarding.
     */
    public static boolean isEnableCap(int pname) {
        if (ClipPlaneBooleanState.isClipPlane(pname)) return true;
        return switch (pname) {
            case GL11.GL_ALPHA_TEST, GL11.GL_AUTO_NORMAL, GL11.GL_BLEND, GL11.GL_COLOR_MATERIAL,
                    GL11.GL_COLOR_LOGIC_OP, GL14.GL_COLOR_SUM, GL11.GL_CULL_FACE, GL11.GL_DEPTH_TEST, GL11.GL_DITHER,
                    GL11.GL_FOG, GL11.GL_INDEX_LOGIC_OP, GL11.GL_LIGHTING, GL11.GL_LIGHT0,
                    GL11.GL_LIGHT1, GL11.GL_LIGHT2, GL11.GL_LIGHT3, GL11.GL_LIGHT4, GL11.GL_LIGHT5,
                    GL11.GL_LIGHT6, GL11.GL_LIGHT7, GL11.GL_LINE_SMOOTH, GL11.GL_LINE_STIPPLE,
                    GL11.GL_MAP1_COLOR_4, GL11.GL_MAP1_INDEX, GL11.GL_MAP1_NORMAL,
                    GL11.GL_MAP1_TEXTURE_COORD_1, GL11.GL_MAP1_TEXTURE_COORD_2,
                    GL11.GL_MAP1_TEXTURE_COORD_3, GL11.GL_MAP1_TEXTURE_COORD_4,
                    GL11.GL_MAP1_VERTEX_3, GL11.GL_MAP1_VERTEX_4, GL11.GL_MAP2_COLOR_4,
                    GL11.GL_MAP2_INDEX, GL11.GL_MAP2_NORMAL, GL11.GL_MAP2_TEXTURE_COORD_1,
                    GL11.GL_MAP2_TEXTURE_COORD_2, GL11.GL_MAP2_TEXTURE_COORD_3,
                    GL11.GL_MAP2_TEXTURE_COORD_4, GL11.GL_MAP2_VERTEX_3, GL11.GL_MAP2_VERTEX_4,
                    GL13.GL_MULTISAMPLE, GL11.GL_NORMALIZE, GL11.GL_POINT_SMOOTH,
                    GL20.GL_POINT_SPRITE, GL11.GL_POLYGON_OFFSET_POINT, GL11.GL_POLYGON_OFFSET_LINE,
                    GL11.GL_POLYGON_OFFSET_FILL, GL11.GL_POLYGON_SMOOTH, GL11.GL_POLYGON_STIPPLE,
                    GL12.GL_RESCALE_NORMAL, GL13.GL_SAMPLE_ALPHA_TO_COVERAGE,
                    GL13.GL_SAMPLE_ALPHA_TO_ONE, GL13.GL_SAMPLE_COVERAGE, GL11.GL_SCISSOR_TEST,
                    GL11.GL_STENCIL_TEST, GL11.GL_TEXTURE_1D, GL11.GL_TEXTURE_2D,
                    GL12.GL_TEXTURE_3D, GL13.GL_TEXTURE_CUBE_MAP, GL11.GL_TEXTURE_GEN_S, GL11.GL_TEXTURE_GEN_T,
                    GL11.GL_TEXTURE_GEN_R, GL11.GL_TEXTURE_GEN_Q, GL20.GL_VERTEX_PROGRAM_TWO_SIDE,
                    // Client array enables answer through VAOManager's conventional slot table, which is the
                    // only record of them the core profile keeps.
                    GL11.GL_VERTEX_ARRAY, GL11.GL_NORMAL_ARRAY, GL11.GL_COLOR_ARRAY, GL11.GL_INDEX_ARRAY,
                    GL11.GL_TEXTURE_COORD_ARRAY, GL11.GL_EDGE_FLAG_ARRAY, GL14.GL_SECONDARY_COLOR_ARRAY,
                    GL14.GL_FOG_COORDINATE_ARRAY -> true;
            default -> false;
        };
    }


    /**
     * Answers the depth or stencil attachment size of the current draw framebuffer. Both legacy
     * {@code GL_DEPTH_BITS} and {@code GL_STENCIL_BITS} are gone from the core profile, so the size comes
     * from the framebuffer attachment query: the default framebuffer answers through its
     * {@code GL_DEPTH} or {@code GL_STENCIL} attachment point, and a named framebuffer answers the depth
     * or stencil attachment, reporting 0 when that attachment is absent.
     */
    static int drawFramebufferAttachmentSize(boolean stencil) {
        final int sizePname = stencil ? GL30.GL_FRAMEBUFFER_ATTACHMENT_STENCIL_SIZE : GL30.GL_FRAMEBUFFER_ATTACHMENT_DEPTH_SIZE;
        if (ctx().drawFramebuffer == 0) {
            return EXECUTOR.getFramebufferAttachmentParameteri(GL30.GL_DRAW_FRAMEBUFFER, stencil ? GL11.GL_STENCIL : GL11.GL_DEPTH, sizePname);
        }
        final int attachment = stencil ? GL30.GL_STENCIL_ATTACHMENT : GL30.GL_DEPTH_ATTACHMENT;
        final int objectType = EXECUTOR.getFramebufferAttachmentParameteri(GL30.GL_DRAW_FRAMEBUFFER, attachment, GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
        if (objectType == GL11.GL_NONE) {
            return 0;
        }
        return EXECUTOR.getFramebufferAttachmentParameteri(GL30.GL_DRAW_FRAMEBUFFER, attachment, sizePname);
    }


    /** Writes the {@code width} tracked elements of a vector pname, capped by the caller array length. */
    static void copyTrackedVector(int pname, int width, int[] params) {
        final IntBuffer scratch = ARRAY_QUERY_INT_SCRATCH;
        scratch.clear();
        glGetInteger(pname, scratch);
        scratch.get(0, params, 0, Math.min(width, params.length));
    }

    /**
     * Answers a pname the driver owns. GL writes to native memory, so the answer goes through a direct
     * scratch that is cleared first: the elements past the pname's own width read as zero instead of
     * what an earlier query left behind.
     */
    static void queryDriverVector(int pname, int[] params) {
        final IntBuffer scratch = params.length <= ARRAY_QUERY_SCRATCH_SIZE
            ? ARRAY_QUERY_INT_SCRATCH
            : BufferUtils.createIntBuffer(params.length);
        scratch.clear();
        zeroScratch(scratch);
        EXECUTOR.getInteger(pname, scratch);
        scratch.get(0, params, 0, params.length);
    }


    private static void zeroScratch(IntBuffer scratch) {
        for (int i = 0; i < scratch.capacity(); i++) {
            scratch.put(i, 0);
        }
    }

    /**
     * Converts a cached light or material vector to the integer flavour of {@code glGetLight}/{@code glGetMaterial}.
     * Color components use the fixed-point scale the driver reports; the remaining values round to nearest.
     */
    static void putLightingInts(FloatBuffer values, int pname, boolean material, IntBuffer params) {
        final int count = switch (pname) {
            case GL11.GL_AMBIENT, GL11.GL_DIFFUSE, GL11.GL_SPECULAR -> 4;
            case GL11.GL_EMISSION -> material ? 4 : 0;
            case GL11.GL_COLOR_INDEXES -> material ? 3 : 0;
            case GL11.GL_SHININESS -> material ? 1 : 0;
            case GL11.GL_POSITION -> material ? 0 : 4;
            case GL11.GL_SPOT_DIRECTION -> material ? 0 : 3;
            case GL11.GL_SPOT_EXPONENT, GL11.GL_SPOT_CUTOFF, GL11.GL_CONSTANT_ATTENUATION, GL11.GL_LINEAR_ATTENUATION,
                 GL11.GL_QUADRATIC_ATTENUATION -> material ? 0 : 1;
            default -> 0;
        };
        final boolean color = count == 4 && pname != GL11.GL_POSITION;
        final int pos = params.position();
        for (int i = 0; i < count; i++) {
            params.put(pos + i, convertLightingValue(values.get(i), color, material));
        }
    }


    private static int convertLightingValue(float value, boolean color, boolean material) {
        if (color) {
            return LegacyQueries.floatToInt(value);
        }
        return material ? LegacyQueries.lround(value) : (int) value;
    }

    static void widenFromFloat(int pname, DoubleBuffer params, int count) {
        final FloatBuffer scratch = ctx().queryScratch;
        scratch.clear();
        glGetFloat(pname, scratch);
        final int pos = params.position();
        for (int i = count - 1; i >= 0; i--) {
            params.put(pos + i, scratch.get(i));
        }
    }


    /**
     * Largest point size the driver accepts, used while the tracked {@code GL_POINT_SIZE_MAX} is still NaN.
     * The result is cached in a static field rather than {@link org.soutalab.facet.glcompat.states.PointState}
     * so a query does not make the value part of the pushable point state. A caller that runs before
     * {@code init} issues the query itself.
     */
    static float maxPointSize() {
        if (Float.isNaN(maxPointSize)) {
            final FloatBuffer range = ctx().queryScratch;
            range.clear();
            float smooth = 0.0f;
            if (!RenderSystem.isGLES()) {
                EXECUTOR.getFloat(GL11.GL_POINT_SIZE_RANGE, range);
                smooth = range.get(1);
            }
            EXECUTOR.getFloat(GL12.GL_ALIASED_POINT_SIZE_RANGE, range);
            maxPointSize = Math.max(smooth, range.get(1));
        }
        return maxPointSize;
    }


    static void postVanillaBlendChange() {
    }

    static boolean snapshotVanillaBlendFunc() {
        // The vanilla-blend snapshot existed to feed the host pipeline's blend-change
        // event, which has no consumer in facet; the snapshot never engages.
        return false;
    }

    static void postVanillaBlendChangeIfMoved(boolean snapshotted) {
        if (!snapshotted) {
            return;
        }
        final BlendState after = ctx().blendState.readEffective(ctx().vanillaBlendAfter);
        if (ctx().blendMode.isEffectivelyEnabled() != ctx().vanillaBlendEnabledBefore
            || after.getSrcRgb() != ctx().vanillaBlendBefore.getSrcRgb()
            || after.getDstRgb() != ctx().vanillaBlendBefore.getDstRgb()
            || after.getSrcAlpha() != ctx().vanillaBlendBefore.getSrcAlpha()
            || after.getDstAlpha() != ctx().vanillaBlendBefore.getDstAlpha()) {
            postVanillaBlendChange();
        }
    }

    /** Returns the blend enable value requested by vanilla for the current draw. */

    /** Copies the blend function requested by vanilla into {@code out}. */

    /** Returns the depth-write mask requested by vanilla for the current draw. */

    /** Returns the alpha-test enable value requested by vanilla for the current draw. */

    /** Copies the alpha-test function requested by vanilla into {@code out}. */

    private static int foreignDrawDepth;

    /** Marks the beginning of a renderer that may issue raw GL state changes. */
    public static void beginForeignDraw() {
        foreignDrawDepth++;
    }

    /** Marks the end of a renderer that may issue raw GL state changes. */
    public static void endForeignDraw() {
        if (foreignDrawDepth <= 0) {
            throw new IllegalStateException("Foreign draw scope underflow");
        }
        if (--foreignDrawDepth == 0) {
            // A pass change requested while the foreign renderer owned the program runs now, before
            // the next batch decides which program it draws with.
            GLSMHooks.resolvePendingProgram();
        }
    }

    /** Returns whether a foreign renderer is currently changing GL state. */
    public static boolean isForeignDraw() {
        return foreignDrawDepth > 0;
    }


    static void issueBlendFunc(BlendStateStack blend) {
        issueBlendFunc(blend.getSrcRgb(), blend.getDstRgb(), blend.getSrcAlpha(), blend.getDstAlpha());
    }

    static void issueBlendFunc(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        final boolean layer = GLSMBlend.isLayerBlending();
        EXECUTOR.blendFuncSeparate(srcRgb, dstRgb,
            emittedBlendSrcAlpha(layer, dstRgb, srcAlpha), emittedBlendDstAlpha(layer, dstRgb, dstAlpha));
    }

    /** Indexed form of {@link #issueBlendFunc}: same emitted alpha factors, one buffer. */
    static void issueBlendFuncSeparatei(int buf, int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        final boolean layer = GLSMBlend.isLayerBlending();
        EXECUTOR.blendFuncSeparatei(buf, srcRgb, dstRgb,
            emittedBlendSrcAlpha(layer, dstRgb, srcAlpha), emittedBlendDstAlpha(layer, dstRgb, dstAlpha));
    }

    private static int emittedBlendSrcAlpha(boolean layer, int dstRgb, int srcAlpha) {
        if (layer && dstRgb == GL11.GL_ONE) return GL11.GL_ZERO;
        return layer || GLSMConfig.hudCacheOverride ? GL11.GL_ONE : srcAlpha;
    }

    private static int emittedBlendDstAlpha(boolean layer, int dstRgb, int dstAlpha) {
        if (layer && dstRgb == GL11.GL_ONE) return GL11.GL_ONE;
        return layer || GLSMConfig.hudCacheOverride ? GL11.GL_ONE_MINUS_SRC_ALPHA : dstAlpha;
    }

    static void postBlendFuncChange(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        // Blend-change event consumer does not exist in facet; nothing to notify.
    }

    public static void checkCompiling() {
        checkCompiling("");
    }

    public static void checkCompiling(String name) {
        if (DisplayListManager.isRecording()) {
            throw new UnsupportedOperationException("Not yet implemented (" + name + ")");
        }
    }

    // Immediate-mode calls (glBegin/glEnd/glVertex) are captured here and
    // later compiled into a VBO; at present that path exists only for display lists.


    static float ub2f(byte b) {
        return (b & 0xFF) / 255.0F;
    }

    static float b2f(byte b) {
        return ((b - Byte.MIN_VALUE) & 0xFF) / 255.0F;
    }


    static boolean changeColor(float red, float green, float blue, float alpha) {
        ctx().exitCapture.write(ExitStateCapture.COLOR);
        // Per GL semantics glColor* clamps its components to [0,1] at the API boundary, so clamp
        // before caching: raw out-of-range values would otherwise leak into the FFP u_CurrentColor
        // upload, where Uniforms.sanitizeUniformColor treats any negative channel as the
        // clearCurrentColor dirty sentinel and substitutes opaque white. Mods do pass negative
        // colors — GalaxySpace computes the night sky dome as skyColor - playerY/400, which is
        // negative at night and rendered as a white sky instead of black (issue #164).
        // The dirty sentinel bypasses this path: clearCurrentColor writes ctx().color directly.
        red = Color4.clamp01(red);
        green = Color4.clamp01(green);
        blue = Color4.clamp01(blue);
        alpha = Color4.clamp01(alpha);
        // Mirrors StellarCore's HudCaching color interceptor: while rendering into the
        // HUD cache framebuffer with blending disabled, translucent colors would write
        // their own alpha into the cache buffer; the cached-HUD blit blends RGB by alpha,
        // so those areas would show through as fully transparent. StellarCore forces
        // alpha to 1 in that window; GLSM's redirect path must apply the same override
        // because StellarCore's own mixin can no longer intercept the call.
        alpha = hudAdjustedAlpha(alpha);
        final boolean caching = isCachingEnabled();
        if (BYPASS_CACHE || !caching || red != ctx().color.getRed() || green != ctx().color.getGreen() || blue != ctx().color.getBlue() || alpha != ctx().color.getAlpha()) {
            if (caching) {
                storeCurrentColor(red, green, blue, alpha);
            }
            if (ImmediateModeRecorder.isDrawing()) {
                ImmediateModeRecorder.setColor(red, green, blue, alpha);
            }
            ctx().dirtyColorAttrib = true;
            return true;
        }
        return false;
    }


    /** Helper for glSecondaryColor* - the color sum is emulated by the FFP shaders, nothing is sent to the driver. */
    static void changeSecondaryColor(float red, float green, float blue) {
        final GLContextState glCtx = ctx();
        if (!isCachingEnabled() || red != glCtx.secondaryColor.getRed() || green != glCtx.secondaryColor.getGreen() || blue != glCtx.secondaryColor.getBlue()) {
            // The secondary colour reaches the fragment only through colour sum, which the batch
            // does not record per draw.
            if (glCtx.colorSumState.isEnabled()) beforeUncapturedStateChange();
            storeSecondaryColor(glCtx, red, green, blue);
        }
    }

    private static float hudAdjustedAlpha(float alpha) {
        return GLSMConfig.hudCacheOverride && !GLSMConfig.hudCacheBlendEnabled && alpha < 1.0F ? 1.0F : alpha;
    }

    private static void storeCurrentColor(float red, float green, float blue, float alpha) {
        mod(ctx().color);
        ctx().color.setRed(red);
        ctx().color.setGreen(green);
        ctx().color.setBlue(blue);
        ctx().color.setAlpha(alpha);
        ctx().colorGeneration++;
    }

    private static void storeSecondaryColor(GLContextState glCtx, float red, float green, float blue) {
        final Color4 secondary = mod(glCtx.secondaryColor);
        secondary.setRed(red);
        secondary.setGreen(green);
        secondary.setBlue(blue);
        glCtx.fragmentGeneration++;
    }

    private static final Color4 DirtyColor = new Color4(-1.0F, -1.0F, -1.0F, -1.0F);

    public static void clearCurrentColor() {
        // Marks the cache dirty, doesn't actually reset the color.
        // The -1 sentinel forces the next real glColor call to bypass the cache,
        // and bumps the generation so FFP emulation re-uploads the default color
        // (GL current color semantics: resetColor restores opaque white).
        // FFP uniform uploads must normalize the sentinel (see Uniforms.sanitizeUniformColor).
        mod(ctx().color).set(DirtyColor);
        ctx().colorGeneration++;
    }


    static int getBoundTexture() {
        return getBoundTexture(ctx().activeTextureUnit.getValue());
    }

     static int getBoundTexture(int unit) {
        return ctx().textures.getTextureUnitBindings(unit).getBinding();
    }


    static int changeFormatIfDeprecated(int internalformat) {
        final int promoted = GLESFormatRemap.promoteAlphaFormat(internalformat);
        return RenderSystem.isGLES() ? GLESFormatRemap.remapInternalFormat(promoted) : promoted;
    }

    public static final class GLESTexImageRemap {
        private final GLESFormatRemap.Result r;
        GLESTexImageRemap(GLESFormatRemap.Result r) { this.r = r; }
        public int internalFormat() { return r.internalFormat(); }
        public int format() { return r.format(); }
        public int type() { return r.type(); }
    }


    static {
        if (ByteOrder.nativeOrder() != ByteOrder.LITTLE_ENDIAN) {
            LOGGER.warn("GLSM GLES pixel-type remap assumes little-endian host; big-endian detected - BGRA uploads may be byte-swapped");
        }
    }

    static int remapPixelTypeForGLES(int format, int type) {
        return RenderSystem.isGLES() ? GLESFormatRemap.remapPixelType(format, type) : type;
    }

    static int remapTypeForRemappedInternalFormat(int internalformat, int type) {
        if (!RenderSystem.isGLES()) return type;
        if (!GLESFormatRemap.isGenericPixelType(type)) return type;
        return GLESFormatRemap.typeForInternalFormatES32(internalformat, type);
    }


    /** Shrink texture to 1x1 to free GPU memory, unbind from all units, but keep the name valid. */
    static void deferDeleteTexture(int id) {
        GLSMTextureLifetime.deferDeleteTexture(id);
    }

    /** Flush deferred deletes so the driver can recycle names. */
    static void flushDeferredTextureDeletes() {
        GLSMTextureLifetime.flushDeferredTextureDeletes();
    }


    /**
     * Force-syncs a texture unit's GL_TEXTURE_2D enable state and notifies TEXTURE_UNIT_STATE
     * listeners. For render paths that restore captured state (e.g. DeferredDrawBatcher) where
     * setting the state directly would silently desync Iris pipeline input tracking (issue #41).
     */
    public static void setTexture2DEnabled(int textureUnit, boolean enabled) {
        final TextureUnitBooleanStateStack state = ctx().textures.getTextureUnitStates(textureUnit);
        if (!shouldBypassCache() && state.isEnabled() == enabled) {
            return;
        }
        postTextureUnitState(textureUnit, enabled);
        state.setEnabled(enabled);
    }

    static void postTextureUnitState(int textureUnit, boolean enabled) {
        // Texture-unit-state event consumer does not exist in facet; nothing to notify.
    }

    static final String PIXELTRANSFER_MSG = "glPixelTransfer is not available in GL 3.3 core profile.";


    private static final String RASTERPOS_MSG = "glRasterPos is not available in GL 3.3 core profile.";


    // Vertex methods for display list recording and live immediate mode


    public static void glMultiDrawArraysIndirect(int mode, long indirect, int drawcount, int stride) {
        preDrawFFP();
        prepareClientArrays();
        recordGpuCommand(GpuCommandType.DRAW_ARRAYS, mode, drawcount);
        EXECUTOR.multiDrawArraysIndirect(mode, indirect, drawcount, stride);
    }


    /**
     * Applies one {@code glPointParameter} call. {@code GL_POINT_SIZE_MIN}/{@code GL_MAX} and
     * {@code GL_POINT_DISTANCE_ATTENUATION} were removed from the core profile, so those only update the
     * tracked state; the remaining targets are stored and forwarded.
     */
    static void pointParameter(int pname, float v0, float v1, float v2) {
        final PointStateStack point = ctx().pointState;
        switch (pname) {
            case GL14.GL_POINT_SIZE_MIN -> {
                if (!(v0 < 0.0f) && point.getMinSize() != v0) mod(point).setMinSize(v0);
            }
            case GL14.GL_POINT_SIZE_MAX -> {
                if (!(v0 < 0.0f) && point.getMaxSize() != v0) mod(point).setMaxSize(v0);
            }
            case GL14.GL_POINT_FADE_THRESHOLD_SIZE -> {
                if (!(v0 < 0.0f) && point.getFadeThreshold() != v0) {
                    mod(point).setFadeThreshold(v0);
                    EXECUTOR.pointParameterf(pname, v0);
                }
            }
            case GL14.GL_POINT_DISTANCE_ATTENUATION -> {
                if (point.getAttenuationConstant() == v0 && point.getAttenuationLinear() == v1 && point.getAttenuationQuadratic() == v2) return;
                mod(point);
                point.setAttenuationConstant(v0);
                point.setAttenuationLinear(v1);
                point.setAttenuationQuadratic(v2);
            }
            case GL20.GL_POINT_SPRITE_COORD_ORIGIN -> {
                final int origin = (int) v0;
                if ((origin == GL20.GL_LOWER_LEFT || origin == GL20.GL_UPPER_LEFT) && point.getSpriteCoordOrigin() != origin) {
                    mod(point).setSpriteCoordOrigin(origin);
                    EXECUTOR.pointParameteri(pname, origin);
                }
            }
            default -> EXECUTOR.pointParameterf(pname, v0);
        }
    }

    static void applyPointState(GLContextState glCtx) {
        final PointStateStack point = glCtx.pointState;
        EXECUTOR.pointSize(point.getSize());
        EXECUTOR.pointParameterf(GL14.GL_POINT_FADE_THRESHOLD_SIZE, point.getFadeThreshold());
        EXECUTOR.pointParameteri(GL20.GL_POINT_SPRITE_COORD_ORIGIN, point.getSpriteCoordOrigin());
    }


    public static String getRenderBackendName() {
        return EXECUTOR.getName();
    }

    /** Full pre-draw preparation for an indexed/unprepared draw of the given GL primitive mode. */

    /** Full pre-draw preparation when the primitive mode is unknown or not line-based. */


    public static void incrementFragmentGeneration() {
        ctx().fragmentGeneration++;
    }


    static void preDrawFFP() {
        final VAOManager vaos = ctx().vaos;
        final ShaderManager ffp = ctx().ffp;
        if (vaos.hasAnyClientSideEnabledAttrib()) {
            ffp.preDraw(vaos.currentClientArrayVertexFlags());
        } else {
            // A bound vertex array carries no client-side pointers, so the flags that describe it are
            // the ones recorded for it: the vertex format's flags, or the ones a batch set explicitly
            // before drawing its own mesh.
            ffp.preDraw(vaos.getVertexFlags());
        }
    }

    static void prepareClientArrays() {
        prepareClientArrays(0, -1);
    }

    static void prepareClientArrays(int first, int count) {
        final boolean perfDebugEnabled = PerfSampler.isEnabled();
        final long perfStart = perfDebugEnabled ? PerfSampler.begin(PerfSampler.Stage.GL_PREPARE_CLIENT_ARRAYS) : 0L;
        final VAOManager vaos = ctx().vaos;
        // E4-b2 ruling: the upload is gated on client arrays actually being enabled, not on
        // the FFP shader-emulation flag - facet's normal execution (FFP included) draws
        // through client-memory arrays (the VertexBuffer shape), and with the flag off the
        // old gate dropped every one of those draws in DirectGlRuntime.assembleDraw.
        if (vaos.hasAnyClientSideEnabledAttrib()) {
            vaos.uploadClientArraysToVBO(first, count);
        }
        if (perfDebugEnabled) {
            PerfSampler.end(PerfSampler.Stage.GL_PREPARE_CLIENT_ARRAYS, perfStart);
        }
    }


    /**
     * The conventional texcoord slot of the current client active texture unit. {@link #glClientActiveTexture}
     * only accepts units {@code 0..MAX_TEXTURE_COORDS-1}, and every one of them has a conventional slot.
     */
    static int texCoordConventional() {
        return VAOManager.CONV_TEX0 + ctx().clientActiveTextureUnit;
    }

    private static boolean isLegalClientArray(int conv, int size, int type, int stride) {
        return checkArrayLegality(conv, size, type, stride,
            "client-array", "client array", "conventional slot", "the array",
            VAOManager.isLegalConventional(conv, size, type));
    }

    static boolean isLegalVertexAttrib(int index, int size, int type, int stride, boolean integer) {
        return checkArrayLegality(index, size, type, stride,
            "vertex-attrib", "vertex attribute", "location", "the pointer",
            VAOManager.isLegalGeneric(index, size, type, integer));
    }

    /**
     * Shared legality verdict for conventional and generic array pointers: a negative stride only
     * warns (the pointer keeps it and the driver rejects it), an illegal size/type pair drops the
     * array. The legality probe itself is evaluated by the caller, after the stride warning order
     * the original bodies had is preserved by warning here before consulting {@code legal} — the
     * probe is a pure table lookup, so evaluating it as an argument is unobservable.
     */
    private static boolean checkArrayLegality(int id, int size, int type, int stride,
                                              String keyPrefix, String noun, String slotNoun,
                                              String keeper, boolean legal) {
        if (stride < 0) {
            warnOnce(keyPrefix + "-stride-" + id,
                "Negative " + noun + " stride {} for " + slotNoun + " {}; " + keeper + " keeps it, the driver rejects it",
                stride, id);
        }
        if (legal) return true;
        warnOnce(keyPrefix + "-illegal-" + id,
            "Ignoring " + noun + " {} with size {} / type 0x{}", id, size, Integer.toHexString(type));
        return false;
    }

    static void ffpClientArrayPointer(int conv, int size, int type, boolean normalized, int stride, long offset) {
        if (!isLegalClientArray(conv, size, type, stride)) return;
        if (ctx().vaos.setConventional(conv, size, type, normalized, stride, offset, ctx().boundVBO)) {
            EXECUTOR.vertexAttribPointer(VAOManager.conventionalLocation(conv), size, type, normalized, stride, offset);
        }
    }

    static void ffpClientArrayPointer(int conv, int size, int type, boolean normalized, int stride, ByteBuffer pointer) {
        if (!isLegalClientArray(conv, size, type, stride)) return;
        ctx().vaos.setConventional(conv, size, type, normalized, stride, pointer);
    }


    public static void glVertexAttribDivisorARB(int index, int divisor) {
        glVertexAttribDivisor(index, divisor);
    }


    static int clientStateToVertexFlag(int cap) {
        return switch (cap) {
            case GL11.GL_COLOR_ARRAY -> VertexFlags.COLOR_BIT;
            case GL11.GL_NORMAL_ARRAY -> VertexFlags.NORMAL_BIT;
            case GL11.GL_TEXTURE_COORD_ARRAY -> switch (ctx().clientActiveTextureUnit) {
                // Units 0/1 are the legacy texture/lightmap slots. Units 2/3 are the extended
                // multi-texture UV slots (attributes 5/6) and carry no legacy FFP format flag; their
                // per-vertex availability is tracked per attribute in VAOManager. This mirrors the
                // conventional texcoord slot mapping, which covers the same units 0..3.
                case 0 -> VertexFlags.TEXTURE_BIT;
                case 1 -> VertexFlags.BRIGHTNESS_BIT;
                case 2, 3 -> 0;
                default -> 0;
            };
            default -> 0; // GL_VERTEX_ARRAY: position is implicit
        };
    }

    static final int CLIENT_ATTRIB_STACK_DEPTH = 16;


    /** Drives the driver back to the pixel store state a matching {@code glPushClientAttrib} recorded. */
    static void restorePixelStore(PixelStoreState unpack, PixelStoreState pack) {
        restorePixelStoreSide(ctx().pixelUnpackState, unpack, false, state -> ctx().pixelUnpackState = state);
        restorePixelStoreSide(ctx().pixelPackState, pack, true, state -> ctx().pixelPackState = state);
    }

    private static void restorePixelStoreSide(PixelStoreState current, PixelStoreState recorded,
                                              boolean pack, Consumer<PixelStoreState> publish) {
        PixelStoreState.applyDiff(current, recorded, pack);
        publish.accept(recorded);
    }


    public static void setFogBlack() {
        glFogf(GL11.GL_FOG_COLOR, 0.0F);
    }


    static void onDeleteTexture(int id) {
        TextureInfoCache.INSTANCE.onDeleteTexture(id);
        org.soutalab.facet.vulkan.NativeTextureBindings.current().delete(id);
        org.soutalab.facet.vulkan.NativeTextureBindings.current().forgetBoundTexture(id);

        for (int i = 0; i <= ctx().maxBoundTextureUnit; i++) {
            if (ctx().textures.getTextureUnitBindings(i).getBinding() == id) {
                mod(ctx().textures.getTextureUnitBindings(i)).setBinding(0);
            }
        }
    }

    public static void makeCurrent(Object contextToken) {
        // facet has exactly one virtual context family: foreign LWJGL2 drawables do
        // not exist in the GL-less runtime, so "display" means the primary token.
        final boolean display = contextToken == null || contextToken == displayContextToken;
        final GLContextState target = display ? null : contextFor(contextToken);
        if (target != null && EXECUTOR.isSDLGPU()) {
            seedViewportFromCurrent(target);
            initializeDrawableResources(target);
        }
        final GLContextState previous = tlWorkerContext.get();
        final boolean changed = bindThreadContext(target);
        final boolean handled;
        try {
            handled = EXECUTOR.handleMakeCurrent(contextToken);
            if (!handled) {
                // No real drawable to make current: the virtual context is always current.
            }
        } catch (Throwable failure) {
            if (changed) bindThreadContext(previous);
            throw failure;
        }
        CurrentThread = Thread.currentThread();
        final long nativeHandle = EXECUTOR.getContextHandle();
        if (display) {
            if (!splashComplete) GLStateManager.drawableGL = contextToken;
            bindDisplayContext(contextToken == null ? DISPLAY_TOKEN : contextToken, nativeHandle);
        } else {
            bindDrawableContext(contextToken, nativeHandle);
        }
        if (!handled && changed) replayStateToBackend();
    }

    public static void releaseContext(Object contextToken) {
        EXECUTOR.handleReleaseContext(contextToken);
        releaseBoundContext();
    }

    /** Returns ownership of the backend's native or logical rendering context. */
    public static boolean isCurrent() {
        return EXECUTOR.isCurrent();
    }

    public static void registerDrawableContext(Object contextToken) {
        requireContextToken(contextToken);
        contextFor(contextToken);
    }

    public static void bindDisplayContext(Object contextToken, long nativeHandle) {
        requireContextToken(contextToken);
        if (displayContextHandle == 0) displayContextHandle = nativeHandle;
        boundDisplayContextHandle = nativeHandle;
        displayContextToken = contextToken;
        synchronized (GLStateManager.class) {
            final GLContextState primary = primaryContext();
            primary.bindClipDistanceContext(nativeHandle);
            drawableContexts.put(contextToken, primary);
        }
        if (!splashComplete) drawableGLHolder = Thread.currentThread();
        finishBind(nativeHandle, null);
    }

    public static void bindDrawableContext(Object contextToken, long nativeHandle) {
        requireContextToken(contextToken);
        if (contextToken == displayContextToken) {
            bindDisplayContext(contextToken, nativeHandle);
            return;
        }
        final GLContextState target = contextFor(contextToken);
        target.bindClipDistanceContext(nativeHandle);
        seedViewportFromCurrent(target);
        initializeDrawableResources(target);
        if (drawableGLHolder == Thread.currentThread()) drawableGLHolder = null;
        finishBind(nativeHandle, target);
    }

    private static void initializeDrawableResources(GLContextState glCtx) {
        if (glCtx.defaultVAO == 0) {
            glCtx.defaultVAO = EXECUTOR.genVertexArrays();
        }
        if (!glCtx.vaos.isInitialized()) {
            glCtx.boundVAO = glCtx.defaultVAO;
            glCtx.vaos.init(glCtx.defaultVAO);
        }
    }

    public static void releaseBoundContext() {
        bindThreadContext(null);
        tlBoundContextHandle.remove();
        if (drawableGLHolder == Thread.currentThread()) drawableGLHolder = null;
    }

    public static long getBoundContextHandle() {
        final Long handle = tlBoundContextHandle.get();
        return handle != null ? handle : 0L;
    }

    public static void retireDrawableContext(Object contextToken) {
        if (contextToken == displayContextToken) {
            retireDisplayContext(contextToken);
            return;
        }
        final GLContextState retired;
        synchronized (GLStateManager.class) {
            retired = drawableContexts.remove(contextToken);
            if (retired != null) registeredContexts.remove(retired);
        }
        if (retired != null && tlWorkerContext.get() == retired) releaseBoundContext();
    }

    public static void retireDisplayContext(Object contextToken) {
        synchronized (GLStateManager.class) {
            drawableContexts.remove(contextToken);
            if (displayContextToken == contextToken) {
                displayContextToken = null;
                boundDisplayContextHandle = 0;
                primaryContext().nativeClipDistanceLimit = -1;
            }
        }
    }

    public static boolean displayContextMigrated() {
        return displayContextHandle != 0 && boundDisplayContextHandle != 0
            && boundDisplayContextHandle != displayContextHandle;
    }

    public static void recreateDefaultVertexArray() {
        final GLContextState glCtx = ctx();
        glCtx.defaultVAO = glGenVertexArrays();
        glCtx.boundVAO = -1;
        glBindVertexArray(0);
        glCtx.vaos.init(glCtx.defaultVAO);
        glCtx.streamingVaos.reset();
        glCtx.ffp.resetForContextMigration();
        // Indexed bindings are per-context driver state, so the slots recorded by the previous context must not
        // survive the swap; the replacement context has no base or range binding for those names.
        Arrays.fill(glCtx.uniformBufferBindings, 0);
        Arrays.fill(glCtx.storageBufferBindings, 0);
        if (boundDisplayContextHandle == 0) {
            boundDisplayContextHandle = EXECUTOR.getContextHandle();
        }
        displayContextHandle = boundDisplayContextHandle;
        replayStateToBackend();
    }

    /**
     * Mark splash as complete - enables fast path that always caches. Called when finish() permanently switches to DrawableGL for the main game loop.
     */
    public static void markSplashComplete() {
        if (splashComplete) return;
        splashComplete = true;
        stateSeedPending = true;
        drawableGLHolder = null;
        drawableGL = null;
    }

    public static void markSplashComplete(String source) {
        if (splashComplete) return;
        LOGGER.info("Splash complete (source={}, thread={})", source, Thread.currentThread().getName());
        markSplashComplete();
    }

    /** Presents the back buffer. Callers that take over the present path use this so the gate stays recorded. */
    public static void swapBuffers() {
        // The sink owns presentation; there is no LWJGL Display to fall back to.
        EXECUTOR.handleSwapBuffers();
    }

    /** Presents the frame and processes window events. */
    public static void updateDisplay() {
        updateDisplay(true);
    }

    /**
     * Presents the frame. The window is the frame layer's own SDL3 GL-less window, which the
     * converter never pumps, so presentation is the swap alone; the seat is a no-op from a
     * worker thread.
     */
    public static void updateDisplay(boolean processMessages) {
        if (Thread.currentThread() != MainThread) {
            return;
        }
        EXECUTOR.handleSwapBuffers();
    }


    /**
     * Whether a display list is currently being recorded.
     */
    public static boolean isRecordingDisplayList() {
        return DisplayListManager.isRecording();
    }

    /**
     * True when a GL context is current on the calling thread. Off-thread GL calls are
     * tolerated by LWJGL2 but abort the JVM under LWJGL3, so callers touching GL from
     * potentially context-less threads (e.g. the integrated server thread) must check this.
     */
    public static boolean hasContext() {
        return EXECUTOR.hasContext();
    }

    public static int getRecordingDisplayListId() {
        return DisplayListManager.getRecordingListId();
    }

    static final DisplayListIDAllocator displayListIdAllocator = new DisplayListIDAllocator();


    public static void pushState(int mask) {
        pushStateLive(StateSet.forMask(mask));
    }

    public static int pushState(StateSet set) {
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            final int token = ctx().attribDepth + DisplayListManager.virtualStateDepth(mode);
            if (token >= MAX_ATTRIB_STACK_DEPTH) {
                throw attribStackOverflow();
            }
            DisplayListManager.recordPushState(set);
            if (mode == RecordMode.COMPILE) {
                return token;
            }
        }
        final int depth = pushStateLive(set);
        if (mode == RecordMode.COMPILE_AND_EXECUTE) DisplayListManager.liveStatePushed(depth + 1);
        return depth;
    }

    private static IllegalStateException attribStackOverflow() {
        return new IllegalStateException("Attrib stack overflow: max depth " + MAX_ATTRIB_STACK_DEPTH + " reached");
    }

    static int pushStateLive(StateSet set) {
        final GLContextState glCtx = ctx();
        glCtx.exitCapture.pushAttrib();
        if (glCtx.attribDepth >= MAX_ATTRIB_STACK_DEPTH) {
            throw attribStackOverflow();
        }
        final int depth = glCtx.attribDepth;
        glCtx.attribSets[depth] = set;
        glCtx.savedBatchStateGen[depth] = glCtx.batchStateGeneration;
        snapshotGenerations(glCtx, set.bump);
        glCtx.modifiedCount[depth] = 0;

        if ((set.restore & StateSet.R_PROGRAM) != 0) {
            glCtx.programStack.setValue(glCtx.activeProgram);
            glCtx.programStack.push();
        }

        glCtx.attribDepth++;
        return depth;
    }

    private static void snapshotGenerations(GLContextState glCtx, int bump) {
        final int depth = glCtx.attribDepth;
        if ((bump & StateSet.B_LIGHTING) != 0) {
            glCtx.savedLightingGen[depth] = glCtx.lightingGeneration;
        }
        if ((bump & (StateSet.B_FRAG_COLORBUF | StateSet.B_FRAG_TEXTURE | StateSet.B_FRAG_FOG)) != 0) {
            glCtx.savedFragmentGen[depth] = glCtx.fragmentGeneration;
        }
        if ((bump & StateSet.B_TRANSFORM) != 0) {
            glCtx.savedMvGen[depth] = glCtx.mvGeneration;
            glCtx.savedProjGen[depth] = glCtx.projGeneration;
            glCtx.savedTexMatGen[depth] = glCtx.texMatrixGeneration;
            glCtx.savedColorMatGen[depth] = glCtx.colorMatrixGeneration;
        }
        if ((bump & StateSet.B_CURRENT) != 0) {
            glCtx.savedColorGen[depth] = glCtx.colorGeneration;
            glCtx.savedNormalGen[depth] = ShaderManager.getNormalGeneration();
            glCtx.savedTexCoordGen[depth] = ShaderManager.getTexCoordGeneration();
        }
    }

    /** The texture-unit stack to watch across a restore, or null when {@code cow} is not a live unit stack. */
    private static TextureUnitBooleanStateStack trackedTextureUnit(GLContextState glCtx, CowStateStack<?> cow) {
        return cow instanceof TextureUnitBooleanStateStack textureState
            && textureState == glCtx.textures.getTextureUnitStates(textureState.getUnitIndex())
            ? textureState : null;
    }

    /** Notes a texture unit whose enabled flag flipped across a restore; returns the (lazily created) list. */
    private static IntArrayList noteRestoredTextureUnit(
            IntArrayList restored, TextureUnitBooleanStateStack textureState, boolean enabledBeforeRestore) {
        if (textureState != null && enabledBeforeRestore != textureState.isEnabled()) {
            if (restored == null) restored = new IntArrayList();
            restored.add(textureState.getUnitIndex());
        }
        return restored;
    }

    /** Posts the blend-func change event when the restored factors moved; {@code gate} short-circuits first. */
    private static void postBlendChangeIfMoved(GLContextState glCtx, boolean gate,
            int srcRgbBefore, int dstRgbBefore, int srcAlphaBefore, int dstAlphaBefore) {
        if (gate
            && (srcRgbBefore != glCtx.blendState.getSrcRgb()
            || dstRgbBefore != glCtx.blendState.getDstRgb()
            || srcAlphaBefore != glCtx.blendState.getSrcAlpha()
            || dstAlphaBefore != glCtx.blendState.getDstAlpha())) {
            postBlendFuncChange(
                glCtx.blendState.getSrcRgb(), glCtx.blendState.getDstRgb(),
                glCtx.blendState.getSrcAlpha(), glCtx.blendState.getDstAlpha());
        }
    }

    private static void postRestoredTextureUnits(GLContextState glCtx, IntArrayList restoredTextureUnits) {
        if (restoredTextureUnits != null) {
            for (int i = 0; i < restoredTextureUnits.size(); i++) {
                final int textureUnit = restoredTextureUnits.getInt(i);
                postTextureUnitState(textureUnit, glCtx.textures.getTextureUnitStates(textureUnit).isEnabled());
            }
        }
    }

    public static void popStateTo(int depth) {
        final GLContextState glCtx = ctx();
        final RecordMode mode = DisplayListManager.getRecordMode();
        while (glCtx.attribDepth + DisplayListManager.virtualStateDepth(mode) > depth) {
            if (mode == RecordMode.COMPILE && DisplayListManager.recordPopStateIfPending()) continue;
            if (mode == RecordMode.COMPILE_AND_EXECUTE) DisplayListManager.recordPopStateIfPending();
            popState();
        }
    }

    public static void popState() {
        final GLContextState glCtx = ctx();
        if (glCtx.attribDepth <= 0) {
            throw new IllegalStateException("Attrib stack underflow");
        }
        if (glCtx.savedBatchStateGen[glCtx.attribDepth - 1] != glCtx.batchStateGeneration) {
            beforeUncapturedStateChange();
        }
        final int poppedDepth = glCtx.attribDepth;
        final StateSet set = glCtx.attribSets[poppedDepth - 1];
        glCtx.exitCapture.popAttrib(set);
        // The alpha-state-change inspection existed only to post the host event; with no
        // consumer in facet it never engages (the scratch values below stay inert).
        final boolean inspectAlpha = false;
        final AlphaState effectiveAlpha = inspectAlpha ? glCtx.alphaState.readEffective(glCtx.restoredAlphaScratch) : null;
        final boolean effectiveEnabled = inspectAlpha && glCtx.alphaTest.isEffectivelyEnabled();
        final int effectiveFunction = inspectAlpha ? effectiveAlpha.getFunction() : 0;
        final float effectiveReference = inspectAlpha ? effectiveAlpha.getReference() : 0.0f;
        final boolean liveEnabled = inspectAlpha && glCtx.alphaTest.isEnabled();
        final int liveFunction = inspectAlpha ? glCtx.alphaState.getFunction() : 0;
        final float liveReference = inspectAlpha ? glCtx.alphaState.getReference() : 0.0f;
        final boolean blendSnapshotted = set.blendSnapshot
            && (glCtx.blendState.cowDepths().claimedAt(poppedDepth) || glCtx.blendMode.cowDepths().claimedAt(poppedDepth))
            && snapshotVanillaBlendFunc();
        final int blendSrcRgbBeforeRestore = glCtx.blendState.getSrcRgb();
        final int blendDstRgbBeforeRestore = glCtx.blendState.getDstRgb();
        final int blendSrcAlphaBeforeRestore = glCtx.blendState.getSrcAlpha();
        final int blendDstAlphaBeforeRestore = glCtx.blendState.getDstAlpha();
        final boolean prevPoppingAttributes = glCtx.poppingAttributes;
        IntArrayList restoredTextureUnits = null;
        glCtx.poppingAttributes = true;
        try {
            glCtx.attribDepth--;
            int changed = 0;
            long unitsChanged = 0L;

            if ((set.restore & StateSet.R_PROGRAM) != 0) {
                glCtx.programStack.setValue(glCtx.activeProgram);
                if (glCtx.programStack.topSlotChanged()) changed |= StateSet.R_PROGRAM;
                glCtx.programStack.pop();
            }

            final int depth = glCtx.attribDepth;
            final int count = glCtx.modifiedCount[depth];
            final int[] ids = glCtx.modifiedIds[depth];
            for (int i = 0; i < count; i++) {
                final int id = ids[i];
                final CowStateStack<?> cow = glCtx.stackById[id];
                final byte kind = glCtx.kindById[id];
                if (set.contains(id)) {
                    final int bit = glCtx.restoreBitById[id];
                    if (bit != 0 && CowDispatch.topSlotChanged(kind, cow)) {
                        changed |= bit;
                        final int unit = glCtx.restoreUnitById[id];
                        if (unit >= 0) unitsChanged |= 1L << Math.min(unit, 63);
                    }
                    final TextureUnitBooleanStateStack textureState = trackedTextureUnit(glCtx, cow);
                    final boolean enabledBeforeRestore = textureState != null && textureState.isEnabled();
                    final int slot = glCtx.depthsById[id].pop();
                    if (slot >= 0) CowDispatch.restoreSlot(kind, cow, slot);
                    restoredTextureUnits = noteRestoredTextureUnit(restoredTextureUnits, textureState, enabledBeforeRestore);
                } else if (glCtx.depthsById[id].discard(poppedDepth) >= 0) {
                    registerModifiedState(id);
                }
            }
            glCtx.modifiedCount[depth] = 0;
            glCtx.restoreChangedMask = changed;
            glCtx.restoreUnitChangedMask = unitsChanged;
            applyRestoredState(set, blendSnapshotted);
        } finally {
            glCtx.poppingAttributes = prevPoppingAttributes;
            // Indexed state the pop did not re-broadcast (not in the popped set, or held by an
            // override) persists into the outer level, as GL leaves it.
            glCtx.blendState.clampFuncUnknownDepth(glCtx.attribDepth);
            glCtx.blendState.clampEquationUnknownDepth(glCtx.attribDepth);
            glCtx.colorMask.clampMaskUnknownDepth(glCtx.attribDepth);
        }

        postBlendChangeIfMoved(glCtx, (set.restore & StateSet.R_BLEND) != 0,
            blendSrcRgbBeforeRestore, blendDstRgbBeforeRestore,
            blendSrcAlphaBeforeRestore, blendDstAlphaBeforeRestore);
        postRestoredTextureUnits(glCtx, restoredTextureUnits);
        DisplayListManager.liveStatePopped(poppedDepth);
    }


    static void applyRetainedChanges(GLContextState glCtx, RetainedState in, int first) {
        // Replaying a retained snapshot changes state the batch did not record per draw.
        beforeUncapturedStateChange();
        final boolean blendSnapshotted = snapshotVanillaBlendFunc();
        final int blendSrcRgbBeforeRestore = glCtx.blendState.getSrcRgb();
        final int blendDstRgbBeforeRestore = glCtx.blendState.getDstRgb();
        final int blendSrcAlphaBeforeRestore = glCtx.blendState.getSrcAlpha();
        final int blendDstAlphaBeforeRestore = glCtx.blendState.getDstAlpha();
        final int alphaFuncId = glCtx.alphaState.stackId();
        final int alphaTestId = glCtx.alphaTest.stackId();
        boolean alphaChanged = false;
        IntArrayList restoredTextureUnits = null;
        final boolean prevPoppingAttributes = glCtx.poppingAttributes;
        glCtx.poppingAttributes = true;
        try {
            final CowStateStack<?>[] stackById = glCtx.stackById;
            final int[] restoreBitById = glCtx.restoreBitById;
            final int[] restoreUnitById = glCtx.restoreUnitById;
            final byte[] kindById = glCtx.kindById;
            int changed = 0;
            long unitsChanged = 0L;
            for (int i = first; i < in.count; i++) {
                final int id = in.ids[i];
                final CowStateStack<?> cow = stackById[id];
                final byte kind = kindById[id];
                if (!CowDispatch.slotChanged(kind, cow, RETAINED_SLOT)) continue;
                cow.beforeModify();
                final int bit = restoreBitById[id];
                if (bit != 0) {
                    changed |= bit;
                    final int unit = restoreUnitById[id];
                    if (unit >= 0) unitsChanged |= 1L << Math.min(unit, 63);
                }
                final TextureUnitBooleanStateStack textureState = trackedTextureUnit(glCtx, cow);
                final boolean enabledBeforeRestore = textureState != null && textureState.isEnabled();
                CowDispatch.restoreSlot(kind, cow, RETAINED_SLOT);
                restoredTextureUnits = noteRestoredTextureUnit(restoredTextureUnits, textureState, enabledBeforeRestore);
                if (id == alphaFuncId || id == alphaTestId) alphaChanged = true;
            }
            glCtx.restoreChangedMask = changed;
            glCtx.restoreUnitChangedMask = unitsChanged;
            issueRestoredBackendState(glCtx, -1);
            glCtx.lightingGeneration++;
            glCtx.fragmentGeneration++;
            glCtx.colorGeneration++;
            ShaderManager.bumpNormalGeneration();
            ShaderManager.bumpTexCoordGeneration();
            glCtx.dirtyColorAttrib = true;
            glCtx.dirtyNormalAttrib = true;
            glCtx.dirtyTexCoordAttrib = true;
            postVanillaBlendChangeIfMoved(blendSnapshotted);
        } finally {
            glCtx.poppingAttributes = prevPoppingAttributes;
        }
        postBlendChangeIfMoved(glCtx, true,
            blendSrcRgbBeforeRestore, blendDstRgbBeforeRestore,
            blendSrcAlphaBeforeRestore, blendDstAlphaBeforeRestore);
        postRestoredTextureUnits(glCtx, restoredTextureUnits);
    }

    /**
     * After popping GLSM stacks, apply restored state to the GL driver.
     */
    private static boolean isDepthColorOverridden() {
        final DeferredDepthColorHandler dch = GLSMHooks.depthColorHandler;
        return dch != null && dch.isOverrideHeld();
    }

    /** Whether {@code bit} is both in the restore set and in the changed mask. */
    private static boolean restoreChanged(int restore, int changed, int bit) {
        return (restore & bit) != 0 && (changed & bit) != 0;
    }

    private static void issueRestoredBackendState(GLContextState glCtx, int restore) {
        final int changed = glCtx.restoreChangedMask;
        if (restoreChanged(restore, changed, StateSet.R_DEPTH)) {
            EXECUTOR.depthFunc(glCtx.depthState.getFunc());
            if (!isDepthColorOverridden()) {
                EXECUTOR.depthMask(glCtx.depthState.isMaskEnabled());
            }
            EXECUTOR.clearDepth(glCtx.depthState.getClearValue());
        }
        if ((restore & StateSet.R_BLEND) != 0) {
            final BlendStateStack blend = glCtx.blendState;
            // An indexed blend-function write inside the popped level left buffers the cache does not
            // hold: GL's pop resets them all, so broadcast even when the cached factors are unchanged.
            // A write from before the push is push-time state the pop must preserve, not broadcast over.
            if ((changed & StateSet.R_BLEND) != 0 || blend.isFuncUnknownAbove(glCtx.attribDepth)) {
                final DeferredBlendHandler restoreBlendHandler = GLSMHooks.blendHandler;
                if (restoreBlendHandler == null || !restoreBlendHandler.isOverrideHeld()) {
                    issueBlendFunc(blend);
                    blend.clearFuncUnknownState();
                }
            }
            // An indexed equation write inside the popped level left buffers the cache does not
            // hold: GL's pop resets them all, so broadcast even when the cached pair is unchanged.
            if ((changed & StateSet.R_BLEND) != 0 || blend.isEquationUnknownAbove(glCtx.attribDepth)) {
                EXECUTOR.blendEquationSeparate(blend.getEquationRgb(), blend.getEquationAlpha());
                blend.clearEquationUnknownState();
            }
            // glBlendColor has no indexed form; only a changed value needs re-issuing.
            if ((changed & StateSet.R_BLEND) != 0) {
                EXECUTOR.blendColor(blend.getBlendColorR(), blend.getBlendColorG(), blend.getBlendColorB(), blend.getBlendColorA());
            }
        }
        if ((restore & StateSet.R_COLOR_MASK) != 0
                && ((changed & StateSet.R_COLOR_MASK) != 0 || glCtx.colorMask.isMaskUnknownAbove(glCtx.attribDepth))
                && !isDepthColorOverridden()) {
            EXECUTOR.colorMask(glCtx.colorMask.red, glCtx.colorMask.green, glCtx.colorMask.blue, glCtx.colorMask.alpha);
            glCtx.colorMask.clearMaskUnknownState();
        }
        if (restoreChanged(restore, changed, StateSet.R_CLEAR_COLOR)) {
            EXECUTOR.clearColor(glCtx.clearColor.getRed(), glCtx.clearColor.getGreen(), glCtx.clearColor.getBlue(), glCtx.clearColor.getAlpha());
        }
        if (restoreChanged(restore, changed, StateSet.R_DRAW_BUFFER) && glCtx.drawFramebuffer == 0) {
            EXECUTOR.drawBuffer(glCtx.drawBuffer.getValue());
        }
        if (restoreChanged(restore, changed, StateSet.R_LOGIC_OP)) {
            EXECUTOR.logicOp(glCtx.logicOpMode.getValue());
        }
        if (restoreChanged(restore, changed, StateSet.R_STENCIL)) {
            EXECUTOR.stencilFuncSeparate(GL11.GL_FRONT, glCtx.stencilState.getFuncFront(), glCtx.stencilState.getRefFront(), glCtx.stencilState.getValueMaskFront());
            EXECUTOR.stencilFuncSeparate(GL11.GL_BACK, glCtx.stencilState.getFuncBack(), glCtx.stencilState.getRefBack(), glCtx.stencilState.getValueMaskBack());
            EXECUTOR.stencilOpSeparate(GL11.GL_FRONT, glCtx.stencilState.getFailOpFront(), glCtx.stencilState.getZFailOpFront(), glCtx.stencilState.getZPassOpFront());
            EXECUTOR.stencilOpSeparate(GL11.GL_BACK, glCtx.stencilState.getFailOpBack(), glCtx.stencilState.getZFailOpBack(), glCtx.stencilState.getZPassOpBack());
            EXECUTOR.stencilMaskSeparate(GL11.GL_FRONT, glCtx.stencilState.getWriteMaskFront());
            EXECUTOR.stencilMaskSeparate(GL11.GL_BACK, glCtx.stencilState.getWriteMaskBack());
            EXECUTOR.clearStencil(glCtx.stencilState.getClearValue());
        }
        if (restoreChanged(restore, changed, StateSet.R_VIEWPORT)) {
            EXECUTOR.viewport(glCtx.viewportState.x, glCtx.viewportState.y, glCtx.viewportState.width, glCtx.viewportState.height);
            EXECUTOR.depthRange(glCtx.viewportState.depthRangeNear, glCtx.viewportState.depthRangeFar);
        }
        if (restoreChanged(restore, changed, StateSet.R_SCISSOR)) {
            EXECUTOR.scissor(glCtx.scissorState.x, glCtx.scissorState.y, glCtx.scissorState.width, glCtx.scissorState.height);
        }
        if (restoreChanged(restore, changed, StateSet.R_LINE)) {
            EXECUTOR.lineWidth(Math.max(lineWidthMin, Math.min(lineWidthMax, glCtx.lineState.getWidth())));
            // The restored stipple pair must move the tracker mirror with
            // it, or the bypass-cache stipple queries keep answering the
            // popped level's pair.
            EXECUTOR.lineStipple(glCtx.lineState.getStippleFactor(), glCtx.lineState.getStipplePattern());
        }
        if (restoreChanged(restore, changed, StateSet.R_POINT)) {
            applyPointState(glCtx);
        }
        if (restoreChanged(restore, changed, StateSet.R_HINT)) {
            applyHintState(glCtx);
        }
        if (restoreChanged(restore, changed, StateSet.R_POLYGON)) {
            EXECUTOR.polygonMode(GL11.GL_FRONT_AND_BACK, glCtx.polygonState.getFrontMode());
            EXECUTOR.polygonOffset(glCtx.polygonState.getOffsetFactor(), glCtx.polygonState.getOffsetUnits());
            EXECUTOR.cullFace(glCtx.polygonState.getCullFaceMode());
            EXECUTOR.frontFace(glCtx.polygonState.getFrontFace());
        }

        final boolean restoreTextures = restoreChanged(restore, changed, StateSet.R_TEXTURE);
        final boolean restoreActiveUnit = (restore & StateSet.R_ACTIVE_UNIT) != 0;
        if (restoreTextures || restoreActiveUnit) {
            boolean unitTouched = false;
            if (restoreTextures) {
                final long unitsChanged = glCtx.restoreUnitChangedMask;
                for (int i = 0; i < MAX_TEXTURE_UNITS; i++) {
                    if ((unitsChanged & (1L << Math.min(i, 63))) != 0) {
                        final TextureBinding restored = glCtx.textures.getTextureUnitBindings(i);
                        final int target = restored.getTarget() != 0 ? restored.getTarget() : GL11.GL_TEXTURE_2D;
                        EXECUTOR.activeTexture(GL13.GL_TEXTURE0 + i);
                        EXECUTOR.bindTexture(target, restored.getBinding());
                        unitTouched = true;
                    }
                }
            }
            if (unitTouched || (restoreActiveUnit && (changed & StateSet.R_ACTIVE_UNIT) != 0)) {
                EXECUTOR.activeTexture(GL13.GL_TEXTURE0 + glCtx.activeTextureUnit.getValue());
            }
        }

    }

    /** Next generation value after a restore: bumped only when it moved away from the saved value. */
    private static int bumpedGeneration(int current, int saved) {
        return current != saved ? current + 1 : current;
    }

    private static void applyRestoredState(StateSet set, boolean blendSnapshotted) {
        final GLContextState glCtx = ctx();
        final int restore = set.restore;
        final int changed = glCtx.restoreChangedMask;
        issueRestoredBackendState(glCtx, restore);

        final int bump = set.bump;
        final int depth = glCtx.attribDepth;
        if ((bump & StateSet.B_LIGHTING) != 0) glCtx.lightingGeneration = bumpedGeneration(glCtx.lightingGeneration, glCtx.savedLightingGen[depth]);
        if ((bump & StateSet.B_FRAG_FOG) != 0) glCtx.fragmentGeneration = bumpedGeneration(glCtx.fragmentGeneration, glCtx.savedFragmentGen[depth]);
        if ((bump & StateSet.B_FRAG_COLORBUF) != 0) glCtx.fragmentGeneration = bumpedGeneration(glCtx.fragmentGeneration, glCtx.savedFragmentGen[depth]);
        if ((bump & StateSet.B_FRAG_TEXTURE) != 0) glCtx.fragmentGeneration = bumpedGeneration(glCtx.fragmentGeneration, glCtx.savedFragmentGen[depth]);
        if ((bump & StateSet.B_TRANSFORM) != 0) {
            glCtx.mvGeneration = bumpedGeneration(glCtx.mvGeneration, glCtx.savedMvGen[depth]);
            glCtx.projGeneration = bumpedGeneration(glCtx.projGeneration, glCtx.savedProjGen[depth]);
            glCtx.texMatrixGeneration = bumpedGeneration(glCtx.texMatrixGeneration, glCtx.savedTexMatGen[depth]);
            glCtx.colorMatrixGeneration = bumpedGeneration(glCtx.colorMatrixGeneration, glCtx.savedColorMatGen[depth]);
        }
        if ((bump & StateSet.B_CURRENT) != 0) {
            final boolean colorStale = glCtx.colorGeneration != glCtx.savedColorGen[depth];
            if (colorStale) {
                glCtx.colorGeneration++;
                glCtx.dirtyColorAttrib = true;
            }
            final boolean normalStale = ShaderManager.getNormalGeneration() != glCtx.savedNormalGen[depth];
            if (normalStale) {
                ShaderManager.bumpNormalGeneration();
                glCtx.dirtyNormalAttrib = true;
            }
            final boolean texCoordStale = ShaderManager.getTexCoordGeneration() != glCtx.savedTexCoordGen[depth];
            if (texCoordStale) {
                ShaderManager.bumpTexCoordGeneration();
                glCtx.dirtyTexCoordAttrib = true;
            }
            if ((restore & StateSet.R_SECONDARY_COLOR) != 0 && (changed & StateSet.R_SECONDARY_COLOR) != 0) glCtx.fragmentGeneration++;
        }

        postVanillaBlendChangeIfMoved(blendSnapshotted);
        if ((restore & StateSet.R_PROGRAM) != 0 && (changed & StateSet.R_PROGRAM) != 0) {
            glUseProgram(glCtx.programStack.getValue());
        }
    }


    public static Matrix4fStack getMatrixStack() {
        return getMatrixStack(ctx());
    }

    static Matrix4fStack getMatrixStack(GLContextState glCtx) {
        switch (glCtx.matrixMode.getMode()) {
            case GL11.GL_MODELVIEW -> {
                return glCtx.modelViewMatrix;
            }
            case GL11.GL_PROJECTION -> {
                return glCtx.projectionMatrix;
            }
            case GL11.GL_TEXTURE -> {
                return glCtx.textures.getTextureUnitMatrix(glCtx.activeTextureUnit.getValue());
            }
            case GL11.GL_COLOR -> {
                return glCtx.colorMatrix;
            }
            default -> {
                LOGGER.warn("Unknown matrix mode {}, falling back to modelViewMatrix", glCtx.matrixMode.getMode());
                return glCtx.modelViewMatrix;
            }
        }
    }

    static void bumpMatrixGeneration(GLContextState glCtx) {
        switch (glCtx.matrixMode.getMode()) {
            case GL11.GL_MODELVIEW -> glCtx.mvGeneration++;
            case GL11.GL_PROJECTION -> glCtx.projGeneration++;
            case GL11.GL_TEXTURE -> glCtx.texMatrixGeneration++;
            case GL11.GL_COLOR -> glCtx.colorMatrixGeneration++;
            default -> {
                LOGGER.warn("Unknown matrix mode {}, falling back to mvGeneration", glCtx.matrixMode.getMode());
                glCtx.mvGeneration++;
            }
        }
    }


    static final Matrix4f multMatrix = new Matrix4f();


    public static final Matrix4d conversionMatrix4d = new Matrix4d();
    public static final Matrix4f conversionMatrix4f = new Matrix4f();


    static final Vector3f rotation = new Vector3f();


    static final Matrix4f gluMatrix = new Matrix4f();
    static final Matrix4f gluMatrix2 = new Matrix4f();
    static final Vector4f gluVec4 = new Vector4f();
    static final FloatBuffer gluBuffer = BufferUtils.createFloatBuffer(16);


    /**
     * Resolves the TextureInfo of the currently bound 2D texture, preferring the per-context
     * binding cache when caching is enabled. A non-2D bind owns the unit's single slot, so it cannot answer for 2D;
     * the hidden 2D binding the driver keeps for that unit is the texture the 2D calls edit.
     */
    static TextureInfo getBoundTextureInfo() {
        final GLContextState glCtx = ctx();
        if (isCachingEnabled()) {
            final TextureBindingStack binding = glCtx.textures.getTextureUnitBindings(glCtx.activeTextureUnit.getValue());
            if (GLSMTextureLifetime.is2D(binding.getTarget())) return binding.getOrResolveInfo();
        }
        return TextureInfoCache.INSTANCE.getInfo(getBoundTextureForServerState());
    }

    /** Auto-mipmap: regenerate mipmaps after a base-level upload when GL_GENERATE_MIPMAP is set. */
    static void maybeGenerateMipmap(int target, int level) {
        if (target != GL11.GL_TEXTURE_2D) return;
        final TextureInfo info = getBoundTextureInfo();
        if (info != null && info.isGenerateMipmap() && level == info.getBaseLevel() && level < info.getMaxLevel()) {
            EXECUTOR.generateMipmap(target);
        }
    }

    /**
     * GL_GENERATE_MIPMAP was removed in GL 3.1 core; track it on the TextureInfo instead of
     * forwarding to the driver. Returns true when the pname was consumed here.
     */
    static boolean handleRemovedTexParam(int target, int pname, int value) {
        if (pname != GL14.GL_GENERATE_MIPMAP) return false;
        if (target == GL11.GL_TEXTURE_2D) {
            final TextureInfo info = getBoundTextureInfo();
            if (info != null) info.setGenerateMipmap(value != 0);
        }
        return true;
    }


    /** LWJGL3 array-signature variants used by kirino's texture accessors. */
    public static void glTexParameteriv(int target, int pname, int[] params) {
        glTexParameter(target, pname, IntBuffer.wrap(params));
    }

    public static void glTexParameterfv(int target, int pname, float[] params) {
        glTexParameter(target, pname, FloatBuffer.wrap(params));
    }

    public static void glTexParameterIiv(int target, int pname, int[] params) {
        EXECUTOR.texParameterIiv(target, pname, IntBuffer.wrap(params));
    }

    public static void glTexParameterIuiv(int target, int pname, int[] params) {
        EXECUTOR.texParameterIuiv(target, pname, IntBuffer.wrap(params));
    }


    public static int getTexParameterOrDefault(int texture, int pname, IntSupplier defaultSupplier) {
        final TextureInfo info = TextureInfoCache.INSTANCE.getInfo(texture);
        if (info == null) {
            if (isRecordingDisplayList()) {
                throw new IllegalStateException(String.format(
                    "glGetTexParameteri called during display list recording with no cached TextureInfo for texture %d. " +
                        "Cannot query OpenGL state during compilation!", texture));
            }
            return defaultSupplier.getAsInt();
        }
        return switch (pname) {
            case GL11.GL_TEXTURE_MIN_FILTER -> info.getMinFilter();
            case GL11.GL_TEXTURE_MAG_FILTER -> info.getMagFilter();
            case GL11.GL_TEXTURE_WRAP_S -> info.getWrapS();
            case GL11.GL_TEXTURE_WRAP_T -> info.getWrapT();
            case GL12.GL_TEXTURE_MAX_LEVEL -> info.getMaxLevel();
            case GL12.GL_TEXTURE_MIN_LOD -> info.getMinLod();
            case GL12.GL_TEXTURE_MAX_LOD -> info.getMaxLod();
            default -> {
                if (isRecordingDisplayList()) {
                    throw new IllegalStateException(String.format(
                        "glGetTexParameteri called during display list recording with uncached pname 0x%s for texture %d. " +
                            "Cannot query OpenGL state during compilation!", Integer.toHexString(pname), texture));
                }
                yield defaultSupplier.getAsInt();
            }
        };
    }


    public static float glGetTexLevelParameterf(int target, int level, int pname) {
        return glGetTexLevelParameteri(target, level, pname);
    }


    static void getTexImageViaFboReadPixels(int target, int level, int format, int type, Buffer pixels) {
        final int texId = target == GL11.GL_TEXTURE_2D ? getBoundTextureForServerState() : 0;
        if (texId == 0) {
            if (target != GL11.GL_TEXTURE_2D) {
                LOGGER.warn("glGetTexImage ES: unsupported target 0x{}", Integer.toHexString(target));
            }
            return;
        }
        final int width = EXECUTOR.getTexLevelParameteri(target, level, GL11.GL_TEXTURE_WIDTH);
        final int height = EXECUTOR.getTexLevelParameteri(target, level, GL11.GL_TEXTURE_HEIGHT);
        if (width <= 0 || height <= 0) return;

        final int prevReadFb = EXECUTOR.getInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        final int fbo = EXECUTOR.genFramebuffers();
        try {
            EXECUTOR.bindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fbo);
            EXECUTOR.framebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, target, texId, level);
            final int status = EXECUTOR.checkFramebufferStatus(GL30.GL_READ_FRAMEBUFFER);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                LOGGER.warn("glGetTexImage ES: FBO incomplete (0x{})", Integer.toHexString(status));
                return;
            }
            final boolean bgra = format == GL12.GL_BGRA;
            final int esType = remapPixelTypeForGLES(format, type);
            final int esFormat = bgra ? GL11.GL_RGBA : format;
            suspendPixelPackBuffer();
            try {
                if (pixels instanceof ByteBuffer bb) {
                    EXECUTOR.readPixels(0, 0, width, height, esFormat, esType, bb);
                } else if (pixels instanceof IntBuffer ib) {
                    EXECUTOR.readPixels(0, 0, width, height, esFormat, esType, ib);
                }
                if (bgra) swapRedBlueInPlace(pixels);
            } finally {
                restorePixelPackBuffer();
            }
        } finally {
            EXECUTOR.bindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevReadFb);
            EXECUTOR.deleteFramebuffers(fbo);
        }
    }

    private static int swapRedBlueChannels(int word) {
        return (word & 0xFF00FF00) | ((word & 0xFF) << 16) | ((word >> 16) & 0xFF);
    }

    private static void swapRedBlueInPlace(Buffer pixels) {
        if (pixels instanceof ByteBuffer bb) {
            final int end = bb.limit() - 3;
            for (int i = bb.position(); i < end; i += 4) {
                final byte first = bb.get(i);
                final byte third = bb.get(i + 2);
                bb.put(i, third);
                bb.put(i + 2, first);
            }
        } else if (pixels instanceof IntBuffer ib) {
            final int end = ib.limit();
            for (int i = ib.position(); i < end; i++) {
                ib.put(i, swapRedBlueChannels(ib.get(i)));
            }
        }
    }


    // ---- Texture image / storage wrappers (cleanroom slice, q-facet-v040-1334) ----
    // Spec for every wrapper below, re-derived from the Facet interface
    // contract (not from the converted text):
    //   1. bracket the executor call with GPU-command BEGIN/END records
    //      (operand0 = texture id, operand1 = packed width/height, or the
    //      mip level / 0 where no extent exists),
    //   2. uploads additionally suspend the pixel-unpack buffer around the
    //      executor call so client-memory pixels are not reinterpreted as
    //      buffer offsets, and restore it afterwards,
    //   3. finish with a GPU checkpoint for the same command type.
    // Readbacks instead suspend the pixel-pack buffer around the call.
    // Order and failure behaviour are part of the contract: if the executor
    // call throws, the restore / END record / checkpoint do not run, exactly
    // as in the pre-rewrite wrappers. Capturing lambdas are acceptable here:
    // texture uploads/storage/readbacks are bulk operations, never per-vertex.
    private static void texCommand(GpuCommandType type, int texture, int operand1,
                                   boolean suspendUnpack, Runnable body) {
        recordGpuCommand(type, GpuCommandPhase.BEGIN, texture, operand1);
        if (suspendUnpack) suspendPixelUnpackBuffer();
        body.run();
        if (suspendUnpack) restorePixelUnpackBuffer();
        recordGpuCommand(type, GpuCommandPhase.END, texture, operand1);
        gpuCheckpoint(type);
    }

    private static void texReadback(Runnable body) {
        suspendPixelPackBuffer();
        body.run();
        restorePixelPackBuffer();
    }

    public static void glClearTexSubImage(int texture, int level, int xoffset, int yoffset, int zoffset, int width, int height, int depth, int format, int type, ByteBuffer data) {
        texCommand(GpuCommandType.CLEAR_TEX_IMAGE, texture, level, false,
            () -> EXECUTOR.clearTexSubImage(texture, level, xoffset, yoffset, zoffset, width, height, depth, format, type, data));
    }

    /** DSA texture parameter paths recover the target from the GLSM-side cache (set at glCreateTextures). */
    private static int dsaTargetOf(int texture) {
        final TextureInfo info = TextureInfoCache.INSTANCE.peekInfo(texture);
        return info != null ? info.getTarget() : 0;
    }

    public static void glTextureParameteri(int texture, int pname, int param) {
        final int remapped = remapTexClamp(pname, param);
        final int target = dsaTargetOf(texture);
        if (updateTexParameteriCache(target, texture, pname, remapped)) {
            EXECUTOR.textureParameteri(texture, target, pname, remapped);
        }
    }

    public static void glTextureParameterf(int texture, int pname, float param) {
        final float remapped = remapTexClamp(pname, param);
        final int target = dsaTargetOf(texture);
        if (updateTexParameterfCache(target, texture, pname, remapped)) {
            EXECUTOR.textureParameterf(texture, target, pname, remapped);
        }
    }

    public static void glTextureParameteriv(int texture, int pname, int[] params) {
        // Refuse an undefined enum before the clamp remap touches the caller's array.
        if (params.length > 0 && !validTexParameterEnum(pname, params[0])) return;
        final IntBuffer buf = IntBuffer.wrap(params);
        remapTexClampBuffer(pname, buf);
        EXECUTOR.textureParameteriv(texture, dsaTargetOf(texture), pname, buf);
    }

    public static void glTextureParameterfv(int texture, int pname, float[] params) {
        if (params.length > 0 && !validTexParameterEnum(pname, Math.round(params[0]))) return;
        if (params.length > 0) params[0] = remapTexClamp(pname, params[0]);
        EXECUTOR.textureParameterfv(texture, dsaTargetOf(texture), pname, FloatBuffer.wrap(params));
    }

    public static void glTextureParameterIiv(int texture, int pname, int[] params) {
        if (params.length > 0 && !validTexParameterEnum(pname, params[0])) return;
        EXECUTOR.textureParameterIiv(texture, dsaTargetOf(texture), pname, IntBuffer.wrap(params));
    }

    public static void glTextureParameterIuiv(int texture, int pname, int[] params) {
        if (params.length > 0 && !validTexParameterEnum(pname, params[0])) return;
        EXECUTOR.textureParameterIuiv(texture, dsaTargetOf(texture), pname, IntBuffer.wrap(params));
    }

    public static void glTexStorage3D(int target, int levels, int internalFormat, int width, int height, int depth) {
        texCommand(GpuCommandType.TEX_STORAGE_3D, getBoundTextureForGpuDiagnostics(), packDimensions(width, height), false,
            () -> EXECUTOR.texStorage3D(target, levels, internalFormat, width, height, depth));
    }

    public static void glTextureStorage3D(int texture, int levels, int internalFormat, int width, int height, int depth) {
        texCommand(GpuCommandType.TEX_STORAGE_3D, texture, packDimensions(width, height), false,
            () -> EXECUTOR.textureStorage3D(texture, levels, internalFormat, width, height, depth));
    }

    public static void glTextureSubImage3D(int texture, int level, int xoffset, int yoffset, int zoffset, int width, int height, int depth, int format, int type, ByteBuffer pixels) {
        texCommand(GpuCommandType.TEX_SUB_IMAGE_3D, texture, packDimensions(width, height), true,
            () -> EXECUTOR.textureSubImage3D(texture, level, xoffset, yoffset, zoffset, width, height, depth, format, type, pixels));
    }

    public static void glCompressedTexImage2D(int target, int level, int internalFormat, int width, int height, int border, ByteBuffer pixels) {
        texCommand(GpuCommandType.TEX_IMAGE_2D, getBoundTextureForGpuDiagnostics(), packDimensions(width, height), true,
            () -> EXECUTOR.compressedTexImage2D(target, level, internalFormat, width, height, border, pixels));
    }

    public static void glCompressedTexImage2D(int target, int level, int internalFormat, int width, int height, int border, int imageSize, long data) {
        texCommand(GpuCommandType.TEX_IMAGE_2D, getBoundTextureForGpuDiagnostics(), packDimensions(width, height), true,
            () -> EXECUTOR.compressedTexImage2D(target, level, internalFormat, width, height, border, imageSize, data));
    }

    public static void glCompressedTexSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height, int format, ByteBuffer pixels) {
        texCommand(GpuCommandType.TEX_SUB_IMAGE_2D, getBoundTextureForGpuDiagnostics(), packDimensions(width, height), true,
            () -> EXECUTOR.compressedTexSubImage2D(target, level, xoffset, yoffset, width, height, format, pixels));
    }

    public static void glCompressedTexImage3D(int target, int level, int internalFormat, int width, int height, int depth, int border, ByteBuffer pixels) {
        texCommand(GpuCommandType.TEX_IMAGE_3D, getBoundTextureForGpuDiagnostics(), packDimensions(width, height), true,
            () -> EXECUTOR.compressedTexImage3D(target, level, internalFormat, width, height, depth, border, pixels));
    }

    public static void glCompressedTexSubImage3D(int target, int level, int xoffset, int yoffset, int zoffset, int width, int height, int depth, int format, ByteBuffer pixels) {
        texCommand(GpuCommandType.TEX_SUB_IMAGE_3D, getBoundTextureForGpuDiagnostics(), packDimensions(width, height), true,
            () -> EXECUTOR.compressedTexSubImage3D(target, level, xoffset, yoffset, zoffset, width, height, depth, format, pixels));
    }

    public static void glCompressedTextureSubImage3D(int texture, int level, int xoffset, int yoffset, int zoffset, int width, int height, int depth, int format, ByteBuffer pixels) {
        texCommand(GpuCommandType.TEX_SUB_IMAGE_3D, texture, packDimensions(width, height), true,
            () -> EXECUTOR.compressedTextureSubImage3D(texture, level, xoffset, yoffset, zoffset, width, height, depth, format, pixels));
    }

    public static void glCopyTextureSubImage3D(int texture, int level, int xoffset, int yoffset, int zoffset, int x, int y, int width, int height) {
        texCommand(GpuCommandType.COPY_TEX_SUB_IMAGE_2D, texture, packDimensions(width, height), false,
            () -> EXECUTOR.copyTextureSubImage3D(texture, level, xoffset, yoffset, zoffset, x, y, width, height));
    }

    public static void glGenerateTextureMipmap(int texture) {
        texCommand(GpuCommandType.GENERATE_MIPMAP, texture, 0, false,
            () -> EXECUTOR.generateTextureMipmap(texture));
    }

    public static int glGetTextureLevelParameteri(int texture, int level, int pname) {
        return EXECUTOR.getTextureLevelParameteri(texture, level, pname);
    }

    public static float glGetTextureLevelParameterf(int texture, int level, int pname) {
        return EXECUTOR.getTextureLevelParameteri(texture, level, pname);
    }

    public static void glGetTextureImage(int texture, int level, int format, int type, ByteBuffer pixels) {
        texReadback(() -> EXECUTOR.getTextureImage(texture, level, format, type, pixels));
    }

    public static void glGetCompressedTextureImage(int texture, int level, ByteBuffer pixels) {
        texReadback(() -> EXECUTOR.getCompressedTextureImage(texture, level, pixels));
    }

    public static void glGetCompressedTexImage(int target, int level, ByteBuffer pixels) {
        texReadback(() -> EXECUTOR.getCompressedTexImage(target, level, pixels));
    }


    // Material parameter dispatch (cleanroom slice, q-facet-v040-1334):
    // one table-driven core for front/back x Float/Int buffers. Unknown
    // pnames are ignored, matching the pre-rewrite switches.
    private static <B extends Buffer> void applyMaterial(MaterialState material, int pname, B params,
            BiConsumer<MaterialState, B> ambient, BiConsumer<MaterialState, B> diffuse,
            BiConsumer<MaterialState, B> specular, BiConsumer<MaterialState, B> emission,
            BiConsumer<MaterialState, B> shininess, BiConsumer<MaterialState, B> colorIndexes) {
        switch (pname) {
            case GL11.GL_AMBIENT -> ambient.accept(material, params);
            case GL11.GL_DIFFUSE -> diffuse.accept(material, params);
            case GL11.GL_SPECULAR -> specular.accept(material, params);
            case GL11.GL_EMISSION -> emission.accept(material, params);
            case GL11.GL_SHININESS -> shininess.accept(material, params);
            case GL11.GL_AMBIENT_AND_DIFFUSE -> {
                // setAmbient consumes the buffer; rewind so setDiffuse
                // reads the same values (q-1303).
                params.mark();
                ambient.accept(material, params);
                params.reset();
                diffuse.accept(material, params);
            }
            case GL11.GL_COLOR_INDEXES -> colorIndexes.accept(material, params);
            default -> { }
        }
    }

    static void glMaterialFront(int pname, FloatBuffer params) {
        applyMaterial(ctx().frontMaterial, pname, params, MaterialState::setAmbient, MaterialState::setDiffuse,
            MaterialState::setSpecular, MaterialState::setEmission, MaterialState::setShininess, MaterialState::setColorIndexes);
    }

    static void glMaterialBack(int pname, FloatBuffer params) {
        applyMaterial(ctx().backMaterial, pname, params, MaterialState::setAmbient, MaterialState::setDiffuse,
            MaterialState::setSpecular, MaterialState::setEmission, MaterialState::setShininess, MaterialState::setColorIndexes);
    }

    static void glMaterialFront(int pname, IntBuffer params) {
        applyMaterial(ctx().frontMaterial, pname, params, MaterialState::setAmbient, MaterialState::setDiffuse,
            MaterialState::setSpecular, MaterialState::setEmission, MaterialState::setShininess, MaterialState::setColorIndexes);
    }

    static void glMaterialBack(int pname, IntBuffer params) {
        applyMaterial(ctx().backMaterial, pname, params, MaterialState::setAmbient, MaterialState::setDiffuse,
            MaterialState::setSpecular, MaterialState::setEmission, MaterialState::setShininess, MaterialState::setColorIndexes);
    }


    // Missing GL commands from Mesa cross-check


    public static void prepareWideLineEmulation(int drawMode) {
        final GLContextState glCtx = ctx();
        setLineStippleActive((LineQuads.isLineMode(drawMode) || glCtx.lineQuadsActive) && glCtx.lineStippleState.isEnabled());
    }

    /**
     * Line stipple emulation feeds a flat varying from each segment's first vertex, so the
     * provoking vertex convention must flip while stippled lines are drawn (GL default is
     * LAST_VERTEX_CONVENTION). Only touched on transitions to avoid redundant driver calls.
     */
    static void setLineStippleActive(boolean active) {
        if (lineStippleActive != active) {
            lineStippleActive = active;
            // Restore the user's own convention, not a hardcoded LAST: a guest
            // that set GL_FIRST_VERTEX_CONVENTION kept losing it after the
            // first stippled line draw (q-1193).
            EXECUTOR.provokingVertex(active ? GL32.GL_FIRST_VERTEX_CONVENTION : ctx().provokingVertexMode);
        }
    }


    /** LWJGL2 {@code Util.checkGLError} semantics: throw on any pending GL error. */

    /**
     * Redirect target for {@code GLContext.getCapabilities()} call sites: the ASM redirector
     * rewrites them here so a backend can substitute its own capabilities view. The GL backend
     * has no override, so this is a plain passthrough.
     */
    public static GlCapabilities currentContextCapabilities() {
        return capabilities;
    }


    static String decodeShaderSourceString(long strings, long lengths, int i) {
        final long strAddr = MemoryUtilities.memGetAddress(strings + (long) i * Pointer.POINTER_SIZE);
        final int len = lengths == MemoryUtilities.NULL ? -1 : MemoryUtilities.memGetInt(lengths + (long) i * 4);
        return len < 0 ? MemoryUtilities.memUTF8(strAddr) : MemoryUtilities.memUTF8(strAddr, len);
    }


    /** Check shader type to determine if fragment output transformation is needed. */
    static boolean isFragmentShader(int shader) {
        return EXECUTOR.getShaderi(shader, GL20.GL_SHADER_TYPE) == GL20.GL_FRAGMENT_SHADER;
    }


    /** Hint targets the converter emulates itself; every other target is forwarded to the driver. */
    private static final int[] EMULATED_HINTS = {
        GL11.GL_PERSPECTIVE_CORRECTION_HINT, GL11.GL_POINT_SMOOTH_HINT, GL11.GL_FOG_HINT,
        GL14.GL_GENERATE_MIPMAP_HINT
    };

    /** Packed hint targets in {@link GLContextState#hintState} order; each owns the 2 bits at twice its index. */
    private static final int[] PACKED_HINT_TARGETS = {
        GL11.GL_PERSPECTIVE_CORRECTION_HINT, GL11.GL_POINT_SMOOTH_HINT, GL11.GL_LINE_SMOOTH_HINT,
        GL11.GL_POLYGON_SMOOTH_HINT, GL11.GL_FOG_HINT, GL13.GL_TEXTURE_COMPRESSION_HINT,
        GL14.GL_GENERATE_MIPMAP_HINT, GL20.GL_FRAGMENT_SHADER_DERIVATIVE_HINT
    };

    /** Whether {@code glHint} accepts the target on the core profile. */
    static boolean isDriverHint(int target) {
        for (final int emulated : EMULATED_HINTS) {
            if (target == emulated) return false;
        }
        return true;
    }

    /** Bit offset of a hint target in the packed {@link GLContextState#hintState}, or -1 when untracked. */
    static int hintShift(int target) {
        for (int i = 0; i < PACKED_HINT_TARGETS.length; i++) {
            if (target == PACKED_HINT_TARGETS[i]) return i * 2;
        }
        return -1;
    }

    static boolean isHintMode(int hint) {
        return hint == GL11.GL_FASTEST || hint == GL11.GL_NICEST || hint == GL11.GL_DONT_CARE;
    }

    /** Hint mode stored for {@code target} in the packed hint state. */
    static int hintMode(GLContextState glCtx, int target) {
        final int shift = hintShift(target);
        if (shift < 0) {
            throw new IllegalArgumentException("Pname 0x" + Integer.toHexString(target) + " is not a packed hint target");
        }
        return HINT_MODE_BY_BITS[glCtx.hintState.getValue() >>> shift & 3];
    }

    /** Packed 2-bit hint mode decode: 1 = fastest, 2 = nicest, 0 and 3 = don't care. */
    private static final int[] HINT_MODE_BY_BITS = {
        GL11.GL_DONT_CARE, GL11.GL_FASTEST, GL11.GL_NICEST, GL11.GL_DONT_CARE
    };

    private static final int[] DRIVER_HINTS = {
        GL11.GL_LINE_SMOOTH_HINT, GL11.GL_POLYGON_SMOOTH_HINT, GL13.GL_TEXTURE_COMPRESSION_HINT, GL20.GL_FRAGMENT_SHADER_DERIVATIVE_HINT
    };

    static void applyHintState(GLContextState glCtx) {
        for (final int target : DRIVER_HINTS) {
            EXECUTOR.hint(target, hintMode(glCtx, target));
        }
    }


    /**
     * {@code glClipControl} (GL 4.5): writes the clip control ledger, the household state both
     * surfaces' integer queries read back. What the values can honestly mean on this converter
     * is the ledger's own contract (see {@code ClipControlState}): a call the converter cannot
     * honour is a counted refusal there, never a silent no-op here.
     */
    public static void glClipControl(int origin, int depthMode) {
        org.soutalab.facet.vulkan.ClipControlState.current().clipControl(origin, depthMode);
    }

    /** Returns true if any GL_CLIP_PLANE0..7 is currently enabled. */


    // Draw Buffer Commands (GL 2.0+)


    // Stencil Separate Functions (GL 2.0+)


    static void invalidateDeletedBuffer(int buffer) {
        if (buffer == 0) return;
        final GLContextState glCtx = ctx();
        if (glCtx.boundVBO == buffer) {
            glCtx.boundVBO = 0;
        }
        if (glCtx.boundPixelUnpackBuffer == buffer) glCtx.boundPixelUnpackBuffer = 0;
        if (glCtx.boundPixelPackBuffer == buffer) glCtx.boundPixelPackBuffer = 0;
        if (glCtx.boundCopyReadBuffer == buffer) glCtx.boundCopyReadBuffer = 0;
        if (glCtx.boundCopyWriteBuffer == buffer) glCtx.boundCopyWriteBuffer = 0;
        for (int i = 0; i < INDEXED_BUFFER_SLOTS; i++) {
            if (glCtx.uniformBufferBindings[i] == buffer) glCtx.uniformBufferBindings[i] = 0;
            if (glCtx.storageBufferBindings[i] == buffer) glCtx.storageBufferBindings[i] = 0;
        }
        glCtx.vaos.onDeleteBuffer(buffer);
    }


    static void suspendPixelUnpackBuffer() {
        if (ctx().boundPixelUnpackBuffer != 0) {
            EXECUTOR.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
        }
    }

    static void restorePixelUnpackBuffer() {
        if (ctx().boundPixelUnpackBuffer != 0) {
            EXECUTOR.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, ctx().boundPixelUnpackBuffer);
        }
    }

    static void suspendPixelPackBuffer() {
        if (ctx().boundPixelPackBuffer != 0) {
            EXECUTOR.bindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
        }
    }

    static void restorePixelPackBuffer() {
        if (ctx().boundPixelPackBuffer != 0) {
            EXECUTOR.bindBuffer(GL21.GL_PIXEL_PACK_BUFFER, ctx().boundPixelPackBuffer);
        }
    }


    public static void nglBufferSubData(int target, long offset, long size, long data) { glBufferSubData(target, offset, MemoryUtilities.memByteBuffer(data, checkedSize(size))); }
    public static void nglGetBufferSubData(int target, long offset, long size, long data) { glGetBufferSubData(target, offset, MemoryUtilities.memByteBuffer(data, checkedSize(size))); }


    static ByteBuffer copyOf(short[] data) {
        final ByteBuffer bb = MemoryUtilities.memAlloc(data.length << 1);
        bb.asShortBuffer().put(data);
        return bb;
    }

    static ByteBuffer copyOf(int[] data) {
        final ByteBuffer bb = MemoryUtilities.memAlloc(data.length << 2);
        bb.asIntBuffer().put(data);
        return bb;
    }

    static ByteBuffer copyOf(long[] data) {
        final ByteBuffer bb = MemoryUtilities.memAlloc(data.length << 3);
        bb.asLongBuffer().put(data);
        return bb;
    }

    static ByteBuffer copyOf(float[] data) {
        final ByteBuffer bb = MemoryUtilities.memAlloc(data.length << 2);
        bb.asFloatBuffer().put(data);
        return bb;
    }

    static ByteBuffer copyOf(double[] data) {
        final ByteBuffer bb = MemoryUtilities.memAlloc(data.length << 3);
        bb.asDoubleBuffer().put(data);
        return bb;
    }


    public static boolean isVBOBound() {
        return ctx().boundVBO != 0;
    }

    public static boolean vendorIsAMD() {
        return VENDOR == AMD;
    }

    public static boolean vendorIsIntel() {
        return VENDOR == INTEL;
    }

    public static boolean vendorIsMesa() {
        return VENDOR == MESA;
    }

    public static boolean vendorIsNVIDIA() {
        return VENDOR == NVIDIA;
    }


    public static void glDeleteRenderbuffers(IntBuffer renderbuffers) {
        for (int i = renderbuffers.position(); i < renderbuffers.limit(); i++) glDeleteRenderbuffers(renderbuffers.get(i));
    }

    public static void glDeleteRenderbuffers(int[] renderbuffers) {
        for (int renderbuffer : renderbuffers) glDeleteRenderbuffers(renderbuffer);
    }


    public static void glDeleteQueries(IntBuffer ids) {
        for (int i = ids.position(); i < ids.limit(); i++) glDeleteQueries(ids.get(i));
    }

    public static void glDeleteQueries(int[] ids) {
        for (int id : ids) glDeleteQueries(id);
    }


    public static void glGetQueryObjectui64(int id, int pname, LongBuffer params) {
        params.put(params.position(), EXECUTOR.getQueryObjectui64(id, pname));
    }


    /**
     * Redirect target for {@code org.lwjgl.opengl.GLUtil.setupDebugMessageCallback(PrintStream)}.
     * GLUtil is core-excluded from transformation, so the call sites in mod classes (Distant
     * Horizons' debug logger) are rewritten to this entry point instead.
     */
    public static Callback setupDebugMessageCallback(PrintStream stream) {
        return GLUtil.setupDebugMessageCallback(stream);
    }


    private static void checkMismatch(int cap) {
        final int cached = GLSMQueries.glGetInteger(cap);
        final int actual = EXECUTOR.getInteger(cap);
        if (actual != cached) {
            throw new IllegalStateException("GLSM Mismatch! cap=" + cap + " cached=" + cached + " actual=" + actual);
        }
    }


    /**
     * The {@code angelica.ffp.warnOnUnsupported} switch over its raw
     * property value, resolved through the tree's switch grammar
     * ({@link DebugProps}) so {@code =1} and a padded {@code " true "}
     * downgrade unsupported fixed-function calls to once-per-function
     * warnings as asked instead of raw {@code Boolean.parseBoolean}
     * silently reading them as off and keeping the throw. Unset or
     * unrecognised values stay off (the throw stays, as before).
     */
    static boolean ffpWarnOnUnsupported(String raw) {
        return DebugProps.parse(raw, false);
    }

    static final boolean FFP_WARN_ON_UNSUPPORTED = ffpWarnOnUnsupported(System.getProperty("angelica.ffp.warnOnUnsupported"));

    static final Set<String> warnedFFPFunctions = new HashSet<>();


    /**
     * Entity glow outline. Mirrors vanilla GlStateManager.enableOutlineMode: switches the active texture unit's texenv to
     * GL_COMBINE wired so the fragment color is replaced by the given outline color, letting the entity render as a flat
     * silhouette. All state changes flow through the tracked glTexEnv/glTexEnvi paths, so FFP shaders pick them up.
     */
    public static void enableOutlineMode(int color) {
        final FloatBuffer envColor = BufferUtils.createFloatBuffer(4);
        envColor.put(0, (color >> 16 & 255) / 255.0F);
        envColor.put(1, (color >> 8 & 255) / 255.0F);
        envColor.put(2, (color & 255) / 255.0F);
        envColor.put(3, (color >> 24 & 255) / 255.0F);
        glTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_COLOR, envColor);
        applyOutlineTexEnv(GL13.GL_COMBINE, GL13.GL_REPLACE, GL13.GL_CONSTANT, GL13.GL_REPLACE, GL13.GL_PREVIOUS);
    }

    /** Reverts enableOutlineMode to the default modulate texenv. */
    public static void disableOutlineMode() {
        applyOutlineTexEnv(GL11.GL_MODULATE, GL11.GL_MODULATE, GL11.GL_TEXTURE, GL11.GL_MODULATE, GL11.GL_TEXTURE);
    }

    /** The seven tracked texenv writes shared by outline enable/disable, in their fixed order. */
    private static void applyOutlineTexEnv(int mode, int combineRgb, int sourceRgb, int combineAlpha, int sourceAlpha) {
        glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, mode);
        glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_COMBINE_RGB, combineRgb);
        glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_SOURCE0_RGB, sourceRgb);
        glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_OPERAND0_RGB, GL11.GL_SRC_COLOR);
        glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_COMBINE_ALPHA, combineAlpha);
        glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_SOURCE0_ALPHA, sourceAlpha);
        glTexEnvi(GL11.GL_TEXTURE_ENV, GL13.GL_OPERAND0_ALPHA, GL11.GL_SRC_ALPHA);
    }


    /**
     * Scalar glTexEnvi/glTexEnvf dispatch. glTexEnv is removed in core profile. GL_TEXTURE_FILTER_CONTROL (LOD bias) is remapped to glTexParameterf. All
     * GL_TEXTURE_ENV parameters including GL_COMBINE sub-params are tracked in per-unit TexEnvState.
     */
    static void handleTexEnvScalar(int target, int pname, float param) {
        beforeUncapturedStateChange();
        if (target == GL14.GL_TEXTURE_FILTER_CONTROL) {
            // LOD bias via legacy glTexEnv path — remap to core-profile glTexParameterf
            glTexParameterf(GL11.GL_TEXTURE_2D, GL14.GL_TEXTURE_LOD_BIAS, param);
            return;
        }
        if (target != GL11.GL_TEXTURE_ENV) return;

        final int unit = ctx().activeTextureUnit.getValue();
        final var envState = ctx().textures.getTexEnvState(unit);
        envState.beforeModify();
        final int iparam = (int) param;

        if (applyTexEnvScalar(envState, pname, iparam, param)) {
            ctx().fragmentGeneration++;
            // Mirror into the store model replay reads (#3655): the deobfuscated texEnv mixin
            // hooks never fire in production, so vanilla setBrightness writes landed only in
            // this stub state and combinedColor() stayed null. Unit-explicit: the stub's
            // active unit, not the bindings unit. Rounded like the direct-GL SEM route.
            org.soutalab.facet.vulkan.NativeTextureEnvironment.current()
                    .parameter(unit, target, pname, Math.round(param));
        }
    }


    /**
     * Writes one scalar texenv pname into {@code envState}; returns whether the pname is tracked
     * (the caller bumps the fragment generation only then). Unknown pnames are silently ignored —
     * other mods may pass unrecognized params. Scale pnames keep the raw float; the rest take the
     * truncating int cast.
     */
    private static boolean applyTexEnvScalar(TexEnvState envState, int pname, int iparam, float param) {
        switch (pname) {
            case GL11.GL_TEXTURE_ENV_MODE -> envState.mode = iparam;
            case GL13.GL_COMBINE_RGB -> envState.combineRgb = iparam;
            case GL13.GL_COMBINE_ALPHA -> envState.combineAlpha = iparam;
            case GL13.GL_SOURCE0_RGB -> envState.sourceRgb[0] = iparam;
            case GL13.GL_SOURCE1_RGB -> envState.sourceRgb[1] = iparam;
            case GL13.GL_SOURCE2_RGB -> envState.sourceRgb[2] = iparam;
            case GL13.GL_SOURCE0_ALPHA -> envState.sourceAlpha[0] = iparam;
            case GL13.GL_SOURCE1_ALPHA -> envState.sourceAlpha[1] = iparam;
            case GL13.GL_SOURCE2_ALPHA -> envState.sourceAlpha[2] = iparam;
            case GL13.GL_OPERAND0_RGB -> envState.operandRgb[0] = iparam;
            case GL13.GL_OPERAND1_RGB -> envState.operandRgb[1] = iparam;
            case GL13.GL_OPERAND2_RGB -> envState.operandRgb[2] = iparam;
            case GL13.GL_OPERAND0_ALPHA -> envState.operandAlpha[0] = iparam;
            case GL13.GL_OPERAND1_ALPHA -> envState.operandAlpha[1] = iparam;
            case GL13.GL_OPERAND2_ALPHA -> envState.operandAlpha[2] = iparam;
            case GL13.GL_RGB_SCALE -> envState.scaleRgb = param;
            case GL11.GL_ALPHA_SCALE -> envState.scaleAlpha = param;
            default -> {
                return false;
            }
        }
        return true;
    }

    static final float[] texGenTempPlane = new float[4];


    static boolean selectWarned = false;


    private static final IntBuffer SHADER_BUF = BufferUtils.createIntBuffer(8);

    /**
     * If a program has a fragment shader but no vertex shader, generate a passthrough vertex shader from the fragment's in declarations and attach it.
     */
    static void generateVertexShaderIfNeeded(int program) {
        final int shaderCount = EXECUTOR.getProgrami(program, GL20.GL_ATTACHED_SHADERS);
        if (shaderCount == 0 || shaderCount > SHADER_BUF.capacity()) return;

        SHADER_BUF.clear().limit(shaderCount);
        EXECUTOR.getAttachedShaders(program, null, SHADER_BUF);

        int fragmentShader = 0;
        boolean hasVertex = false;
        for (int i = 0; i < shaderCount && !hasVertex; i++) {
            final int shader = SHADER_BUF.get(i);
            final int type = EXECUTOR.getShaderi(shader, GL20.GL_SHADER_TYPE);
            hasVertex = type == GL20.GL_VERTEX_SHADER;
            if (!hasVertex && type == GL20.GL_FRAGMENT_SHADER) {
                fragmentShader = shader;
            }
        }

        if (hasVertex || fragmentShader == 0) return;

        // Fragment-only program — generate a passthrough vertex shader
        final String fragSource = EXECUTOR.getShaderSource(fragmentShader, 65536);
        final String vertSource = CompatShaderTransformer.generatePassthroughVertexShader(fragSource);

        final int vertShader = EXECUTOR.createShader(GL20.GL_VERTEX_SHADER);
        EXECUTOR.shaderSource(vertShader, vertSource);
        EXECUTOR.compileShader(vertShader);

        if (EXECUTOR.getShaderi(vertShader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            final String log = EXECUTOR.getShaderInfoLog(vertShader, 8192);
            LOGGER.warn("CompatShaderTransformer: Generated passthrough vertex shader failed to compile:\n{}\nSource:\n{}", log, vertSource);
            EXECUTOR.deleteShader(vertShader);
            return;
        }

        LOGGER.debug("CompatShaderTransformer: Generated passthrough vertex shader for fragment-only program {}", program);
        EXECUTOR.attachShader(program, vertShader);
        EXECUTOR.deleteShader(vertShader);
    }

    static long programLifetimeGeneration;


    public static void glDispatchCompute(int x, int y, int z) {
        recordGpuCommand(GpuCommandType.DISPATCH_COMPUTE, x, y << 16 | z & 0xFFFF);
        EXECUTOR.dispatchCompute(x, y, z);
    }


    private static final ByteBuffer TEXTURE_BYTES = ByteBuffer.wrap(TEXTURE.getBytes(StandardCharsets.US_ASCII));

    static boolean isTextureBuffer(ByteBuffer buf) {
        // The driver string is 7 bytes; an 8th byte counts only as a NUL terminator.
        final int len = buf.remaining();
        if (len < 7 || len > 8) return false;
        if (len == 8 && buf.get(buf.position() + 7) != 0) return false;
        return buf.slice(buf.position(), 7).equals(TEXTURE_BYTES);
    }


    public static void glUniform1ui(int location, int v0) {
        EXECUTOR.uniform1ui(location, v0);
    }

    public static void glUniform2ui(int location, int v0, int v1) {
        EXECUTOR.uniform2ui(location, v0, v1);
    }

    public static void glUniform3ui(int location, int v0, int v1, int v2) {
        EXECUTOR.uniform3ui(location, v0, v1, v2);
    }

    public static void glUniform4ui(int location, int v0, int v1, int v2, int v3) {
        EXECUTOR.uniform4ui(location, v0, v1, v2, v3);
    }

    public static void glUniform1d(int location, double v0) {
        EXECUTOR.uniform1d(location, v0);
    }


    // ARB_shader_objects buffer forms: the GL redirector rewrites ARBShaderObjects
    // glUniform{1..4}ARB calls to these same-named methods while preserving the caller's
    // descriptor, so every FloatBuffer/IntBuffer overload must exist here or the call
    // fails with NoSuchMethodError (Dynamic Surroundings aurora shader, issue #137).
    public static void glUniform1ARB(int location, FloatBuffer values) {
        glUniform1(location, values);
    }

    public static void glUniform1ARB(int location, IntBuffer values) {
        glUniform1(location, values);
    }

    public static void glUniform2ARB(int location, FloatBuffer values) {
        glUniform2(location, values);
    }

    public static void glUniform2ARB(int location, IntBuffer values) {
        glUniform2(location, values);
    }

    public static void glUniform3ARB(int location, FloatBuffer values) {
        glUniform3(location, values);
    }

    public static void glUniform3ARB(int location, IntBuffer values) {
        glUniform3(location, values);
    }

    public static void glUniform4ARB(int location, FloatBuffer values) {
        glUniform4(location, values);
    }

    public static void glUniform4ARB(int location, IntBuffer values) {
        glUniform4(location, values);
    }


    public static float glGetUniformf(int program, int location) {
        final FloatBuffer buf = BufferUtils.createFloatBuffer(1);
        EXECUTOR.getUniformfv(program, location, buf);
        return buf.get(0);
    }

    public static int glGetUniformi(int program, int location) {
        final IntBuffer buf = BufferUtils.createIntBuffer(1);
        EXECUTOR.getUniformiv(program, location, buf);
        return buf.get(0);
    }


    public static void setFog(int mode) {
        glFogi(GL11.GL_FOG_MODE, mode);
    }

    public static void setFogDensity(float density) {
        glFogf(GL11.GL_FOG_DENSITY, density);
    }

    public static void setFogStart(float start) {
        glFogf(GL11.GL_FOG_START, start);
    }

    public static void setFogEnd(float end) {
        glFogf(GL11.GL_FOG_END, end);
    }

    public static void enablePolygonOffset() {
        glEnable(GL11.GL_POLYGON_OFFSET_FILL);
    }

    public static void disablePolygonOffset() {
        glDisable(GL11.GL_POLYGON_OFFSET_FILL);
    }

    public static void enableColorLogic() {
        glEnable(GL11.GL_COLOR_LOGIC_OP);
    }

    public static void disableColorLogic() {
        glDisable(GL11.GL_COLOR_LOGIC_OP);
    }

    public static void enableTexGenCoord(int coord) {
        glEnable(texGenCapability(coord));
    }

    public static void disableTexGenCoord(int coord) {
        glDisable(texGenCapability(coord));
    }

    public static void texGen(int coord, int param) {
        glTexGeni(coord, GL11.GL_TEXTURE_GEN_MODE, param);
    }

    public static void texGen(int coord, int pname, FloatBuffer params) {
        glTexGen(coord, pname, params);
    }

    private static int texGenCapability(int coord) {
        return switch (coord) {
            case GL11.GL_S -> GL11.GL_TEXTURE_GEN_S;
            case GL11.GL_T -> GL11.GL_TEXTURE_GEN_T;
            case GL11.GL_R -> GL11.GL_TEXTURE_GEN_R;
            case GL11.GL_Q -> GL11.GL_TEXTURE_GEN_Q;
            default -> throw new IllegalArgumentException("Not a texture coordinate: " + coord);
        };
    }

    public static void bindTexture(int texture) {
        glBindTexture(GL11.GL_TEXTURE_2D, texture);
    }

    public static void enableNormalize() {
        glEnable(GL11.GL_NORMALIZE);
    }

    public static void disableNormalize() {
        glDisable(GL11.GL_NORMALIZE);
    }


    static void applyPolygonOffset(GLContextState glCtx) {
        final float clamp = glCtx.polygonState.getOffsetClamp();
        if (clamp == 0.0f) {
            EXECUTOR.polygonOffset(glCtx.polygonState.getOffsetFactor(), glCtx.polygonState.getOffsetUnits());
        } else {
            EXECUTOR.polygonOffsetClamp(glCtx.polygonState.getOffsetFactor(), glCtx.polygonState.getOffsetUnits(), clamp);
        }
    }


    public static int getColorMatrixGeneration() {
        return ctx().colorMatrixGeneration;
    }


    public static int getFragmentGeneration() {
        return ctx().fragmentGeneration;
    }

    public static int getColorGeneration() {
        return ctx().colorGeneration;
    }

    /**
     * Bumps {@code lightingGeneration} after a direct-GL excursion entry seeds GLSM lighting state
     * from Lane 2's {@code Lane2ImmediateState} (#1541 / #1130), so {@code Uniforms.uploadLighting()}
     * re-uploads the updated light directions, diffuse, and ambient parameters.
     */
    public static void bumpLightingGeneration() {
        ctx().lightingGeneration++;
    }

    /**
     * Value-guarded excursion-entry seed for the GLSM current color from Lane 2's
     * {@code Lane2ImmediateState} (#1130 / #1541): updates {@code ctx().color} and bumps
     * {@code colorGeneration} without recording display-list traffic or firing exit capture.
     */
    public static void seedCurrentColor(float red, float green, float blue, float alpha) {
        red = Color4.clamp01(red);
        green = Color4.clamp01(green);
        blue = Color4.clamp01(blue);
        alpha = Color4.clamp01(alpha);
        final GLContextState glCtx = ctx();
        if (red != glCtx.color.getRed() || green != glCtx.color.getGreen()
                || blue != glCtx.color.getBlue() || alpha != glCtx.color.getAlpha()) {
            storeCurrentColor(red, green, blue, alpha);
        }
    }


    public static int getClipPlaneGeneration() {
        return ctx().clipPlaneGeneration;
    }

    public static int getTexGenGeneration() {
        return ctx().texGenGeneration;
    }


    public static ImageUnitArray getImageUnits() {
        return ctx().imageUnits;
    }


    static int indexedIntegerOrBackend(int pname, int index) {
        if (pname == GL31.GL_UNIFORM_BUFFER_BINDING) return getIndexedBufferBinding(GL31.GL_UNIFORM_BUFFER, index);
        if (pname == GL43.GL_SHADER_STORAGE_BUFFER_BINDING) {
            return getIndexedBufferBinding(GL43.GL_SHADER_STORAGE_BUFFER, index);
        }
        final ImageUnitBinding binding = !isCachingEnabled() ? null : ctx().imageUnits.get(index);
        if (binding == null) return EXECUTOR.getIntegerIndexed(pname, index);
        return switch (pname) {
            case GL42.GL_IMAGE_BINDING_NAME -> binding.getTexture();
            case GL42.GL_IMAGE_BINDING_LEVEL -> binding.getLevel();
            case GL42.GL_IMAGE_BINDING_LAYERED -> binding.isLayered() ? GL11.GL_TRUE : GL11.GL_FALSE;
            case GL42.GL_IMAGE_BINDING_LAYER -> binding.getLayer();
            case GL42.GL_IMAGE_BINDING_ACCESS -> binding.getAccess();
            case GL42.GL_IMAGE_BINDING_FORMAT -> binding.getFormat();
            default -> EXECUTOR.getIntegerIndexed(pname, index);
        };
    }


    public static Matrix4fStack getColorMatrix() {
        return ctx().colorMatrix;
    }


    public static int getListBase() {
        return ctx().listBase;
    }


    public static PixelStoreState getPixelUnpackState() {
        return ctx().pixelUnpackState;
    }


    // =====================================================================
    // Generated delegation facade (actinium-cleanroom-1211, q-facet-v040-1320).
    // Every method below is a one-line delegation re-emitted from the
    // GLStateManager interface spec, grouped by delegate target. GL entry
    // point names/signatures are API contract; the expression here is
    // generated, not converted text. Regenerate with the lane script
    // (night-queue/actinium-cleanroom-1211/regen-facade.py) rather than
    // hand-editing placement. Substantive core methods above remain under
    // cleanroom rewrite in follow-up queue units.
    // =====================================================================

    // ---- delegations to EXECUTOR ----
    public static void glBeginQuery(int target, int id) { EXECUTOR.beginQuery(target, id); }
    public static void glBindFragDataLocation(int program, int colorNumber, CharSequence name) { EXECUTOR.bindFragDataLocation(program, colorNumber, name); }
    public static void glBindRenderbuffer(int target, int renderbuffer) { GLSMFramebuffer.glBindRenderbuffer(target, renderbuffer); }
    public static void glBindVertexBuffer(int bindingindex, int buffer, long offset, int stride) { EXECUTOR.bindVertexBuffer(bindingindex, buffer, offset, stride); }
    public static int glClientWaitSync(long sync, int flags, long timeout) { return EXECUTOR.clientWaitSync(sync, flags, timeout); }
    public static void glDeleteQueries(int id) { EXECUTOR.deleteQueries(id); }
    public static void glDeleteRenderbuffers(int renderbuffer) {
        if (org.soutalab.facet.vulkan.GlsmClientArrayState.current().boundRenderbuffer() == renderbuffer) {
            org.soutalab.facet.vulkan.GlsmClientArrayState.current().bindRenderbuffer(0);
        }
        EXECUTOR.deleteRenderbuffers(renderbuffer);
    }
    public static void glEndQuery(int target) { EXECUTOR.endQuery(target); }
    public static long glFenceSync(int condition, int flags) { return EXECUTOR.fenceSync(condition, flags); }
    public static String glGetObjectLabel(int identifier, int name, int bufSize) { return EXECUTOR.getObjectLabel(identifier, name); }
    public static void glGetQueryObject(int id, int pname, IntBuffer params) { EXECUTOR.getQueryObjecti(id, pname, params); }
    public static int glGetQueryObjecti(int id, int pname) { return EXECUTOR.getQueryObjecti(id, pname); }
    public static void glGetQueryObjectui(int id, int pname, IntBuffer params) { EXECUTOR.getQueryObjectui(id, pname, params); }
    public static int glGetQueryObjectui(int id, int pname) { return EXECUTOR.getQueryObjectui(id, pname); }
    public static long glGetQueryObjectui64(int id, int pname) { return EXECUTOR.getQueryObjectui64(id, pname); }
    public static int glGetUniformBlockIndex(int program, CharSequence name) { return EXECUTOR.getUniformBlockIndex(program, name); }
    public static int glGetUniformBlockIndex(int program, ByteBuffer name) { return EXECUTOR.getUniformBlockIndex(program, name); }
    public static void glGetVertexAttrib(int index, int pname, IntBuffer params) { EXECUTOR.getVertexAttribi(index, pname, params); }
    public static boolean glIsBuffer(int buffer) { return EXECUTOR.isBuffer(buffer); }
    public static boolean glIsFramebuffer(int framebuffer) { return EXECUTOR.isFramebuffer(framebuffer); }
    public static boolean glIsQuery(int query) { return EXECUTOR.isQuery(query); }
    public static boolean glIsRenderbuffer(int renderbuffer) { return EXECUTOR.isRenderbuffer(renderbuffer); }
    public static void glQueryCounter(int id, int target) { EXECUTOR.queryCounter(id, target); }
    public static void glRenderbufferStorage(int target, int internalformat, int width, int height) { EXECUTOR.renderbufferStorage(target, internalformat, width, height); }
    public static void glRenderbufferStorageMultisample(int target, int samples, int internalformat, int width, int height) { EXECUTOR.renderbufferStorageMultisample(target, samples, internalformat, width, height); }
    public static void glUniformBlockBinding(int program, int blockIndex, int binding) { EXECUTOR.uniformBlockBinding(program, blockIndex, binding); }
    public static void glVertexAttribBinding(int attribindex, int bindingindex) { EXECUTOR.vertexAttribBinding(attribindex, bindingindex); }
    public static void glVertexAttribFormat(int attribindex, int size, int type, boolean normalized, int relativeoffset) { EXECUTOR.vertexAttribFormat(attribindex, size, type, normalized, relativeoffset); }
    public static void glVertexAttribIFormat(int attribindex, int size, int type, int relativeoffset) { EXECUTOR.vertexAttribIFormat(attribindex, size, type, relativeoffset); }

    // ---- delegations to ExitStateCapture ----
    public static boolean beginExitTextureFilter(boolean nearest) { return ExitStateCapture.anyOpen() && ctx().exitCapture.beginTextureFilter(nearest); }
    public static boolean beginExitTextureFilterRestore() { return ExitStateCapture.anyOpen() && ctx().exitCapture.beginTextureFilterRestore(); }
    public static boolean isExitCaptureActive() { return ExitStateCapture.anyOpen() && ctx().exitCapture.active(); }
    public static boolean isExitLightingWritten() { return ExitStateCapture.anyOpen() && ctx().exitCapture.lightingWritten(); }

    // ---- delegations to GLSMAttribStack ----
    public static void applyRetainedState(RetainedState in) { GLSMAttribStack.applyRetainedState(in); }
    public static int getAttribDepth() { return GLSMAttribStack.getAttribDepth(); }
    public static void glPopAttrib() { GLSMAttribStack.glPopAttrib(); }
    public static void glPopClientAttrib() { GLSMAttribStack.glPopClientAttrib(); }
    public static void glPushAttrib(int mask) { GLSMAttribStack.glPushAttrib(mask); }
    public static void glPushAttrib() { GLSMAttribStack.glPushAttrib(); }
    public static void glPushClientAttrib(int mask) { GLSMAttribStack.glPushClientAttrib(mask); }
    public static boolean isPoppingAttributes() { return GLSMAttribStack.isPoppingAttributes(); }
    public static void registerModifiedState(int id) { GLSMAttribStack.registerModifiedState(id); }
    /**
    * Re-apply every cached GL state value to the driver. Used after a display-context
    * migration (the new context starts with driver defaults) and available to
    * {@link DirectGlExecutor#onFrameBegin()} for consuming the splash state seed.
    */
    public static void replayStateToBackend() { GLSMAttribStack.replayStateToBackend(); }
    public static void retainModifiedState(int depth, RetainedState out) { GLSMAttribStack.retainModifiedState(depth, out); }

    // ---- delegations to GLSMBlend ----
    public static void defaultBlendFunc() { GLSMBlend.defaultBlendFunc(); }
    public static void disableBlend() { GLSMBlend.disableBlend(); }
    public static void enableBlend() { GLSMBlend.enableBlend(); }
    public static BooleanStateStack getBlendMode() { return GLSMBlend.getBlendMode(); }
    public static BlendStateStack getBlendState() { return GLSMBlend.getBlendState(); }
    public static Color4Stack getClearColor() { return GLSMBlend.getClearColor(); }
    public static BooleanStateStack getColorLogicOpState() { return GLSMBlend.getColorLogicOpState(); }
    public static ColorMaskStack getColorMask() { return GLSMBlend.getColorMask(); }
    public static BlendState getEffectiveBlendState(BlendState out) { return GLSMBlend.getEffectiveBlendState(out); }
    public static BooleanStateStack getIndexLogicOpState() { return GLSMBlend.getIndexLogicOpState(); }
    public static IntegerStateStack getLogicOpMode() { return GLSMBlend.getLogicOpMode(); }
    public static void glBlendColor(float red, float green, float blue, float alpha) { GLSMBlend.glBlendColor(red, green, blue, alpha); }
    public static void glBlendEquation(int mode) { GLSMBlend.glBlendEquation(mode); }
    public static void glBlendEquationSeparate(int modeRGB, int modeAlpha) { GLSMBlend.glBlendEquationSeparate(modeRGB, modeAlpha); }
    public static void glBlendFunc(int srcFactor, int dstFactor) { GLSMBlend.glBlendFunc(srcFactor, dstFactor); }
    public static void glBlendFuncSeparate(int srcRGB, int dstRGB, int srcAlpha, int dstAlpha) { GLSMBlend.glBlendFuncSeparate(srcRGB, dstRGB, srcAlpha, dstAlpha); }
    public static void glClearColor(float red, float green, float blue, float alpha) { GLSMBlend.glClearColor(red, green, blue, alpha); }
    public static void glColorMask(boolean red, boolean green, boolean blue, boolean alpha) { GLSMBlend.glColorMask(red, green, blue, alpha); }
    public static void glLogicOp(int opcode) { GLSMBlend.glLogicOp(opcode); }
    public static boolean isEffectiveBlendEnabled() { return GLSMBlend.isEffectiveBlendEnabled(); }
    /**
    * StellarCore and Gnetum render the HUD into a cached framebuffer and change the blend factors
    * directly on the driver. GLSM answers their blend calls from its cache, so their interceptors
    * never run and the cached blit would show the per-element alpha areas as fully transparent.
    * While the override is active the cache keeps the factors the caller asked for and only the
    * driver receives {@code (ONE, ONE_MINUS_SRC_ALPHA)} for the alpha factors.
    */
    public static void setHudCacheOverride(boolean enabled) { GLSMBlend.setHudCacheOverride(enabled); }
    public static void tryBlendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) { GLSMBlend.tryBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha); }

    // ---- delegations to GLSMBuffers ----
    static int checkedSize(long size) { return GLSMBuffers.checkedSize(size); }
    public static int getBoundVBO() { return GLSMBuffers.getBoundVBO(); }
    public static int getIndexedBufferBinding(int target, int index) { return GLSMBuffers.getIndexedBufferBinding(target, index); }
    public static void glBindBuffer(int target, int buffer) { GLSMBuffers.glBindBuffer(target, buffer); }
    public static void glBindBufferBase(int target, int index, int buffer) { GLSMBuffers.glBindBufferBase(target, index, buffer); }
    public static void glBindBufferRange(int target, int index, int buffer, long offset, long size) { GLSMBuffers.glBindBufferRange(target, index, buffer, offset, size); }
    public static void glBufferData(int target, long size, int usage) { GLSMBuffers.glBufferData(target, size, usage); }
    public static void glBufferData(int target, int[] data, int usage) { GLSMBuffers.glBufferData(target, data, usage); }
    public static void glBufferData(int target, float[] data, int usage) { GLSMBuffers.glBufferData(target, data, usage); }
    public static void glBufferData(int target, java.nio.ByteBuffer data, int usage) { GLSMBuffers.glBufferData(target, data, usage); }
    public static void glBufferData(int target, java.nio.ShortBuffer data, int usage) { GLSMBuffers.glBufferData(target, data, usage); }
    public static void glBufferData(int target, java.nio.IntBuffer data, int usage) { GLSMBuffers.glBufferData(target, data, usage); }
    public static void glBufferData(int target, java.nio.FloatBuffer data, int usage) { GLSMBuffers.glBufferData(target, data, usage); }
    public static void glBufferData(int target, java.nio.DoubleBuffer data, int usage) { GLSMBuffers.glBufferData(target, data, usage); }
    public static void glBufferData(int target, LongBuffer data, int usage) { GLSMBuffers.glBufferData(target, data, usage); }
    public static void glBufferData(int target, short[] data, int usage) { GLSMBuffers.glBufferData(target, data, usage); }
    public static void glBufferData(int target, long[] data, int usage) { GLSMBuffers.glBufferData(target, data, usage); }
    public static void glBufferData(int target, double[] data, int usage) { GLSMBuffers.glBufferData(target, data, usage); }
    public static void glBufferStorage(int target, java.nio.ByteBuffer data, int flags) { GLSMBuffers.glBufferStorage(target, data, flags); }
    public static void glBufferStorage(int target, long size, int flags) { GLSMBuffers.glBufferStorage(target, size, flags); }
    public static void glBufferStorage(int target, ShortBuffer data, int flags) { GLSMBuffers.glBufferStorage(target, data, flags); }
    public static void glBufferStorage(int target, IntBuffer data, int flags) { GLSMBuffers.glBufferStorage(target, data, flags); }
    public static void glBufferStorage(int target, FloatBuffer data, int flags) { GLSMBuffers.glBufferStorage(target, data, flags); }
    public static void glBufferStorage(int target, DoubleBuffer data, int flags) { GLSMBuffers.glBufferStorage(target, data, flags); }
    public static void glBufferStorage(int target, short[] data, int flags) { GLSMBuffers.glBufferStorage(target, data, flags); }
    public static void glBufferStorage(int target, int[] data, int flags) { GLSMBuffers.glBufferStorage(target, data, flags); }
    public static void glBufferStorage(int target, float[] data, int flags) { GLSMBuffers.glBufferStorage(target, data, flags); }
    public static void glBufferStorage(int target, double[] data, int flags) { GLSMBuffers.glBufferStorage(target, data, flags); }
    public static void glBufferSubData(int target, long offset, java.nio.ByteBuffer data) { GLSMBuffers.glBufferSubData(target, offset, data); }
    public static void glBufferSubData(int target, long offset, java.nio.ShortBuffer data) { GLSMBuffers.glBufferSubData(target, offset, data); }
    public static void glBufferSubData(int target, long offset, java.nio.IntBuffer data) { GLSMBuffers.glBufferSubData(target, offset, data); }
    public static void glBufferSubData(int target, long offset, java.nio.FloatBuffer data) { GLSMBuffers.glBufferSubData(target, offset, data); }
    public static void glBufferSubData(int target, long offset, java.nio.DoubleBuffer data) { GLSMBuffers.glBufferSubData(target, offset, data); }
    public static void glBufferSubData(int target, long offset, LongBuffer data) { GLSMBuffers.glBufferSubData(target, offset, data); }
    public static void glBufferSubData(int target, long offset, short[] data) { GLSMBuffers.glBufferSubData(target, offset, data); }
    public static void glBufferSubData(int target, long offset, int[] data) { GLSMBuffers.glBufferSubData(target, offset, data); }
    public static void glBufferSubData(int target, long offset, long[] data) { GLSMBuffers.glBufferSubData(target, offset, data); }
    public static void glBufferSubData(int target, long offset, float[] data) { GLSMBuffers.glBufferSubData(target, offset, data); }
    public static void glBufferSubData(int target, long offset, double[] data) { GLSMBuffers.glBufferSubData(target, offset, data); }
    public static void glClearBufferData(int target, int internalformat, int format, int type, ByteBuffer data) { GLSMBuffers.glClearBufferData(target, internalformat, format, type, data); }
    public static void glClearBufferSubData(int target, int internalFormat, long offset, long size, int format, int type, java.nio.ByteBuffer data) { GLSMBuffers.glClearBufferSubData(target, internalFormat, offset, size, format, type, data); }
    public static void glCopyBufferSubData(int readTarget, int writeTarget, long readOffset, long writeOffset, long size) { GLSMBuffers.glCopyBufferSubData(readTarget, writeTarget, readOffset, writeOffset, size); }
    public static int glCreateBuffers() { return GLSMBuffers.glCreateBuffers(); }
    public static void glCreateBuffers(IntBuffer buffers) { GLSMBuffers.glCreateBuffers(buffers); }
    public static void glCreateBuffers(int[] buffers) { GLSMBuffers.glCreateBuffers(buffers); }
    public static void glDeleteBuffers(int buffer) { GLSMBuffers.glDeleteBuffers(buffer); }
    public static void glDeleteBuffers(IntBuffer buffers) { GLSMBuffers.glDeleteBuffers(buffers); }
    public static void glDeleteBuffers(int[] buffers) { GLSMBuffers.glDeleteBuffers(buffers); }
    public static void glDeleteSync(long sync) { GLSMBuffers.glDeleteSync(sync); }
    public static void glFlushMappedBufferRange(int target, long offset, long length) { GLSMBuffers.glFlushMappedBufferRange(target, offset, length); }
    public static void glFlushMappedNamedBufferRange(int buffer, long offset, long length) { GLSMBuffers.glFlushMappedNamedBufferRange(buffer, offset, length); }
    public static int glGenBuffers() { return GLSMBuffers.glGenBuffers(); }
    public static void glGenBuffers(IntBuffer buffers) { GLSMBuffers.glGenBuffers(buffers); }
    public static void glGenBuffers(int[] buffers) { GLSMBuffers.glGenBuffers(buffers); }
    public static int glGetBufferParameter(int target, int pname) { return GLSMBuffers.glGetBufferParameter(target, pname); }
    public static void glGetBufferParameter(int target, int pname, IntBuffer params) { GLSMBuffers.glGetBufferParameter(target, pname, params); }
    public static int glGetBufferParameteri(int target, int pname) { return GLSMBuffers.glGetBufferParameteri(target, pname); }
    public static void glGetBufferParameteriv(int target, int pname, IntBuffer params) { GLSMBuffers.glGetBufferParameteriv(target, pname, params); }
    public static void glGetBufferParameteriv(int target, int pname, int[] params) { GLSMBuffers.glGetBufferParameteriv(target, pname, params); }
    public static void glGetBufferSubData(int target, long offset, java.nio.ByteBuffer data) { GLSMBuffers.glGetBufferSubData(target, offset, data); }
    public static void glGetBufferSubData(int target, long offset, java.nio.ShortBuffer data) { GLSMBuffers.glGetBufferSubData(target, offset, data); }
    public static void glGetBufferSubData(int target, long offset, java.nio.IntBuffer data) { GLSMBuffers.glGetBufferSubData(target, offset, data); }
    public static void glGetBufferSubData(int target, long offset, java.nio.FloatBuffer data) { GLSMBuffers.glGetBufferSubData(target, offset, data); }
    public static void glGetBufferSubData(int target, long offset, java.nio.DoubleBuffer data) { GLSMBuffers.glGetBufferSubData(target, offset, data); }
    public static void glGetBufferSubData(int target, long offset, LongBuffer data) { GLSMBuffers.glGetBufferSubData(target, offset, data); }
    public static void glGetBufferSubData(int target, long offset, short[] data) { GLSMBuffers.glGetBufferSubData(target, offset, data); }
    public static void glGetBufferSubData(int target, long offset, int[] data) { GLSMBuffers.glGetBufferSubData(target, offset, data); }
    public static void glGetBufferSubData(int target, long offset, long[] data) { GLSMBuffers.glGetBufferSubData(target, offset, data); }
    public static void glGetBufferSubData(int target, long offset, float[] data) { GLSMBuffers.glGetBufferSubData(target, offset, data); }
    public static void glGetBufferSubData(int target, long offset, double[] data) { GLSMBuffers.glGetBufferSubData(target, offset, data); }
    public static int glGetSynci(long sync, int pname, IntBuffer length) { return GLSMBuffers.glGetSynci(sync, pname, length); }
    public static ByteBuffer glMapBuffer(int target, int access) { return GLSMBuffers.glMapBuffer(target, access); }
    public static ByteBuffer glMapBuffer(int target, int access, ByteBuffer old_buffer) { return GLSMBuffers.glMapBuffer(target, access, old_buffer); }
    public static ByteBuffer glMapBuffer(int target, int access, long length, ByteBuffer old_buffer) { return GLSMBuffers.glMapBuffer(target, access, length, old_buffer); }
    public static ByteBuffer glMapBufferRange(int target, long offset, long length, int access) { return GLSMBuffers.glMapBufferRange(target, offset, length, access); }
    public static ByteBuffer glMapBufferRange(int target, long offset, long length, int access, ByteBuffer old_buffer) { return GLSMBuffers.glMapBufferRange(target, offset, length, access, old_buffer); }
    public static void glMemoryBarrier(int barriers) { GLSMBuffers.glMemoryBarrier(barriers); }
    public static void glNamedBufferData(int buffer, long size, int usage) { GLSMBuffers.glNamedBufferData(buffer, size, usage); }
    public static void glNamedBufferData(int buffer, ByteBuffer data, int usage) { GLSMBuffers.glNamedBufferData(buffer, data, usage); }
    public static void glNamedBufferData(int buffer, FloatBuffer data, int usage) { GLSMBuffers.glNamedBufferData(buffer, data, usage); }
    public static void glNamedBufferData(int buffer, ShortBuffer data, int usage) { GLSMBuffers.glNamedBufferData(buffer, data, usage); }
    public static void glNamedBufferData(int buffer, IntBuffer data, int usage) { GLSMBuffers.glNamedBufferData(buffer, data, usage); }
    public static void glNamedBufferData(int buffer, LongBuffer data, int usage) { GLSMBuffers.glNamedBufferData(buffer, data, usage); }
    public static void glNamedBufferData(int buffer, DoubleBuffer data, int usage) { GLSMBuffers.glNamedBufferData(buffer, data, usage); }
    public static void glNamedBufferData(int buffer, short[] data, int usage) { GLSMBuffers.glNamedBufferData(buffer, data, usage); }
    public static void glNamedBufferData(int buffer, int[] data, int usage) { GLSMBuffers.glNamedBufferData(buffer, data, usage); }
    public static void glNamedBufferData(int buffer, long[] data, int usage) { GLSMBuffers.glNamedBufferData(buffer, data, usage); }
    public static void glNamedBufferData(int buffer, float[] data, int usage) { GLSMBuffers.glNamedBufferData(buffer, data, usage); }
    public static void glNamedBufferData(int buffer, double[] data, int usage) { GLSMBuffers.glNamedBufferData(buffer, data, usage); }
    public static void glNamedBufferSubData(int buffer, long offset, ByteBuffer data) { GLSMBuffers.glNamedBufferSubData(buffer, offset, data); }
    public static void glNamedBufferSubData(int buffer, long offset, ShortBuffer data) { GLSMBuffers.glNamedBufferSubData(buffer, offset, data); }
    public static void glNamedBufferSubData(int buffer, long offset, IntBuffer data) { GLSMBuffers.glNamedBufferSubData(buffer, offset, data); }
    public static void glNamedBufferSubData(int buffer, long offset, LongBuffer data) { GLSMBuffers.glNamedBufferSubData(buffer, offset, data); }
    public static void glNamedBufferSubData(int buffer, long offset, FloatBuffer data) { GLSMBuffers.glNamedBufferSubData(buffer, offset, data); }
    public static void glNamedBufferSubData(int buffer, long offset, DoubleBuffer data) { GLSMBuffers.glNamedBufferSubData(buffer, offset, data); }
    public static void glNamedBufferSubData(int buffer, long offset, short[] data) { GLSMBuffers.glNamedBufferSubData(buffer, offset, data); }
    public static void glNamedBufferSubData(int buffer, long offset, int[] data) { GLSMBuffers.glNamedBufferSubData(buffer, offset, data); }
    public static void glNamedBufferSubData(int buffer, long offset, long[] data) { GLSMBuffers.glNamedBufferSubData(buffer, offset, data); }
    public static void glNamedBufferSubData(int buffer, long offset, float[] data) { GLSMBuffers.glNamedBufferSubData(buffer, offset, data); }
    public static void glNamedBufferSubData(int buffer, long offset, double[] data) { GLSMBuffers.glNamedBufferSubData(buffer, offset, data); }
    public static boolean glUnmapBuffer(int target) { return GLSMBuffers.glUnmapBuffer(target); }
    public static void glWaitSync(long sync, int flags, long timeout) { GLSMBuffers.glWaitSync(sync, flags, timeout); }
    public static void nglBufferData(int target, long size, long data, int usage) { GLSMBuffers.nglBufferData(target, size, data, usage); }
    public static long nglMapBuffer(int target, int access) { return GLSMBuffers.nglMapBuffer(target, access); }

    // ---- delegations to GLSMCurrentAttribs ----
    public static boolean consumeUnit23TexCoordSetDuringDraw() { return GLSMCurrentAttribs.consumeUnit23TexCoordSetDuringDraw(); }
    public static void flushDeferredVertexAttribs() { GLSMCurrentAttribs.flushDeferredVertexAttribs(); }
    public static void forceAttribDefaultsDirty() { GLSMCurrentAttribs.forceAttribDefaultsDirty(); }
    public static Color4Stack getColor() { return GLSMCurrentAttribs.getColor(); }
    public static BooleanStateStack getColorSumState() { return GLSMCurrentAttribs.getColorSumState(); }
    public static float getOverlayA() { return GLSMCurrentAttribs.getOverlayA(); }
    public static float getOverlayB() { return GLSMCurrentAttribs.getOverlayB(); }
    public static float getOverlayG() { return GLSMCurrentAttribs.getOverlayG(); }
    public static float getOverlayR() { return GLSMCurrentAttribs.getOverlayR(); }
    public static Color4Stack getSecondaryColor() { return GLSMCurrentAttribs.getSecondaryColor(); }
    public static float getShaderColorA() { return GLSMCurrentAttribs.getShaderColorA(); }
    public static float getShaderColorB() { return GLSMCurrentAttribs.getShaderColorB(); }
    public static float getShaderColorG() { return GLSMCurrentAttribs.getShaderColorG(); }
    public static float getShaderColorR() { return GLSMCurrentAttribs.getShaderColorR(); }
    public static void glColor3b(byte red, byte green, byte blue) { GLSMCurrentAttribs.glColor3b(red, green, blue); }
    public static void glColor3d(double red, double green, double blue) { GLSMCurrentAttribs.glColor3d(red, green, blue); }
    public static void glColor3f(float red, float green, float blue) { GLSMCurrentAttribs.glColor3f(red, green, blue); }
    public static void glColor3ub(byte red, byte green, byte blue) { GLSMCurrentAttribs.glColor3ub(red, green, blue); }
    public static void glColor4b(byte red, byte green, byte blue, byte alpha) { GLSMCurrentAttribs.glColor4b(red, green, blue, alpha); }
    public static void glColor4d(double red, double green, double blue, double alpha) { GLSMCurrentAttribs.glColor4d(red, green, blue, alpha); }
    public static void glColor4f(float red, float green, float blue, float alpha) { GLSMCurrentAttribs.glColor4f(red, green, blue, alpha); }
    public static void glColor4f(float red, float green, float blue) { GLSMCurrentAttribs.glColor4f(red, green, blue); }
    public static void glColor4ub(byte red, byte green, byte blue, byte alpha) { GLSMCurrentAttribs.glColor4ub(red, green, blue, alpha); }
    public static void glEdgeFlag(boolean flag) { GLSMCurrentAttribs.glEdgeFlag(flag); }
    public static void glFogCoordd(double coord) { GLSMCurrentAttribs.glFogCoordd(coord); }
    public static void glFogCoordf(float coord) { GLSMCurrentAttribs.glFogCoordf(coord); }
    public static void glIndexd(double index) { GLSMCurrentAttribs.glIndexd(index); }
    public static void glIndexf(float index) { GLSMCurrentAttribs.glIndexf(index); }
    public static void glIndexi(int index) { GLSMCurrentAttribs.glIndexi(index); }
    public static void glIndexs(short index) { GLSMCurrentAttribs.glIndexs(index); }
    public static void glIndexub(byte index) { GLSMCurrentAttribs.glIndexub(index); }
    public static void glMultiTexCoord2d(int target, double s, double t) { GLSMCurrentAttribs.glMultiTexCoord2d(target, s, t); }
    public static void glMultiTexCoord2f(int target, float s, float t) { GLSMCurrentAttribs.glMultiTexCoord2f(target, s, t); }
    public static void glMultiTexCoord2s(int target, short s, short t) { GLSMCurrentAttribs.glMultiTexCoord2s(target, s, t); }
    public static void glNormal3b(byte nx, byte ny, byte nz) { GLSMCurrentAttribs.glNormal3b(nx, ny, nz); }
    public static void glNormal3d(double nx, double ny, double nz) { GLSMCurrentAttribs.glNormal3d(nx, ny, nz); }
    public static void glNormal3f(float nx, float ny, float nz) { GLSMCurrentAttribs.glNormal3f(nx, ny, nz); }
    public static void glNormal3i(int nx, int ny, int nz) { GLSMCurrentAttribs.glNormal3i(nx, ny, nz); }
    public static void glSecondaryColor3b(byte red, byte green, byte blue) { GLSMCurrentAttribs.glSecondaryColor3b(red, green, blue); }
    public static void glSecondaryColor3d(double red, double green, double blue) { GLSMCurrentAttribs.glSecondaryColor3d(red, green, blue); }
    public static void glSecondaryColor3f(float red, float green, float blue) { GLSMCurrentAttribs.glSecondaryColor3f(red, green, blue); }
    public static void glSecondaryColor3i(int red, int green, int blue) { GLSMCurrentAttribs.glSecondaryColor3i(red, green, blue); }
    public static void glSecondaryColor3s(short red, short green, short blue) { GLSMCurrentAttribs.glSecondaryColor3s(red, green, blue); }
    public static void glSecondaryColor3ub(byte red, byte green, byte blue) { GLSMCurrentAttribs.glSecondaryColor3ub(red, green, blue); }
    public static void glSecondaryColor3ui(int red, int green, int blue) { GLSMCurrentAttribs.glSecondaryColor3ui(red, green, blue); }
    public static void glSecondaryColor3us(short red, short green, short blue) { GLSMCurrentAttribs.glSecondaryColor3us(red, green, blue); }
    public static void glTexCoord1d(double s) { GLSMCurrentAttribs.glTexCoord1d(s); }
    public static void glTexCoord1f(float s) { GLSMCurrentAttribs.glTexCoord1f(s); }
    public static void glTexCoord2d(double s, double t) { GLSMCurrentAttribs.glTexCoord2d(s, t); }
    public static void glTexCoord2f(float s, float t) { GLSMCurrentAttribs.glTexCoord2f(s, t); }
    public static void glTexCoord3d(double s, double t, double r) { GLSMCurrentAttribs.glTexCoord3d(s, t, r); }
    public static void glTexCoord3f(float s, float t, float r) { GLSMCurrentAttribs.glTexCoord3f(s, t, r); }
    public static void glTexCoord4d(double s, double t, double r, double q) { GLSMCurrentAttribs.glTexCoord4d(s, t, r, q); }
    public static void glTexCoord4f(float s, float t, float r, float q) { GLSMCurrentAttribs.glTexCoord4f(s, t, r, q); }
    public static void glVertexAttrib2f(int index, float v0, float v1) { GLSMCurrentAttribs.glVertexAttrib2f(index, v0, v1); }
    public static void glVertexAttrib2s(int index, short v0, short v1) { GLSMCurrentAttribs.glVertexAttrib2s(index, v0, v1); }
    public static void glVertexAttrib3f(int index, float v0, float v1, float v2) { GLSMCurrentAttribs.glVertexAttrib3f(index, v0, v1, v2); }
    public static void glVertexAttrib4f(int index, float v0, float v1, float v2, float v3) { GLSMCurrentAttribs.glVertexAttrib4f(index, v0, v1, v2, v3); }
    public static void setLightmapTextureCoords(int unit, float x, float y) { GLSMCurrentAttribs.setLightmapTextureCoords(unit, x, y); }
    public static void setOverlayColor(float r, float g, float b, float a) { GLSMCurrentAttribs.setOverlayColor(r, g, b, a); }
    public static void setShaderColor(float r, float g, float b, float a) { GLSMCurrentAttribs.setShaderColor(r, g, b, a); }

    // ---- delegations to GLSMDepthStencilAlpha ----
    public static void disableAlphaTest() { GLSMDepthStencilAlpha.disableAlphaTest(); }
    public static void disableDepthTest() { GLSMDepthStencilAlpha.disableDepthTest(); }
    public static void enableAlphaTest() { GLSMDepthStencilAlpha.enableAlphaTest(); }
    public static void enableDepthTest() { GLSMDepthStencilAlpha.enableDepthTest(); }
    public static AlphaStateStack getAlphaState() { return GLSMDepthStencilAlpha.getAlphaState(); }
    public static BooleanStateStack getAlphaTest() { return GLSMDepthStencilAlpha.getAlphaTest(); }
    public static DepthStateStack getDepthState() { return GLSMDepthStencilAlpha.getDepthState(); }
    public static BooleanStateStack getDepthTest() { return GLSMDepthStencilAlpha.getDepthTest(); }
    public static AlphaState getEffectiveAlphaState(AlphaState out) { return GLSMDepthStencilAlpha.getEffectiveAlphaState(out); }
    public static StencilStateStack getStencilState() { return GLSMDepthStencilAlpha.getStencilState(); }
    public static BooleanStateStack getStencilTest() { return GLSMDepthStencilAlpha.getStencilTest(); }
    public static void glAlphaFunc(int function, float reference) { GLSMDepthStencilAlpha.glAlphaFunc(function, reference); }
    public static void glClearDepth(double depth) { GLSMDepthStencilAlpha.glClearDepth(depth); }
    public static void glClearStencil(int s) { GLSMDepthStencilAlpha.glClearStencil(s); }
    public static void glDepthFunc(int func) { GLSMDepthStencilAlpha.glDepthFunc(func); }
    public static void glDepthMask(boolean mask) { GLSMDepthStencilAlpha.glDepthMask(mask); }
    public static void glDepthRange(double near, double far) { GLSMDepthStencilAlpha.glDepthRange(near, far); }
    public static void glStencilFunc(int func, int ref, int mask) { GLSMDepthStencilAlpha.glStencilFunc(func, ref, mask); }
    public static void glStencilFuncSeparate(int face, int func, int ref, int mask) { GLSMDepthStencilAlpha.glStencilFuncSeparate(face, func, ref, mask); }
    public static void glStencilMask(int mask) { GLSMDepthStencilAlpha.glStencilMask(mask); }
    public static void glStencilMaskSeparate(int face, int mask) { GLSMDepthStencilAlpha.glStencilMaskSeparate(face, mask); }
    public static void glStencilOp(int fail, int zfail, int zpass) { GLSMDepthStencilAlpha.glStencilOp(fail, zfail, zpass); }
    public static void glStencilOpSeparate(int face, int sfail, int dpfail, int dppass) { GLSMDepthStencilAlpha.glStencilOpSeparate(face, sfail, dpfail, dppass); }
    public static boolean isEffectiveAlphaTestEnabled() { return GLSMDepthStencilAlpha.isEffectiveAlphaTestEnabled(); }
    public static boolean isEffectiveDepthMaskEnabled() { return GLSMDepthStencilAlpha.isEffectiveDepthMaskEnabled(); }

    // ---- delegations to GLSMDraws ----
    /**
    * Check if a display list exists (has been compiled and stored). Delegates to DisplayListManager.
    */
    public static boolean displayListExists(int list) { return GLSMDraws.displayListExists(list); }
    /**
    * Get a compiled display list from the cache. Used for executing nested display lists.
    *
    * @return The CompiledDisplayList, or null if not found
    */
    public static CompiledDisplayList getDisplayList(int list) { return GLSMDraws.getDisplayList(list); }
    public static int getListMode() { return GLSMDraws.getListMode(); }
    public static void glAccum(int op, float value) { GLSMDraws.glAccum(op, value); }
    public static void glBegin(int mode) { GLSMDraws.glBegin(mode); }
    public static void glCallList(int list) { GLSMDraws.glCallList(list); }
    public static void glCallLists(IntBuffer lists) { GLSMDraws.glCallLists(lists); }
    public static void glCallLists(ShortBuffer lists) { GLSMDraws.glCallLists(lists); }
    public static void glCallLists(ByteBuffer lists) { GLSMDraws.glCallLists(lists); }
    public static void glDebugMessageCallback(Object callback) { GLSMDraws.glDebugMessageCallback(callback); }
    public static void glDebugMessageControl(int source, int type, int severity, IntBuffer ids, boolean enabled) { GLSMDraws.glDebugMessageControl(source, type, severity, ids, enabled); }
    public static void glDebugMessageInsert(int source, int type, int id, int severity, CharSequence buf) { GLSMDraws.glDebugMessageInsert(source, type, id, severity, buf); }
    /**
    * Delete display lists and free their VBO resources.
    */
    public static void glDeleteLists(int list, int range) { GLSMDraws.glDeleteLists(list, range); }
    public static void glDrawArrays(int mode, int first, int count) { GLSMDraws.glDrawArrays(mode, first, count); }
    public static void glDrawArraysInstanced(int mode, int first, int count, int primcount) { GLSMDraws.glDrawArraysInstanced(mode, first, count, primcount); }
    public static void glDrawElements(int mode, ByteBuffer indices) { GLSMDraws.glDrawElements(mode, indices); }
    public static void glDrawElements(int mode, IntBuffer indices) { GLSMDraws.glDrawElements(mode, indices); }
    public static void glDrawElements(int mode, ShortBuffer indices) { GLSMDraws.glDrawElements(mode, indices); }
    public static void glDrawElements(int mode, int count, int type, ByteBuffer indices) { GLSMDraws.glDrawElements(mode, count, type, indices); }
    public static void glDrawElements(int mode, int count, ByteBuffer indices) { GLSMDraws.glDrawElements(mode, count, indices); }
    public static void glDrawElements(int mode, int indices_count, int type, long indices_buffer_offset) { GLSMDraws.glDrawElements(mode, indices_count, type, indices_buffer_offset); }
    public static void glDrawElementsBaseVertex(int mode, int count, int type, long indices, int basevertex) { GLSMDraws.glDrawElementsBaseVertex(mode, count, type, indices, basevertex); }
    public static void glDrawElementsInstanced(int mode, int count, int type, long indices, int primcount) { GLSMDraws.glDrawElementsInstanced(mode, count, type, indices, primcount); }
    public static void glDrawRangeElements(int mode, int start, int end, int count, int type, long indices) { GLSMDraws.glDrawRangeElements(mode, start, end, count, type, indices); }
    public static void glDrawRangeElementsBaseVertex(int mode, int start, int end, int count, int type, long indices, int baseVertex) { GLSMDraws.glDrawRangeElementsBaseVertex(mode, start, end, count, type, indices, baseVertex); }
    public static void glEnd() { GLSMDraws.glEnd(); }
    public static void glEndList() { GLSMDraws.glEndList(); }
    public static void glFeedbackBuffer(int type, FloatBuffer buffer) { GLSMDraws.glFeedbackBuffer(type, buffer); }
    public static void glFinish() { GLSMDraws.glFinish(); }
    public static void glFlush() { GLSMDraws.glFlush(); }
    public static int glGenLists(int range) { return GLSMDraws.glGenLists(range); }
    public static int glGetDebugMessageLog(int count, IntBuffer sources, IntBuffer types, IntBuffer ids, IntBuffer severities, IntBuffer lengths, ByteBuffer messageLog) { return GLSMDraws.glGetDebugMessageLog(count, sources, types, ids, severities, lengths, messageLog); }
    public static void glInitNames() { GLSMDraws.glInitNames(); }
    public static boolean glIsList(int list) { return GLSMDraws.glIsList(list); }
    public static void glListBase(int base) { GLSMDraws.glListBase(base); }
    public static void glLoadName(int name) { GLSMDraws.glLoadName(name); }
    public static void glMultiDrawArrays(int mode, IntBuffer firsts, IntBuffer counts) { GLSMDraws.glMultiDrawArrays(mode, firsts, counts); }
    public static void glMultiDrawArrays(int mode, int[] firsts, int[] counts) { GLSMDraws.glMultiDrawArrays(mode, firsts, counts); }
    public static void glMultiDrawArraysIndirectCount(int mode, long indirect, long drawcount, int maxdrawcount, int stride) { GLSMDraws.glMultiDrawArraysIndirectCount(mode, indirect, drawcount, maxdrawcount, stride); }
    public static void glMultiDrawElementsBaseVertex(int mode, long pCount, int type, long pIndices, int drawcount, long pBaseVertex) { GLSMDraws.glMultiDrawElementsBaseVertex(mode, pCount, type, pIndices, drawcount, pBaseVertex); }
    public static void glMultiDrawElementsIndirect(int mode, int type, long indirect, int drawcount, int stride) { GLSMDraws.glMultiDrawElementsIndirect(mode, type, indirect, drawcount, stride); }
    public static void glMultiDrawElementsIndirectCount(int mode, int type, long indirect, long drawcount, int maxdrawcount, int stride) { GLSMDraws.glMultiDrawElementsIndirectCount(mode, type, indirect, drawcount, maxdrawcount, stride); }
    public static void glNewList(int list, int mode) { GLSMDraws.glNewList(list, mode); }
    public static void glObjectLabel(int identifier, int name, CharSequence label) { GLSMDraws.glObjectLabel(identifier, name, label); }
    public static void glPassThrough(float token) { GLSMDraws.glPassThrough(token); }
    public static void glPixelTransferf(int pname, float param) { GLSMDraws.glPixelTransferf(pname, param); }
    public static void glPixelTransferi(int pname, int param) { GLSMDraws.glPixelTransferi(pname, param); }
    public static void glPopDebugGroup() { GLSMDraws.glPopDebugGroup(); }
    public static void glPopName() { GLSMDraws.glPopName(); }
    public static void glPrimitiveRestartIndex(int index) { GLSMDraws.glPrimitiveRestartIndex(index); }
    public static void glPushDebugGroup(int source, int id, CharSequence message) { GLSMDraws.glPushDebugGroup(source, id, message); }
    public static void glPushName(int name) { GLSMDraws.glPushName(name); }
    public static void glRasterPos2d(double x, double y) { GLSMDraws.glRasterPos2d(x, y); }
    public static void glRasterPos2f(float x, float y) { GLSMDraws.glRasterPos2f(x, y); }
    public static void glRasterPos2i(int x, int y) { GLSMDraws.glRasterPos2i(x, y); }
    public static void glRasterPos3d(double x, double y, double z) { GLSMDraws.glRasterPos3d(x, y, z); }
    public static void glRasterPos3f(float x, float y, float z) { GLSMDraws.glRasterPos3f(x, y, z); }
    public static void glRasterPos3i(int x, int y, int z) { GLSMDraws.glRasterPos3i(x, y, z); }
    public static void glRasterPos4d(double x, double y, double z, double w) { GLSMDraws.glRasterPos4d(x, y, z, w); }
    public static void glRasterPos4f(float x, float y, float z, float w) { GLSMDraws.glRasterPos4f(x, y, z, w); }
    public static void glRasterPos4i(int x, int y, int z, int w) { GLSMDraws.glRasterPos4i(x, y, z, w); }
    public static int glRenderMode(int mode) { return GLSMDraws.glRenderMode(mode); }
    public static void glSelectBuffer(IntBuffer buffer) { GLSMDraws.glSelectBuffer(buffer); }
    public static void glVertex2d(double x, double y) { GLSMDraws.glVertex2d(x, y); }
    public static void glVertex2f(float x, float y) { GLSMDraws.glVertex2f(x, y); }
    public static void glVertex2i(int x, int y) { GLSMDraws.glVertex2i(x, y); }
    public static void glVertex3d(double x, double y, double z) { GLSMDraws.glVertex3d(x, y, z); }
    public static void glVertex3f(float x, float y, float z) { GLSMDraws.glVertex3f(x, y, z); }
    public static void glVertex3i(int x, int y, int z) { GLSMDraws.glVertex3i(x, y, z); }
    /**
    * Entry point for fixed-function features that core profile removed.
    * The default reaction is an UnsupportedOperationException; setting
    * {@code -Dangelica.ffp.warnOnUnsupported=true} downgrades it to a once-per-function
    * warning for diagnostics.
    * @return true (always — caller should skip the GL call)
    */
    static boolean guardUnsupportedFFP(String function, String explanation) { return GLSMDraws.guardUnsupportedFFP(function, explanation); }
    public static void nglMultiDrawElementsBaseVertex(int mode, long count, int type, long indices, int primcount, long basevertex) { GLSMDraws.nglMultiDrawElementsBaseVertex(mode, count, type, indices, primcount, basevertex); }
    public static void preDraw(int drawMode) { GLSMDraws.preDraw(drawMode); }
    public static void preDraw() { GLSMDraws.preDraw(); }
    public static void registerDebugMessageListener(GLDebugMessageListener listener, long userParam) { GLSMDraws.registerDebugMessageListener(listener, userParam); }

    // ---- delegations to GLSMEnable ----
    public static void glDisable(int cap) { GLSMEnable.glDisable(cap); }
    public static void glEnable(int cap) { GLSMEnable.glEnable(cap); }
    public static boolean glIsEnabled(int cap) { return GLSMEnable.glIsEnabled(cap); }
    public static boolean glIsEnabledi(int cap, int index) { return GLSMEnable.glIsEnabledi(cap, index); }

    // ---- delegations to GLSMFog ----
    public static void disableFog() { GLSMFog.disableFog(); }
    public static void enableFog() { GLSMFog.enableFog(); }
    public static void fogColor(float red, float green, float blue, float alpha) { GLSMFog.fogColor(red, green, blue, alpha); }
    public static Vector3d getFogColor() { return GLSMFog.getFogColor(); }
    public static BooleanStateStack getFogMode() { return GLSMFog.getFogMode(); }
    public static FogStateStack getFogState() { return GLSMFog.getFogState(); }
    public static void glFog(int pname, FloatBuffer param) { GLSMFog.glFog(pname, param); }
    public static void glFog(int pname, IntBuffer param) { GLSMFog.glFog(pname, param); }
    public static void glFogf(int pname, float param) { GLSMFog.glFogf(pname, param); }
    public static void glFogi(int pname, int param) { GLSMFog.glFogi(pname, param); }

    // ---- delegations to GLSMFramebuffer ----
    public static boolean framebufferCompletenessIsMeaningful() { return GLSMFramebuffer.framebufferCompletenessIsMeaningful(); }
    public static IntegerStateStack getDrawBuffer() { return GLSMFramebuffer.getDrawBuffer(); }
    public static int getDrawFramebuffer() { return GLSMFramebuffer.getDrawFramebuffer(); }
    public static int getDrawFramebufferGeneration() { return GLSMFramebuffer.getDrawFramebufferGeneration(); }
    public static int getReadFramebuffer() { return GLSMFramebuffer.getReadFramebuffer(); }
    public static void glBindFramebuffer(int target, int framebuffer) { GLSMFramebuffer.glBindFramebuffer(target, framebuffer); }
    public static void glBlitFramebuffer(int srcX0, int srcY0, int srcX1, int srcY1, int dstX0, int dstY0, int dstX1, int dstY1, int mask, int filter) { GLSMFramebuffer.glBlitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, filter); }
    public static int glCheckFramebufferStatus(int target) { return GLSMFramebuffer.glCheckFramebufferStatus(target); }
    public static void glClear(int mask) { GLSMFramebuffer.glClear(mask); }
    public static void glDeleteFramebuffers(int framebuffer) { GLSMFramebuffer.glDeleteFramebuffers(framebuffer); }
    public static void glDeleteFramebuffers(IntBuffer framebuffers) { GLSMFramebuffer.glDeleteFramebuffers(framebuffers); }
    public static void glDeleteFramebuffers(int[] framebuffers) { GLSMFramebuffer.glDeleteFramebuffers(framebuffers); }
    public static void glDrawBuffer(int mode) { GLSMFramebuffer.glDrawBuffer(mode); }
    public static void glDrawBuffers(int buffer) { GLSMFramebuffer.glDrawBuffers(buffer); }
    public static void glDrawBuffers(IntBuffer bufs) { GLSMFramebuffer.glDrawBuffers(bufs); }
    public static void glDrawBuffers(int[] bufs) { GLSMFramebuffer.glDrawBuffers(bufs); }
    public static void glFramebufferRenderbuffer(int target, int attachment, int renderbuffertarget, int renderbuffer) { GLSMFramebuffer.glFramebufferRenderbuffer(target, attachment, renderbuffertarget, renderbuffer); }
    public static void glFramebufferTexture(int target, int attachment, int texture, int level) { GLSMFramebuffer.glFramebufferTexture(target, attachment, texture, level); }
    public static void glFramebufferTexture1D(int target, int attachment, int textarget, int texture, int level) { GLSMFramebuffer.glFramebufferTexture1D(target, attachment, textarget, texture, level); }
    public static void glFramebufferTexture2D(int target, int attachment, int textarget, int texture, int level) { GLSMFramebuffer.glFramebufferTexture2D(target, attachment, textarget, texture, level); }
    public static void glFramebufferTexture3D(int target, int attachment, int textarget, int texture, int level, int zoffset) { GLSMFramebuffer.glFramebufferTexture3D(target, attachment, textarget, texture, level, zoffset); }
    public static void glFramebufferTextureFace(int target, int attachment, int texture, int level, int face) { GLSMFramebuffer.glFramebufferTextureFace(target, attachment, texture, level, face); }
    public static void glFramebufferTextureLayer(int target, int attachment, int texture, int level, int layer) { GLSMFramebuffer.glFramebufferTextureLayer(target, attachment, texture, level, layer); }
    public static int glGenFramebuffers() { return GLSMFramebuffer.glGenFramebuffers(); }
    public static void glGenFramebuffers(IntBuffer framebuffers) { GLSMFramebuffer.glGenFramebuffers(framebuffers); }
    public static void glGenFramebuffers(int[] framebuffers) { GLSMFramebuffer.glGenFramebuffers(framebuffers); }
    public static int glGenRenderbuffers() { return GLSMFramebuffer.glGenRenderbuffers(); }
    public static void glGenRenderbuffers(IntBuffer renderbuffers) { GLSMFramebuffer.glGenRenderbuffers(renderbuffers); }
    public static void glGenRenderbuffers(int[] renderbuffers) { GLSMFramebuffer.glGenRenderbuffers(renderbuffers); }
    public static int glGetFramebufferAttachmentParameteri(int target, int attachment, int pname) { return GLSMFramebuffer.glGetFramebufferAttachmentParameteri(target, attachment, pname); }
    public static int glGetRenderbufferParameteri(int target, int pname) { return GLSMFramebuffer.glGetRenderbufferParameteri(target, pname); }
    public static void glGetRenderbufferParameteriv(int target, int pname, IntBuffer params) { GLSMFramebuffer.glGetRenderbufferParameteriv(target, pname, params); }
    public static void glGetRenderbufferParameteriv(int target, int pname, int[] params) { GLSMFramebuffer.glGetRenderbufferParameteriv(target, pname, params); }
    public static void glNamedFramebufferDrawBuffer(int framebuffer, int mode) { GLSMFramebuffer.glNamedFramebufferDrawBuffer(framebuffer, mode); }
    public static void glNamedFramebufferDrawBuffers(int framebuffer, IntBuffer bufs) { GLSMFramebuffer.glNamedFramebufferDrawBuffers(framebuffer, bufs); }
    public static void glNamedFramebufferRenderbuffer(int framebuffer, int attachment, int renderbuffertarget, int renderbuffer) { GLSMFramebuffer.glNamedFramebufferRenderbuffer(framebuffer, attachment, renderbuffertarget, renderbuffer); }
    public static void glNamedFramebufferTexture(int framebuffer, int attachment, int texture, int level) { GLSMFramebuffer.glNamedFramebufferTexture(framebuffer, attachment, texture, level); }
    public static void glNamedFramebufferTexture1DEXT(int framebuffer, int attachment, int textarget, int texture, int level) { GLSMFramebuffer.glNamedFramebufferTexture1DEXT(framebuffer, attachment, textarget, texture, level); }
    public static void glNamedFramebufferTexture2DEXT(int framebuffer, int attachment, int textarget, int texture, int level) { GLSMFramebuffer.glNamedFramebufferTexture2DEXT(framebuffer, attachment, textarget, texture, level); }
    public static void glNamedFramebufferTexture3DEXT(int framebuffer, int attachment, int textarget, int texture, int level, int zoffset) { GLSMFramebuffer.glNamedFramebufferTexture3DEXT(framebuffer, attachment, textarget, texture, level, zoffset); }
    public static void glNamedFramebufferTextureEXT(int framebuffer, int attachment, int texture, int level) { GLSMFramebuffer.glNamedFramebufferTextureEXT(framebuffer, attachment, texture, level); }
    public static void glNamedFramebufferTextureFaceEXT(int framebuffer, int attachment, int texture, int level, int face) { GLSMFramebuffer.glNamedFramebufferTextureFaceEXT(framebuffer, attachment, texture, level, face); }
    public static void glNamedFramebufferTextureLayer(int framebuffer, int attachment, int texture, int level, int layer) { GLSMFramebuffer.glNamedFramebufferTextureLayer(framebuffer, attachment, texture, level, layer); }
    public static void glReadBuffer(int mode) { GLSMFramebuffer.glReadBuffer(mode); }
    public static void glReadPixels(int x, int y, int width, int height, int format, int type, ByteBuffer pixels) { GLSMFramebuffer.glReadPixels(x, y, width, height, format, type, pixels); }
    public static void glReadPixels(int x, int y, int width, int height, int format, int type, FloatBuffer pixels) { GLSMFramebuffer.glReadPixels(x, y, width, height, format, type, pixels); }
    public static void glReadPixels(int x, int y, int width, int height, int format, int type, IntBuffer pixels) { GLSMFramebuffer.glReadPixels(x, y, width, height, format, type, pixels); }
    /**
    * Reads pixels into the currently bound pixel-pack buffer at a byte offset. This overload
    * preserves that binding for PBO-backed capture paths that pass a raw OpenGL buffer offset.
    */
    public static void glReadPixels(int x, int y, int width, int height, int format, int type, long pixelBufferOffset) { GLSMFramebuffer.glReadPixels(x, y, width, height, format, type, pixelBufferOffset); }
    public static boolean isFramebufferEnabled() { return GLSMFramebuffer.isFramebufferEnabled(); }

    // ---- delegations to GLSMLighting ----
    public static void disableColorMaterial() { GLSMLighting.disableColorMaterial(); }
    public static void disableLight(int light) { GLSMLighting.disableLight(light); }
    public static void disableLighting() { GLSMLighting.disableLighting(); }
    public static void disableRescaleNormal() { GLSMLighting.disableRescaleNormal(); }
    public static void enableColorMaterial() { GLSMLighting.enableColorMaterial(); }
    public static void enableLight(int light) { GLSMLighting.enableLight(light); }
    public static void enableLighting() { GLSMLighting.enableLighting(); }
    public static void enableRescaleNormal() { GLSMLighting.enableRescaleNormal(); }
    public static MaterialStateStack getBackMaterial() { return GLSMLighting.getBackMaterial(); }
    public static BooleanStateStack getColorMaterial() { return GLSMLighting.getColorMaterial(); }
    public static IntegerStateStack getColorMaterialFace() { return GLSMLighting.getColorMaterialFace(); }
    public static IntegerStateStack getColorMaterialParameter() { return GLSMLighting.getColorMaterialParameter(); }
    public static MaterialStateStack getFrontMaterial() { return GLSMLighting.getFrontMaterial(); }
    public static LightStateStack[] getLightDataStates() { return GLSMLighting.getLightDataStates(); }
    public static LightModelStateStack getLightModel() { return GLSMLighting.getLightModel(); }
    public static BooleanStateStack[] getLightStates() { return GLSMLighting.getLightStates(); }
    public static int getLightingGeneration() { return GLSMLighting.getLightingGeneration(); }
    public static BooleanStateStack getLightingState() { return GLSMLighting.getLightingState(); }
    public static BooleanStateStack getNormalizeState() { return GLSMLighting.getNormalizeState(); }
    public static BooleanStateStack getRescaleNormalState() { return GLSMLighting.getRescaleNormalState(); }
    public static void glColorMaterial(int face, int mode) { GLSMLighting.glColorMaterial(face, mode); }
    public static void glGetLight(int light, int pname, FloatBuffer params) { GLSMLighting.glGetLight(light, pname, params); }
    public static void glGetLight(int light, int pname, IntBuffer params) { GLSMLighting.glGetLight(light, pname, params); }
    public static void glGetMaterial(int face, int pname, FloatBuffer params) { GLSMLighting.glGetMaterial(face, pname, params); }
    public static void glGetMaterial(int face, int pname, IntBuffer params) { GLSMLighting.glGetMaterial(face, pname, params); }
    public static void glLight(int light, int pname, FloatBuffer params) { GLSMLighting.glLight(light, pname, params); }
    public static void glLight(int light, int pname, IntBuffer params) { GLSMLighting.glLight(light, pname, params); }
    public static void glLightModel(int pname, FloatBuffer params) { GLSMLighting.glLightModel(pname, params); }
    public static void glLightModel(int pname, IntBuffer params) { GLSMLighting.glLightModel(pname, params); }
    public static void glLightModelf(int pname, float param) { GLSMLighting.glLightModelf(pname, param); }
    public static void glLightModeli(int pname, int param) { GLSMLighting.glLightModeli(pname, param); }
    public static void glLightf(int light, int pname, float param) { GLSMLighting.glLightf(light, pname, param); }
    public static void glLighti(int light, int pname, int param) { GLSMLighting.glLighti(light, pname, param); }
    public static void glMaterial(int face, int pname, FloatBuffer params) { GLSMLighting.glMaterial(face, pname, params); }
    public static void glMaterial(int face, int pname, IntBuffer params) { GLSMLighting.glMaterial(face, pname, params); }
    public static void glMaterialf(int face, int pname, float val) { GLSMLighting.glMaterialf(face, pname, val); }
    public static void glMateriali(int face, int pname, int val) { GLSMLighting.glMateriali(face, pname, val); }
    public static float i2f(int i) { return GLSMLighting.i2f(i); }

    // ---- delegations to GLSMMatrices ----
    public static void applyMultMatrix(Matrix4f multMatrix) { GLSMMatrices.applyMultMatrix(multMatrix); }
    public static MatrixModeStack getMatrixMode() { return GLSMMatrices.getMatrixMode(); }
    public static int getMatrixStackDepth(Matrix4fStack stack) { return GLSMMatrices.getMatrixStackDepth(stack); }
    public static Matrix4fStack getModelViewMatrix() { return GLSMMatrices.getModelViewMatrix(); }
    public static int getMvGeneration() { return GLSMMatrices.getMvGeneration(); }
    public static int getProjGeneration() { return GLSMMatrices.getProjGeneration(); }
    public static Matrix4fStack getProjectionMatrix() { return GLSMMatrices.getProjectionMatrix(); }
    public static int getTexMatrixGeneration() { return GLSMMatrices.getTexMatrixGeneration(); }
    public static void glFrustum(double left, double right, double bottom, double top, double zNear, double zFar) { GLSMMatrices.glFrustum(left, right, bottom, top, zNear, zFar); }
    public static void glLoadIdentity() { GLSMMatrices.glLoadIdentity(); }
    public static void glLoadMatrix(FloatBuffer m) { GLSMMatrices.glLoadMatrix(m); }
    public static void glLoadMatrix(DoubleBuffer m) { GLSMMatrices.glLoadMatrix(m); }
    public static void glMatrixMode(int mode) { GLSMMatrices.glMatrixMode(mode); }
    public static void glMultMatrix(FloatBuffer floatBuffer) { GLSMMatrices.glMultMatrix(floatBuffer); }
    public static void glMultMatrix(DoubleBuffer matrix) { GLSMMatrices.glMultMatrix(matrix); }
    public static void glOrtho(double left, double right, double bottom, double top, double zNear, double zFar) { GLSMMatrices.glOrtho(left, right, bottom, top, zNear, zFar); }
    public static void glPopMatrix() { GLSMMatrices.glPopMatrix(); }
    public static void glPushMatrix() { GLSMMatrices.glPushMatrix(); }
    public static void glRotated(double angle, double x, double y, double z) { GLSMMatrices.glRotated(angle, x, y, z); }
    public static void glRotatef(float angle, float x, float y, float z) { GLSMMatrices.glRotatef(angle, x, y, z); }
    public static void glRotatef(double angle, float x, float y, float z) { GLSMMatrices.glRotatef(angle, x, y, z); }
    public static void glRotatef(org.joml.Quaternionf quaternion) { GLSMMatrices.glRotatef(quaternion); }
    public static void glScaled(double x, double y, double z) { GLSMMatrices.glScaled(x, y, z); }
    public static void glScalef(float x, float y, float z) { GLSMMatrices.glScalef(x, y, z); }
    public static void glScalef(double x, double y, double z) { GLSMMatrices.glScalef(x, y, z); }
    public static void glTranslated(double x, double y, double z) { GLSMMatrices.glTranslated(x, y, z); }
    public static void glTranslatef(float x, float y, float z) { GLSMMatrices.glTranslatef(x, y, z); }
    public static void glTranslatef(double x, double y, double z) { GLSMMatrices.glTranslatef(x, y, z); }
    public static int gluBuild2DMipmaps(int target, int components, int width, int height, int format, int type, ByteBuffer data) { return GLSMMatrices.gluBuild2DMipmaps(target, components, width, height, format, type, data); }
    public static String gluErrorString(int errorCode) { return GLSMMatrices.gluErrorString(errorCode); }
    public static void gluLookAt(float eyex, float eyey, float eyez, float centerx, float centery, float centerz, float upx, float upy, float upz) { GLSMMatrices.gluLookAt(eyex, eyey, eyez, centerx, centery, centerz, upx, upy, upz); }
    public static void gluOrtho2D(float left, float right, float bottom, float top) { GLSMMatrices.gluOrtho2D(left, right, bottom, top); }
    public static void gluPerspective(float fovy, float aspect, float zNear, float zFar) { GLSMMatrices.gluPerspective(fovy, aspect, zNear, zFar); }
    public static void gluPickMatrix(float x, float y, float deltaX, float deltaY, IntBuffer viewport) { GLSMMatrices.gluPickMatrix(x, y, deltaX, deltaY, viewport); }
    public static boolean gluUnProject(float winx, float winy, float winz, FloatBuffer modelMatrix, FloatBuffer projMatrix, IntBuffer viewport, FloatBuffer obj_pos) { return GLSMMatrices.gluUnProject(winx, winy, winz, modelMatrix, projMatrix, viewport, obj_pos); }
    public static void setModelViewMatrix(Matrix4fc m) { GLSMMatrices.setModelViewMatrix(m); }
    public static void setProjectionMatrix(Matrix4fc m) { GLSMMatrices.setProjectionMatrix(m); }

    // ---- delegations to GLSMPrograms ----
    public static int getActiveProgram() { return GLSMPrograms.getActiveProgram(); }
    public static int getProgramGeneration() { return GLSMPrograms.getProgramGeneration(); }
    public static IntegerStateStack getProgramStack() { return GLSMPrograms.getProgramStack(); }
    public static BooleanStateStack getVertexProgramTwoSideState() { return GLSMPrograms.getVertexProgramTwoSideState(); }
    public static void glAttachShader(int program, int shader) { GLSMPrograms.glAttachShader(program, shader); }
    public static void glBindAttribLocation(int program, int index, CharSequence name) { GLSMPrograms.glBindAttribLocation(program, index, name); }
    public static void glCompileShader(int shader) { GLSMPrograms.glCompileShader(shader); }
    public static int glCreateProgram() { return GLSMPrograms.glCreateProgram(); }
    public static int glCreateShader(int type) { return GLSMPrograms.glCreateShader(type); }
    public static void glDeleteObjectARB(int obj) { GLSMPrograms.glDeleteObjectARB(obj); }
    public static void glDeleteProgram(int program) { GLSMPrograms.glDeleteProgram(program); }
    public static void glDeleteShader(int shader) { GLSMPrograms.glDeleteShader(shader); }
    public static void glDetachShader(int program, int shader) { GLSMPrograms.glDetachShader(program, shader); }
    public static void glGetActiveAttrib(int program, int index, IntBuffer length, IntBuffer size, IntBuffer type, ByteBuffer name) { GLSMPrograms.glGetActiveAttrib(program, index, length, size, type, name); }
    public static void glGetActiveAttrib(int program, int index, int[] length, int[] size, int[] type, ByteBuffer name) { GLSMPrograms.glGetActiveAttrib(program, index, length, size, type, name); }
    public static String glGetActiveAttrib(int program, int index, int maxLength, IntBuffer sizeType) { return GLSMPrograms.glGetActiveAttrib(program, index, maxLength, sizeType); }
    public static String glGetActiveAttrib(int program, int index, int maxLength, IntBuffer size, IntBuffer type) { return GLSMPrograms.glGetActiveAttrib(program, index, maxLength, size, type); }
    public static String glGetActiveAttrib(int program, int index, IntBuffer size, IntBuffer type) { return GLSMPrograms.glGetActiveAttrib(program, index, size, type); }
    public static void glGetActiveUniform(int program, int index, IntBuffer length, IntBuffer size, IntBuffer type, ByteBuffer name) { GLSMPrograms.glGetActiveUniform(program, index, length, size, type, name); }
    public static void glGetActiveUniform(int program, int index, int[] length, int[] size, int[] type, ByteBuffer name) { GLSMPrograms.glGetActiveUniform(program, index, length, size, type, name); }
    public static String glGetActiveUniform(int program, int index, int maxLength) { return GLSMPrograms.glGetActiveUniform(program, index, maxLength); }
    public static void glGetAttachedShaders(int program, IntBuffer count, IntBuffer shaders) { GLSMPrograms.glGetAttachedShaders(program, count, shaders); }
    public static void glGetAttachedShaders(int program, int[] count, int[] shaders) { GLSMPrograms.glGetAttachedShaders(program, count, shaders); }
    public static int glGetAttribLocation(int program, CharSequence name) { return GLSMPrograms.glGetAttribLocation(program, name); }
    public static int glGetAttribLocation(int program, ByteBuffer name) { return GLSMPrograms.glGetAttribLocation(program, name); }
    public static int glGetHandleARB(int pname) { return GLSMPrograms.glGetHandleARB(pname); }
    public static String glGetInfoLogARB(int obj, int maxLength) { return GLSMPrograms.glGetInfoLogARB(obj, maxLength); }
    public static void glGetInfoLogARB(int obj, IntBuffer length, ByteBuffer infoLog) { GLSMPrograms.glGetInfoLogARB(obj, length, infoLog); }
    public static void glGetObjectParameterARB(int obj, int pname, IntBuffer params) { GLSMPrograms.glGetObjectParameterARB(obj, pname, params); }
    public static void glGetObjectParameterARB(int obj, int pname, FloatBuffer params) { GLSMPrograms.glGetObjectParameterARB(obj, pname, params); }
    public static int glGetObjectParameteriARB(int obj, int pname) { return GLSMPrograms.glGetObjectParameteriARB(obj, pname); }
    public static String glGetProgramInfoLog(int program, int maxLength) { return GLSMPrograms.glGetProgramInfoLog(program, maxLength); }
    public static String glGetProgramInfoLog(int program) { return GLSMPrograms.glGetProgramInfoLog(program); }
    public static void glGetProgramInfoLog(int program, IntBuffer length, ByteBuffer infoLog) { GLSMPrograms.glGetProgramInfoLog(program, length, infoLog); }
    public static void glGetProgramInfoLog(int program, int[] length, ByteBuffer infoLog) { GLSMPrograms.glGetProgramInfoLog(program, length, infoLog); }
    public static int glGetProgrami(int program, int pname) { return GLSMPrograms.glGetProgrami(program, pname); }
    public static String glGetShaderInfoLog(int shader, int maxLength) { return GLSMPrograms.glGetShaderInfoLog(shader, maxLength); }
    public static String glGetShaderInfoLog(int shader) { return GLSMPrograms.glGetShaderInfoLog(shader); }
    public static void glGetShaderInfoLog(int shader, IntBuffer length, ByteBuffer infoLog) { GLSMPrograms.glGetShaderInfoLog(shader, length, infoLog); }
    public static void glGetShaderInfoLog(int shader, int[] length, ByteBuffer infoLog) { GLSMPrograms.glGetShaderInfoLog(shader, length, infoLog); }
    public static String glGetShaderSource(int shader, int maxLength) { return GLSMPrograms.glGetShaderSource(shader, maxLength); }
    public static String glGetShaderSource(int shader) { return GLSMPrograms.glGetShaderSource(shader); }
    public static void glGetShaderSource(int shader, IntBuffer length, ByteBuffer source) { GLSMPrograms.glGetShaderSource(shader, length, source); }
    public static void glGetShaderSource(int shader, int[] length, ByteBuffer source) { GLSMPrograms.glGetShaderSource(shader, length, source); }
    public static int glGetShaderi(int shader, int pname) { return GLSMPrograms.glGetShaderi(shader, pname); }
    public static void glGetUniform(int program, int location, FloatBuffer params) { GLSMPrograms.glGetUniform(program, location, params); }
    public static void glGetUniform(int program, int location, IntBuffer params) { GLSMPrograms.glGetUniform(program, location, params); }
    public static int glGetUniformLocation(int program, CharSequence name) { return GLSMPrograms.glGetUniformLocation(program, name); }
    public static int glGetUniformLocation(int program, ByteBuffer name) { return GLSMPrograms.glGetUniformLocation(program, name); }
    public static boolean glIsProgram(int obj) { return GLSMPrograms.glIsProgram(obj); }
    public static boolean glIsShader(int obj) { return GLSMPrograms.glIsShader(obj); }
    public static void glLinkProgram(int program) { GLSMPrograms.glLinkProgram(program); }
    public static void glShaderSource(int shader, CharSequence source) { GLSMPrograms.glShaderSource(shader, source); }
    public static void glShaderSource(int shader, ByteBuffer source) { GLSMPrograms.glShaderSource(shader, source); }
    public static void glShaderSource(int shader, CharSequence[] sources) { GLSMPrograms.glShaderSource(shader, sources); }
    public static void glSpecializeShader(int shader, CharSequence entryPoint, IntBuffer constantIndex, IntBuffer constantValue) { GLSMPrograms.glSpecializeShader(shader, entryPoint, constantIndex, constantValue); }
    public static void glUniform1(int location, FloatBuffer values) { GLSMPrograms.glUniform1(location, values); }
    public static void glUniform1(int location, IntBuffer values) { GLSMPrograms.glUniform1(location, values); }
    public static void glUniform1(int location, float[] values) { GLSMPrograms.glUniform1(location, values); }
    public static void glUniform1f(int location, float v0) { GLSMPrograms.glUniform1f(location, v0); }
    public static void glUniform1i(int location, int v0) { GLSMPrograms.glUniform1i(location, v0); }
    public static void glUniform2(int location, FloatBuffer values) { GLSMPrograms.glUniform2(location, values); }
    public static void glUniform2(int location, IntBuffer values) { GLSMPrograms.glUniform2(location, values); }
    public static void glUniform2f(int location, float v0, float v1) { GLSMPrograms.glUniform2f(location, v0, v1); }
    public static void glUniform2i(int location, int v0, int v1) { GLSMPrograms.glUniform2i(location, v0, v1); }
    public static void glUniform3(int location, FloatBuffer values) { GLSMPrograms.glUniform3(location, values); }
    public static void glUniform3(int location, IntBuffer values) { GLSMPrograms.glUniform3(location, values); }
    public static void glUniform3(int location, float[] values) { GLSMPrograms.glUniform3(location, values); }
    public static void glUniform3f(int location, float v0, float v1, float v2) { GLSMPrograms.glUniform3f(location, v0, v1, v2); }
    public static void glUniform3i(int location, int v0, int v1, int v2) { GLSMPrograms.glUniform3i(location, v0, v1, v2); }
    public static void glUniform4(int location, FloatBuffer values) { GLSMPrograms.glUniform4(location, values); }
    public static void glUniform4(int location, IntBuffer values) { GLSMPrograms.glUniform4(location, values); }
    public static void glUniform4(int location, float[] values) { GLSMPrograms.glUniform4(location, values); }
    public static void glUniform4f(int location, float v0, float v1, float v2, float v3) { GLSMPrograms.glUniform4f(location, v0, v1, v2, v3); }
    public static void glUniform4i(int location, int v0, int v1, int v2, int v3) { GLSMPrograms.glUniform4i(location, v0, v1, v2, v3); }
    public static void glUniformMatrix2(int location, boolean transpose, FloatBuffer matrices) { GLSMPrograms.glUniformMatrix2(location, transpose, matrices); }
    public static void glUniformMatrix3(int location, boolean transpose, FloatBuffer matrices) { GLSMPrograms.glUniformMatrix3(location, transpose, matrices); }
    public static void glUniformMatrix3(int location, boolean transpose, float[] matrices) { GLSMPrograms.glUniformMatrix3(location, transpose, matrices); }
    public static void glUniformMatrix4(int location, boolean transpose, FloatBuffer matrices) { GLSMPrograms.glUniformMatrix4(location, transpose, matrices); }
    public static void glUniformMatrix4(int location, boolean transpose, float[] matrices) { GLSMPrograms.glUniformMatrix4(location, transpose, matrices); }
    public static void glUseProgram(int program) { GLSMPrograms.glUseProgram(program); }
    public static void glValidateProgram(int program) { GLSMPrograms.glValidateProgram(program); }
    public static void nglShaderSource(int shader, int count, long strings, long lengths) { GLSMPrograms.nglShaderSource(shader, count, strings, lengths); }

    // ---- delegations to GLSMQueries ----
    public static void checkGLError() { GLSMQueries.checkGLError(); }
    public static void glGenQueries(IntBuffer ids) { GLSMQueries.glGenQueries(ids); }
    public static void glGenQueries(int[] ids) { GLSMQueries.glGenQueries(ids); }
    public static int glGenQueries() { return GLSMQueries.glGenQueries(); }
    public static boolean glGetBoolean(int pname) { return GLSMQueries.glGetBoolean(pname); }
    public static void glGetBoolean(int pname, ByteBuffer params) { GLSMQueries.glGetBoolean(pname, params); }
    public static void glGetBoolean(int pname, int index, ByteBuffer params) { GLSMQueries.glGetBoolean(pname, index, params); }
    public static boolean glGetBooleani(int pname, int index) { return GLSMQueries.glGetBooleani(pname, index); }
    public static void glGetBooleani(int pname, int index, ByteBuffer params) { GLSMQueries.glGetBooleani(pname, index, params); }
    public static void glGetBooleani_v(int pname, int index, ByteBuffer params) { GLSMQueries.glGetBooleani_v(pname, index, params); }
    public static double glGetDouble(int pname) { return GLSMQueries.glGetDouble(pname); }
    public static void glGetDouble(int pname, DoubleBuffer params) { GLSMQueries.glGetDouble(pname, params); }
    public static void glGetDouble(int pname, double[] params) { GLSMQueries.glGetDouble(pname, params); }
    public static int glGetError() { return GLSMQueries.glGetError(); }
    public static void glGetFloat(int pname, FloatBuffer params) { GLSMQueries.glGetFloat(pname, params); }
    public static void glGetFloat(int pname, float[] params) { GLSMQueries.glGetFloat(pname, params); }
    public static float glGetFloat(int pname) { return GLSMQueries.glGetFloat(pname); }
    public static int glGetInteger(int pname) { return GLSMQueries.glGetInteger(pname); }
    public static void glGetInteger(int pname, IntBuffer params) { GLSMQueries.glGetInteger(pname, params); }
    public static void glGetInteger(int pname, int[] params) { GLSMQueries.glGetInteger(pname, params); }
    public static int glGetInteger(int pname, int index) { return GLSMQueries.glGetInteger(pname, index); }
    public static int glGetIntegeri(int pname, int index) { return GLSMQueries.glGetIntegeri(pname, index); }
    public static void glGetIntegeri(int pname, int index, IntBuffer params) { GLSMQueries.glGetIntegeri(pname, index, params); }
    public static void glGetIntegeri_v(int pname, int index, IntBuffer params) { GLSMQueries.glGetIntegeri_v(pname, index, params); }
    public static void glGetIntegeri_v(int pname, int index, int[] params) { GLSMQueries.glGetIntegeri_v(pname, index, params); }
    public static String glGetString(int pname) { return GLSMQueries.glGetString(pname); }
    public static String glGetStringi(int name, int index) { return GLSMQueries.glGetStringi(name, index); }

    // ---- delegations to GLSMRasterizer ----
    public static boolean anyClipPlaneEnabled() { return GLSMRasterizer.anyClipPlaneEnabled(); }
    public static void disableCull() { GLSMRasterizer.disableCull(); }
    public static void disableScissorTest() { GLSMRasterizer.disableScissorTest(); }
    public static void enableCull() { GLSMRasterizer.enableCull(); }
    public static void enableScissorTest() { GLSMRasterizer.enableScissorTest(); }
    public static BooleanStateStack getAutoNormalState() { return GLSMRasterizer.getAutoNormalState(); }
    public static ClipPlaneState getClipPlaneState() { return GLSMRasterizer.getClipPlaneState(); }
    public static BooleanStateStack[] getClipPlaneStates() { return GLSMRasterizer.getClipPlaneStates(); }
    public static BooleanStateStack getCullState() { return GLSMRasterizer.getCullState(); }
    public static BooleanStateStack getDitherState() { return GLSMRasterizer.getDitherState(); }
    public static BooleanStateStack getEdgeFlagState() { return GLSMRasterizer.getEdgeFlagState(); }
    public static IntegerStateStack getHintState() { return GLSMRasterizer.getHintState(); }
    public static BooleanStateStack getLineSmoothState() { return GLSMRasterizer.getLineSmoothState(); }
    public static LineStateStack getLineState() { return GLSMRasterizer.getLineState(); }
    public static BooleanStateStack getLineStippleState() { return GLSMRasterizer.getLineStippleState(); }
    public static BooleanStateStack getMap1Color4State() { return GLSMRasterizer.getMap1Color4State(); }
    public static BooleanStateStack getMap1IndexState() { return GLSMRasterizer.getMap1IndexState(); }
    public static BooleanStateStack getMap1NormalState() { return GLSMRasterizer.getMap1NormalState(); }
    public static BooleanStateStack getMap1TextureCoord1State() { return GLSMRasterizer.getMap1TextureCoord1State(); }
    public static BooleanStateStack getMap1TextureCoord2State() { return GLSMRasterizer.getMap1TextureCoord2State(); }
    public static BooleanStateStack getMap1TextureCoord3State() { return GLSMRasterizer.getMap1TextureCoord3State(); }
    public static BooleanStateStack getMap1TextureCoord4State() { return GLSMRasterizer.getMap1TextureCoord4State(); }
    public static BooleanStateStack getMap1Vertex3State() { return GLSMRasterizer.getMap1Vertex3State(); }
    public static BooleanStateStack getMap1Vertex4State() { return GLSMRasterizer.getMap1Vertex4State(); }
    public static BooleanStateStack getMap2Color4State() { return GLSMRasterizer.getMap2Color4State(); }
    public static BooleanStateStack getMap2IndexState() { return GLSMRasterizer.getMap2IndexState(); }
    public static BooleanStateStack getMap2NormalState() { return GLSMRasterizer.getMap2NormalState(); }
    public static BooleanStateStack getMap2TextureCoord1State() { return GLSMRasterizer.getMap2TextureCoord1State(); }
    public static BooleanStateStack getMap2TextureCoord2State() { return GLSMRasterizer.getMap2TextureCoord2State(); }
    public static BooleanStateStack getMap2TextureCoord3State() { return GLSMRasterizer.getMap2TextureCoord3State(); }
    public static BooleanStateStack getMap2TextureCoord4State() { return GLSMRasterizer.getMap2TextureCoord4State(); }
    public static BooleanStateStack getMap2Vertex3State() { return GLSMRasterizer.getMap2Vertex3State(); }
    public static BooleanStateStack getMap2Vertex4State() { return GLSMRasterizer.getMap2Vertex4State(); }
    public static BooleanStateStack getMultisampleState() { return GLSMRasterizer.getMultisampleState(); }
    public static BooleanStateStack getPointSmoothState() { return GLSMRasterizer.getPointSmoothState(); }
    public static BooleanStateStack getPointSpriteState() { return GLSMRasterizer.getPointSpriteState(); }
    public static PointStateStack getPointState() { return GLSMRasterizer.getPointState(); }
    public static BooleanStateStack getPolygonOffsetFillState() { return GLSMRasterizer.getPolygonOffsetFillState(); }
    public static BooleanStateStack getPolygonOffsetLineState() { return GLSMRasterizer.getPolygonOffsetLineState(); }
    public static BooleanStateStack getPolygonOffsetPointState() { return GLSMRasterizer.getPolygonOffsetPointState(); }
    public static BooleanStateStack getPolygonSmoothState() { return GLSMRasterizer.getPolygonSmoothState(); }
    public static PolygonStateStack getPolygonState() { return GLSMRasterizer.getPolygonState(); }
    public static BooleanStateStack getPolygonStippleState() { return GLSMRasterizer.getPolygonStippleState(); }
    public static BooleanStateStack getSampleAlphaToCoverageState() { return GLSMRasterizer.getSampleAlphaToCoverageState(); }
    public static BooleanStateStack getSampleAlphaToOneState() { return GLSMRasterizer.getSampleAlphaToOneState(); }
    public static BooleanStateStack getSampleCoverageState() { return GLSMRasterizer.getSampleCoverageState(); }
    public static ScissorStateStack getScissorState() { return GLSMRasterizer.getScissorState(); }
    public static BooleanStateStack getScissorTest() { return GLSMRasterizer.getScissorTest(); }
    public static IntegerStateStack getShadeModelState() { return GLSMRasterizer.getShadeModelState(); }
    public static ViewPortStateStack getViewportState() { return GLSMRasterizer.getViewportState(); }
    public static void glClipPlane(int plane, DoubleBuffer equation) { GLSMRasterizer.glClipPlane(plane, equation); }
    public static void glCullFace(int mode) { GLSMRasterizer.glCullFace(mode); }
    public static void glFrontFace(int mode) { GLSMRasterizer.glFrontFace(mode); }
    public static void glGetClipPlane(int plane, DoubleBuffer equation) { GLSMRasterizer.glGetClipPlane(plane, equation); }
    public static void glHint(int target, int hint) { GLSMRasterizer.glHint(target, hint); }
    public static void glLineStipple(int factor, short pattern) { GLSMRasterizer.glLineStipple(factor, pattern); }
    public static void glLineWidth(float width) { GLSMRasterizer.glLineWidth(width); }
    public static void glPointParameter(int pname, FloatBuffer params) { GLSMRasterizer.glPointParameter(pname, params); }
    public static void glPointParameter(int pname, IntBuffer params) { GLSMRasterizer.glPointParameter(pname, params); }
    public static void glPointParameterf(int pname, float param) { GLSMRasterizer.glPointParameterf(pname, param); }
    public static void glPointParameteri(int pname, int param) { GLSMRasterizer.glPointParameteri(pname, param); }
    public static void glPointSize(float size) { GLSMRasterizer.glPointSize(size); }
    public static void glPolygonMode(int face, int polygonMode) { GLSMRasterizer.glPolygonMode(face, polygonMode); }
    public static void glPolygonOffset(float factor, float units) { GLSMRasterizer.glPolygonOffset(factor, units); }
    public static void glPolygonOffsetClamp(float factor, float units, float clamp) { GLSMRasterizer.glPolygonOffsetClamp(factor, units, clamp); }
    public static void glPolygonStipple(ByteBuffer pattern) { GLSMRasterizer.glPolygonStipple(pattern); }
    public static void glSampleCoverage(float value, boolean invert) { GLSMRasterizer.glSampleCoverage(value, invert); }
    public static void glScissor(int x, int y, int width, int height) { GLSMRasterizer.glScissor(x, y, width, height); }
    public static void glShadeModel(int mode) { GLSMRasterizer.glShadeModel(mode); }
    public static void glViewport(int x, int y, int width, int height) { GLSMRasterizer.glViewport(x, y, width, height); }

    // ---- delegations to GLSMTexEnvGen ----
    public static void glGetTexEnv(int target, int pname, IntBuffer params) { GLSMTexEnvGen.glGetTexEnv(target, pname, params); }
    public static void glGetTexEnv(int target, int pname, FloatBuffer params) { GLSMTexEnvGen.glGetTexEnv(target, pname, params); }
    public static float glGetTexEnvf(int target, int pname) { return GLSMTexEnvGen.glGetTexEnvf(target, pname); }
    public static int glGetTexEnvi(int target, int pname) { return GLSMTexEnvGen.glGetTexEnvi(target, pname); }
    public static void glGetTexGen(int coord, int pname, IntBuffer params) { GLSMTexEnvGen.glGetTexGen(coord, pname, params); }
    public static void glGetTexGen(int coord, int pname, FloatBuffer params) { GLSMTexEnvGen.glGetTexGen(coord, pname, params); }
    public static void glGetTexGen(int coord, int pname, DoubleBuffer params) { GLSMTexEnvGen.glGetTexGen(coord, pname, params); }
    public static double glGetTexGend(int coord, int pname) { return GLSMTexEnvGen.glGetTexGend(coord, pname); }
    public static float glGetTexGenf(int coord, int pname) { return GLSMTexEnvGen.glGetTexGenf(coord, pname); }
    public static int glGetTexGeni(int coord, int pname) { return GLSMTexEnvGen.glGetTexGeni(coord, pname); }
    public static void glTexEnv(int target, int pname, FloatBuffer params) { GLSMTexEnvGen.glTexEnv(target, pname, params); }
    public static void glTexEnv(int target, int pname, IntBuffer params) { GLSMTexEnvGen.glTexEnv(target, pname, params); }
    public static void glTexEnvf(int target, int pname, float param) { GLSMTexEnvGen.glTexEnvf(target, pname, param); }
    public static void glTexEnvi(int target, int pname, int param) { GLSMTexEnvGen.glTexEnvi(target, pname, param); }
    public static void glTexGen(int coord, int pname, FloatBuffer params) { GLSMTexEnvGen.glTexGen(coord, pname, params); }
    public static void glTexGen(int coord, int pname, DoubleBuffer params) { GLSMTexEnvGen.glTexGen(coord, pname, params); }
    public static void glTexGen(int coord, int pname, IntBuffer params) { GLSMTexEnvGen.glTexGen(coord, pname, params); }
    public static void glTexGend(int coord, int pname, double param) { GLSMTexEnvGen.glTexGend(coord, pname, param); }
    public static void glTexGenf(int coord, int pname, float param) { GLSMTexEnvGen.glTexGenf(coord, pname, param); }
    public static void glTexGeni(int coord, int pname, int param) { GLSMTexEnvGen.glTexGeni(coord, pname, param); }

    // ---- delegations to GLSMTextures ----
    public static void abandonTextureStaging(TextureStaging staging) { GLSMTextures.abandonTextureStaging(staging); }
    public static TextureStaging beginTextureStaging(int level, int x, int y, int width, int height) { return GLSMTextures.beginTextureStaging(level, x, y, width, height); }
    public static boolean commitTextureStaging(TextureStaging staging) { return GLSMTextures.commitTextureStaging(staging); }
    public static void disableTexture() { GLSMTextures.disableTexture(); }
    public static void enableTexture() { GLSMTextures.enableTexture(); }
    public static void forcePixelUnpackState(PixelStoreState target) { GLSMTextures.forcePixelUnpackState(target); }
    public static int getActiveTextureUnit() { return GLSMTextures.getActiveTextureUnit(); }
    /**
    * The active texture unit as seen by server-side state operations: the cached unit while
    * caching is on, or a live GL query when it is off (SharedDrawable).
    */
    public static int getActiveTextureUnitForServerState() { return GLSMTextures.getActiveTextureUnitForServerState(); }
    public static IntegerStateStack getActiveTextureUnitStack() { return GLSMTextures.getActiveTextureUnitStack(); }
    /**
    * Get the 2D texture bound to the current texture unit for server-side state operations.
    * If caching is enabled, returns the cached name while the unit's slot holds a 2D target, otherwise the 2D binding
    * the driver keeps for that unit.
    * If caching is disabled (SharedDrawable), queries actual GL state.
    */
    public static int getBoundTextureForServerState() { return GLSMTextures.getBoundTextureForServerState(); }
    /**
    * Get the 2D texture bound to a specific texture unit for server-side state operations.
    * If caching is enabled, returns the cached name while that unit's slot holds a 2D target, otherwise the 2D
    * binding the driver keeps for that unit; the unit is made active for the query and the previous unit is restored.
    * If caching is disabled (SharedDrawable), returns -1 to force operations to proceed
    */
    public static int getBoundTextureForServerState(int unit) { return GLSMTextures.getBoundTextureForServerState(unit); }
    /**
    * Get the texture bound to {@code target} on the active texture unit for server-side state operations.
    * The cached name answers while the unit's slot holds this target; otherwise the backend's binding
    * query for the target answers.
    */
    public static int getBoundTextureForTargetForServerState(int target) { return GLSMTextures.getBoundTextureForTargetForServerState(target); }
    public static int getClientActiveTextureUnit() { return GLSMTextures.getClientActiveTextureUnit(); }
    public static ImageUnitBinding getImageUnitBinding(int unit) { return GLSMTextures.getImageUnitBinding(unit); }
    public static int getMaxBoundTextureUnit() { return GLSMTextures.getMaxBoundTextureUnit(); }
    public static TextureUnitArray getTextures() { return GLSMTextures.getTextures(); }
    public static void glActiveTexture(int texture) { GLSMTextures.glActiveTexture(texture); }
    public static void glActiveTextureARB(int texture) { GLSMTextures.glActiveTextureARB(texture); }
    public static void glBindImageTexture(int unit, int texture, int level, boolean layered, int layer, int access, int format) { GLSMTextures.glBindImageTexture(unit, texture, level, layered, layer, access, format); }
    public static void glBindImageTextures(int first, int count, IntBuffer textures) { GLSMTextures.glBindImageTextures(first, count, textures); }
    public static void glBindImageTextures(int first, IntBuffer textures) { GLSMTextures.glBindImageTextures(first, textures); }
    public static void glBindImageTextures(int first, int[] textures) { GLSMTextures.glBindImageTextures(first, textures); }
    public static void glBindMultiTextureEXT(int texunit, int target, int texture) { GLSMTextures.glBindMultiTextureEXT(texunit, target, texture); }
    public static void glBindSampler(int unit, int sampler) { GLSMTextures.glBindSampler(unit, sampler); }
    public static void glBindSamplers(int first, int count, IntBuffer samplers) { GLSMTextures.glBindSamplers(first, count, samplers); }
    public static void glBindSamplers(int first, IntBuffer samplers) { GLSMTextures.glBindSamplers(first, samplers); }
    public static void glBindSamplers(int first, int[] samplers) { GLSMTextures.glBindSamplers(first, samplers); }
    public static void glBindTexture(int target, int texture) { GLSMTextures.glBindTexture(target, texture); }
    public static void glBindTextureUnit(int unit, int texture) { GLSMTextures.glBindTextureUnit(unit, texture); }
    public static void glBindTextures(int first, int count, IntBuffer textures) { GLSMTextures.glBindTextures(first, count, textures); }
    public static void glBindTextures(int first, IntBuffer textures) { GLSMTextures.glBindTextures(first, textures); }
    public static void glBindTextures(int first, int[] textures) { GLSMTextures.glBindTextures(first, textures); }
    public static void glClearTexImage(int texture, int level, int format, int type, ByteBuffer data) { GLSMTextures.glClearTexImage(texture, level, format, type, data); }
    public static void glClientActiveTexture(int texture) { GLSMTextures.glClientActiveTexture(texture); }
    public static void glCopyImageSubData(int srcName, int srcTarget, int srcLevel, int srcX, int srcY, int srcZ, int dstName, int dstTarget, int dstLevel, int dstX, int dstY, int dstZ, int srcWidth, int srcHeight, int srcDepth) { GLSMTextures.glCopyImageSubData(srcName, srcTarget, srcLevel, srcX, srcY, srcZ, dstName, dstTarget, dstLevel, dstX, dstY, dstZ, srcWidth, srcHeight, srcDepth); }
    public static void glCopyTexImage1D(int target, int level, int internalFormat, int x, int y, int width, int border) { GLSMTextures.glCopyTexImage1D(target, level, internalFormat, x, y, width, border); }
    public static void glCopyTexImage2D(int target, int level, int internalFormat, int x, int y, int width, int height, int border) { GLSMTextures.glCopyTexImage2D(target, level, internalFormat, x, y, width, height, border); }
    public static void glCopyTexSubImage1D(int target, int level, int xoffset, int x, int y, int width) { GLSMTextures.glCopyTexSubImage1D(target, level, xoffset, x, y, width); }
    public static void glCopyTexSubImage2D(int target, int level, int xoffset, int yoffset, int x, int y, int width, int height) { GLSMTextures.glCopyTexSubImage2D(target, level, xoffset, yoffset, x, y, width, height); }
    public static void glCopyTexSubImage3D(int target, int level, int xoffset, int yoffset, int zoffset, int x, int y, int width, int height) { GLSMTextures.glCopyTexSubImage3D(target, level, xoffset, yoffset, zoffset, x, y, width, height); }
    public static int glCreateTextures(int target) { return GLSMTextures.glCreateTextures(target); }
    public static void glCreateTextures(int target, IntBuffer textures) { GLSMTextures.glCreateTextures(target, textures); }
    public static void glCreateTextures(int target, int[] textures) { GLSMTextures.glCreateTextures(target, textures); }
    public static void glDeleteSamplers(int sampler) { GLSMTextures.glDeleteSamplers(sampler); }
    public static void glDeleteTextures(int id) { GLSMTextures.glDeleteTextures(id); }
    public static void glDeleteTextures(IntBuffer ids) { GLSMTextures.glDeleteTextures(ids); }
    public static void glDeleteTextures(int[] ids) { GLSMTextures.glDeleteTextures(ids); }
    public static int glGenSamplers() { return GLSMTextures.glGenSamplers(); }
    public static int glGenTextures() { return GLSMTextures.glGenTextures(); }
    public static void glGenTextures(IntBuffer textures) { GLSMTextures.glGenTextures(textures); }
    public static void glGenTextures(int[] textures) { GLSMTextures.glGenTextures(textures); }
    public static void glGenerateMipmap(int target) { GLSMTextures.glGenerateMipmap(target); }
    public static void glGetSamplerParameterIiv(int sampler, int pname, IntBuffer params) { GLSMTextures.glGetSamplerParameterIiv(sampler, pname, params); }
    public static void glGetSamplerParameterIuiv(int sampler, int pname, IntBuffer params) { GLSMTextures.glGetSamplerParameterIuiv(sampler, pname, params); }
    public static void glGetSamplerParameterfv(int sampler, int pname, FloatBuffer params) { GLSMTextures.glGetSamplerParameterfv(sampler, pname, params); }
    public static void glGetSamplerParameteriv(int sampler, int pname, IntBuffer params) { GLSMTextures.glGetSamplerParameteriv(sampler, pname, params); }
    public static void glGetTexImage(int target, int level, int format, int type, ByteBuffer pixels) { GLSMTextures.glGetTexImage(target, level, format, type, pixels); }
    public static void glGetTexImage(int target, int level, int format, int type, IntBuffer pixels) { GLSMTextures.glGetTexImage(target, level, format, type, pixels); }
    public static void glGetTexImage(int target, int level, int format, int type, long pixelBufferOffset) { GLSMTextures.glGetTexImage(target, level, format, type, pixelBufferOffset); }
    public static int glGetTexLevelParameteri(int target, int level, int pname) { return GLSMTextures.glGetTexLevelParameteri(target, level, pname); }
    public static float glGetTexParameterf(int target, int pname) { return GLSMTextures.glGetTexParameterf(target, pname); }
    public static int glGetTexParameteri(int target, int pname) { return GLSMTextures.glGetTexParameteri(target, pname); }
    public static boolean glIsSampler(int sampler) { return GLSMTextures.glIsSampler(sampler); }
    public static boolean glIsTexture(int texture) { return GLSMTextures.glIsTexture(texture); }
    public static void glPixelStoref(int pname, float param) { GLSMTextures.glPixelStoref(pname, param); }
    public static void glPixelStorei(int pname, int param) { GLSMTextures.glPixelStorei(pname, param); }
    public static void glSamplerParameterIiv(int sampler, int pname, IntBuffer params) { GLSMTextures.glSamplerParameterIiv(sampler, pname, params); }
    public static void glSamplerParameterIuiv(int sampler, int pname, IntBuffer params) { GLSMTextures.glSamplerParameterIuiv(sampler, pname, params); }
    public static void glSamplerParameterf(int sampler, int pname, float param) { GLSMTextures.glSamplerParameterf(sampler, pname, param); }
    public static void glSamplerParameterfv(int sampler, int pname, FloatBuffer params) { GLSMTextures.glSamplerParameterfv(sampler, pname, params); }
    public static void glSamplerParameterfv(int sampler, int pname, float[] params) { GLSMTextures.glSamplerParameterfv(sampler, pname, params); }
    public static void glSamplerParameteri(int sampler, int pname, int param) { GLSMTextures.glSamplerParameteri(sampler, pname, param); }
    public static void glSamplerParameteriv(int sampler, int pname, IntBuffer params) { GLSMTextures.glSamplerParameteriv(sampler, pname, params); }
    public static void glSamplerParameteriv(int sampler, int pname, int[] params) { GLSMTextures.glSamplerParameteriv(sampler, pname, params); }
    public static void glTexImage1D(int target, int level, int internalformat, int width, int border, int format, int type, ByteBuffer pixels) { GLSMTextures.glTexImage1D(target, level, internalformat, width, border, format, type, pixels); }
    public static void glTexImage2D(int target, int level, int internalformat, int width, int height, int border, int format, int type, IntBuffer pixels) { GLSMTextures.glTexImage2D(target, level, internalformat, width, height, border, format, type, pixels); }
    public static void glTexImage2D(int target, int level, int internalformat, int width, int height, int border, int format, int type, FloatBuffer pixels) { GLSMTextures.glTexImage2D(target, level, internalformat, width, height, border, format, type, pixels); }
    public static void glTexImage2D(int target, int level, int internalformat, int width, int height, int border, int format, int type, DoubleBuffer pixels) { GLSMTextures.glTexImage2D(target, level, internalformat, width, height, border, format, type, pixels); }
    public static void glTexImage2D(int target, int level, int internalformat, int width, int height, int border, int format, int type, ByteBuffer pixels) { GLSMTextures.glTexImage2D(target, level, internalformat, width, height, border, format, type, pixels); }
    public static void glTexImage2D(int target, int level, int internalformat, int width, int height, int border, int format, int type, long pixels_buffer_offset) { GLSMTextures.glTexImage2D(target, level, internalformat, width, height, border, format, type, pixels_buffer_offset); }
    public static void glTexImage3D(int target, int level, int internalformat, int width, int height, int depth, int border, int format, int type, ByteBuffer pixels) { GLSMTextures.glTexImage3D(target, level, internalformat, width, height, depth, border, format, type, pixels); }
    public static void glTexImage3D(int target, int level, int internalformat, int width, int height, int depth, int border, int format, int type, IntBuffer pixels) { GLSMTextures.glTexImage3D(target, level, internalformat, width, height, depth, border, format, type, pixels); }
    public static void glTexParameter(int target, int pname, IntBuffer params) { GLSMTextures.glTexParameter(target, pname, params); }
    public static void glTexParameter(int target, int pname, FloatBuffer params) { GLSMTextures.glTexParameter(target, pname, params); }
    public static void glTexParameterf(int target, int pname, float param) { GLSMTextures.glTexParameterf(target, pname, param); }
    public static void glTexParameteri(int target, int pname, int param) { GLSMTextures.glTexParameteri(target, pname, param); }
    public static void glTexStorage2D(int target, int levels, int internalFormat, int width, int height) { GLSMTextures.glTexStorage2D(target, levels, internalFormat, width, height); }
    public static void glTexSubImage1D(int target, int level, int xoffset, int width, int format, int type, ByteBuffer pixels) { GLSMTextures.glTexSubImage1D(target, level, xoffset, width, format, type, pixels); }
    public static void glTexSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height, int format, int type, ByteBuffer pixels) { GLSMTextures.glTexSubImage2D(target, level, xoffset, yoffset, width, height, format, type, pixels); }
    public static void glTexSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height, int format, int type, IntBuffer pixels) { GLSMTextures.glTexSubImage2D(target, level, xoffset, yoffset, width, height, format, type, pixels); }
    public static void glTexSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height, int format, int type, long pixels_buffer_offset) { GLSMTextures.glTexSubImage2D(target, level, xoffset, yoffset, width, height, format, type, pixels_buffer_offset); }
    public static void glTexSubImage3D(int target, int level, int xoffset, int yoffset, int zoffset, int width, int height, int depth, int format, int type, ByteBuffer pixels) { GLSMTextures.glTexSubImage3D(target, level, xoffset, yoffset, zoffset, width, height, depth, format, type, pixels); }
    /**
    * Core profile dropped GL_CLAMP (0x2900); wrap modes are remapped to GL_CLAMP_TO_EDGE,
    * which behaves the same whenever border texels are unused (border textures are gone in core too).
    */
    public static int remapTexClamp(int pname, int param) { return GLSMTextures.remapTexClamp(pname, param); }
    public static float remapTexClamp(int pname, float param) { return GLSMTextures.remapTexClamp(pname, param); }
    public static void remapTexClampBuffer(int pname, IntBuffer params) { GLSMTextures.remapTexClampBuffer(pname, params); }
    public static boolean validTexParameterEnum(int pname, int param) { return GLSMTextures.validTexParameterEnum(pname, param); }
    public static GLESTexImageRemap remapTexImageForGLES(int internalformat, int format, int type) { return GLSMTextures.remapTexImageForGLES(internalformat, format, type); }
    public static void restorePixelUnpackState(PixelStoreState applied) { GLSMTextures.restorePixelUnpackState(applied); }
    public static void setActiveTexture(int textureUnit) { GLSMTextures.setActiveTexture(textureUnit); }
    public static void setFilter(boolean bilinear, boolean mipmap) { GLSMTextures.setFilter(bilinear, mipmap); }
    public static void trackMaxBoundTextureUnit(int unit) { GLSMTextures.trackMaxBoundTextureUnit(unit); }
    public static void trimTextureStaging() { GLSMTextures.trimTextureStaging(); }
    public static boolean updateTexParameterfCache(int target, int texture, int pname, float param) { return GLSMTextures.updateTexParameterfCache(target, texture, pname, param); }
    static boolean updateTexParameterfCache(TextureInfo info, int pname, float param) { return GLSMTextures.updateTexParameterfCache(info, pname, param); }
    public static boolean updateTexParameteriCache(int target, int texture, int pname, int param) { return GLSMTextures.updateTexParameteriCache(target, texture, pname, param); }
    static boolean updateTexParameteriCache(TextureInfo info, int pname, int param) { return GLSMTextures.updateTexParameteriCache(info, pname, param); }

    // ---- delegations to GLSMVertexInput ----
    public static int getBoundEBO() { return GLSMVertexInput.getBoundEBO(); }
    public static int getBoundVAO() { return GLSMVertexInput.getBoundVAO(); }
    public static void glBindVertexArray(int array) { GLSMVertexInput.glBindVertexArray(array); }
    public static void glBindVertexArrayAPPLE(int array) { GLSMVertexInput.glBindVertexArrayAPPLE(array); }
    public static void glColorPointer(int size, int stride, FloatBuffer pointer) { GLSMVertexInput.glColorPointer(size, stride, pointer); }
    public static void glColorPointer(int size, int stride, DoubleBuffer pointer) { GLSMVertexInput.glColorPointer(size, stride, pointer); }
    public static void glColorPointer(int size, int type, int stride, ByteBuffer pointer) { GLSMVertexInput.glColorPointer(size, type, stride, pointer); }
    public static void glColorPointer(int size, boolean unsigned, int stride, ByteBuffer pointer) { GLSMVertexInput.glColorPointer(size, unsigned, stride, pointer); }
    public static void glColorPointer(int size, int type, int stride, long pointer_buffer_offset) { GLSMVertexInput.glColorPointer(size, type, stride, pointer_buffer_offset); }
    public static void glColorPointer(int size, int type, int stride, int pointer) { GLSMVertexInput.glColorPointer(size, type, stride, pointer); }
    public static void glDeleteVertexArrays(int array) { GLSMVertexInput.glDeleteVertexArrays(array); }
    public static void glDeleteVertexArrays(IntBuffer arrays) { GLSMVertexInput.glDeleteVertexArrays(arrays); }
    public static void glDeleteVertexArrays(int[] arrays) { GLSMVertexInput.glDeleteVertexArrays(arrays); }
    public static void glDisableClientState(int cap) { GLSMVertexInput.glDisableClientState(cap); }
    public static void glDisableVertexAttribArray(int index) { GLSMVertexInput.glDisableVertexAttribArray(index); }
    public static void glEdgeFlagPointer(int stride, ByteBuffer pointer) { GLSMVertexInput.glEdgeFlagPointer(stride, pointer); }
    public static void glEdgeFlagPointer(int stride, long pointer_buffer_offset) { GLSMVertexInput.glEdgeFlagPointer(stride, pointer_buffer_offset); }
    public static void glEnableClientState(int cap) { GLSMVertexInput.glEnableClientState(cap); }
    public static void glEnableVertexAttribArray(int index) { GLSMVertexInput.glEnableVertexAttribArray(index); }
    public static void glFogCoordPointer(int type, FloatBuffer data) { GLSMVertexInput.glFogCoordPointer(type, data); }
    public static void glFogCoordPointer(int type, DoubleBuffer data) { GLSMVertexInput.glFogCoordPointer(type, data); }
    public static void glFogCoordPointer(int type, int stride, long data_buffer_offset) { GLSMVertexInput.glFogCoordPointer(type, stride, data_buffer_offset); }
    public static int glGenVertexArrays() { return GLSMVertexInput.glGenVertexArrays(); }
    public static void glGenVertexArrays(IntBuffer arrays) { GLSMVertexInput.glGenVertexArrays(arrays); }
    public static void glGenVertexArrays(int[] arrays) { GLSMVertexInput.glGenVertexArrays(arrays); }
    /**
    * Answers the pointer of a conventional client array. Client-side pointers report the address of the
    * memory GLSM captured for them, buffer-backed arrays report their offset, and an array that was never
    * specified reports {@code null}.
    */
    public static ByteBuffer glGetPointer(int pname, long result_size) { return GLSMVertexInput.glGetPointer(pname, result_size); }
    public static void glInterleavedArrays(int format, int stride, long pointer) { GLSMVertexInput.glInterleavedArrays(format, stride, pointer); }
    public static void glInterleavedArrays(int format, int stride, ByteBuffer pointer) { GLSMVertexInput.glInterleavedArrays(format, stride, pointer); }
    public static void glInterleavedArrays(int format, int stride, FloatBuffer pointer) { GLSMVertexInput.glInterleavedArrays(format, stride, pointer); }
    public static void glInterleavedArrays(int format, int stride, DoubleBuffer pointer) { GLSMVertexInput.glInterleavedArrays(format, stride, pointer); }
    public static void glInterleavedArrays(int format, int stride, IntBuffer pointer) { GLSMVertexInput.glInterleavedArrays(format, stride, pointer); }
    public static void glInterleavedArrays(int format, int stride, ShortBuffer pointer) { GLSMVertexInput.glInterleavedArrays(format, stride, pointer); }
    public static boolean glIsVertexArray(int array) { return GLSMVertexInput.glIsVertexArray(array); }
    public static void glNormalPointer(int stride, FloatBuffer pointer) { GLSMVertexInput.glNormalPointer(stride, pointer); }
    public static void glNormalPointer(int stride, ByteBuffer pointer) { GLSMVertexInput.glNormalPointer(stride, pointer); }
    public static void glNormalPointer(int stride, IntBuffer pointer) { GLSMVertexInput.glNormalPointer(stride, pointer); }
    public static void glNormalPointer(int stride, DoubleBuffer pointer) { GLSMVertexInput.glNormalPointer(stride, pointer); }
    public static void glNormalPointer(int type, int stride, ByteBuffer pointer) { GLSMVertexInput.glNormalPointer(type, stride, pointer); }
    public static void glNormalPointer(int type, int stride, FloatBuffer pointer) { GLSMVertexInput.glNormalPointer(type, stride, pointer); }
    public static void glNormalPointer(int type, int stride, ShortBuffer pointer) { GLSMVertexInput.glNormalPointer(type, stride, pointer); }
    public static void glNormalPointer(int type, int stride, IntBuffer pointer) { GLSMVertexInput.glNormalPointer(type, stride, pointer); }
    public static void glNormalPointer(int type, int stride, DoubleBuffer pointer) { GLSMVertexInput.glNormalPointer(type, stride, pointer); }
    public static void glNormalPointer(int type, int stride, long pointer_buffer_offset) { GLSMVertexInput.glNormalPointer(type, stride, pointer_buffer_offset); }
    public static void glSecondaryColorPointer(int size, int stride, FloatBuffer data) { GLSMVertexInput.glSecondaryColorPointer(size, stride, data); }
    public static void glSecondaryColorPointer(int size, int stride, DoubleBuffer data) { GLSMVertexInput.glSecondaryColorPointer(size, stride, data); }
    public static void glSecondaryColorPointer(int size, boolean unsigned, int stride, ByteBuffer data) { GLSMVertexInput.glSecondaryColorPointer(size, unsigned, stride, data); }
    public static void glSecondaryColorPointer(int size, int type, int stride, long data_buffer_offset) { GLSMVertexInput.glSecondaryColorPointer(size, type, stride, data_buffer_offset); }
    public static void glTexCoordPointer(int size, int type, int stride, ByteBuffer pointer) { GLSMVertexInput.glTexCoordPointer(size, type, stride, pointer); }
    public static void glTexCoordPointer(int size, int stride, FloatBuffer pointer) { GLSMVertexInput.glTexCoordPointer(size, stride, pointer); }
    public static void glTexCoordPointer(int size, int stride, IntBuffer pointer) { GLSMVertexInput.glTexCoordPointer(size, stride, pointer); }
    public static void glTexCoordPointer(int size, int stride, ShortBuffer pointer) { GLSMVertexInput.glTexCoordPointer(size, stride, pointer); }
    public static void glTexCoordPointer(int size, int stride, DoubleBuffer pointer) { GLSMVertexInput.glTexCoordPointer(size, stride, pointer); }
    public static void glTexCoordPointer(int size, int type, int stride, FloatBuffer pointer) { GLSMVertexInput.glTexCoordPointer(size, type, stride, pointer); }
    public static void glTexCoordPointer(int size, int type, int stride, ShortBuffer pointer) { GLSMVertexInput.glTexCoordPointer(size, type, stride, pointer); }
    public static void glTexCoordPointer(int size, int type, int stride, IntBuffer pointer) { GLSMVertexInput.glTexCoordPointer(size, type, stride, pointer); }
    public static void glTexCoordPointer(int size, int type, int stride, DoubleBuffer pointer) { GLSMVertexInput.glTexCoordPointer(size, type, stride, pointer); }
    public static void glTexCoordPointer(int size, int type, int stride, long pointer_buffer_offset) { GLSMVertexInput.glTexCoordPointer(size, type, stride, pointer_buffer_offset); }
    public static void glTexCoordPointer(int size, int type, int stride, int pointer) { GLSMVertexInput.glTexCoordPointer(size, type, stride, pointer); }
    public static void glVertexAttribDivisor(int index, int divisor) { GLSMVertexInput.glVertexAttribDivisor(index, divisor); }
    public static void glVertexAttribIPointer(int index, int size, int type, int stride, long offset) { GLSMVertexInput.glVertexAttribIPointer(index, size, type, stride, offset); }
    public static void glVertexAttribIPointer(int index, int size, int type, int stride, ByteBuffer pointer) { GLSMVertexInput.glVertexAttribIPointer(index, size, type, stride, pointer); }
    public static void glVertexAttribIPointer(int index, int size, int type, int stride, IntBuffer pointer) { GLSMVertexInput.glVertexAttribIPointer(index, size, type, stride, pointer); }
    public static void glVertexAttribIPointer(int index, int size, int type, int stride, ShortBuffer pointer) { GLSMVertexInput.glVertexAttribIPointer(index, size, type, stride, pointer); }
    public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, long offset) { GLSMVertexInput.glVertexAttribPointer(index, size, type, normalized, stride, offset); }
    public static void glVertexAttribPointer(int index, int size, boolean normalized, int stride, FloatBuffer pointer) { GLSMVertexInput.glVertexAttribPointer(index, size, normalized, stride, pointer); }
    public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, FloatBuffer pointer) { GLSMVertexInput.glVertexAttribPointer(index, size, type, normalized, stride, pointer); }
    public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, DoubleBuffer pointer) { GLSMVertexInput.glVertexAttribPointer(index, size, type, normalized, stride, pointer); }
    public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, IntBuffer pointer) { GLSMVertexInput.glVertexAttribPointer(index, size, type, normalized, stride, pointer); }
    public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, ShortBuffer pointer) { GLSMVertexInput.glVertexAttribPointer(index, size, type, normalized, stride, pointer); }
    public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, ByteBuffer pointer) { GLSMVertexInput.glVertexAttribPointer(index, size, type, normalized, stride, pointer); }
    public static void glVertexPointer(int size, int stride, IntBuffer pointer) { GLSMVertexInput.glVertexPointer(size, stride, pointer); }
    public static void glVertexPointer(int size, int stride, ShortBuffer pointer) { GLSMVertexInput.glVertexPointer(size, stride, pointer); }
    public static void glVertexPointer(int size, int stride, FloatBuffer pointer) { GLSMVertexInput.glVertexPointer(size, stride, pointer); }
    public static void glVertexPointer(int size, int stride, DoubleBuffer pointer) { GLSMVertexInput.glVertexPointer(size, stride, pointer); }
    public static void glVertexPointer(int size, int type, int stride, ByteBuffer pointer) { GLSMVertexInput.glVertexPointer(size, type, stride, pointer); }
    public static void glVertexPointer(int size, int type, int stride, long pointer_buffer_offset) { GLSMVertexInput.glVertexPointer(size, type, stride, pointer_buffer_offset); }
    public static void glVertexPointer(int size, int type, int stride, int pointer) { GLSMVertexInput.glVertexPointer(size, type, stride, pointer); }

    // -- explicit accessors (delomboked during the S4 native conversion) --
    public static Thread getMainThread() { return MainThread; }
    public static GLSMInitConfig getInitConfig() { return initConfig; }
    public static Vendor getVENDOR() { return VENDOR; }
    public static boolean isRunningSplash() { return runningSplash; }
    public static void setRunningSplash(boolean runningSplash) { GLStateManager.runningSplash = runningSplash; }
    public static Thread getDrawableGLHolder() { return drawableGLHolder; }
    public static void setDrawableGLHolder(Thread drawableGLHolder) { GLStateManager.drawableGLHolder = drawableGLHolder; }
    public static void setDrawableGL(Object drawableGL) { GLStateManager.drawableGL = drawableGL; }
}
