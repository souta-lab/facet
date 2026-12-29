package org.soutalab.facet.glcompat.capture;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.APIUtil;
import org.lwjgl.system.Configuration;
import org.lwjgl.system.FunctionProvider;
import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.glcompat.DisplayListManager;
import org.soutalab.facet.glcompat.DirectGlDispatcher;
import org.soutalab.facet.glcompat.backend.CaptureSpanDump;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.glcompat.backend.DirectGlStateTracker;
import org.soutalab.facet.glcompat.GLSMAttribStack;
import org.soutalab.facet.glcompat.GLSMBlend;
import org.soutalab.facet.glcompat.GLSMBuffers;
import org.soutalab.facet.glcompat.GLSMDepthStencilAlpha;
import org.soutalab.facet.glcompat.GLSMDraws;
import org.soutalab.facet.glcompat.GLSMEnable;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.glcompat.GLSMFog;
import org.soutalab.facet.glcompat.GLSMFramebuffer;
import org.soutalab.facet.glcompat.GLSMLighting;
import org.soutalab.facet.glcompat.GLSMMatrices;
import org.soutalab.facet.glcompat.GLSMPrograms;
import org.soutalab.facet.glcompat.GLSMQueries;
import org.soutalab.facet.glcompat.GLSMRasterizer;
import org.soutalab.facet.glcompat.GLSMTexEnvGen;
import org.soutalab.facet.glcompat.GLSMTextureLifetime;
import org.soutalab.facet.glcompat.GLSMTextures;
import org.soutalab.facet.glcompat.GLSMVertexInput;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.glcompat.ffp.ShaderManager;
import org.soutalab.facet.vulkan.BackendCallCounters;
import org.soutalab.facet.vulkan.BufferStorageRecord;
import org.soutalab.facet.vulkan.CaptureUploadContext;
import org.soutalab.facet.vulkan.FacetBackends;
import org.soutalab.facet.vulkan.FramebufferAttachmentTable;
import org.soutalab.facet.vulkan.FramebufferBindings;
import org.soutalab.facet.vulkan.FramebufferClearState;
import org.soutalab.facet.vulkan.FramebufferViewportState;
import org.soutalab.facet.vulkan.GlAnisotropyCap;
import org.soutalab.facet.vulkan.GlComputeLimits;
import org.soutalab.facet.vulkan.GlsmBufferState;
import org.soutalab.facet.vulkan.GlsmClientArrayState;
import org.soutalab.facet.vulkan.GlsmEnableState;
import org.soutalab.facet.vulkan.GlsmIndexedRasterState;
import org.soutalab.facet.vulkan.GlsmAttribStacks;
import org.soutalab.facet.vulkan.GlsmNameLedger;
import org.soutalab.facet.vulkan.LegacyAttribSnapshot;
import org.soutalab.facet.vulkan.ImmediateFogState;
import org.soutalab.facet.vulkan.NativeGeometryBuffer;
import org.soutalab.facet.vulkan.NativeImageBindings;
import org.soutalab.facet.vulkan.NativeRasterState;
import org.soutalab.facet.vulkan.NativeTextureBindings;
import org.soutalab.facet.vulkan.PixelUnpackState;
import org.soutalab.facet.vulkan.RenderObjectIds;
import org.soutalab.facet.vulkan.TextureCaptureStore;
import org.soutalab.facet.vulkan.VulkanModelQuadCapture;
import org.soutalab.facet.vulkan.VulkanTextureRegistry;
import org.soutalab.facet.vulkan.Lane2ImmediateRecorder;
import org.soutalab.facet.vulkan.VulkanBackendAdapter;
import org.soutalab.facet.vulkan.lane2.Lane2StateMirror;

/**
 * The capture entrance: the one class the loading plugins install as LWJGL's GL provider
 * (S3-b E4-b, Neon E4 door ruling §3.2).
 *
 * <p>The entrance holds exactly five duties and no state of its own beyond them:
 * <ol>
 * <li>the LWJGL3 ICD surface - {@link #install()} / {@link #installFirstCapabilities()} and the
 * {@link DispatchThreadGate} every dispatch funnels through;</li>
 * <li>the function table absorbed from the old stub - {@link GlFn} rows, the {@code fn()}
 * factory and the {@code R_*}/{@code A_*}/{@code SEM_*} encodings {@link GlFunctionTable}
 * registers in - with thin distribution from the dispatch to the seats of the eight-family
 * table (the {@code GLSM*} converter classes, {@code GLStateManager},
 * {@code DisplayListManager} and the seat A / seat B / HAL records);</li>
 * <li>the thin {@code glGet*} composite router: each pname is answered by the seat that owns
 * the record, never by a bulk zero;</li>
 * <li>the minimal font-window gate ({@link #beginFontWindow()} / {@link #endFontWindow()});</li>
 * <li>the static drawing-entry predicate {@link #isDrawingEntryPointKey(String)} the bytecode
 * transformer consults.</li>
 * </ol>
 *
 * <p>Until E4-b2 this surface lived inside the {@code GlsmFrontend} monolith in
 * {@code vulkan.gl}; the monolith keeps its own copy of the dispatch for its tests until E4-c
 * retires it, but no production caller reaches it any more: the plugins install this class,
 * and the table below is the single registration both sides read.
 */
public final class DirectGlCaptureEntry implements FunctionProvider {

    // Return types (the table's R_* encoding; GlFunctionTable.A_* carries the argument side).
    public static final byte R_VOID = 0;
    public static final byte R_INT = 1;
    public static final byte R_LONG = 2;
    public static final byte R_PTR = 3;

    // Semantics ids - what the dispatch does with the call. The enum keeps the table lines short.
    public static final int SEM_NOOP = 0;            // record only - state the Vulkan side owns or nobody reads
    public static final int SEM_GEN = 1;             // object-name allocation: returns the next id
    public static final int SEM_GET_ERROR = 2;       // the converter's recorded error (GLStateManager)
    public static final int SEM_GET_STRING = 3;      // arg0 pname -> interned ascii
    public static final int SEM_IS_ENABLED = 4;      // arg0 cap -> recorded enable bit
    public static final int SEM_ENABLE = 5;          // arg0 cap -> set enable bit
    public static final int SEM_DISABLE = 6;         // arg0 cap -> clear enable bit
    public static final int SEM_GET_INTEGERV = 7;    // arg0 pname, arg1 out[] -> plausible ints
    public static final int SEM_GET_FLOATV = 8;      // arg0 pname, arg1 out[] -> plausible floats
    public static final int SEM_GET_BOOLEANV = 9;    // arg0 pname, arg1 out[] -> plausible bytes
    public static final int SEM_IS_OBJECT = 10;      // arg0 id -> whether the table generated it
    public static final int SEM_DELETE = 11;         // id list -> retire names (reissue is the same counter-free)
    public static final int SEM_GET_STRINGI = 12;    // pname, index -> extension string
    public static final int SEM_GET_INTEGER64V = 13; // pname, out64[] -> plausible longs
    // GAP-SEM-1 (b): SEM_ROUTE (id 14) removed - zero function-table rows ever targeted it.
    public static final int SEM_ZERO = 15;           // int return: 0 - valid-but-empty answers (uniform loc etc)
    public static final int SEM_FBO_COMPLETE = 16;   // int return: GL_FRAMEBUFFER_COMPLETE
    public static final int SEM_SIGNALED = 17;       // int return: GL_ALREADY_SIGNALED
    public static final int SEM_MAP = 18;            // ptr return: the named buffer's storage
    public static final int SEM_UNMAP = 19;          // byte return: true, buffer contents already live
    public static final int SEM_BUFFER_DATA = 20;    // (target,size,data,usage) -> size bytes of storage
    public static final int SEM_STATUS = 21;         // (obj,pname,out[]) -> successful-answer queries
    public static final int SEM_INFO_LOG = 22;       // (obj,bufSize,len*,log) -> empty string
    public static final int SEM_BIND_BUFFER = 23;    // (target,name) -> binding record for map/data
    public static final int SEM_BIND_TEXTURE = 24;   // (target,name) -> texture binding record
    public static final int SEM_ACTIVE_TEXTURE = 25; // (unit) -> texture unit selector record
    public static final int SEM_TEXIMAGE = 26;       // (target,level,internal,w,h,...) -> size record per bound
    public static final int SEM_VIEWPORT = 27;       // (x,y,w,h) -> viewport record feeding GL_VIEWPORT
    public static final int SEM_FOG_I = 71;
    public static final int SEM_FOG_F = 72;
    public static final int SEM_FOG_FV = 73;
    public static final int SEM_FOG_IV = 74;
    public static final int SEM_TEX_ENV_I = 47;      // (target,pname,param) -> texture-env int, per active unit
    public static final int SEM_TEX_ENV_F = 48;      // (target,pname,param) -> texture-env float
    public static final int SEM_TEX_ENV_FV = 49;     // (target,pname,values) -> texture-env float array
    public static final int SEM_GET_TEX_ENV_I = 50;  // (target,pname,out) -> the recorded int
    public static final int SEM_GET_TEX_ENV_FV = 51; // (target,pname,out) -> the recorded floats
    public static final int SEM_COPY_TEX_IMAGE = 52;    // copy from the bound read framebuffer into a texture level
    public static final int SEM_COPY_TEX_SUB_IMAGE = 53; // the same, into a sub-rectangle
    public static final int SEM_BLIT_FRAMEBUFFER = 78;  // framebuffer-to-framebuffer blit (the depth bit is served)
    public static final int SEM_COPY_IMAGE_SUB_DATA = 79; // (srcName,srcTarget,srcLevel,srcX,srcY,srcZ,dstName,dstTarget,dstLevel,dstX,dstY,dstZ,w,h,d) -> captured level to captured level
    public static final int SEM_TEX_PARAM_I = 54;     // (target,pname,param) -> texture parameter of the bound texture
    public static final int SEM_TEX_PARAM_IV = 55;    // (target,pname,values) -> the same, from an array
    public static final int SEM_TEX_PARAM_I_DSA = 56; // (texture,pname,param) -> the same, texture named directly
    public static final int SEM_TEX_PARAM_IV_DSA = 57; // (texture,pname,values) -> the same, from an array
    public static final int SEM_MULT_MATRIX = 58;     // (matrix) -> multiply the active tracked stack (the mirror's copies arrive through their mixins)
    public static final int SEM_MATRIX_MODE = 59;     // (mode) -> which stack glMultMatrix* multiplies
    public static final int SEM_LOAD_MATRIX = 80;     // (matrix) -> replace the active tracked stack
    public static final int SEM_MATRIX_XFORM = 81;    // (scalars) -> translate/rotate/scale/ortho/frustum on the active tracked stack
    public static final int SEM_BIND_FRAMEBUFFER = 28; // (target,name) -> framebuffer binding record
    public static final int SEM_CLEAR = 29;          // (mask) -> pending clear of the owned frame image
    public static final int SEM_CLEAR_COLOR = 30;    // (r,g,b,a) -> the colour glClear will use
    public static final int SEM_CLEAR_DEPTH = 31;    // (d) -> the depth glClear will use
    public static final int SEM_CLEAR_STENCIL = 82;  // (s) -> the stencil glClear will use
    public static final int SEM_BUFFER_SUBDATA = 32; // (target,offset,size,data) -> into the recorded storage
    public static final int SEM_LINE_WIDTH = 33;      // (w) -> recorded raster line width
    public static final int SEM_USE_PROGRAM = 34;     // (program) -> recorded current program
    public static final int SEM_NEW_LIST = 35;        // (list,mode) -> the list being compiled
    public static final int SEM_END_LIST = 36;        // () -> compilation finished
    public static final int SEM_CALL_LIST = 37;       // (list) -> execute the recorded list
    public static final int SEM_BIND_VERTEX_ARRAY = 38; // (vao) -> recorded vertex array binding
    public static final int SEM_TEXIMAGE_PIXELS = 39; // (target,level,internal,w,h,border,fmt,type,pixels) -> extent + RGBA8
    public static final int SEM_TEXSUBIMAGE = 40;     // (target,level,x,y,w,h,fmt,type,pixels) -> patch into a captured level
    public static final int SEM_TEXSUBIMAGE_NAMED = 83; // (texture,level,x,y,w,h,fmt,type,pixels) -> the same patch, texture named (DSA)
    public static final int SEM_TEXIMAGE_NAMED_PIXELS = 84; // (texture,target,level,internal,w,h,border,fmt,type,pixels) -> extent + RGBA8 under the name (EXT DSA)
    public static final int SEM_COLOR_MASK_I = 93;    // (index,r,g,b,a) -> indexed colour mask; index 0 is the single target (q-1169)
    public static final int SEM_COMPRESSED_TEXIMAGE = 41; // (target,level,internal,w,h,border,size,data) -> BC image upload
    public static final int SEM_PIXEL_STORE = 42;     // (pname,value) -> the unpack state upload conversion needs
    public static final int SEM_VERTEX_POINTER = 43;  // (size,type,stride,offset) -> how to read the bound array buffer
    public static final int SEM_DRAW_ARRAYS = 44;     // (mode,first,count) -> one array-buffer draw, drawn natively
    public static final int SEM_COMPILED_ARRAYS = -2; // legacy compiled client arrays (the libffi path's row)
    public static final int SEM_BEGIN = 68;           // (mode) -> the site that opens an immediate-mode run
    public static final int SEM_END = 69;             // () -> the site that closes it
    public static final int SEM_READ_PIXELS = 70;     // (x,y,w,h,format,type,pixels) -> read the bound read framebuffer
    public static final int SEM_SCISSOR = 45;         // (x,y,w,h) -> the game's clip rectangle, for the group's scissor
    public static final int SEM_CULL_FACE = 60;       // arg0 = the face GL will cull
    public static final int SEM_FRONT_FACE = 61;      // arg0 = the winding GL calls front
    public static final int SEM_POLYGON_OFFSET = 62;  // (factor, units) as float bits -> the depth bias GL wants
    public static final int SEM_COLOR_MASK = 63;      // (r,g,b,a) -> which channels the draw may write (BH-10)
    public static final int SEM_BLEND_FUNC = 64;      // (src,dst) -> all four GL blend factors, as glBlendFunc does
    public static final int SEM_BLEND_FUNC_SEPARATE = 65; // (srcRgb,dstRgb,srcAlpha,dstAlpha) -> the four factors
    public static final int SEM_BLEND_EQUATION = 66;  // (mode) -> both blend equations
    public static final int SEM_BLEND_EQUATION_SEPARATE = 67; // (rgbMode, alphaMode) -> the two equations
    public static final int SEM_LIST_BASE = 75;      // (base) -> the offset glCallLists adds to every name
    public static final int SEM_CALL_LISTS = 76;     // (count, type, address) -> execute a run of display lists
    public static final int SEM_BIND_IMAGE_TEXTURE = 77; // full GL image-unit tuple -> native ledger
    public static final int SEM_BLEND_FUNC_SEPARATE_I = 85; // (buf,srcRgb,dstRgb,srcAlpha,dstAlpha) -> indexed blend factors
    public static final int SEM_BLEND_EQUATION_I = 86;  // (buf,mode) -> indexed blend equations
    public static final int SEM_BLEND_EQUATION_SEPARATE_I = 87; // (buf,rgbMode,alphaMode) -> indexed blend equations
    public static final int SEM_BLEND_FUNC_I = 88;      // (buf,src,dst) -> indexed blend factors, as glBlendFunci does
    // 85-88 are taken by in-flight PRs #983/#984; indexed enables start at 89 (q-1164).
    public static final int SEM_ENABLE_I = 89;       // (cap,index) -> indexed enable, index kept
    public static final int SEM_DISABLE_I = 90;      // (cap,index) -> indexed disable, index kept
    public static final int SEM_IS_ENABLED_I = 91;   // (cap,index) -> recorded indexed enable bit
    public static final int SEM_BLEND_COLOR = 92;    // (r,g,b,a) float bits -> the constant blend colour (q-1174)
    // Indexed raster state (q-1182): 92+ are past every in-flight SEM claim (#983 85-88, #984 85, #989 90).
    public static final int SEM_VIEWPORT_INDEXED = 94;    // (index,x,y,w,h) float bits -> indexed viewport record
    public static final int SEM_SCISSOR_INDEXED = 95;     // (index,x,y,w,h) -> indexed scissor record
    public static final int SEM_DEPTH_RANGE_INDEXED = 96; // (index,near,far) doubles -> indexed depth range record
    public static final int SEM_SAMPLE_MASK_I = 97;       // (index,mask) -> indexed sample mask record
    public static final int SEM_MIN_SAMPLE_SHADING = 98;  // (value) float bits -> min sample shading record
    // 92=#989 SEM_BLEND_COLOR, 93=#984 (renumbered), 94-98=#990 indexed raster (renumbered); 99-100 here (e93).
    public static final int SEM_POINT_SIZE = 99;     // (size) float bits -> the point-size seat (e86)
    public static final int SEM_SAMPLE_COVERAGE = 100; // (value,invert) -> the sample-coverage seat (e86)
    public static final int SEM_TEX_GEN_I = 101;     // (coord,pname,param) -> texgen int seat
    public static final int SEM_TEX_GEN_F = 102;     // (coord,pname,param) -> texgen float seat
    public static final int SEM_TEX_GEN_D = 103;     // (coord,pname,param) -> texgen double seat
    public static final int SEM_TEX_GEN_FV = 104;    // (coord,pname,values) -> texgen float array
    public static final int SEM_TEX_GEN_IV = 105;    // (coord,pname,values) -> texgen int array
    public static final int SEM_TEX_GEN_DV = 106;    // (coord,pname,values) -> texgen double array

    /**
     * Registers one function-table row; called only by {@link GlFunctionTable}
     * during this class's static initialiser, and refuses once registration
     * has finished so no row lands outside the built name-to-id index.
     */
    public static GlFn fn(String name, byte ret, int semantics, byte... args) {
        if ("glAlphaFunc".equals(name)) {
            // The no-op block registers its rows with an all-pointer signature, which cannot carry the float
            // reference (it stays in an SSE register). Declare the real (func, reference) shape in place so
            // the row keeps its id and the direct route receives the reference bits.
            args = new byte[] {GlFunctionTable.A_INT, GlFunctionTable.A_FLOAT};
        }
        return DirectGlCaptureFunctionTable.register(name, ret, semantics, args);
    }

    static {
        GlFunctionTable.registerAll();
        DirectGlCaptureFunctionTable.finishRegistration();
    }

    /** {@return the function table, in registration order} (the old frontend reads the same rows until E4-c). */
    public static List<GlFn> table() {
        return DirectGlCaptureFunctionTable.table();
    }

    /** {@return the name-to-id index over {@link #table()}}. */
    public static Map<String, Integer> ids() {
        return DirectGlCaptureFunctionTable.ids();
    }

    /** {@return the row for a function id, or {@code null} when the id is outside the table}. */
    public static GlFn row(int functionId) {
        return DirectGlCaptureFunctionTable.row(functionId);
    }

    // ---- duty 1: the LWJGL3 ICD surface ------------------------------------------------

    /** The installed entry - one per process; GL capabilities are process-global so this is a singleton. */
    private static volatile DirectGlCaptureEntry installed;
    private static volatile boolean capabilitiesInstalled;

    // The provider's own small records, ported from the monolith's dispatch fields (E4-b2): the
    // pixel pack binding (the unpack binding lives in PixelUnpackState) and the depth/alpha
    // function record the attribute stack and the hint's note doors write, whose query answers
    // fall back to them when no backend mirror exists.
    volatile int pixelPackBuffer;
    volatile boolean attribDepthWrites = true;
    volatile int attribDepthFunc = 0x0201;
    volatile int attribAlphaFunc = 0x0207;
    volatile float attribAlphaReference;

    /** Vanilla-bracket suppression of the raw-framebuffer bind registration (see {@link #bindFramebuffer}). */
    private static int bindReportSuppression;

    // Capability constants the query router answers from (the monolith's GlStateQueries values).
    static final int TEXTURE_UNITS_PER_STAGE = 32;
    static final int TEXTURE_UNITS_COMBINED = 64;
    static final int COLOR_ATTACHMENT_SLOTS = 8;
    /**
     * The image units a mod shader can actually use - and therefore the only honest
     * {@code GL_MAX_IMAGE_UNITS} answer on every surface. The Lane 3 compiler refuses every
     * program that names a storage image ({@code DirectGlShaderCompiler}, both the graphics
     * and the compute path), so no image unit is consumable: {@code NativeImageBindings}
     * records {@code glBindImageTexture} state in 32 slots, but a state slot no program may
     * read is not an advertised unit. The hint's pre-install fallback reads this same
     * constant - the two surfaces share one source (issue #437).
     */
    public static final int IMAGE_UNITS_SERVED = 0;
    /**
     * {@code GL_MAX_COMBINED_IMAGE_UNITS_AND_FRAGMENT_OUTPUTS} ({@code 0x8F39}): the served
     * image units plus the fragment outputs a program can write - the MRT ledger's slots.
     * (Not a texture-unit count: {@code GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS} is
     * {@code 0x8B4D} - issue #438.)
     */
    public static final int COMBINED_IMAGE_UNITS_AND_FRAGMENT_OUTPUTS =
            IMAGE_UNITS_SERVED + COLOR_ATTACHMENT_SLOTS;
    /** The index the enable record uses for {@code glDepthMask}, which GL has no capability for. */
    static final int GL_DEPTH_WRITEMASK_CAP = 0x0B72;

    private final GlTrampolines glTrampolines = new GlTrampolines(this::dispatch, this::legacyDispatch);
    private final DispatchThreadGate dispatchGate = new DispatchThreadGate();

    private DirectGlCaptureEntry() {
        // A new entrance is a new GL context: the registry's capture store starts empty for it.
        VulkanTextureRegistry.captureStore().clear();
        // The framebuffer bindings seat likewise starts from a fresh context's values.
        FramebufferBindings.current().reset();
        // The capture store's allocation producers act through the entrance's upload context.
        VulkanTextureRegistry.captureStore().uploadContext(CaptureUploadContext.current());
        // GL's initial GL_DEPTH_WRITEMASK is GL_TRUE. The record existed but started at zero, so a query before any
        // glDepthMask answered "writes disabled" - the opposite of the context's initial state.
        GlsmEnableState.current().set(GL_DEPTH_WRITEMASK_CAP, true);
    }

    /** {@return whether {@link #install()} has installed the entry}. */
    public static boolean isInstalled() {
        return installed != null;
    }

    /** {@return the installed entry, or {@code null} when none is}. */
    public static DirectGlCaptureEntry installed() {
        return installed;
    }

    /**
     * Installs this provider as the process's GL function source; call before
     * {@code GL.createCapabilities()}. LWJGL only lets {@code GL.create} supply the function
     * source when the library's default load was deferred, so this also asserts
     * {@link Configuration#OPENGL_EXPLICIT_INIT} - the window-creation path must set it before
     * anything touches the GL class. (Moved from the old stub's {@code install()} at E4-b2; the
     * census hook keeps the two lines the entry itself owns - unknown symbols and the fn census -
     * while the old stub's own censuses stay with its records until E4-c.)
     */
    public static synchronized DirectGlCaptureEntry install() {
        if (installed == null) {
            installed = new DirectGlCaptureEntry();
            Configuration.OPENGL_EXPLICIT_INIT.set(true);
            GL.create(installed);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                facet$printAtExit("FACET_UNKNOWN_SYMBOLS " + unknownSymbolSummary());
                if (FN_CENSUS) {
                    facet$printAtExit("FACET_FN_CENSUS " + fnCensusSummary());
                }
            }, "facet-capture-entry-census"));
        }
        return installed;
    }

    /**
     * {@return the extension-name set the capabilities install hands to the
     * constructor}. The whitelist and its derivation live in
     * {@link DirectGlCaptureCensus} (issue #449); this delegating method
     * keeps the entry's signature unchanged.
     */
    static java.util.Set<String> advertisedExtensionNames() {
        return DirectGlCaptureCensus.advertisedExtensionNames();
    }

    /**
     * {@return the whitelisted extension names in a stable order, for the
     * {@code GL_EXTENSIONS} string, {@code GL_NUM_EXTENSIONS} and
     * {@code glGetStringi} answers on every surface; the derivation is
     * recorded on {@link DirectGlCaptureCensus#advertisedExtensions()}}.
     */
    public static java.util.List<String> advertisedExtensions() {
        return DirectGlCaptureCensus.advertisedExtensions();
    }

    /** {@return {@link #advertisedExtensions()} as the space-separated GL_EXTENSIONS string}. */
    public static String advertisedExtensionsString() {
        return DirectGlCaptureCensus.advertisedExtensionsString();
    }

    /**
     * Builds LWJGL3's {@code GLCapabilities} from this entry and installs it; must be called
     * <b>before</b> anything else creates one. The extension set is the
     * {@link #advertisedExtensionNames()} whitelist - before the whitelist disposition this
     * seat claimed every {@code GL_*} name the capabilities class declares, which sent mods
     * branching on extension presence down paths the converter cannot execute. An empty set
     * is still not an option: it leaves the generated classes' addresses at zero and aborts
     * the JVM on first use (measured 2026-10-15 against the old stub, whose identity answers
     * this entry preserves); the whitelist is non-empty and every name in it is a field the
     * capabilities class declares. Failure is logged and never fatal.
     */
    public static synchronized void installFirstCapabilities() {
        if (installed == null || capabilitiesInstalled) {
            return;
        }
        try {
            Class<?> capabilitiesClass = Class.forName("org.lwjgl.opengl.GLCapabilities");
            java.util.Set<String> extensions = advertisedExtensionNames();
            java.lang.reflect.Constructor<?> constructor = capabilitiesClass.getDeclaredConstructor(
                    FunctionProvider.class, java.util.Set.class, boolean.class,
                    java.util.function.IntFunction.class);
            constructor.setAccessible(true);
            Object capabilities = constructor.newInstance(installed, extensions, Boolean.FALSE,
                    (java.util.function.IntFunction<org.lwjgl.PointerBuffer>) org.lwjgl.BufferUtils::createPointerBuffer);
            GL.setCapabilities((org.lwjgl.opengl.GLCapabilities) capabilities);
            capabilitiesInstalled = true;
            facet$printAtExit("FACET_GLSTUB LWJGL3 capabilities installed first from the capture entry: extensions="
                    + extensions.size() + " thread=" + Thread.currentThread().getName());
        } catch (Throwable error) {
            facet$printAtExit("FACET_GLSTUB first capabilities install failed: " + error);
        }
    }

    /** Writes one line to the process's own stdout (FileDescriptor.out survives Forge's Log4j shutdown race). */
    static void facet$printAtExit(String line) {
        try {
            // Closing this wrapper would close stdout for the entire game and other shutdown hooks.
            java.io.PrintStream out = new java.io.PrintStream(
                    new java.io.FileOutputStream(java.io.FileDescriptor.out), true);
            out.println(line);
        } catch (Throwable ignored) {
            // Not fatal: the exit census is a diagnostic, never a gate.
        }
    }

    // ---- FunctionProvider ---------------------------------------------------------------

    @Override
    public long getFunctionAddress(ByteBuffer nameBuffer) {
        String name = StandardCharsets.UTF_8.decode(nameBuffer.duplicate()).toString();
        int nul = name.indexOf(0);
        if (nul >= 0) {
            name = name.substring(0, nul);
        }
        return addressFor(name);
    }

    @Override
    public long getFunctionAddress(CharSequence name) {
        return addressFor(String.valueOf(name));
    }

    private long addressFor(String name) {
        // Every name gets a trampoline - the names the table knows get their semantics, the rest
        // get a generic no-op. Returning 0 would tell LWJGL capability detection the whole
        // version or extension block is absent, leaving the corresponding pointers empty.
        Integer idValue = DirectGlCaptureFunctionTable.ids().get(name);
        int id = idValue == null ? -1 : idValue.intValue();
        if (id < 0) {
            facet$noteUnknownSymbol(name);
        }
        byte[] args = id >= 0 ? DirectGlCaptureFunctionTable.table().get(id).args : DirectGlCaptureFunctionTable.emptyArgs();
        return this.glTrampolines.addressFor(name, id, args);
    }

    // ---- unknown symbols + fn census ------------------------------------------------------

    private static void facet$noteUnknownSymbol(String name) {
        DirectGlCaptureCensus.noteUnknownSymbol(name);
    }

    /** {@return the unknown-symbol census: total arrivals and the most frequent names}. */
    public static String unknownSymbolSummary() {
        return DirectGlCaptureCensus.unknownSymbolSummary();
    }

    private static final boolean FN_CENSUS = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.debug.fnCensus");

    private static String fnCensusSummary() {
        return DirectGlCaptureCensus.fnCensusSummary(DirectGlCaptureFunctionTable.table());
    }

    // ---- duty 4: the font-window gate ------------------------------------------------------

    /** Opens the font window: glyph draws until {@link #endFontWindow()} belong to the font capture. */
    public static void beginFontWindow() {
        DirectGlCaptureCensus.beginFontWindow();
    }

    /** Closes the font window opened by {@link #beginFontWindow()}. */
    public static void endFontWindow() {
        DirectGlCaptureCensus.endFontWindow();
    }

    /** {@return whether a font window is open}. */
    public static boolean isFontWindowActive() {
        return DirectGlCaptureCensus.isFontWindowActive();
    }

    /** Counts one legacy begin suppressed by the open font window (DP-26). */
    public static void noteFontWindowSuppressed() {
        DirectGlCaptureCensus.noteFontWindowSuppressed();
    }

    /** {@return how many legacy begins the font window has suppressed}. */
    public static long fontWindowSuppressed() {
        return DirectGlCaptureCensus.fontWindowSuppressed();
    }

    // ---- duty 5: the drawing-entry predicate ------------------------------------------------

    /**
     * {@return whether {@code key} names a drawing entry point, with or without a descriptor}.
     * The transformer's unrouted census holds JVM keys ({@code glDrawElements(IIIJ)V}); the
     * descriptor is stripped in {@link DirectGlCaptureCensus}, once, so the join between the
     * two censuses cannot silently read "none" forever.
     */
    public static boolean isDrawingEntryPointKey(String key) {
        return DirectGlCaptureCensus.isDrawingEntryPointKey(key);
    }

    // ---- duty 2: the dispatch -------------------------------------------------------------
    //
    // Every trampoline arrival funnels through the DispatchThreadGate (the state the routes
    // write is confined to the dispatching thread; a foreign arrival that overlaps a dispatch in
    // flight is refused and counted, sequential foreign arrivals are served), then routes by the
    // row's semantics to the eight-family destinations: the GLSM* converter classes and
    // GLStateManager inside a DirectGlDispatcher Lane 3 excursion, DisplayListManager for lists,
    // and the seat records (NativeRasterState, PixelUnpackState, GlsmNameLedger) for what they
    // own. Handlers never throw across the boundary: a failure is counted by name and answered
    // with zero, because both upcall entries end in native code that cannot receive a Java
    // exception (audit-gl-deep G1).

    private static final java.util.concurrent.atomic.AtomicLong FOREIGN_DISPATCH_REFUSALS =
            new java.util.concurrent.atomic.AtomicLong();

    private static void facet$noteDispatchFailure(String name, Throwable failure) {
        DirectGlCaptureCensus.noteDispatchFailure(name, failure);
    }

    /** {@return the dispatch failures so far: the total and the worst offenders by name}. */
    public static String dispatchFailureSummary() {
        return DirectGlCaptureCensus.dispatchFailureSummary();
    }

    private final long[] dispatchScratch = new long[GlTrampolines.SLOTS];
    private final java.util.concurrent.atomic.AtomicReference<Thread> dispatchScratchOwner =
            new java.util.concurrent.atomic.AtomicReference<>();

    private long[] dispatchArgsScratch() {
        Thread calling = Thread.currentThread();
        if (calling == this.dispatchScratchOwner.get()) {
            return this.dispatchScratch;
        }
        if (this.dispatchScratchOwner.compareAndSet(null, calling)) {
            return this.dispatchScratch;
        }
        if (calling == this.dispatchScratchOwner.get()) {
            return this.dispatchScratch;
        }
        return new long[GlTrampolines.SLOTS];
    }

    private long dispatch(int functionId, long c0, long c1, long c2, long c3, long c4, long c5, long c6,
            long c7, long c8, long c9, long c10, long c11) {
        long callBegin = BackendCallCounters.noteCallBegin();
        try {
            if (functionId < 0) {
                return 0L;
            }
            GlFn fn = DirectGlCaptureFunctionTable.table().get(functionId);
            if (FN_CENSUS) {
                fn.calls++;
            }
            long[] c = dispatchArgsScratch();
            c[0] = c0; c[1] = c1; c[2] = c2; c[3] = c3; c[4] = c4; c[5] = c5;
            c[6] = c6; c[7] = c7; c[8] = c8; c[9] = c9; c[10] = c10; c[11] = c11;
            return dispatchArgs(fn, c);
        } catch (Throwable failure) {
            facet$noteDispatchFailure(facet$fnNameForId(functionId), failure);
            return 0L;
        } finally {
            BackendCallCounters.noteCallEnd(callBegin);
        }
    }

    private void legacyDispatch(int functionId, long result, long args) {
        long value;
        long callBegin = BackendCallCounters.noteCallBegin();
        try {
            value = legacyDispatchBody(functionId, args);
        } catch (Throwable failure) {
            facet$noteDispatchFailure(facet$fnNameForId(functionId), failure);
            value = 0L;
        } finally {
            BackendCallCounters.noteCallEnd(callBegin);
        }
        APIUtil.apiClosureRetP(result, value);
    }

    private long legacyDispatchBody(int functionId, long args) {
        if (functionId < 0) {
            return 0L;
        }
        GlFn fn = DirectGlCaptureFunctionTable.table().get(functionId);
        if (FN_CENSUS) {
            fn.calls++;
        }
        long[] c = dispatchArgsScratch();
        for (int i = 0; i < fn.args.length && i < GlTrampolines.SLOTS; i++) {
            long slot = MemoryUtil.memGetAddress(args + (long) i * org.lwjgl.system.Pointer.POINTER_SIZE);
            switch (fn.args[i]) {
                case GlFunctionTable.A_INT:
                case GlFunctionTable.A_UINT:
                    c[i] = MemoryUtil.memGetInt(slot);
                    break;
                case GlFunctionTable.A_PTR:
                    c[i] = MemoryUtil.memGetAddress(slot);
                    break;
                case GlFunctionTable.A_LONG:
                    c[i] = MemoryUtil.memGetLong(slot);
                    break;
                case GlFunctionTable.A_FLOAT:
                    c[i] = Float.floatToRawIntBits(MemoryUtil.memGetFloat(slot)) & 0xFFFFFFFFL;
                    break;
                case GlFunctionTable.A_DOUBLE:
                    c[i] = Double.doubleToRawLongBits(MemoryUtil.memGetDouble(slot));
                    break;
                default:
                    break;
            }
        }
        return dispatchArgs(fn, c);
    }

    private static String facet$fnNameForId(int functionId) {
        GlFn fn = row(functionId);
        return fn == null ? "id=" + functionId : fn.name;
    }

    private long dispatchArgs(GlFn fn, long[] c) {
        Thread self = Thread.currentThread();
        if (this.dispatchGate.enter(self) == DispatchThreadGate.REFUSED) {
            FOREIGN_DISPATCH_REFUSALS.incrementAndGet();
            return 0L;
        }
        try {
            DirectGlDispatcher.enterLane3();
            try {
                return dispatchSemantics(fn, c);
            } finally {
                DirectGlDispatcher.exitLane3();
            }
        } catch (Throwable failure) {
            facet$noteDispatchFailure(fn == null ? "<unresolved>" : fn.name, failure);
            return 0L;
        } finally {
            this.dispatchGate.exit(self);
        }
    }

    static float f(long slot) {
        return DirectGlCaptureArgs.f(slot);
    }

    private static double d(long slot) {
        return DirectGlCaptureArgs.d(slot);
    }

    static ByteBuffer bytes(long ptr, int size) {
        return DirectGlCaptureArgs.bytes(ptr, size);
    }

    static String cString(long ptr) {
        return DirectGlCaptureArgs.cString(ptr);
    }

    /** Bytes one tex image of this shape carries, honouring the recorded unpack row length. */
    static int texBytes(int format, int type, int width, int height) {
        return DirectGlCaptureArgs.texBytes(format, type, width, height);
    }

    /** Bytes of one glTexSubImage3D upload: the per-image size times the depth, clamped. */
    static int texSubImage3DBytes(long[] c) {
        return DirectGlCaptureArgs.texSubImage3DBytes(c);
    }

    /**
     * The client bytes of one pixel upload, for the sub-image routes. With no unpack
     * buffer bound the last argument is the caller's memory and is wrapped directly;
     * with one bound it is an offset into that buffer's recorded storage, resolved the
     * way the readback side resolves a pack offset. Null when the span cannot be
     * resolved - the door then receives no pixels rather than a view over memory that
     * is not the caller's upload.
     */
    static ByteBuffer uploadPixels(long address, int size) {
        return DirectGlCaptureArgs.uploadPixels(address, size);
    }

    private long dispatchSemantics(GlFn fn, long[] c) {
        switch (fn.semantics) {
            case SEM_NOOP:
                return routeNoopByName(fn, c);
            case SEM_GET_ERROR:
                return GLStateManager.glGetError();
            case SEM_GET_STRING:
                return GlsmStringState.current().intern(GLStateManager.glGetString((int) c[0]));
            case SEM_GET_STRINGI:
                return GlsmStringState.current().intern(GLStateManager.glGetStringi((int) c[0], (int) c[1]));
            case SEM_IS_ENABLED:
                return sharedEnabled((int) c[0]) ? 1L : 0L;
            case SEM_ENABLE:
                setCapability((int) c[0], true);
                return 0L;
            case SEM_DISABLE:
                setCapability((int) c[0], false);
                return 0L;
            case SEM_IS_ENABLED_I:
                return sharedEnabledIndexed((int) c[0], (int) c[1]) ? 1L : 0L;
            case SEM_ENABLE_I:
                setCapabilityIndexed((int) c[0], (int) c[1], true);
                return 0L;
            case SEM_DISABLE_I:
                setCapabilityIndexed((int) c[0], (int) c[1], false);
                return 0L;
            case SEM_VIEWPORT_INDEXED:
                viewportIndexed((int) c[0], f(c[1]), f(c[2]), f(c[3]), f(c[4]));
                return 0L;
            case SEM_SCISSOR_INDEXED:
                scissorIndexed((int) c[0], (int) c[1], (int) c[2], (int) c[3], (int) c[4]);
                return 0L;
            case SEM_DEPTH_RANGE_INDEXED:
                depthRangeIndexed((int) c[0], d(c[1]), d(c[2]));
                return 0L;
            case SEM_SAMPLE_MASK_I:
                GlsmIndexedRasterState.current().sampleMaski((int) c[0], (int) c[1]);
                return 0L;
            case SEM_MIN_SAMPLE_SHADING:
                GlsmIndexedRasterState.current().minSampleShading(f(c[0]));
                return 0L;
            case SEM_GET_INTEGERV:
                DirectGlCaptureQueryRouter.getInts(this, (int) c[0], c[1]);
                return 0L;
            case SEM_GET_FLOATV:
                DirectGlCaptureQueryRouter.getFloats(this, fn, (int) c[0], c[1]);
                return 0L;
            case SEM_GET_BOOLEANV:
                DirectGlCaptureQueryRouter.routeBooleans(this, (int) c[0], c[1]);
                return 0L;
            case SEM_GET_INTEGER64V:
                DirectGlCaptureQueryRouter.getLongs(this, (int) c[0], c[1]);
                return 0L;
            case SEM_IS_OBJECT:
                return isObject(fn.name, (int) c[0]) ? 1L : 0L;
            case SEM_GEN:
                return generate(fn, c);
            case SEM_DELETE:
                delete(fn, c);
                return 0L;
            case SEM_ZERO:
                return zeroAnswer(fn, c);
            case SEM_FBO_COMPLETE:
                // The provider's framebuffer names are HAL-seat names, not converter names, so
                // the converter has no status to report for them; the shipped answer stands.
                return 0x8CD5L; // GL_FRAMEBUFFER_COMPLETE
            case SEM_SIGNALED:
                return 0x911AL; // GL_ALREADY_SIGNALED - the frame-slot fence is the wait (see the hint's fence doors)
            case SEM_MAP:
                return mapBuffer(fn, c);
            case SEM_UNMAP:
                return unmapBuffer(fn, c);
            case SEM_BUFFER_DATA:
                bufferData(fn, c);
                return 0L;
            case SEM_BUFFER_SUBDATA:
                bufferSubDataFor(bufferFor(fn, c), c[1], c[2], c[3]);
                if (c[3] != 0L && !fn.namedObject) {
                    GLSMBuffers.glBufferSubData((int) c[0], c[1], bytes(c[3], (int) c[2]));
                }
                return 0L;
            case SEM_STATUS:
                statusAnswer(fn, c);
                return 0L;
            case SEM_INFO_LOG:
                infoLogAnswer(fn, c);
                return 0L;
            case SEM_BIND_BUFFER:
                bindBuffer((int) c[0], (int) c[1]);
                GLSMBuffers.glBindBuffer((int) c[0], (int) c[1]);
                return 0L;
            case SEM_BIND_TEXTURE:
                final int bindTarget = (int) c[0];
                final int bindTexture = (int) c[1];
                // The converter learns every accepted bind, program or none: its binding map
                // is the ledger its draws resolve samplers from. The Lane 2 ledger follows
                // only when GLSM accepts the bind and it executes (not GL_COMPILE), so a
                // refused proxy/deferred bind cannot pre-write it.
                final boolean bindAccepted = GLSMTextures.acceptsTextureBind(bindTarget, bindTexture);
                GLSMTextures.glBindTexture(bindTarget, bindTexture);
                if (bindAccepted
                        && DisplayListManager.getRecordMode() != DisplayListManager.RecordMode.COMPILE) {
                    NativeTextureBindings.current().bindTexture(bindTarget, bindTexture);
                }
                return 0L;
            case SEM_ACTIVE_TEXTURE:
                // The unit index, not the raw enum: the getter adds the GL_TEXTURE0 base back, and a stored enum made
                // every save/restore round trip add another base (measured as the 0x84C0 ladder in the game's own
                // active-unit reads), which sent every unit-keyed binding record to a key no reader looked up.
                final int activeUnitEnum = (int) c[0];
                GLSMTextures.glActiveTexture(activeUnitEnum);
                if (GLSMTextures.isValidTextureUnit(activeUnitEnum)
                        && DisplayListManager.getRecordMode() != DisplayListManager.RecordMode.COMPILE) {
                    NativeTextureBindings.current().activeUnit(activeUnitEnum - 0x84C0);
                }
                return 0L;
            case SEM_TEXIMAGE:
                CaptureUploadContext.current().recordExtent((int) c[0], 0, (int) c[2], (int) c[3], (int) c[4]);
                return 0L;
            case SEM_TEXIMAGE_PIXELS:
                texImagePixels(fn, c);
                return 0L;
            case SEM_TEXSUBIMAGE:
                VulkanTextureRegistry.captureStore().texSubImage(CaptureUploadContext.current(), c);
                return 0L;
            case SEM_TEXSUBIMAGE_NAMED:
                // The DSA spelling names its texture in slot 0: the patch files under that name, exactly
                // where the transformer's glTexSubImageNamed route puts the same call.
                VulkanTextureRegistry.captureStore().texSubImageForName(CaptureUploadContext.current(),
                        (int) c[0], (int) c[1], (int) c[2], (int) c[3], (int) c[4], (int) c[5], (int) c[6],
                        (int) c[7], c[8]);
                return 0L;
            case SEM_TEXIMAGE_NAMED_PIXELS:
                VulkanTextureRegistry.captureStore().texImageForName(CaptureUploadContext.current(), c);
                return 0L;
            case SEM_COMPRESSED_TEXIMAGE:
                // The compressed image lands in the converter's BC sampled image: the
                // bytes are the format's own blocks and pass through untouched.
                GLStateManager.glCompressedTexImage2D((int) c[0], (int) c[1], (int) c[2],
                        (int) c[3], (int) c[4], (int) c[5], uploadPixels(c[7], (int) c[6]));
                return 0L;
            case SEM_PIXEL_STORE:
                // The GLSM front owns validation/error recording and keeps the GLSM,
                // capture and tracker pixel-store records in step; the raw route used to
                // write only the capture record and accepted illegal values silently.
                if (fn.name.indexOf('f') == fn.name.length() - 1) {
                    GLSMTextures.glPixelStoref((int) c[0], f(c[1]));
                } else {
                    GLSMTextures.glPixelStorei((int) c[0], (int) c[1]);
                }
                return 0L;
            case SEM_POINT_SIZE:
                // Was a no-op row (e86): a raw glPointSize never reached the GLSM seat,
                // so the point-size query and the sink's size push kept the initial 1.0.
                // The GLSM front validates the size and mirrors an accepted value into
                // both its tracked seat and GlsmImmediateState (the capture query's answer).
                GLSMRasterizer.glPointSize(f(c[0]));
                return 0L;
            case SEM_SAMPLE_COVERAGE:
                // Was a no-op row (e86): a raw glSampleCoverage never reached the GLSM
                // seat, so GL_SAMPLE_COVERAGE_VALUE/INVERT answered the initial values.
                GLSMRasterizer.glSampleCoverage(f(c[0]), c[1] != 0L);
                return 0L;
            case SEM_VIEWPORT:
                // The GLSM front owns validation/error recording, display-list
                // recording, the tracker viewport and the capture rectangle.
                GLSMRasterizer.glViewport((int) c[0], (int) c[1], (int) c[2], (int) c[3]);
                return 0L;
            case SEM_SCISSOR: {
                final int x = (int) c[0];
                final int y = (int) c[1];
                final int width = (int) c[2];
                final int height = (int) c[3];
                // GLSM validates/records the box; the Lane 2 mirror and call
                // counter move only for an accepted box.
                GLSMRasterizer.glScissor(x, y, width, height);
                if (GLSMRasterizer.isValidScissor(width, height)) {
                    NativeRasterState.current().noteScissorCall();
                    NativeRasterState.current().scissor(x, y, width, height);
                }
                return 0L;
            }
            case SEM_CLEAR:
                recordClear((int) c[0]);
                return 0L;
            case SEM_CLEAR_COLOR:
                GLSMBlend.glClearColor(f(c[0]), f(c[1]), f(c[2]), f(c[3]));
                return 0L;
            case SEM_CLEAR_DEPTH:
                double depth = "glClearDepth".equals(fn.name) ? d(c[0]) : (double) f(c[0]);
                GLSMDepthStencilAlpha.glClearDepth(depth);
                return 0L;
            case SEM_CLEAR_STENCIL:
                GLSMDepthStencilAlpha.glClearStencil((int) c[0]);
                return 0L;
            case SEM_LINE_WIDTH:
                // Route through the GLSM front so a non-positive width is refused with
                // GL_INVALID_VALUE and never reaches GlsmImmediateState or the tracker.
                GLSMRasterizer.glLineWidth(f(c[0]));
                return 0L;
            case SEM_USE_PROGRAM:
                final int usedProgram = (int) c[0];
                GLSMPrograms.glUseProgram(usedProgram);
                if (DisplayListManager.getRecordMode() != DisplayListManager.RecordMode.COMPILE) {
                    Lane2StateMirror.current().register().setActiveProgramId(usedProgram);
                }
                return 0L;
            case SEM_NEW_LIST:
                GLSMDraws.glNewList((int) c[0], (int) c[1]);
                if (c[0] > 0) {
                    VulkanModelQuadCapture.listCompileStarted((int) c[0]);
                }
                return 0L;
            case SEM_END_LIST:
                GLSMDraws.glEndList();
                return 0L;
            case SEM_CALL_LIST:
                GLSMDraws.glCallList((int) c[0]);
                return 0L;
            case SEM_CALL_LISTS:
                callLists(c);
                return 0L;
            case SEM_LIST_BASE:
                GLSMDraws.glListBase((int) c[0]);
                return 0L;
            case SEM_BIND_VERTEX_ARRAY:
                // The client-array state's bound VAO swaps with the binding (the Hint door
                // keeps the same seat in step): the entry's attrib queries read it.
                GlsmClientArrayState.current().bindVertexArray((int) c[0]);
                GlsmClientArrayState.current().bindAttribs((int) c[0]);
                syncVertexPointerRecord();
                GLSMVertexInput.glBindVertexArray((int) c[0]);
                return 0L;
            case SEM_BIND_FRAMEBUFFER:
                if (isValidFramebufferTarget((int) c[0])) {
                    bindFramebuffer((int) c[0], (int) c[1]);
                    GLSMFramebuffer.glBindFramebuffer((int) c[0], (int) c[1]);
                } else {
                    DirectGlExecutor.EXECUTOR.recordError(0x0500);
                }
                return 0L;
            case SEM_BLIT_FRAMEBUFFER:
                noteBlitFramebuffer((int) c[0], (int) c[1], (int) c[2], (int) c[3], (int) c[4],
                        (int) c[5], (int) c[6], (int) c[7], (int) c[8], (int) c[9]);
                return 0L;
            case SEM_COPY_TEX_IMAGE:
                if (CaptureUploadContext.isDepthInternalFormat((int) c[2])) {
                    // Same refusal as the transformer's route: a depth copy is not read back.
                    CaptureUploadContext.current().recordExtent((int) c[0], (int) c[1], (int) c[2],
                            (int) c[5], (int) c[6]);
                    CaptureUploadContext.current().noteDepthCopySkipped();
                    return 0L;
                }
                CaptureUploadContext.current().noteTextureCopy(fn.name, (int) c[0], (int) c[1], 0, 0,
                        (int) c[3], (int) c[4], (int) c[5], (int) c[6]);
                return 0L;
            case SEM_COPY_TEX_SUB_IMAGE:
                CaptureUploadContext.current().noteTextureCopy(fn.name, (int) c[0], (int) c[1],
                        (int) c[2], (int) c[3], (int) c[4], (int) c[5], (int) c[6], (int) c[7]);
                return 0L;
            case SEM_COPY_IMAGE_SUB_DATA:
                // All 15 slots ride the dispatch (the table row declares them); the size tail
                // c[12..14] is the copy's width/height/depth - zeroing it made every copy a
                // no-op (E4-c repair; the monolith passed the slots through).
                CaptureUploadContext.current().copyImageSubData((int) c[0], (int) c[1], (int) c[2],
                        (int) c[3], (int) c[4], (int) c[5], (int) c[6], (int) c[7], (int) c[8],
                        (int) c[9], (int) c[10], (int) c[11], (int) c[12], (int) c[13], (int) c[14]);
                return 0L;
            case SEM_TEX_PARAM_I:
                if ("glTexParameterf".equals(fn.name)) {
                    CaptureUploadContext.current().setTextureParameterBoundFloat((int) c[0], (int) c[1],
                            Float.intBitsToFloat((int) c[2]), paramSite());
                } else {
                    CaptureUploadContext.current().setTextureParameterBound((int) c[0], (int) c[1],
                            (int) c[2], paramSite());
                }
                return 0L;
            case SEM_TEX_PARAM_IV:
                if ((int) c[1] == 0x1004 && c[2] != 0L) {
                    // GL_TEXTURE_BORDER_COLOR is the one four-component pname (#2760): the
                    // whole vector is recorded, not the first component the scalar seat reads.
                    setBorderColorVector(false, fn.name, (int) c[0], c[2]);
                } else if (fn.name.endsWith("fv")) {
                    CaptureUploadContext.current().setTextureParameterBoundFloat((int) c[0], (int) c[1],
                            firstParamFloatValue(c[2]), paramSite());
                } else {
                    CaptureUploadContext.current().setTextureParameterBound((int) c[0], (int) c[1],
                            firstParamValue(fn, c[2]), paramSite());
                }
                return 0L;
            case SEM_TEX_PARAM_I_DSA:
                if ("glTextureParameterf".equals(fn.name)) {
                    CaptureUploadContext.current().setTextureParameterFloat((int) c[0], (int) c[1],
                            Float.intBitsToFloat((int) c[2]), paramSite());
                } else {
                    CaptureUploadContext.current().setTextureParameter((int) c[0], (int) c[1],
                            (int) c[2], paramSite());
                }
                return 0L;
            case SEM_TEX_PARAM_IV_DSA:
                if ((int) c[1] == 0x1004 && c[2] != 0L) {
                    // The DSA twin of the border-colour vector seat above (#2760).
                    setBorderColorVector(true, fn.name, (int) c[0], c[2]);
                } else if (fn.name.endsWith("fv")) {
                    CaptureUploadContext.current().setTextureParameterFloat((int) c[0], (int) c[1],
                            firstParamFloatValue(c[2]), paramSite());
                } else {
                    CaptureUploadContext.current().setTextureParameter((int) c[0], (int) c[1],
                            firstParamValue(fn, c[2]), paramSite());
                }
                return 0L;
            case SEM_MULT_MATRIX:
                noteMatrixMultiplyArrival(fn);
                // The multiply itself lands on the GLSM tracked stack: this raw entry is
                // the projection's only feeder (Project.gluPerspective ends in it), and
                // the mirror's copy of the same operations arrives through the
                // GluProjectionMixin / ForgeHooksClientMixin owners instead - one
                // operation, one owner per state store.
                if (c[0] != 0L) {
                    if (fn.name.endsWith("d")) {
                        GLSMMatrices.glMultMatrix(MemoryUtil.memDoubleBuffer(c[0], 16));
                    } else {
                        GLSMMatrices.glMultMatrix(MemoryUtil.memFloatBuffer(c[0], 16));
                    }
                    MATRIX_MULTIPLY_APPLIED.incrementAndGet();
                    propagateMatrixToLane2Mirror(fn, c[0], false);
                }
                return 0L;
            case SEM_LOAD_MATRIX:
                if (c[0] != 0L) {
                    if (fn.name.endsWith("d")) {
                        GLSMMatrices.glLoadMatrix(MemoryUtil.memDoubleBuffer(c[0], 16));
                    } else {
                        GLSMMatrices.glLoadMatrix(MemoryUtil.memFloatBuffer(c[0], 16));
                    }
                    propagateMatrixToLane2Mirror(fn, c[0], true);
                }
                return 0L;
            case SEM_MATRIX_XFORM:
                return matrixTransform(fn, c);
            case SEM_MATRIX_MODE: {
                final int mode = (int) c[0];
                GLSMMatrices.glMatrixMode(mode);
                // Direct to the Lane 2 mirror only for a defined matrix mode: a refused
                // enum already recorded GL_INVALID_ENUM in GLSM and must leave the mirror
                // on its previous mode. GL_COLOR (valid to GL, outside the mirror's three
                // matrix stacks) keeps the record's MODELVIEW fallback.
                if (mode == 0x1700 || mode == 0x1701 || mode == 0x1702) {
                    Lane2StateMirror.current().setMatrixMode(mode);
                } else if (mode == 0x1800) {
                    Lane2StateMirror.current().setMatrixMode(0x1700);
                }
                return 0L;
            }
            case SEM_CULL_FACE: {
                final int face = (int) c[0];
                // GLSM validates/records the face; the single ledger writes only
                // for an accepted face. NativeRasterState is the cull owner, the
                // mirror derives the key's cull mode from it, and the ledger's
                // change listener republishes the register an excursion inherits -
                // including the "off, face remembered" case the mirror's old
                // single field could not hold, which is why this seat used to
                // forward to the mirror by hand.
                GLSMRasterizer.glCullFace(face);
                if (GLSMRasterizer.isValidCullFace(face)) {
                    NativeRasterState.current().cullFace(face);
                }
                return 0L;
            }
            case SEM_FRONT_FACE: {
                final int mode = (int) c[0];
                GLSMRasterizer.glFrontFace(mode);
                if (GLSMRasterizer.isValidFrontFace(mode)) {
                    NativeRasterState.current().frontFace(mode);
                }
                return 0L;
            }
            case SEM_POLYGON_OFFSET:
                GLSMRasterizer.glPolygonOffset(f(c[0]), f(c[1]));
                NativeRasterState.current().polygonOffset(f(c[0]), f(c[1]));
                return 0L;
            case SEM_COLOR_MASK:
                GLStateManager.glColorMask(c[0] != 0L, c[1] != 0L, c[2] != 0L, c[3] != 0L);
                // E4-c seat repair: the entry's own queries and the attrib snapshot read the
                // native raster seat (as the monolith's dispatch wrote it); the GLSM write above
                // feeds the executor. Both seats are written, as the scissor case already does.
                NativeRasterState.current().colorMask(((int) c[0] != 0 ? 0x1 : 0) | ((int) c[1] != 0 ? 0x2 : 0)
                        | ((int) c[2] != 0 ? 0x4 : 0) | ((int) c[3] != 0 ? 0x8 : 0));
                return 0L;
            case SEM_COLOR_MASK_I:
                // q-1169: glColorMaski used to sit in the no-op table, so a mask set through the
                // indexed setter reached neither seat and masked clears (PR #978) never saw it.
                colorMaskIndexed((int) c[0], c[1] != 0L, c[2] != 0L, c[3] != 0L, c[4] != 0L);
                return 0L;
            case SEM_BLEND_FUNC: {
                final int src = (int) c[0];
                final int dst = (int) c[1];
                GLSMBlend.glBlendFunc(src, dst);
                if (DirectGlStateTracker.isBlendFactor(src) && DirectGlStateTracker.isBlendFactor(dst)) {
                    NativeRasterState.current().blendFunc(src, dst, src, dst);
                }
                return 0L;
            }
            case SEM_BLEND_FUNC_SEPARATE: {
                final int srcRgb = (int) c[0];
                final int dstRgb = (int) c[1];
                final int srcAlpha = (int) c[2];
                final int dstAlpha = (int) c[3];
                GLSMBlend.glBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
                if (DirectGlStateTracker.isBlendFactor(srcRgb) && DirectGlStateTracker.isBlendFactor(dstRgb)
                        && DirectGlStateTracker.isBlendFactor(srcAlpha) && DirectGlStateTracker.isBlendFactor(dstAlpha)) {
                    NativeRasterState.current().blendFunc(srcRgb, dstRgb, srcAlpha, dstAlpha);
                }
                return 0L;
            }
            case SEM_BLEND_EQUATION: {
                final int mode = (int) c[0];
                GLSMBlend.glBlendEquation(mode);
                if (DirectGlStateTracker.isBlendEquation(mode)) {
                    NativeRasterState.current().blendEquation(mode, mode);
                }
                return 0L;
            }
            case SEM_BLEND_EQUATION_SEPARATE: {
                final int modeRgb = (int) c[0];
                final int modeAlpha = (int) c[1];
                GLSMBlend.glBlendEquationSeparate(modeRgb, modeAlpha);
                if (DirectGlStateTracker.isBlendEquation(modeRgb) && DirectGlStateTracker.isBlendEquation(modeAlpha)) {
                    NativeRasterState.current().blendEquation(modeRgb, modeAlpha);
                }
                return 0L;
            }
            // Indexed blend state (q-1163): these sat in the no-op table, so even buf=0 -
            // the one attachment this renderer has - silently kept the previous factors,
            // while the transformer route applied index 0 to the native raster seat.
            // Buffer 0 writes both seats (GLSM cache + native raster) through the indexed
            // route, so buffers beyond 0 keep their records; buffers beyond 0 are
            // recorded in the tracker (blendFuncForBuffer/blendEquationForBuffer) instead
            // of vanishing, matching blendFuncSeparatei's existing record contract.
            case SEM_BLEND_FUNC_I:
                // Indexed even for buffer 0: the unindexed form would broadcast over
                // (and clear) the per-buffer records above 0, as glColorMaski(0, ...)
                // already avoids. Buffer 0 also moves the native raster seat.
                blendFuncSeparateIndexed((int) c[0], (int) c[1], (int) c[2], (int) c[1], (int) c[2]);
                return 0L;
            case SEM_BLEND_FUNC_SEPARATE_I:
                blendFuncSeparateIndexed((int) c[0], (int) c[1], (int) c[2], (int) c[3], (int) c[4]);
                return 0L;
            case SEM_BLEND_EQUATION_I:
                blendEquationIndexed((int) c[0], (int) c[1], (int) c[1]);
                return 0L;
            case SEM_BLEND_EQUATION_SEPARATE_I:
                blendEquationIndexed((int) c[0], (int) c[1], (int) c[2]);
                return 0L;
            case SEM_BLEND_COLOR:
                // Was a no-op row (q-1174): a raw glBlendColor never reached the GLSM
                // record or the tracker, so CONSTANT_COLOR blending used the initial
                // (0,0,0,0) constants and the GL_BLEND_COLOR query answered zeros.
                // GLSMBlend writes both seats; the raster seat has no colour field.
                GLSMBlend.glBlendColor(f(c[0]), f(c[1]), f(c[2]), f(c[3]));
                return 0L;
            case SEM_BEGIN:
                GLSMDraws.glBegin((int) c[0]);
                return 0L;
            case SEM_END:
                GLSMDraws.glEnd();
                return 0L;
            case SEM_READ_PIXELS:
                serveReadPixels((int) c[0], (int) c[1], (int) c[2], (int) c[3], (int) c[4],
                        (int) c[5], c[6]);
                return 0L;
            case SEM_FOG_I:
                // Refused raw fog records the GLSM seat's error instead of
                // vanishing in the owner's silent refusal; valid writes
                // proceed exactly as before.
                if (!GLSMFog.refuseRawScalar((int) c[0], (int) c[1])) {
                    org.soutalab.facet.vulkan.ImmediateFogState.current()
                            .parameter((int) c[0], (int) c[1]);
                }
                return 0L;
            case SEM_FOG_F:
                if (!GLSMFog.refuseRawScalar((int) c[0], f(c[1]))) {
                    org.soutalab.facet.vulkan.ImmediateFogState.current()
                            .parameter((int) c[0], f(c[1]));
                }
                return 0L;
            case SEM_FOG_FV:
            case SEM_FOG_IV:
                if (c[1] != 0L) {
                    org.soutalab.facet.vulkan.ImmediateFogState fog =
                            org.soutalab.facet.vulkan.ImmediateFogState.current();
                    boolean ints = fn.semantics == SEM_FOG_IV;
                    if ((int) c[0] == 0x0B66) {
                        // Integer fog colours are normalized signed integers, unlike the enum/scalar parameters.
                        float red = ints ? (float) Math.max(-1.0, MemoryUtil.memGetInt(c[1]) / 2147483647.0) : MemoryUtil.memGetFloat(c[1]);
                        float green = ints ? (float) Math.max(-1.0, MemoryUtil.memGetInt(c[1] + 4) / 2147483647.0) : MemoryUtil.memGetFloat(c[1] + 4);
                        float blue = ints ? (float) Math.max(-1.0, MemoryUtil.memGetInt(c[1] + 8) / 2147483647.0) : MemoryUtil.memGetFloat(c[1] + 8);
                        float alpha = ints ? (float) Math.max(-1.0, MemoryUtil.memGetInt(c[1] + 12) / 2147483647.0) : MemoryUtil.memGetFloat(c[1] + 12);
                        if (!GLSMFog.refuseRawColor(red, green, blue, alpha)) {
                            fog.color(red, green, blue, alpha);
                        }
                    } else {
                        float value = ints ? MemoryUtil.memGetInt(c[1]) : MemoryUtil.memGetFloat(c[1]);
                        if (!GLSMFog.refuseRawScalar((int) c[0], value)) {
                            fog.parameter((int) c[0], value);
                        }
                    }
                }
                return 0L;
            case SEM_TEX_ENV_I:
                // glTexEnviv carries a pointer, glTexEnvi a value; both
                // converge on the GLSM seat first so a refusal records
                // its GL error, and the native mirror runs only when
                // the seat accepted the call.
                if (fn.name.endsWith("iv")) {
                    texEnvInts((int) c[0], (int) c[1], c[2]);
                } else if (GLSMTexEnvGen.glTexEnvi((int) c[0], (int) c[1], (int) c[2])) {
                    org.soutalab.facet.vulkan.NativeTextureEnvironment.current()
                            .parameter((int) c[0], (int) c[1], (int) c[2]);
                }
                return 0L;
            case SEM_TEX_ENV_F:
                // An A_FLOAT slot carries the raw IEEE-754 bits; decode it the way the int form
                // records, so both spellings land on the same value (the monolith's BH-34 note).
                if (GLSMTexEnvGen.glTexEnvf((int) c[0], (int) c[1], f(c[2]))) {
                    org.soutalab.facet.vulkan.NativeTextureEnvironment.current()
                            .parameter((int) c[0], (int) c[1], Math.round(f(c[2])));
                }
                return 0L;
            case SEM_TEX_ENV_FV:
                texEnvFloats((int) c[0], (int) c[1], c[2]);
                return 0L;
            case SEM_GET_TEX_ENV_I:
                if (c[2] != 0L) {
                    java.nio.IntBuffer scratch = java.nio.IntBuffer.allocate(4);
                    if (GLSMTexEnvGen.glGetTexEnv((int) c[0], (int) c[1], scratch)) {
                        MemoryUtil.memPutInt(c[2], (int) c[0] == 0x2300
                                ? org.soutalab.facet.vulkan.NativeTextureEnvironment
                                        .current().activeParameter((int) c[0], (int) c[1])
                                : scratch.get(0));
                    }
                }
                return 0L;
            case SEM_GET_TEX_ENV_FV:
                getTexEnvFloats((int) c[0], (int) c[1], c[2]);
                return 0L;
            case SEM_TEX_GEN_I:
                if (GLSMTexEnvGen.glTexGeni((int) c[0], (int) c[1], (int) c[2])) {
                    texGenModeMirror((int) c[0], (int) c[1], (int) c[2]);
                }
                return 0L;
            case SEM_TEX_GEN_F:
                if (GLSMTexEnvGen.glTexGenf((int) c[0], (int) c[1], f(c[2]))) {
                    texGenModeMirror((int) c[0], (int) c[1], Math.round(f(c[2])));
                }
                return 0L;
            case SEM_TEX_GEN_D:
                if (GLSMTexEnvGen.glTexGend((int) c[0], (int) c[1], d(c[2]))) {
                    texGenModeMirror((int) c[0], (int) c[1], (int) Math.round(d(c[2])));
                }
                return 0L;
            case SEM_TEX_GEN_FV:
                texGenFloats((int) c[0], (int) c[1], c[2]);
                return 0L;
            case SEM_TEX_GEN_IV:
                texGenInts((int) c[0], (int) c[1], c[2]);
                return 0L;
            case SEM_TEX_GEN_DV:
                texGenDoubles((int) c[0], (int) c[1], c[2]);
                return 0L;
            case SEM_VERTEX_POINTER:
                vertexPointer(fn, c);
                return 0L;
            case SEM_DRAW_ARRAYS:
                GLSMDraws.glDrawArrays((int) c[0], (int) c[1], (int) c[2]);
                return 0L;
            case SEM_BIND_IMAGE_TEXTURE:
                NativeImageBindings.current().bind((int) c[0], (int) c[1], (int) c[2],
                        c[3] != 0L, (int) c[4], (int) c[5], (int) c[6]);
                GLSMTextures.glBindImageTexture((int) c[0], (int) c[1], (int) c[2], c[3] != 0L,
                        (int) c[4], (int) c[5], (int) c[6]);
                return 0L;
            default:
                return 0L;
        }
    }

    // ---- seat writes the dispatch shares with the hint doors --------------------------------
    //
    // These are the monolith's door bodies with the monolith removed: each writes the seat that
    // owns the record (family table, adjudication §2), and the hint doors call the static forms
    // so a transformed call and a provider call land in the same place.

    /** The buffer binding record: the array seat, the two pixel seats, or the flat binding map. */
    private void bindBuffer(int target, int name) {
        if (target == 0x8892) { // GL_ARRAY_BUFFER
            NativeGeometryBuffer.bindId(name);
        } else if (target == 0x88EB) { // GL_PIXEL_PACK_BUFFER
            this.pixelPackBuffer = name;
            return;
        } else if (target == 0x88EC) { // GL_PIXEL_UNPACK_BUFFER
            PixelUnpackState.current().pixelUnpackBuffer(name);
            return;
        }
        GlsmBufferState.current().bind(target, name);
    }

    /** {@return whether {@code target} names a GL framebuffer binding point}. */
    public static boolean isValidFramebufferTarget(int target) {
        return target == 0x8D40 || target == 0x8CA9 || target == 0x8CA8;
    }

    /** The framebuffer binding record plus the raw-bind registration with the renderer. */
    private void bindFramebuffer(int target, int name) {
        if (!isValidFramebufferTarget(target)) {
            DirectGlExecutor.EXECUTOR.recordError(0x0500);
            return;
        }
        FramebufferBindings.current().bind(target, name);
        // The registration the renderer makes from a raw bind (identity, records, pair, shared-depth borrow)
        // is triggered here rather than in the hint's report: every raw bind lands in this record, including
        // the ones GLSM's state cache and the vanilla-bracket suppression kept the hint's report from ever
        // seeing for the shadow framebuffers (legs 14/15: served native-depth copies = 0). The hint suppresses
        // the trigger while a vanilla Framebuffer method runs, because those binds are the object's own and the
        // mixin reports them by object identity.
        if (target != 0x8CA8 && bindReportSuppression == 0) {
            Object backend = FacetBackends.current();
            Lane2ImmediateRecorder vulkan = vulkanBackend();
            if (vulkan != null) {
                vulkan.facet$registerRawFramebuffer(name, true);
            }
        }
    }

    /** Suppresses the bind registration for the duration of one vanilla-bracketed bind. */
    public static void pushBindReportSuppression() {
        bindReportSuppression++;
    }

    /** Ends one {@link #pushBindReportSuppression}. */
    public static void popBindReportSuppression() {
        if (bindReportSuppression > 0) bindReportSuppression--;
    }

    /** Registers a raw framebuffer with the renderer without a bind (the hint's unbind-on-delete path). */
    public static void registerRawFramebuffer(int framebuffer) {
        Object backend = FacetBackends.current();
        Lane2ImmediateRecorder vulkan = vulkanBackend();
            if (vulkan != null) {
            vulkan.facet$registerRawFramebuffer(framebuffer, true);
        }
    }

    /** {@return how many framebuffer binds the seat has recorded}. */
    public static long framebufferBindSerial() {
        return FramebufferBindings.current().bindSerial();
    }

    /** Mirrors the bound pixel-pack buffer into the installed capture entry the readback paths read. */
    public static void notePixelPackBuffer(int buffer) {
        DirectGlCaptureEntry entry = installed;
        if (entry != null) entry.pixelPackBuffer = buffer;
    }

    /** Clears the installed capture entry's pixel-pack binding when it named the deleted buffer. */
    public static void forgetPixelPackBuffer(int buffer) {
        DirectGlCaptureEntry entry = installed;
        if (entry != null && entry.pixelPackBuffer == buffer) entry.pixelPackBuffer = 0;
    }

    /** The bound pixel pack buffer record (the unpack half lives in {@link PixelUnpackState}). */
    public static int pixelPackBuffer() {
        DirectGlCaptureEntry entry = installed;
        return entry == null ? 0 : entry.pixelPackBuffer;
    }

    /** The clear latch: the HAL clear seat issues the mask against the bound draw framebuffer. */
    private void recordClear(int mask) {
        if ((mask & 0x0400) != 0) {
            // Lane 2's clear machinery owns only colour (0x4000) and depth (0x0100); stencil clears
            // (e.g. FP2's preRender glClearStencil(127) + glClear(GL_STENCIL_BUFFER_BIT)) must reach
            // Lane 3's DirectGlFramebufferController so vkCmdClearAttachments resets the stencil
            // attachment before stencil-tested draws run.
            DirectGlExecutor.EXECUTOR.clear(0x0400);
        }
        mask = FramebufferClearState.effectiveClearMask(mask);
        FramebufferClearState.current().issue(mask, FramebufferBindings.current().drawFramebuffer(),
                FramebufferBindings.current().drawIsMain());
        if (FramebufferBindings.current().drawIsMain()) {
            // The main framebuffer's clear can be carried by the draw queue instead of by the latch: the backend
            // attached it to the last queued group of the frame image when the ordering flush was asked for
            // (Lane2ImmediateRecorder.flushBeforeClear), and this consumes the pending mask so the latch and the
            // window acquire do not apply the same clear a second time. A mask the backend did not carry is left
            // pending, so the frame machinery still applies it at the next pass begin.
            try {
                Object backend = FacetBackends.current();
                Lane2ImmediateRecorder vulkan = vulkanBackend();
            if (vulkan != null) {
                    vulkan.facet$takeCarriedMainClear(mask);
                }
            } catch (RuntimeException | LinkageError ignored) {
                // The pending mask stays set, so the next bind's latch still carries the clear as before.
            }
        } else {
            // A non-main framebuffer's clear has no other carrier: the latch only runs on the next vanilla
            // bindFramebuffer, and a readback that binds by raw GL name never trips it - measured as a
            // framebufferClear() whose drawn quad survived through glReadPixels. Recording it at the clear call
            // keeps it between the draws before it and the draws after it, which is GL's own ordering; the
            // main-framebuffer case keeps the latch path, which the frame machinery already owns.
            try {
                Object backend = FacetBackends.current();
                Lane2ImmediateRecorder vulkan = vulkanBackend();
            if (vulkan != null) {
                    vulkan.facet$gameClear(mask, FramebufferBindings.current().drawFramebuffer());
                }
            } catch (RuntimeException | LinkageError ignored) {
                // The pending mask stays set, so the next bind's latch still carries the clear as before.
            }
        }
    }

    /**
     * Records one capability enable/disable, from the dispatch or the transformer's route.
     * <p>
     * The capabilities whose state the immediate pipeline reads go to their mirrors (fog, the
     * backend's depth/alpha/lighting switches, the raster seat, the texture-unit record); every
     * capability also lands in the flat enable record the queries answer from.
     */
    /**
     * Records an indexed colour mask, from the dispatch or the transformer's route.
     * <p>
     * This renderer has one target, so index 0 is the same state the unindexed
     * {@code glColorMask} writes: both seats (the GLSM/executor tracker the Lane3 clear
     * and draw paths read, and the native raster seat the entry's queries read) are
     * written, exactly as {@code SEM_COLOR_MASK} does. An index above 0 names a draw
     * buffer this renderer does not have; it must not clobber buffer 0's mask.
     */
    public static void colorMaskIndexed(int index, boolean red, boolean green, boolean blue, boolean alpha) {
        if (index != 0) {
            // q-1224: a per-buffer mask is recorded for the sink pipeline's
            // colorWriteMask; dropping it wrote every channel of that buffer.
            org.soutalab.facet.glcompat.GLSMBlend.glColorMaski(index, red, green, blue, alpha);
            return;
        }
        org.soutalab.facet.glcompat.GLSMBlend.glColorMaski(0, red, green, blue, alpha);
        // GL_COMPILE records the indexed command without executing it; the ledger mirrors
        // follow only an execution, exactly as the GLSM path leaves its cache alone there.
        if (DisplayListManager.getRecordMode() == DisplayListManager.RecordMode.COMPILE) {
            return;
        }
        NativeRasterState.current().colorMask((red ? 0x1 : 0) | (green ? 0x2 : 0)
                | (blue ? 0x4 : 0) | (alpha ? 0x8 : 0));
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            org.soutalab.facet.vulkan.lane2.RenderStateTable.current().setColorMask(red, green, blue, alpha);
        }
    }

    /**
     * Records one indexed blend function through the GLSM recording/execution path
     * ({@code glBlendFuncSeparatei} and its {@code glBlendFunci}/{@code ...IndexedEXT} forms).
     * Index 0 also mirrors the Lane 2 ledgers, but only when the call actually executes:
     * under GL_COMPILE the command is recorded and the live seats stay untouched.
     */
    public static void blendFuncSeparateIndexed(int buf, int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        if (buf < 0) {
            return;
        }
        GLSMBlend.glBlendFuncSeparatei(buf, srcRgb, dstRgb, srcAlpha, dstAlpha);
        if (buf != 0 || DisplayListManager.getRecordMode() == DisplayListManager.RecordMode.COMPILE
                || !DirectGlStateTracker.isBlendFactor(srcRgb) || !DirectGlStateTracker.isBlendFactor(dstRgb)
                || !DirectGlStateTracker.isBlendFactor(srcAlpha) || !DirectGlStateTracker.isBlendFactor(dstAlpha)) {
            return;
        }
        NativeRasterState.current().blendFunc(srcRgb, dstRgb, srcAlpha, dstAlpha);
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            org.soutalab.facet.vulkan.lane2.RenderStateTable.current()
                    .setBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
        }
    }

    /**
     * Records one indexed blend equation through the GLSM recording/execution path; like
     * {@link #blendFuncSeparateIndexed}, the buffer-0 ledger mirror follows execution only.
     */
    public static void blendEquationIndexed(int buf, int modeRgb, int modeAlpha) {
        if (buf < 0) {
            return;
        }
        GLSMBlend.glBlendEquationSeparatei(buf, modeRgb, modeAlpha);
        if (buf != 0 || DisplayListManager.getRecordMode() == DisplayListManager.RecordMode.COMPILE
                || !DirectGlStateTracker.isBlendEquation(modeRgb)
                || !DirectGlStateTracker.isBlendEquation(modeAlpha)) {
            return;
        }
        NativeRasterState.current().blendEquation(modeRgb, modeAlpha);
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            org.soutalab.facet.vulkan.lane2.RenderStateTable.current()
                    .setBlendEquation(modeRgb, modeAlpha);
        }
    }

    public static void setCapability(int capability, boolean enabled) {
        if (capability < 0 || capability >= 0x10000) {
            return;
        }
        GlsmEnableState.current().set(capability, enabled);
        // Keep the GLSM cached context stacks in step with the raw toggle before the
        // raw mirror seats and special-case routes write their own records.
        GLSMEnable.applyRawCapabilityState(capability, enabled);
        switch (capability) {
            case 0x0BC0: // GL_ALPHA_TEST: the GLSM door updates the cache and mirrors the seats.
                if (enabled) {
                    GLSMDepthStencilAlpha.enableAlphaTest();
                } else {
                    GLSMDepthStencilAlpha.disableAlphaTest();
                }
                return;
            case 0x0DE1: // GL_TEXTURE_2D: the GLSM door updates the unit stack and mirrors the seats.
                if (enabled) {
                    GLSMTextures.enableTexture();
                } else {
                    GLSMTextures.disableTexture();
                }
                return;
            case 0x0B50: // GL_LIGHTING
                org.soutalab.facet.glcompat.GLStateManager.getLightingState().setEnabled(enabled);
                mirrorCapability(capability, enabled);
                return;
            case 0x4000: // GL_LIGHT0
            case 0x4001: { // GL_LIGHT1
                int lightIndex = capability - 0x4000;
                org.soutalab.facet.glcompat.stacks.BooleanStateStack[] lightStates =
                        org.soutalab.facet.glcompat.GLStateManager.getLightStates();
                if (lightIndex < lightStates.length) {
                    lightStates[lightIndex].setEnabled(enabled);
                }
                mirrorCapability(capability, enabled);
                return;
            }
            case 0x0B57: // GL_COLOR_MATERIAL
                org.soutalab.facet.glcompat.GLStateManager.getColorMaterial().setEnabled(enabled);
                mirrorCapability(capability, enabled);
                return;
            case 0x0C11: // GL_SCISSOR_TEST: the toggle census counts the raw capability door only.
                NativeRasterState.current().noteScissorToggle();
                mirrorCapability(capability, enabled);
                return;
            default:
                mirrorCapability(capability, enabled);
        }
    }

    /**
     * Mirrors one accepted capability enable/disable into the direct-query and Lane 2 owners,
     * without re-entering the GLSM cache or display-list recording path. This is the shared
     * seat mapping both the raw capability door and the GLSM enable/disable wrappers use.
     */
    public static void mirrorCapability(int capability, boolean enabled) {
        mirrorCapability(capability, enabled, -1);
    }

    /** Mirror variant for a texture-2D toggle that already knows the unit it landed on. */
    public static void mirrorCapability(int capability, boolean enabled, int textureUnit) {
        if (capability < 0 || capability >= 0x10000) {
            return;
        }
        mirrorCapabilitySeats(capability, enabled, textureUnit);
        GlsmEnableState.current().set(capability, enabled);
    }

    /** The owner writes of {@link #mirrorCapability}, without the flat-record broadcast. */
    private static void mirrorCapabilitySeats(int capability, boolean enabled) {
        mirrorCapabilitySeats(capability, enabled, -1);
    }

    private static void mirrorCapabilitySeats(int capability, boolean enabled, int textureUnit) {
        switch (capability) {
            case 0x0B60: // GL_FOG
                ImmediateFogState.current().enabled(enabled);
                break;
            case 0x0B71: { // GL_DEPTH_TEST
                if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
                    org.soutalab.facet.vulkan.lane2.RenderStateTable.current().setDepthTestEnabled(enabled);
                } else {
                    org.soutalab.facet.vulkan.FacetBackend backend = FacetBackends.current();
                    if (backend != null) backend.setDepthTest(enabled);
                }
                Lane2StateMirror.current().setDepthTestEnabled(enabled);
                break;
            }
            case 0x0BC0: // GL_ALPHA_TEST
                if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
                    // Raw and GLSM toggles must survive enterLane3's adoption and the alpha seed reads this table.
                    org.soutalab.facet.vulkan.lane2.RenderStateTable.current().setAlphaTestEnabled(enabled);
                } else {
                    org.soutalab.facet.vulkan.FacetBackend backend = FacetBackends.current();
                    if (backend != null) backend.setAlphaTestEnabled(enabled);
                }
                break;
            case 0x0B50: // GL_LIGHTING
                if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
                    org.soutalab.facet.vulkan.lane2.RenderStateTable.current().setLightingEnabled(enabled);
                } else {
                    org.soutalab.facet.vulkan.FacetBackend backend = FacetBackends.current();
                    if (backend != null) backend.setLightingEnabled(enabled);
                }
                break;
            case 0x4000: // GL_LIGHT0
            case 0x4001: { // GL_LIGHT1
                int lightIndex = capability - 0x4000;
                if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
                    org.soutalab.facet.vulkan.lane2.RenderStateTable.current().setLightEnabled(lightIndex, enabled);
                } else {
                    org.soutalab.facet.vulkan.FacetBackend backend = FacetBackends.current();
                    if (backend != null) backend.setLightEnabled(lightIndex, enabled);
                }
                break;
            }
            // GL_BLEND is written to the Lane 2 mirror as well as the native record: the
            // mirror's register is the starting truth every converter excursion syncs
            // from (DirectGlStateTracker.syncFromRegister), and the mirror is its only
            // writer - a raw glEnable/glDisable that landed only in the native record
            // left the register stale, so an excursion inherited the pre-call state.
            // GL_CULL_FACE needs no such second write since the C-4 single-ledger
            // ruling: the native record IS the cull ledger, and its change listener
            // republishes the mirror's key (glprobe seat 2: a raw glDisable(GL_CULL_FACE)
            // never arrived and every converted draw stayed CULL_BACK - the failure this
            // projection keeps closed).
            case 0x0BE2: // GL_BLEND
                NativeRasterState.current().blendEnabled(enabled);
                Lane2StateMirror.current().setBlendEnabled(enabled);
                if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
                    // #1130/#1541: In SINGLE_TABLE mode, enterLane3() immediately calls syncToHousehold(),
                    // which overwrites NativeRasterState/Lane2StateMirror from RenderStateTable.
                    // Write GL_BLEND toggles into RenderStateTable so they survive enterLane3().
                    org.soutalab.facet.vulkan.lane2.RenderStateTable.current().setBlendEnabled(enabled);
                }
                break;
            // GL_STENCIL_TEST and GL_COLOR_LOGIC_OP are written through to the mirror's
            // register key, the GL_BLEND pattern applied to the converter-owned bits:
            // the key is the only seed a converter excursion reads for these two, and a
            // toggle that landed only in the flat record left the key stale, so the
            // excursion inherited stencil/logic-op off whatever the guest set (state census B-7).
            // #1822: both also land in the native record Lane 2's group capture reads.
            case 0x0B90: // GL_STENCIL_TEST
                NativeRasterState.current().stencilTestEnabled(enabled);
                Lane2StateMirror.current().setStencilTestEnabled(enabled);
                break;
            case 0x0BF2: // GL_COLOR_LOGIC_OP
                NativeRasterState.current().logicOpEnabled(enabled);
                Lane2StateMirror.current().setLogicOpEnabled(enabled);
                break;
            case 0x0B44: NativeRasterState.current().cullEnabled(enabled); break; // GL_CULL_FACE
            case 0x0C11: NativeRasterState.current().scissorTest(enabled); break; // GL_SCISSOR_TEST
            case 0x8037: NativeRasterState.current().polygonOffsetFillEnabled(enabled); break; // GL_POLYGON_OFFSET_FILL
            // #1822: the line/point offset enables land beside fill - the capture picks the one
            // matching the front polygon mode, so a wireframe batch reads its own enable.
            case 0x2A02: NativeRasterState.current().polygonOffsetLineEnabled(enabled); break; // GL_POLYGON_OFFSET_LINE
            case 0x2A01: NativeRasterState.current().polygonOffsetPointEnabled(enabled); break; // GL_POLYGON_OFFSET_POINT
            case 0x0DE1: { // GL_TEXTURE_2D
                NativeTextureBindings bindings = NativeTextureBindings.current();
                if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
                    org.soutalab.facet.vulkan.lane2.RenderStateTable table =
                            org.soutalab.facet.vulkan.lane2.RenderStateTable.current();
                    int unit = textureUnit >= 0 ? textureUnit : table.activeTextureUnit();
                    if (textureUnit < 0) {
                        int nativeUnit = bindings.activeUnit();
                        if (nativeUnit >= org.soutalab.facet.vulkan.lane2.RenderStateTable.TEXTURE_UNITS) {
                            unit = nativeUnit;
                        }
                    }
                    bindings.enabled2d(unit, enabled);
                    if (unit >= 0 && unit < org.soutalab.facet.vulkan.lane2.RenderStateTable.TEXTURE_UNITS) {
                        // In single-table mode the table is the state store every route writes;
                        // a selected unit above the 16-seat table has no table slot to update.
                        table.setTexture2dEnabled(enabled);
                        // The mirror's single texture-2D flag is the base sampler's, adopted by
                        // syncFromHousehold at excursion exit; a base-unit toggle must move it or
                        // the exit adoption resurrects the pre-excursion value.
                        if (unit == 0) Lane2StateMirror.current().setTexture2dEnabled(enabled);
                    }
                } else {
                    bindings.enabled2d(enabled);
                    Lane2StateMirror.current().setTexture2dEnabled(enabled);
                }
                break;
            }
            default: break;
        }
    }

    /**
     * Records one indexed capability enable/disable (glEnablei/glDisablei, q-1164).
     * Index 0 is the single target this renderer draws, so it takes the full scalar
     * seat writes; a higher index must not move the scalar seats (the old SEM_ENABLE
     * routing turned every buffer's blend on for glEnablei(GL_BLEND, 1)) and lands
     * only in the indexed record the queries answer from.
     */
    public static void setCapabilityIndexed(int capability, int index, boolean enabled) {
        if (capability < 0 || capability >= 0x10000 || index < 0) {
            return;
        }
        final boolean compileOnly =
                DisplayListManager.getRecordMode() == DisplayListManager.RecordMode.COMPILE;
        // Route through GLSMEnable so the indexed command is recorded into display lists,
        // executes through the executor outside GL_COMPILE, and invalidates the cached
        // blend/scissor enable where the indexed write makes it stale.
        if (enabled) {
            GLSMEnable.glEnablei(capability, index);
        } else {
            GLSMEnable.glDisablei(capability, index);
        }
        if (compileOnly) {
            return;
        }
        if (index == 0) {
            // Scalar seat writes without the scalar broadcast: setCapability would also
            // reset the indexed default/exceptions for the other indices.
            GlsmEnableState.current().setIndexed(capability, 0, enabled);
            switch (capability) {
                case 0x0BC0: // GL_ALPHA_TEST
                    GLSMDepthStencilAlpha.applyAlphaTestEnabledState(enabled);
                    break;
                case 0x0DE1: // GL_TEXTURE_2D
                    GLSMTextures.applyTexture2DEnabledState(enabled);
                    break;
                case 0x0B50: // GL_LIGHTING
                    org.soutalab.facet.glcompat.GLStateManager.getLightingState().setEnabled(enabled);
                    break;
                case 0x4000: // GL_LIGHT0
                case 0x4001: { // GL_LIGHT1
                    int lightIndex = capability - 0x4000;
                    org.soutalab.facet.glcompat.stacks.BooleanStateStack[] lightStates =
                            org.soutalab.facet.glcompat.GLStateManager.getLightStates();
                    if (lightIndex < lightStates.length) {
                        lightStates[lightIndex].setEnabled(enabled);
                    }
                    break;
                }
                case 0x0B57: // GL_COLOR_MATERIAL
                    org.soutalab.facet.glcompat.GLStateManager.getColorMaterial().setEnabled(enabled);
                    break;
                default:
                    break;
            }
            if (capability == 0x0C11) {
                NativeRasterState.current().noteScissorToggle();
            }
            mirrorCapabilitySeats(capability, enabled);
            return;
        }
        GlsmEnableState.current().setIndexed(capability, index, enabled);
    }

    /** {@return whether an indexed capability is enabled}, from the indexed record. */
    public static boolean sharedEnabledIndexed(int cap, int index) {
        if (index == 0) {
            return sharedEnabled(cap);
        }
        return GlsmEnableState.current().enabledIndexed(cap, index);
    }

    /**
     * Records one indexed viewport (glViewportIndexedf, q-1182). Index 0 is the single
     * target drawn, so it also takes the scalar viewport seat; a higher index lands
     * only in the indexed record and must not move the scalar seat.
     */
    public static void viewportIndexed(int index, float x, float y, float width, float height) {
        // The scalar mirror is conditional on the owner accepting the write:
        // a refused call (non-finite component, negative size) moves no state.
        boolean accepted = GlsmIndexedRasterState.current().viewportIndexed(index, x, y, width, height);
        if (!accepted) {
            recordIndexedRasterRefusal();
            return;
        }
        if (index == 0) {
            FramebufferViewportState.current().set(Math.round(x), Math.round(y),
                    Math.round(width), Math.round(height));
        }
    }

    /** Records one indexed scissor box (glScissorIndexed, q-1182); index 0 also takes the scalar seat. */
    public static void scissorIndexed(int index, int x, int y, int width, int height) {
        boolean accepted = GlsmIndexedRasterState.current().scissorIndexed(index, x, y, width, height);
        if (!accepted) {
            recordIndexedRasterRefusal();
            return;
        }
        if (index == 0) {
            NativeRasterState.current().noteScissorCall();
            NativeRasterState.current().scissor(x, y, width, height);
        }
    }

    /** Records the GL error for an indexed viewport/scissor write the owner refused. */
    private static void recordIndexedRasterRefusal() {
        // Indexed viewport/scissor writes are not display-list recorded, so there is
        // no replay pass to re-enter this guard: record the refusal immediately even
        // while a list is being compiled.
        DirectGlExecutor.EXECUTOR.recordError(0x0501); // GL_INVALID_VALUE
    }

    /** Records one indexed depth range (glDepthRangeIndexed, q-1182); index 0 also takes the scalar seat. */
    public static void depthRangeIndexed(int index, double near, double far) {
        boolean accepted = GlsmIndexedRasterState.current().depthRangeIndexed(index, near, far);
        if (accepted && index == 0) {
            GLSMDepthStencilAlpha.glDepthRange(near, far);
        }
    }

    /**
     * {@return the table the game's own state calls write}, or {@code null} while the native ledgers answer instead.
     * {@code GlStateManager} writes only this table; the ledgers are brought up to date when a converter excursion
     * opens, so outside one they can hold what an earlier excursion saw. Inside one they are the live record.
     */
    static org.soutalab.facet.vulkan.lane2.RenderStateTable gameStateTable() {
        return org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE && !DirectGlDispatcher.inLane3()
                ? org.soutalab.facet.vulkan.lane2.RenderStateTable.current() : null;
    }

    /** {@return whether a capability is enabled}, answered from the same records {@link #setCapability} writes. */
    public static boolean sharedEnabled(int cap) {
        org.soutalab.facet.vulkan.lane2.RenderStateTable game = gameStateTable();
        switch (cap) {
            case 0x0B60: return ImmediateFogState.current().enabled(); // GL_FOG
            case 0x0BE2: // GL_BLEND
                return game != null ? game.blendEnabled() : NativeRasterState.current().blendEnabled();
            case 0x0B44: return NativeRasterState.current().cullEnabled(); // GL_CULL_FACE
            case 0x0C11: return NativeRasterState.current().scissorTest(); // GL_SCISSOR_TEST
            case 0x8037: return NativeRasterState.current().polygonOffsetFillEnabled(); // GL_POLYGON_OFFSET_FILL
            case 0x2A02: return NativeRasterState.current().polygonOffsetLineEnabled(); // GL_POLYGON_OFFSET_LINE
            case 0x2A01: return NativeRasterState.current().polygonOffsetPointEnabled(); // GL_POLYGON_OFFSET_POINT
            case 0x0DE1: { // GL_TEXTURE_2D
                NativeTextureBindings textures = NativeTextureBindings.current();
                if (game != null) {
                    int nativeUnit = textures.activeUnit();
                    if (nativeUnit >= org.soutalab.facet.vulkan.lane2.RenderStateTable.TEXTURE_UNITS) {
                        return textures.enabled2d(nativeUnit);
                    }
                    return game.texture2dEnabled(game.activeTextureUnit());
                }
                return textures.enabled2d(textures.activeUnit());
            }
            // The mirror is the authority for these three: vanilla's GlStateManager cache can skip the native
            // glEnable/glDisable entirely, so a private enable record never sees the change - the model state
            // probe measured glIsEnabled(GL_DEPTH_TEST)=false against a captured depthTest=1.
            case 0x0B71: { // GL_DEPTH_TEST
                Lane2ImmediateRecorder vulkan = vulkanBackend();
                return vulkan != null ? vulkan.facet$depthTestEnabled() : GlsmEnableState.current().enabled(0x0B71);
            }
            case 0x0BC0: { // GL_ALPHA_TEST
                Lane2ImmediateRecorder vulkan = vulkanBackend();
                return vulkan != null ? vulkan.facet$alphaTestEnabled() : GlsmEnableState.current().enabled(0x0BC0);
            }
            case 0x0B50: { // GL_LIGHTING
                Lane2ImmediateRecorder vulkan = vulkanBackend();
                return vulkan != null ? vulkan.facet$lightingEnabled() : GlsmEnableState.current().enabled(0x0B50);
            }
            // The register key is the authority for these two, as it is for the three
            // above: setCapability writes raw changes through to it, so the query
            // answers from the same record the converter seeds from.
            case 0x0B90: return Lane2StateMirror.current().register().key().stencilTestEnabled(); // GL_STENCIL_TEST
            case 0x0BF2: return Lane2StateMirror.current().register().key().logicOpEnabled(); // GL_COLOR_LOGIC_OP
            default: break;
        }
        return GlsmEnableState.current().enabled(cap);
    }

    /** {@return the live Vulkan backend, or null when another renderer (or none) is installed. */
    static Lane2ImmediateRecorder vulkanBackend() {
        Object backend = FacetBackends.current();
        return backend instanceof VulkanBackendAdapter adapter ? adapter.funnel() : null;
    }

    /** The stub's record of a raw or managed {@code glDepthMask}, for the push snapshot and the query fallback. */
    public static void noteDepthMask(boolean mask) {
        DirectGlCaptureEntry entry = installed;
        if (entry != null) {
            entry.attribDepthWrites = mask;
        }
        GlsmEnableState.current().set(GL_DEPTH_WRITEMASK_CAP, mask);
    }

    /** The record of a raw {@code glDepthFunc}, for the query fallback when no backend mirror exists. */
    public static void noteDepthFunc(int func) {
        DirectGlCaptureEntry entry = installed;
        if (entry != null) {
            entry.attribDepthFunc = func;
        }
    }

    /** The record of a raw {@code glAlphaFunc}, for the query fallback when no backend mirror exists. */
    public static void noteAlphaFunc(int func, float reference) {
        if (Float.isNaN(reference)) {
            return;
        }
        DirectGlCaptureEntry entry = installed;
        if (entry != null) {
            entry.attribAlphaFunc = func;
            entry.attribAlphaReference = Math.max(0.0f, Math.min(1.0f, reference));
        }
    }

    /**
     * Writes an object's info log for the transformer's LWJGL3 route: a program whose recorded
     * link failed carries that failure as its log; anything else carries the empty log.
     *
     * @return the number of bytes written, excluding any terminator
     */
    public static int writeInfoLog(int object, int maxLength, long log) {
        if (log == 0L || maxLength <= 0) {
            return 0;
        }
        String text = GLSMPrograms.glIsProgram(object)
                ? GLSMPrograms.glGetProgramInfoLog(object)
                : GLSMPrograms.glIsShader(object) ? GLSMPrograms.glGetShaderInfoLog(object) : "";
        if (text == null) {
            text = "";
        }
        byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int count = Math.min(bytes.length, maxLength);
        for (int i = 0; i < count; i++) {
            MemoryUtil.memPutByte(log + i, bytes[i]);
        }
        return count;
    }

    /**
     * The transformer's {@code glUseProgram} route: the converter applies the program (family
     * 5's seat) and the register publishes it, which is the read the backend's refusal gate and
     * the bound-texture dual route key on.
     */
    public static void useProgram(int program) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMPrograms.glUseProgram(program);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
        if (DisplayListManager.getRecordMode() != DisplayListManager.RecordMode.COMPILE) {
            Lane2StateMirror.current().register().setActiveProgramId(program);
        }
    }

    // Texture-unit query census: one line per pname for the life of this JVM.
    private static final java.util.Set<Integer> TEXUNIT_ANSWER_LOGGED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Set<Integer> IMGUNIT_ANSWER_LOGGED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Hands one texture-unit answer to the census (one line per pname). */
    public static void noteTextureUnitAnswer(int pname, int value) {
        if (pname != 0x8872 && pname != 0x8B4C && pname != 0x8B4D && pname != 0x8F39) {
            return;
        }
        if (TEXUNIT_ANSWER_LOGGED.add(Integer.valueOf(pname))) {
            System.out.println("[Facet] FACET_TEXUNIT_ANSWER pname=0x" + Integer.toHexString(pname)
                    + " value=" + value);
        }
    }

    /** Hands one image-unit answer to the census (one line for the sole pname). */
    static void noteImageUnitAnswer(int pname, int value) {
        if (pname == 0x8F38 && IMGUNIT_ANSWER_LOGGED.add(Integer.valueOf(pname))) {
            System.out.println("[Facet] FACET_IMGUNIT_ANSWER pname=0x8f38 value=" + value);
        }
    }


    // ---- framebuffer blit / readback notes, ported from the monolith (E4-b2) -----------------
    private int blitDepthRequests;
    private int blitUnservedRequests;
    private int readPixelsEntries;
    private int readPixelsCalls;
    private int pixelBufferRefusals;
    private static int readPixelsRefusals;
    private static final java.util.Set<String> BLIT_DEPTH_SHAPES = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Set<String> BLIT_UNSERVED_SHAPES = java.util.concurrent.ConcurrentHashMap.newKeySet();
    static final java.util.concurrent.atomic.AtomicLong MATRIX_MULTIPLY_ARRIVALS = new java.util.concurrent.atomic.AtomicLong();
    static final java.util.concurrent.atomic.AtomicLong MATRIX_MULTIPLY_APPLIED = new java.util.concurrent.atomic.AtomicLong();

    private void noteUnservedBlit(int srcX0, int srcY0, int srcX1, int srcY1,
            int dstX0, int dstY0, int dstX1, int dstY1, int mask, int filter) {
        this.blitUnservedRequests++;
        String bits = (mask & 0x00004000) != 0
                ? ((mask & 0x00000400) != 0 ? "color+stencil" : "color")
                : "stencil";
        String key = bits + "/" + (srcX1 - srcX0) + "x" + (srcY1 - srcY0)
                + "->" + (dstX1 - dstX0) + "x" + (dstY1 - dstY0)
                + "/filter=0x" + Integer.toHexString(filter)
                + "/readFbo=" + FramebufferBindings.current().readFramebuffer() + "/drawFbo=" + FramebufferBindings.current().drawFramebuffer();
        if (BLIT_UNSERVED_SHAPES.size() < 8 && BLIT_UNSERVED_SHAPES.add(key)) {
            System.out.println("[Facet] FACET_BLIT_UNSERVED glBlitFramebuffer bits=" + bits
                    + " source=" + srcX0 + "," + srcY0 + " " + (srcX1 - srcX0) + "x" + (srcY1 - srcY0)
                    + " dest=" + dstX0 + "," + dstY0 + " " + (dstX1 - dstX0) + "x" + (dstY1 - dstY0)
                    + " readFbo=" + FramebufferBindings.current().readFramebuffer() + " drawFbo=" + FramebufferBindings.current().drawFramebuffer()
                    + " requests=" + this.blitUnservedRequests
                    + " site=[" + callSite(8) + "]");
        }
    }

    private void noteBlitFramebuffer(int srcX0, int srcY0, int srcX1, int srcY1,
            int dstX0, int dstY0, int dstX1, int dstY1, int mask, int filter) {
        if ((mask & (0x00004000 | 0x00000400)) != 0) {
            noteUnservedBlit(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, filter);
        }
        if ((mask & 0x00000100) == 0) {
            return;
        }
        this.blitDepthRequests++;
        int sourceTexture = FramebufferAttachmentTable.current().depthTexture(FramebufferBindings.current().readFramebuffer());
        int destTexture = FramebufferAttachmentTable.current().depthTexture(FramebufferBindings.current().drawFramebuffer());
        int width = srcX1 - srcX0;
        int height = srcY1 - srcY0;
        String servedFrom;
        if (sourceTexture == 0 || destTexture == 0) {
            servedFrom = "refused-depth-unrecorded: readFbo=" + FramebufferBindings.current().readFramebuffer() + " drawFbo=" + FramebufferBindings.current().drawFramebuffer()
                    + " sourceTexture=" + sourceTexture + " destTexture=" + destTexture;
        } else if (width <= 0 || height <= 0 || dstX1 - dstX0 != width || dstY1 - dstY0 != height
                || filter != 0x2600) {
            servedFrom = "refused-depth-shape: src=" + width + "x" + height + " dst=" + (dstX1 - dstX0) + "x"
                    + (dstY1 - dstY0) + " filter=0x" + Integer.toHexString(filter)
                    + " (only an equal-extent NEAREST depth blit is a copy)";
        } else {
            try {
                Object backend = org.soutalab.facet.vulkan.FacetBackends.current();
                servedFrom = vulkanBackend() != null
                        ? vulkanBackend().facet$serveDepthCopy(sourceTexture, destTexture, srcX0, srcY0, width, height,
                                dstX0, dstY0)
                        : "refused-no-vulkan-backend";
            } catch (RuntimeException | LinkageError error) {
                servedFrom = "refused-serve-failed: " + error;
            }
            if ("served".equals(servedFrom)) {
                servedFrom = "native-depth";
            }
        }
        String key = width + "x" + height + "/readFbo=" + FramebufferBindings.current().readFramebuffer() + "/drawFbo=" + FramebufferBindings.current().drawFramebuffer()
                + "/" + servedFrom;
        if (BLIT_DEPTH_SHAPES.size() < 8 && BLIT_DEPTH_SHAPES.add(key)) {
            System.out.println("[Facet] FACET_BLIT_DEPTH glBlitFramebuffer"
                    + " source=" + srcX0 + "," + srcY0 + " " + width + "x" + height
                    + " dest=" + dstX0 + "," + dstY0
                    + " readFbo=" + FramebufferBindings.current().readFramebuffer() + " drawFbo=" + FramebufferBindings.current().drawFramebuffer()
                    + " servedFrom=" + servedFrom + " requests=" + this.blitDepthRequests
                    + " site=[" + callSite(8) + "]");
        }
    }

    private void serveReadPixels(int x, int y, int width, int height, int format, int type, long address) {
        if (this.readPixelsEntries < 6) {
            this.readPixelsEntries++;
            System.out.println("[Facet] FACET_READ_PIXELS_ENTRY readFbo=" + FramebufferBindings.current().readFramebuffer()
                    + " rect=" + x + "," + y + " " + width + "x" + height
                    + " format=0x" + Integer.toHexString(format) + " type=0x" + Integer.toHexString(type));
        }
        if (this.pixelPackBuffer > 0) {
            serveReadPixelsIntoPackBuffer(x, y, width, height, format, type, address);
            this.readPixelsCalls++;
            return;
        }
        try {
            Object backend = org.soutalab.facet.vulkan.FacetBackends.current();
            boolean served = vulkanBackend() != null
                    && vulkanBackend().facet$readPixels(FramebufferBindings.current().readFramebuffer(), x, y, width, height, format, type, address);
            if (!served && readPixelsRefusals < 8) {
                readPixelsRefusals++;
                System.out.println("[Facet] FACET_READ_PIXELS refused readFbo=" + FramebufferBindings.current().readFramebuffer()
                        + " rect=" + x + "," + y + " " + width + "x" + height
                        + " format=0x" + Integer.toHexString(format) + " type=0x" + Integer.toHexString(type)
                        + " backend=" + (backend == null ? "none" : backend.getClass().getSimpleName()));
            }
            this.readPixelsCalls++;
        } catch (RuntimeException | LinkageError error) {
            if (readPixelsRefusals < 8) {
                readPixelsRefusals++;
                System.out.println("[Facet] FACET_READ_PIXELS failed: " + error);
            }
        }
    }

    /** The bounded FACET_PBO_REFUSED note: the first few refusals are logged, all are counted here. */
    private void notePboRefusal(String refusal) {
        if (this.pixelBufferRefusals < 8) {
            this.pixelBufferRefusals++;
            System.out.println("[Facet] FACET_PBO_REFUSED " + refusal);
        }
    }

    /**
     * A {@code glReadPixels} with {@code GL_PIXEL_PACK_BUFFER} bound: the address argument is an
     * offset into the bound buffer, and the destination is that buffer's recorded storage - the
     * same resolution {@link #serveGetTexImage} makes for its pack form. The offset is never
     * dereferenced as a client pointer (the audit #360 refusal this replaces); it is resolved
     * against the buffer's recorded size and the backend's capacity form carries the bound to
     * the write seat, so a rectangle that does not fit is a counted refusal, never a write past
     * the storage's end. A bound buffer with no recorded storage, or an offset outside its
     * recorded size, is likewise a counted refusal - nothing is zero-filled in its place.
     * Content only the GPU holds stays the backend's refusal, exactly as the client-pointer
     * form answers it. A served readback is a write to the buffer's content, so the storage's
     * generation is bumped: adopted copies of the buffer read as stale, and a following map of
     * the buffer (which returns this same storage) observes the pixels.
     */
    private void serveReadPixelsIntoPackBuffer(int x, int y, int width, int height, int format, int type, long offset) {
        ByteBuffer storage = GlsmBufferState.current().storage(this.pixelPackBuffer);
        int logicalSize = storage == null ? 0
                : BufferStorageRecord.current().logicalSizeOf(this.pixelPackBuffer, storage.capacity());
        long capacity = storage == null ? -1L : TextureCaptureStore.packReadbackCapacity(logicalSize, offset);
        if (capacity < 0L) {
            notePboRefusal("glReadPixels with a pixel pack buffer bound (buffer=" + this.pixelPackBuffer
                    + " offset=" + offset + "): " + (storage == null
                            ? "the bound buffer has no recorded storage to resolve the offset against"
                            : "the offset is outside the buffer's recorded size " + logicalSize));
            return;
        }
        try {
            boolean served = vulkanBackend() != null
                    && vulkanBackend().facet$readPixels(FramebufferBindings.current().readFramebuffer(),
                            x, y, width, height, format, type, MemoryUtil.memAddress(storage) + offset, capacity);
            if (served) {
                GlsmBufferState.current().noteStorageWrite(this.pixelPackBuffer);
            } else if (readPixelsRefusals < 8) {
                readPixelsRefusals++;
                System.out.println("[Facet] FACET_READ_PIXELS refused into pack buffer=" + this.pixelPackBuffer
                        + " offset=" + offset + " rect=" + x + "," + y + " " + width + "x" + height
                        + " format=0x" + Integer.toHexString(format) + " type=0x" + Integer.toHexString(type));
            }
        } catch (RuntimeException | LinkageError error) {
            if (readPixelsRefusals < 8) {
                readPixelsRefusals++;
                System.out.println("[Facet] FACET_READ_PIXELS failed into pack buffer=" + this.pixelPackBuffer
                        + ": " + error);
            }
        }
    }

    static String callSite(int limit) {
        StackTraceElement[] stack = new Throwable().getStackTrace();
        StringBuilder frames = new StringBuilder();
        int taken = 0;
        for (StackTraceElement frame : stack) {
            String name = frame.getClassName();
            if (name.startsWith("org.soutalab.facet")
                    || name.startsWith("org.spongepowered") || name.contains("$facet$")) {
                continue;
            }
            if (taken > 0) {
                frames.append(" <- ");
            }
            frames.append(shortSiteName(name)).append('.').append(frame.getMethodName()).append(':')
                    .append(frame.getLineNumber());
            if (++taken >= limit) {
                break;
            }
        }
        return frames.toString();
    }

    private static String shortSiteName(String className) {
        String shortened = className;
        for (String prefix : new String[] { "org.lwjgl.opengl.", "org.lwjgl.util.", "org.lwjgl.", "org.lwjglx.",
                "net.minecraftforge.", "net.minecraft." }) {
            if (shortened.startsWith(prefix)) {
                shortened = shortened.substring(prefix.length());
            }
        }
        return shortened;
    }

    /** The pointer form of the tex-env write: the colour pname reads four floats, the rest one. */
    private static void texEnvFloats(int target, int pname, long values) {
        int components = pname == 0x2201 ? 4 : 1; // GL_TEXTURE_ENV_COLOR
        boolean accepted = GLSMTexEnvGen.glTexEnv(target, pname,
                values != 0L ? MemoryUtil.memFloatBuffer(values, components)
                        : java.nio.FloatBuffer.allocate(0));
        if (!accepted || values == 0L || target != 0x2300) { // GL_TEXTURE_ENV
            return;
        }
        org.soutalab.facet.vulkan.NativeTextureEnvironment env =
                org.soutalab.facet.vulkan.NativeTextureEnvironment.current();
        if (pname == 0x2201) { // GL_TEXTURE_ENV_COLOR
            env.color(target, pname, MemoryUtil.memGetFloat(values), MemoryUtil.memGetFloat(values + 4L),
                    MemoryUtil.memGetFloat(values + 8L), MemoryUtil.memGetFloat(values + 12L));
        } else {
            env.parameter(target, pname, Math.round(MemoryUtil.memGetFloat(values)));
        }
    }

    /** The int-pointer form of the tex-env write, converged the same way. */
    private static void texEnvInts(int target, int pname, long values) {
        int components = pname == 0x2201 ? 4 : 1; // GL_TEXTURE_ENV_COLOR
        boolean accepted = GLSMTexEnvGen.glTexEnv(target, pname,
                values != 0L ? MemoryUtil.memIntBuffer(values, components)
                        : java.nio.IntBuffer.allocate(0));
        if (!accepted || values == 0L || target != 0x2300 || pname == 0x2201) {
            return;
        }
        org.soutalab.facet.vulkan.NativeTextureEnvironment.current()
                .parameter(target, pname, MemoryUtil.memGetInt(values));
    }

    /** The float form of the tex-env read. */
    private static void getTexEnvFloats(int target, int pname, long out) {
        java.nio.FloatBuffer scratch = java.nio.FloatBuffer.allocate(4);
        boolean accepted = GLSMTexEnvGen.glGetTexEnv(target, pname, scratch);
        if (!accepted || out == 0L) {
            return;
        }
        if (target != 0x2300) { // GL_TEXTURE_ENV; POINT_SPRITE answers from the seat scratch
            MemoryUtil.memPutFloat(out, scratch.get(0));
            return;
        }
        org.soutalab.facet.vulkan.NativeTextureEnvironment env =
                org.soutalab.facet.vulkan.NativeTextureEnvironment.current();
        if (pname == 0x2201) { // GL_TEXTURE_ENV_COLOR
            for (int i = 0; i < 4; i++) {
                MemoryUtil.memPutFloat(out + (long) i * 4L, env.colorComponent(i));
            }
        } else {
            MemoryUtil.memPutFloat(out, env.activeParameter(target, pname));
        }
    }

    // Capture texgen: the GLSM seat validates and records refusals
    // first; the NativeTexGen rendering seat mirrors only accepted
    // calls, so a non-finite plane cannot mutate it before refusal.
    private static void texGenModeMirror(int coord, int pname, int mode) {
        if (pname == 0x2500 && coord >= 0x2000 && coord <= 0x2003) { // GL_TEXTURE_GEN_MODE, GL_S..GL_Q
            org.soutalab.facet.vulkan.NativeTexGen.current().setMode(coord - 0x2000, mode);
        }
    }

    private static void texGenPlaneMirror(int coord, int pname, float a, float b, float c, float d) {
        if (coord >= 0x2000 && coord <= 0x2003) {
            org.soutalab.facet.vulkan.NativeTexGen.current().setPlane(coord - 0x2000, pname, a, b, c, d);
        }
    }

    private static void texGenFloats(int coord, int pname, long values) {
        int components = pname == 0x2500 ? 1 : 4; // GL_TEXTURE_GEN_MODE
        boolean accepted = GLSMTexEnvGen.glTexGen(coord, pname,
                values != 0L ? MemoryUtil.memFloatBuffer(values, components)
                        : java.nio.FloatBuffer.allocate(0));
        if (!accepted || values == 0L) {
            return;
        }
        if (pname == 0x2500) {
            texGenModeMirror(coord, pname, Math.round(MemoryUtil.memGetFloat(values)));
        } else {
            texGenPlaneMirror(coord, pname, MemoryUtil.memGetFloat(values),
                    MemoryUtil.memGetFloat(values + 4L), MemoryUtil.memGetFloat(values + 8L),
                    MemoryUtil.memGetFloat(values + 12L));
        }
    }

    private static void texGenInts(int coord, int pname, long values) {
        int components = pname == 0x2500 ? 1 : 4;
        boolean accepted = GLSMTexEnvGen.glTexGen(coord, pname,
                values != 0L ? MemoryUtil.memIntBuffer(values, components)
                        : java.nio.IntBuffer.allocate(0));
        if (accepted && values != 0L && pname == 0x2500) {
            texGenModeMirror(coord, pname, MemoryUtil.memGetInt(values));
        }
    }

    private static void texGenDoubles(int coord, int pname, long values) {
        int components = pname == 0x2500 ? 1 : 4;
        boolean accepted = GLSMTexEnvGen.glTexGen(coord, pname,
                values != 0L ? MemoryUtil.memDoubleBuffer(values, components)
                        : java.nio.DoubleBuffer.allocate(0));
        if (!accepted || values == 0L) {
            return;
        }
        if (pname == 0x2500) {
            texGenModeMirror(coord, pname, (int) Math.round(MemoryUtil.memGetDouble(values)));
        } else {
            texGenPlaneMirror(coord, pname, (float) MemoryUtil.memGetDouble(values),
                    (float) MemoryUtil.memGetDouble(values + 8L),
                    (float) MemoryUtil.memGetDouble(values + 16L),
                    (float) MemoryUtil.memGetDouble(values + 24L));
        }
    }

    /** The transformer's {@code glMapBuffer}/{@code glMapBufferRange} route; 0 is GL's NULL. */
    public static long mapBufferRoute(int target, boolean range, long offset, long length, int access) {
        DirectGlCaptureEntry entry = installed;
        return entry == null ? 0L : DirectGlCaptureBufferRoutes.mapBuffer(
                entry.boundBuffer(target), range, offset, length, access);
    }

    /** The DSA mapping form: the buffer is named, not the bound target. */
    public static long mapNamedBufferRoute(int name, boolean range, long offset, long length, int access) {
        return DirectGlCaptureBufferRoutes.mapBuffer(name, range, offset, length, access);
    }

    /** The transformer's {@code glUnmapBuffer} route. */
    public static boolean unmapBufferRoute(int target) {
        DirectGlCaptureEntry entry = installed;
        return entry != null && DirectGlCaptureBufferRoutes.unmapBuffer(entry.boundBuffer(target));
    }

    /** The DSA unmap form. */
    public static boolean unmapNamedBufferRoute(int name) {
        return DirectGlCaptureBufferRoutes.unmapBuffer(name);
    }

    /** The transformer's {@code glBufferData} route: mirrors the bound buffer's storage. */
    public static void bufferDataRoute(int target, long size, long data) {
        DirectGlCaptureEntry entry = installed;
        if (entry != null) {
            if (CaptureSpanDump.enabled()) {
                CaptureSpanDump.noteBufferData(entry.boundBuffer(target), size, data);
            }
            BufferStorageRecord.current().bufferDataFor(entry.boundBuffer(target), size, data);
        }
    }

    /** The transformer's named buffer-parameter query: GL_BUFFER_SIZE from the record, else 0. */
    public static void getNamedBufferParameter(int name, int pname, long out, boolean wide) {
        DirectGlCaptureBufferQuery.getNamedBufferParameter(name, pname, out, wide);
    }

    /**
     * {@code glClearBufferData/SubData} and their named forms, for the zero fill only: a null
     * clear value zeroes the bytes whatever the internal format's component layout is. A
     * non-zero value stays untouched.
     */
    public static void clearBufferRoute(int targetOrName, boolean named, long offset, long size, long data) {
        DirectGlCaptureEntry entry = installed;
        if (entry == null) {
            return;
        }
        int name = named ? targetOrName : entry.boundBuffer(targetOrName);
        DirectGlCaptureBufferRoutes.clearBuffer(name, offset, size, data);
    }

    /** The transformer's {@code glClear} route: the clear latch on the entry. */
    public static void clearRoute(int mask) {
        DirectGlCaptureEntry entry = installed;
        if (entry != null) {
            entry.recordClear(mask);
        }
    }

    /** Reads a byte range out of a buffer mirror into the caller's address (bound form). */
    public static void readBufferRoute(int target, long offset, long size, long out) {
        DirectGlCaptureEntry entry = installed;
        if (entry != null) {
            DirectGlCaptureBufferRoutes.readBuffer(entry.boundBuffer(target), offset, size, out);
        }
    }

    /** The DSA spelling of the buffer readback. */
    public static void readNamedBufferRoute(int name, long offset, long size, long out) {
        DirectGlCaptureBufferRoutes.readBuffer(name, offset, size, out);
    }

    /** Name-resolved readback seat kept for reflective callers; the body lives in the routes owner. */
    private static void readBuffer(int name, long offset, long size, long out) {
        DirectGlCaptureBufferRoutes.readBuffer(name, offset, size, out);
    }

    /** Copies a byte range between the two bound buffer mirrors. */
    public static void copyBufferRoute(int readTarget, int writeTarget, long readOffset, long writeOffset, long size) {
        DirectGlCaptureEntry entry = installed;
        if (entry != null) {
            DirectGlCaptureBufferRoutes.copyBuffer(entry.boundBuffer(readTarget), entry.boundBuffer(writeTarget),
                    readOffset, writeOffset, size);
        }
    }

    /** The DSA spelling of the buffer copy. */
    public static void copyNamedBufferRoute(int readBuffer, int writeBuffer, long readOffset, long writeOffset,
            long size) {
        DirectGlCaptureBufferRoutes.copyBuffer(readBuffer, writeBuffer, readOffset, writeOffset, size);
    }

    /** Name-resolved copy seat kept for reflective callers; the body lives in the routes owner. */
    private static void copyBuffer(int readName, int writeName, long readOffset, long writeOffset, long size) {
        DirectGlCaptureBufferRoutes.copyBuffer(readName, writeName, readOffset, writeOffset, size);
    }

    /** The transformer's {@code glBufferSubData} route, against the bound buffer. */
    public static void bufferSubDataRoute(int target, long offset, long size, long data) {
        DirectGlCaptureEntry entry = installed;
        if (entry != null) {
            entry.bufferSubDataFor(entry.boundBuffer(target), offset, size, data);
        }
    }

    /** The DSA spelling of the sub-data mirror write. */
    public static void namedBufferSubDataRoute(int name, long offset, long size, long data) {
        DirectGlCaptureEntry entry = installed;
        if (entry != null) {
            entry.bufferSubDataFor(name, offset, size, data);
        }
    }

    /**
     * {@code glDelete*} array names from the transformer's route. The dispatcher's delete path
     * already knows each family; the name is normalised to the core spelling it matches.
     */
    public static void deleteObjects(String name, int count, long names) {
        DirectGlCaptureEntry entry = installed;
        if (entry == null || count <= 0 || names == 0L) {
            return;
        }
        int bounded = Math.min(count, 1 << 16);
        entry.delete(new GlFn(coreDeleteName(name), R_VOID, new byte[] {GlFunctionTable.A_INT, GlFunctionTable.A_PTR}, SEM_DELETE),
                new long[] {bounded, names});
    }

    /** {@code glDeleteProgram/glDeleteShader} from the transformer's route. */
    public static void deleteObject(String name, int object) {
        DirectGlCaptureEntry entry = installed;
        if (entry == null) {
            return;
        }
        entry.delete(new GlFn(coreDeleteName(name), R_VOID, new byte[] {GlFunctionTable.A_INT}, SEM_DELETE),
                new long[] {object});
    }

    /**
     * {@code glDeleteTextures(count, namesPointer)} from the transformer's route: retires each
     * name's texture claim and settles its capture records and GLSM/executor lifetime. Runs
     * without an installed entry, as the route predates the stub.
     */
    public static void deleteTexturesRoute(int count, long names) {
        if (names == 0L || count <= 0) {
            return;
        }
        int bounded = Math.min(count, 1 << 16);
        DirectGlDispatcher.enterLane3();
        try {
            for (int i = 0; i < bounded; i++) {
                int name = MemoryUtil.memGetInt(names + (long) i * 4L);
                GlsmNameLedger.current().removeName(name,
                        GlsmNameLedger.kindForDeleteName("glDeleteTextures"));
                forgetTexture(name);
            }
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    private static String coreDeleteName(String name) {
        String core = name.startsWith("ngl") ? name.substring(1) : name;
        if (core.endsWith("EXT") || core.endsWith("ARB") || core.endsWith("OES")) {
            core = core.substring(0, core.length() - 3);
        }
        return core;
    }

    /** {@code glDeleteLists} from the transformer's route. */
    public static void deleteListsRoute(int first, int range) {
        if (range < 0) {
            // Converge with the GLSM seat instead of silently dropping the
            // call: GL_INVALID_VALUE, and no list is deleted.
            DirectGlDispatcher.enterLane3();
            try {
                GLSMDraws.glDeleteLists(first, range);
            } finally {
                DirectGlDispatcher.exitLane3();
            }
            return;
        }
        DirectGlCaptureEntry entry = installed;
        if (entry != null && first > 0 && range > 0) {
            entry.deleteListsRange(first, range);
            DirectGlDispatcher.enterLane3();
            try {
                GLSMDraws.glDeleteLists(first, range);
            } finally {
                DirectGlDispatcher.exitLane3();
            }
        }
    }

    /** {@code glIsList} from the transformer's route: the one display-list id space (C3). */
    public static boolean isListRoute(int list) {
        DirectGlDispatcher.enterLane3();
        try {
            return GLSMDraws.glIsList(list);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The int-returning texture-parameter query, bound or named. */
    public static int getTextureParameterInt(int targetOrName, int pname, boolean named) {
        if (named) {
            return textureParameterValue(targetOrName, pname);
        }
        int textureName = 0;
        if (!isProxyTarget(targetOrName)) {
            int bound = NativeTextureBindings.current().boundTexture(targetOrName);
            textureName = bound < 0 ? 0 : bound;
        }
        return textureParameterValue(textureName, pname);
    }

    /** GL_PROXY_TEXTURE_1D/2D/3D/CUBE_MAP - uploads to these carry no pixels and bind to nothing. */
    public static boolean isProxyTarget(int target) {
        return target == 0x8063 || target == 0x8064 || target == 0x8070 || target == 0x851B;
    }

    /** {@code glGetTextureLevelParameteriv/i64v}: the DSA spelling of the recorded level extent. */
    public static void getTexLevelParameterNamed(int texture, int level, int pname, long out, boolean wide) {
        DirectGlCaptureTexLevelQuery.getTexLevelParameterNamed(texture, level, pname, out, wide);
    }

    /**
     * The answer for a shader/program status query. LINK_STATUS and VALIDATE_STATUS answer
     * the executor's recorded link truth for a program it knows; an id with no recorded link
     * keeps the default true, and COMPILE_STATUS is always true: compilation here happens at
     * link, per program, so no per-shader result exists when a caller asks.
     */
    public static int shaderProgramQueryAnswer(int object, int pname) {
        return DirectGlCaptureShaderProgramQuery.shaderProgramQueryAnswer(object, pname);
    }

    /** {@code glShaderObjectParameter*} from the transformer's route. */
    public static void shaderObjectParameter(int object, int pname, long out) {
        DirectGlCaptureShaderProgramQuery.shaderObjectParameter(object, pname, out);
    }

    /**
     * {@code glGetFramebufferAttachmentParameteriv} (and its named form): a colour attachment
     * the game itself reported is answered with its texture, from the attachment table.
     */
    public static void framebufferAttachmentParameter(boolean named, int framebufferOrTarget, int attachment,
            int pname, long out) {
        DirectGlCaptureFramebufferAttachmentQuery.framebufferAttachmentParameter(
                named, framebufferOrTarget, attachment, pname, out);
    }

    private static int framebufferAttachmentAnswer(boolean named, int framebufferOrTarget, int attachment,
            int pname) {
        return DirectGlCaptureFramebufferAttachmentQuery.framebufferAttachmentAnswer(
                named, framebufferOrTarget, attachment, pname);
    }

    /**
     * The bound texture's recorded extent answer for the queried level, or 0.
     * <p>
     * The uploads record every level they specify, so a mip level above 0 answers its own recorded
     * size; answering 0 there made the caller substitute the fixed 256 fallback, which is the wrong
     * divisor for any texture whose level 1 is not 256 square. A level with no record still answers
     * 0 (the caller's fallback seat), and level 0 keeps the recorded-extent route it always used.
     */
    public static int texLevelSize(int target, int level, int pname) {
        return DirectGlCaptureTexLevelQuery.texLevelSize(target, level, pname);
    }

    /**
     * The named texture's recorded extent answer for the queried level, or 0 when that level was
     * never specified. This is the DSA spelling's answer: like the named int form, it reports the
     * record and invents no fallback.
     */
    public static int texLevelSizeNamed(int texture, int level, int pname) {
        return DirectGlCaptureTexLevelQuery.texLevelSizeNamed(texture, level, pname);
    }

    /** One recorded attribute answer, from the bound VAO's per-attribute record. */
    private static int vertexAttribAnswer(int index, int pname) {
        return DirectGlCaptureVertexAttribQuery.vertexAttribAnswer(index, pname);
    }

    /** {@code glGetVertexAttribfv/dv} from the transformer's route. */
    public static void getVertexAttribFloats(int index, int pname, long out, boolean asDouble) {
        DirectGlCaptureVertexAttribQuery.getVertexAttribFloats(index, pname, out, asDouble);
    }

    /** {@code glGetVertexAttribPointerv} from the transformer's route. */
    public static void getVertexAttribPointer(int index, int pname, long out) {
        DirectGlCaptureVertexAttribQuery.getVertexAttribPointer(index, pname, out);
    }

    /** {@code glGetVertexAttribiv} from the transformer's route. */
    public static void getVertexAttribiv(int index, int pname, long out) {
        DirectGlCaptureVertexAttribQuery.getVertexAttribiv(index, pname, out);
    }

    /** {@code glClearBufferfv} from the transformer's route: colour or depth, with the caller's value. */
    public static void clearBufferfvRoute(int buffer, int drawBuffer, long value) {
        DirectGlCaptureEntry entry = installed;
        DirectGlCaptureFramebufferClearRoutes.clearBufferfv(buffer, drawBuffer, value,
                entry == null ? null : entry::recordClear);
    }

    /** {@code glClearBufferiv} from the transformer's route. */
    public static void clearBufferivRoute(int buffer, int drawBuffer, long value) {
        DirectGlCaptureEntry entry = installed;
        DirectGlCaptureFramebufferClearRoutes.clearBufferiv(buffer, drawBuffer, value,
                entry == null ? null : entry::recordClear);
    }

    /** {@code glClearBufferuiv} from the transformer's route. */
    public static void clearBufferuivRoute(int buffer, int drawBuffer, long value) {
        DirectGlCaptureEntry entry = installed;
        DirectGlCaptureFramebufferClearRoutes.clearBufferuiv(buffer, drawBuffer, value,
                entry == null ? null : entry::recordClear);
    }

    /** {@code glClearBufferfi} from the transformer's route: the depth/stencil pair clear. */
    public static void clearBufferfiRoute(int buffer, int drawBuffer, float depth, int stencil) {
        DirectGlCaptureEntry entry = installed;
        DirectGlCaptureFramebufferClearRoutes.clearBufferfi(buffer, drawBuffer, depth, stencil,
                entry == null ? null : entry::recordClear);
    }

    /** The transformer's {@code glListBase} route: the converter's single list seat. */
    public static void listBaseRoute(int base) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMDraws.glListBase(base);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glCallLists} route, shared with the dispatch's SEM_CALL_LISTS. */
    public static void callListsRoute(int count, int type, long lists) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMDraws.glCallLists(count, type, lists);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glDrawArrays} route. */
    public static void drawArraysRoute(int mode, int first, int count) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMDraws.glDrawArrays(mode, first, count);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glDrawElements} route. */
    public static void drawElementsRoute(int mode, int count, int type, long indices) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMDraws.glDrawElements(mode, count, type, indices);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glDrawElementsBaseVertex} route. */
    public static void drawElementsBaseVertexRoute(int mode, int count, int type, long indices, int baseVertex) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMDraws.glDrawElementsBaseVertex(mode, count, type, indices, baseVertex);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glDrawRangeElementsBaseVertex} route. */
    public static void drawRangeElementsBaseVertexRoute(int mode, int start, int end, int count, int type,
            long indices, int baseVertex) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMDraws.glDrawRangeElementsBaseVertex(mode, start, end, count, type, indices, baseVertex);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glMultiDrawElementsBaseVertex} route. */
    public static void multiDrawElementsBaseVertexRoute(int mode, long counts, int type, long indices,
            int drawcount, long baseVertex) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMDraws.glMultiDrawElementsBaseVertex(mode, counts, type, indices, drawcount, baseVertex);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    // #1822 next86: the multi-draw marshalling scratch pair. Both glMultiDrawArrays
    // marshalling sites (the transformer route below and the SEM_NOOP name router)
    // used to allocate a fresh firsts/counts array pair on every call. The consumer
    // chain (GLSMDraws -> DirectGlExecutor -> DirectGlDrawAssembler) reads the
    // arrays synchronously inside the call and never retains them, and no consumer
    // re-enters a marshalling site, so a shared scratch pair is equivalence-only.
    // The pair is thread-local because capture arrivals are not confined to one
    // thread (the same reason ClientArrayRange keeps its published range
    // thread-local), and the draw count travels explicitly: the scratch arrays
    // may be longer than the live range, and the consumers size the draw from
    // the count, never from the array length.
    static final class MultiDrawScratch {
        int[] firsts = new int[0];
        int[] counts = new int[0];
    }

    private static final ThreadLocal<MultiDrawScratch> MULTI_DRAW_SCRATCH =
            ThreadLocal.withInitial(MultiDrawScratch::new);

    /** {@return the calling thread's scratch pair, grown to hold {@code drawcount} values}. */
    static MultiDrawScratch facet$multiDrawScratch(int drawcount) {
        MultiDrawScratch scratch = MULTI_DRAW_SCRATCH.get();
        if (scratch.firsts.length < drawcount) {
            scratch.firsts = new int[drawcount];
        }
        if (scratch.counts.length < drawcount) {
            scratch.counts = new int[drawcount];
        }
        return scratch;
    }

    /** Reads {@code drawcount} native first/count pairs into the given arrays. */
    static void facet$fillMultiDrawArrays(long firsts, long counts, int drawcount,
                                          int[] firstOut, int[] countOut) {
        for (int i = 0; i < drawcount; i++) {
            firstOut[i] = MemoryUtil.memGetInt(firsts + (long) i * 4L);
            countOut[i] = MemoryUtil.memGetInt(counts + (long) i * 4L);
        }
    }

    /** The transformer's {@code glMultiDrawArrays} route: the two native arrays read out here. */
    public static void multiDrawArraysRoute(int mode, long firsts, long counts, int drawcount) {
        if (firsts == 0L || counts == 0L || drawcount <= 0) {
            return;
        }
        int bounded = Math.min(drawcount, 1 << 16);
        MultiDrawScratch scratch = facet$multiDrawScratch(bounded);
        facet$fillMultiDrawArrays(firsts, counts, bounded, scratch.firsts, scratch.counts);
        DirectGlDispatcher.enterLane3();
        try {
            GLSMDraws.glMultiDrawArrays(mode, scratch.firsts, scratch.counts, bounded);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glMultiDrawElements} route: one indexed draw per element. */
    public static void multiDrawElementsRoute(int mode, long counts, int type, long indices, int drawcount) {
        if (counts == 0L || indices == 0L || drawcount <= 0) {
            return;
        }
        int bounded = Math.min(drawcount, 1 << 16);
        DirectGlDispatcher.enterLane3();
        try {
            for (int i = 0; i < bounded; i++) {
                int count = MemoryUtil.memGetInt(counts + (long) i * 4L);
                long pointer = MemoryUtil.memGetLong(indices + (long) i * 8L);
                GLSMDraws.glDrawElements(mode, count, type, pointer);
            }
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glDispatchCompute} route: the converter's program door. */
    public static void dispatchComputeRoute(int numGroupsX, int numGroupsY, int numGroupsZ) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMPrograms.glDispatchCompute(numGroupsX, numGroupsY, numGroupsZ);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glDispatchComputeIndirect} route. */
    public static void dispatchComputeIndirectRoute(long indirect) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMPrograms.glDispatchComputeIndirect(indirect);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /**
     * The transformer's {@code glMemoryBarrier} route. The ByRegion spelling enters through
     * the same route: its region restriction is a permission to order less, so the full
     * barrier the converter records is the caller's ordering kept whole, never narrowed.
     */
    public static void memoryBarrierRoute(int barriers) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMBuffers.glMemoryBarrier(barriers);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** GL_TEXTURE_FETCH_BARRIER_BIT: the bit glMemoryBarrier names for texture-fetch ordering. */
    private static final int GL_TEXTURE_FETCH_BARRIER_BIT = 0x00000008;

    /**
     * The transformer's {@code glTextureBarrier} route. The call carries no mask because GL
     * defines it as exactly one ordering - texture fetches after the call observe writes made
     * before it - and GL_TEXTURE_FETCH_BARRIER_BIT is the bit glMemoryBarrier reserves for
     * that same ordering, so the route enters the barrier door with the bit set rather than
     * inventing a bitless form for the sink. The sink's mapping answers the bit with
     * shader-stage sampled reads on the consuming side, which is the fetch itself; the
     * producing side it names (all commands, memory write) is a superset of the rendering
     * writes the call orders, so the caller's ordering is kept whole, never narrowed.
     */
    public static void textureBarrierRoute() {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMBuffers.glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glBindBufferBase} route. */
    public static void bindBufferBaseRoute(int target, int index, int buffer) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMBuffers.glBindBufferBase(target, index, buffer);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glBindBufferRange} route. */
    public static void bindBufferRangeRoute(int target, int index, int buffer, long offset, long size) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMBuffers.glBindBufferRange(target, index, buffer, offset, size);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /**
     * The transformer's {@code glBindBuffersBase} route: the plural form is by definition
     * the singular form applied per element of the caller's array, so the route reads the
     * array out and applies it - the same expansion the multi-draw routes perform.
     */
    public static void bindBuffersBaseRoute(int target, int first, int count, long buffers) {
        if (buffers == 0L || count <= 0) {
            return;
        }
        int bounded = Math.min(count, 1 << 16);
        DirectGlDispatcher.enterLane3();
        try {
            for (int i = 0; i < bounded; i++) {
                GLSMBuffers.glBindBufferBase(target, first + i, MemoryUtil.memGetInt(buffers + (long) i * 4L));
            }
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glBindBuffersRange} route: the per-element expansion again. */
    public static void bindBuffersRangeRoute(int target, int first, int count, long buffers, long offsets,
            long sizes) {
        if (buffers == 0L || offsets == 0L || sizes == 0L || count <= 0) {
            return;
        }
        int bounded = Math.min(count, 1 << 16);
        DirectGlDispatcher.enterLane3();
        try {
            for (int i = 0; i < bounded; i++) {
                GLSMBuffers.glBindBufferRange(target, first + i,
                        MemoryUtil.memGetInt(buffers + (long) i * 4L),
                        MemoryUtil.memGetLong(offsets + (long) i * 8L),
                        MemoryUtil.memGetLong(sizes + (long) i * 8L));
            }
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /**
     * The transformer's {@code glDrawArraysIndirect} route: the single-command form is a
     * multi-draw of count one with stride zero, the reading the function table's router
     * already gives the elements form.
     */
    public static void drawArraysIndirectRoute(int mode, long indirect) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMDraws.glMultiDrawArraysIndirect(mode, indirect, 1, 0);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glDrawElementsIndirect} route: count one, stride zero. */
    public static void drawElementsIndirectRoute(int mode, int type, long indirect) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMDraws.glMultiDrawElementsIndirect(mode, type, indirect, 1, 0);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glMultiDrawArraysIndirect} route. */
    public static void multiDrawArraysIndirectRoute(int mode, long indirect, int drawcount, int stride) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMDraws.glMultiDrawArraysIndirect(mode, indirect, drawcount, stride);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glMultiDrawElementsIndirect} route. */
    public static void multiDrawElementsIndirectRoute(int mode, int type, long indirect, int drawcount,
            int stride) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMDraws.glMultiDrawElementsIndirect(mode, type, indirect, drawcount, stride);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glMultiDrawArraysIndirectCount} route (GL 4.6 / ARB spelling). */
    public static void multiDrawArraysIndirectCountRoute(int mode, long indirect, long drawcount,
            int maxdrawcount, int stride) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMDraws.glMultiDrawArraysIndirectCount(mode, indirect, drawcount, maxdrawcount, stride);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glMultiDrawElementsIndirectCount} route (GL 4.6 / ARB spelling). */
    public static void multiDrawElementsIndirectCountRoute(int mode, int type, long indirect, long drawcount,
            int maxdrawcount, int stride) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMDraws.glMultiDrawElementsIndirectCount(mode, type, indirect, drawcount, maxdrawcount, stride);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glClipControl} route: the clip control ledger is the seat. */
    public static void clipControlRoute(int origin, int depthMode) {
        DirectGlDispatcher.enterLane3();
        try {
            GLStateManager.glClipControl(origin, depthMode);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glDrawArraysInstanced} route. */
    public static void drawArraysInstancedRoute(int mode, int first, int count, int instanceCount) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMDraws.glDrawArraysInstanced(mode, first, count, instanceCount);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glDrawElementsInstanced} route. */
    public static void drawElementsInstancedRoute(int mode, int count, int type, long indices, int instanceCount) {
        DirectGlDispatcher.enterLane3();
        try {
            GLSMDraws.glDrawElementsInstanced(mode, count, type, indices, instanceCount);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /** The transformer's {@code glReadPixels} route. */
    public static void readPixels(int x, int y, int width, int height, int format, int type, long address) {
        DirectGlCaptureEntry entry = installed;
        if (entry != null) {
            entry.serveReadPixels(x, y, width, height, format, type, address);
        }
    }

    /** The transformer's {@code glGetTexImage} route. */
    public static void getTexImage(int target, int level, int format, int type, long address) {
        DirectGlCaptureEntry entry = installed;
        if (entry != null) {
            entry.serveGetTexImage(target, level, format, type, address);
        }
    }

    /** The texture-parameter record's call-site label (bounded by the record's shape census). */
    static String paramSite() {
        return org.soutalab.facet.vulkan.VulkanDiagnostics.withinLimit(
                org.soutalab.facet.vulkan.TextureParameterRecord.paramShapeCount(), 24)
                ? callSite(5) : "";
    }

    /** Records a four-component GL_TEXTURE_BORDER_COLOR vector from either pointer spelling. */
    private static void setBorderColorVector(boolean dsa, String name, int targetOrTexture, long values) {
        float red;
        float green;
        float blue;
        float alpha;
        if (name.endsWith("fv")) {
            red = MemoryUtil.memGetFloat(values);
            green = MemoryUtil.memGetFloat(values + 4L);
            blue = MemoryUtil.memGetFloat(values + 8L);
            alpha = MemoryUtil.memGetFloat(values + 12L);
        } else {
            boolean unsigned = name.endsWith("Iuiv");
            red = borderColorComponent(MemoryUtil.memGetInt(values), unsigned);
            green = borderColorComponent(MemoryUtil.memGetInt(values + 4L), unsigned);
            blue = borderColorComponent(MemoryUtil.memGetInt(values + 8L), unsigned);
            alpha = borderColorComponent(MemoryUtil.memGetInt(values + 12L), unsigned);
        }
        CaptureUploadContext context = CaptureUploadContext.current();
        if (dsa) {
            context.setTextureBorderColor(targetOrTexture, red, green, blue, alpha, paramSite());
        } else {
            context.setTextureBorderColorBound(targetOrTexture, red, green, blue, alpha, paramSite());
        }
    }

    private static float borderColorComponent(int bits, boolean unsigned) {
        return unsigned
                ? ((long) bits & 0xFFFFFFFFL) / (float) 0xFFFFFFFFL
                : bits / (float) Integer.MAX_VALUE;
    }

    /** The first element of an array-valued texture parameter: every scalar pname this record carries is one wide. */
    static int firstParamValue(GlFn fn, long values) {
        if (values == 0L) {
            return 0;
        }
        return fn.name.endsWith("fv") ? Math.round(MemoryUtil.memGetFloat(values)) : MemoryUtil.memGetInt(values);
    }

    /** The first element of a float array-valued texture parameter, unrounded for the float record. */
    static float firstParamFloatValue(long values) {
        return values == 0L ? 0.0f : MemoryUtil.memGetFloat(values);
    }

    /** The scalar matrix transforms, routed by name: each lands on the GLSM tracked stack's active matrix. */
    private long matrixTransform(GlFn fn, long[] c) {
        switch (fn.name) {
            case "glTranslatef": GLSMMatrices.glTranslatef(f(c[0]), f(c[1]), f(c[2])); break;
            case "glTranslated": GLSMMatrices.glTranslated(d(c[0]), d(c[1]), d(c[2])); break;
            case "glRotatef": GLSMMatrices.glRotatef(f(c[0]), f(c[1]), f(c[2]), f(c[3])); break;
            case "glRotated": GLSMMatrices.glRotated(d(c[0]), d(c[1]), d(c[2]), d(c[3])); break;
            case "glScalef": GLSMMatrices.glScalef(f(c[0]), f(c[1]), f(c[2])); break;
            case "glScaled": GLSMMatrices.glScaled(d(c[0]), d(c[1]), d(c[2])); break;
            case "glOrtho": GLSMMatrices.glOrtho(d(c[0]), d(c[1]), d(c[2]), d(c[3]), d(c[4]), d(c[5])); break;
            case "glFrustum": GLSMMatrices.glFrustum(d(c[0]), d(c[1]), d(c[2]), d(c[3]), d(c[4]), d(c[5])); break;
            default: break;
        }
        return 0L;
    }

    /** The matrix-multiply arrival note: the mirror hooks apply matrices; this counts the raw arrivals. */
    private void noteMatrixMultiplyArrival(GlFn fn) {
        MATRIX_MULTIPLY_ARRIVALS.incrementAndGet();
        if (MATRIX_MULTIPLY_ARRIVALS.get() <= 4L
                && org.soutalab.facet.vulkan.VulkanDiagnostics.enabled()) {
            System.out.println("[Facet] FACET_MULT_MATRIX arrival-only fn=" + fn.name
                    + " mode=" + Lane2StateMirror.current().matrixMode()
                    + " applied=" + MATRIX_MULTIPLY_APPLIED.get()
                    + " site=[" + callSite(8) + "]");
        }
    }

    /**
     * A {@code glGetTexImage} of the bound texture, answered from that texture's mirror by the backend.
     */
    void serveGetTexImage(int target, int level, int format, int type, long address) {
        if (target != 0x0DE1) {
            return;
        }
        long capacity = Long.MAX_VALUE;
        if (this.pixelPackBuffer > 0) {
            ByteBuffer storage = GlsmBufferState.current().storage(this.pixelPackBuffer);
            int logicalSize = storage == null ? 0
                    : BufferStorageRecord.current().logicalSizeOf(this.pixelPackBuffer, storage.capacity());
            if (storage == null || address < 0L || address >= logicalSize) {
                return;
            }
            capacity = logicalSize - address;
            address = MemoryUtil.memAddress(storage) + address;
        }
        Lane2ImmediateRecorder vulkan = vulkanBackend();
        boolean served = vulkan != null && vulkan.facet$getTexImage(NativeTextureBindings.current().texture2d(), level, format, type,
                address, capacity);
        if (!served && getTexImageUnservedLogs < 8) {
            int texture = NativeTextureBindings.current().texture2d();
            // An unserved screenshot read is otherwise invisible: the service names its own gate on
            // its FACET_GET_TEX_IMAGE_REFUSED line, and this line carries the bound name the read was
            // asked for, so the two together say what was bound and why nothing came back. A null
            // backend is the one refusal the service never sees, so it is named here too.
            getTexImageUnservedLogs++;
            System.out.println("[Facet] FACET_GET_TEX_IMAGE_UNSERVED texture=" + texture
                    + " level=" + level + " format=0x" + Integer.toHexString(format)
                    + " type=0x" + Integer.toHexString(type)
                    + (vulkan == null ? " gate=no-vulkan-backend" : ""));
        }
    }

    /** How many unserved {@code glGetTexImage} reads have been logged at this entry. */
    private static int getTexImageUnservedLogs;


    // ---- framebuffer attachment record: split to DirectGlCaptureFramebufferAttachment (#449) ----
    static int framebufferAttachmentLogs;
    static int framebufferDepthAttachmentLogs;
    static int framebufferLevelRefusals;
    static int framebufferLevelRefusalLogs;

    void framebufferTexture2D(int target, int attachment, int textarget, int texture, int level) {
        DirectGlCaptureFramebufferAttachment.framebufferTexture2D(target, attachment, textarget, texture, level);
    }

    static boolean isDepthAttachment(int attachment) {
        return DirectGlCaptureFramebufferAttachment.isDepthAttachment(attachment);
    }

    static int colorAttachmentSlot(int attachment) {
        return DirectGlCaptureFramebufferAttachment.colorAttachmentSlot(attachment);
    }

    /** The transformer's {@code glFramebufferTexture2D} route: files under the bound framebuffer. */
    public static void framebufferTexture2DRoute(int target, int attachment, int textarget, int texture, int level) {
        DirectGlCaptureEntry entry = installed;
        if (entry != null) {
            entry.framebufferTexture2D(target, attachment, textarget, texture, level);
        }
    }

    /**
     * Files a texture attachment arriving through the capture dispatch (the direct
     * routes and the legacy name switch) under the bound framebuffer, exactly as
     * {@link #framebufferTexture2DRoute} does for the transformer route: the GLSM
     * destination executes the attach on the converter side, but the Lane 2
     * registration reads this record for the colour texture, the identity and the
     * chain pair - without it a dispatch-attached framebuffer (VoxelMap's EXT
     * minimap target) registered with no colour texture and its draws and samples
     * never met (item 19).
     */
    static void recordFramebufferTextureAttach(int target, int attachment, int textarget, int texture, int level) {
        DirectGlCaptureEntry entry = installed;
        if (entry != null) {
            entry.framebufferTexture2D(target, attachment, textarget, texture, level);
        }
    }

    /** The transformer's named-framebuffer texture route (the DSA spelling). */
    public static void namedFramebufferTexture(int framebuffer, int attachment, int texture, int level) {
        DirectGlCaptureFramebufferAttachment.namedFramebufferTexture(framebuffer, attachment, texture, level);
    }

    /** The transformer's buffer-binding route: the same seat writes the dispatch makes. */
    public static void bindBufferRoute(int target, int name) {
        DirectGlCaptureEntry entry = installed;
        if (entry != null) entry.bindBuffer(target, name);
        GLSMBuffers.glBindBuffer(target, name);
    }

    /** The transformer's framebuffer-binding route. */
    public static void bindFramebufferRoute(int target, int name) {
        if (!isValidFramebufferTarget(target)) {
            DirectGlExecutor.EXECUTOR.recordError(0x0500);
            return;
        }
        DirectGlCaptureEntry entry = installed;
        if (entry != null) {
            entry.bindFramebuffer(target, name);
        } else {
            FramebufferBindings.current().bind(target, name);
        }
        GLSMFramebuffer.glBindFramebuffer(target, name);
    }

    /**
     * The transformer's texture-binding route: the crossing a raw
     * {@code GL11.glBindTexture} has to make and, until this route existed, did
     * not. The hint recorded the bind in the Native ledger only, so the name
     * never reached the converter: the FFP fragment key read the GLSM unit
     * state, and the draw assembler resolved its samplers from the converter's
     * binding map, which an excursion seeds from the shared register - a
     * register the raw bind never published to either. A fixed-function caller
     * that bound its texture this way (the glprobe checker's upload-then-draw
     * form is the measured case) therefore sampled whatever name an earlier
     * excursion had left in the seed, or nothing.
     * <p>
     * The route writes every ledger the capture dispatch writes, from the one
     * seat: the Native record stays the manager-route form
     * ({@code noteBoundTexture}), because the upload, parameter and copy paths
     * read its last-bound name to file their work under this bind. The GLSM
     * face runs inside a dispatcher excursion, so its outcome publishes back
     * to the register at the excursion's exit - the register being the only
     * channel the next excursion seeds from. The executor's binding map is
     * written beside it when GLSM accepts the bind: the GLSM face is cache-gated,
     * so a rebind of the very name its cache already holds executes nothing
     * there, and without this write the map would keep the excursion's stale
     * seed (and the exit would publish that seed back over the rebind). A bind
     * being recorded into a display list (GL_COMPILE) or refused (proxy target,
     * rejected deferred delete) executes nothing, so the mirrors and map write
     * are skipped there, exactly as the GLSM face skips execution;
     * COMPILE_AND_EXECUTE executes, and the write stands.
     */
    public static void bindTextureRoute(int target, int texture) {
        if (org.soutalab.facet.vulkan.GuiTexTrace.ENABLED) {
            // The GUI texture trace's raw-route seat: before the note below files the name.
            org.soutalab.facet.vulkan.GuiTexTrace.rawBind(target, texture);
        }
        // GLSM owns the acceptance/lifetime decision (proxy target, rejected deferred
        // delete); a refused or GL_COMPILE-recorded bind must not pre-write the Lane 2
        // ledgers or the executor map before the GLSM face has spoken.
        final boolean accepted = GLSMTextures.acceptsTextureBind(target, texture);
        if (!accepted) {
            // Still route the command and refusal through GLSM (display-list record,
            // GL_INVALID_ENUM on proxy); no excursion means no sync may move a mirror.
            GLSMTextures.glBindTexture(target, texture);
            return;
        }
        final boolean execute = DisplayListManager.getRecordMode() != DisplayListManager.RecordMode.COMPILE;
        if (execute) {
            NativeTextureBindings.current().noteBoundTexture(target, texture);
            if (target == 0x0DE1 // GL_TEXTURE_2D
                    && org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
                // In single-table mode the entry adoption (RenderStateTable.syncToHousehold)
                // republishes the table's per-unit names over the Native ledger, so a raw
                // bind the table never heard of was overwritten by the table's older name
                // before the excursion body ran. The table is the state store every route
                // writes in this mode - the manager route writes it in its mixin - so the
                // raw bind lands there too, on the raw route's own active unit, the unit
                // the note above filed the name under (the table holds 16 units; a name
                // on a higher unit has no table slot and the adoption never covered it).
                // The note itself stays before entry: the excursion seeds from the
                // household registers, and a note that lands after the seeding leaves the
                // excursion's draws keyed by the previous bind (measured: GUI icon/widget
                // batches sampling the wrong texture).
                int unit = NativeTextureBindings.current().activeUnit();
                if (unit < 16) {
                    org.soutalab.facet.vulkan.lane2.RenderStateTable.current().bindTexture(unit, texture);
                }
            }
        }
        DirectGlDispatcher.enterLane3();
        try {
            GLSMTextures.glBindTexture(target, texture);
            if (execute) {
                DirectGlExecutor.EXECUTOR.bindTexture(target, texture);
            }
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /**
     * The transformer's active-unit route: the same crossing as
     * {@link #bindTextureRoute}, for the unit selector a raw
     * {@code GL11.glActiveTexture} issues. The Native ledger takes the unit
     * index (its readers add the GL_TEXTURE0 base back, the form the capture
     * dispatch's SEM_ACTIVE_TEXTURE case pins), the GLSM face takes the enum,
     * and for a valid executing call the executor's unit follows inside the
     * excursion - the GLSM face is cache-gated the same way, so reselection
     * of the unit it already holds would otherwise leave the converter
     * working on the seeded unit while the guest's binds land on another.
     * An invalid unit is refused before any mirror or executor write.
     */
    public static void activeTextureRoute(int unit) {
        if (org.soutalab.facet.vulkan.GuiTexTrace.ENABLED) {
            org.soutalab.facet.vulkan.GuiTexTrace.rawUnit(unit - 0x84C0);
        }
        final boolean accepted = GLSMTextures.isValidTextureUnit(unit);
        if (!accepted) {
            // Still route the command and refusal through GLSM (display-list record,
            // GL_INVALID_ENUM); no excursion means no sync may move a mirror.
            GLSMTextures.glActiveTexture(unit);
            return;
        }
        final boolean execute = DisplayListManager.getRecordMode() != DisplayListManager.RecordMode.COMPILE;
        if (execute) {
            NativeTextureBindings.current().activeUnit(unit - 0x84C0);
            if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
                // The table's active unit is the one the entry adoption imposes on the
                // ledger, so a raw unit selection the table never heard of left the two
                // stores pointing at different units and the next routed bind landed on
                // the wrong slot of one of them. The manager route keeps the table's
                // unit current in its mixin; the raw route does the same here (the
                // table holds 16 units; a higher selection has no table seat).
                int index = unit - 0x84C0;
                if (index >= 0 && index < 16) {
                    org.soutalab.facet.vulkan.lane2.RenderStateTable.current().setActiveTextureUnit(index);
                }
            }
        }
        DirectGlDispatcher.enterLane3();
        try {
            GLSMTextures.glActiveTexture(unit);
            if (execute) {
                DirectGlExecutor.EXECUTOR.activeTexture(unit);
            }
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }


    // ---- attribute stacks, ported from the monolith (E4-b2) ----------------------------------
    int attribPushes;
    int attribPops;
    int attribOverflow;
    int attribUnmatchedPops;
    int attribRestoredGroups;
    int attribUnrestoredGroups;
    int attribPartialGroups;
    int lastAttribRestored;
    int lastAttribMask;
    int attribLightingRestores;
    int attribLightingRestoresChanged;
    final it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap attribMasks = new it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap();
    private static final int MAX_ATTRIB_MASKS = 64;
    void noteAttribMask(int mask) {
        // Stored counts are always >= 1, so the primitive map's absent default of 0
        // distinguishes "not seen yet" exactly like the boxed map's null did.
        long previous = this.attribMasks.get(mask);
        if (previous != 0L) {
            this.attribMasks.put(mask, previous + 1L);
        } else if (this.attribMasks.size() < MAX_ATTRIB_MASKS) {
            this.attribMasks.put(mask, 1L);
        }
    }

    // The push/pop logic lives in DirectGlCaptureAttribStacks (issue #449); the counters and
    // the mask census above stay on the entry, where the census and its tests read them.
    public static void pushAttrib(int mask) {
        DirectGlCaptureAttribStacks.pushAttrib(mask);
    }

    public static void popAttrib() {
        DirectGlCaptureAttribStacks.popAttrib();
    }

    public static void pushClientAttrib() {
        DirectGlCaptureAttribStacks.pushClientAttrib();
    }

    public static void popClientAttrib() {
        DirectGlCaptureAttribStacks.popClientAttrib();
    }

    // ---- dispatch helpers -------------------------------------------------------------------

    private static boolean isObject(String name, int id) {
        if ("glIsList".equals(name)) {
            // C3: list names live in the GLSM allocator's space, not the name ledger.
            return GLSMDraws.glIsList(id);
        }
        // Kind-aware where the ledger carries a tag: a name issued as one object
        // family no longer answers true to another family's query (glIsShader of a
        // program name, glIsTexture of a buffer name). An untagged name keeps the
        // monolith's flat answer, unchanged: a name is an object when the shared
        // ledger holds it (or it is a live sync); a buffer name backed by a native
        // geometry buffer counts too.
        GlsmNameLedger ledger = GlsmNameLedger.current();
        GlsmNameLedger.NameKind expected = GlsmNameLedger.kindForQueryName(name);
        if (expected != null) {
            GlsmNameLedger.NameKind actual = ledger.kindOf(id);
            if (actual != GlsmNameLedger.NameKind.UNKNOWN) {
                return actual == expected;
            }
        }
        return ledger.isLive(id) || ledger.isLiveSync(id)
                || ("glIsBuffer".equals(name) && NativeGeometryBuffer.find(id) != null);
    }

    /**
     * Name allocation, ported from the monolith's dispatch: every name comes out of the one
     * shared window ({@link RenderObjectIds}) and is entered in the name ledger, whatever the
     * object kind - the mirrors key on names across kinds, so two windows both starting at 1
     * would hand two different resources the same name. The converter allocates its own ids
     * for calls that arrive transformed; this surface serves the provider's callers.
     * Display-list names are the single exception (C3): they come out of the GLSM display-list
     * allocator, the one space {@code glIsList}/{@code glDeleteLists} also answer from.
     * Registrations carry the object kind the function name implies
     * ({@link GlsmNameLedger#kindForGenerateName}) so the glIs* answers can be
     * kind-aware; the shader/program family seats tag SHADER / PROGRAM explicitly
     * because their names come out of the converter's own id space.
     */
    private static int reserveFreshBufferName() {
        return DirectGlExecutor.EXECUTOR.reserveBufferName();
    }

    private long generate(GlFn fn, long[] c) {
        if (GlsmNameLedger.kindForGenerateName(fn.name) == GlsmNameLedger.NameKind.TEXTURE) {
            // Raw texture generation is the lifetime's retirement point, as it is in
            // GLSMTextures.glGenTextures: the deferred map must not grow unbounded or
            // keep the executor record past the next generated name.
            GLSMTextureLifetime.flushDeferredTextureDeletes();
        }
        if ("glGenLists".equals(fn.name) && fn.args.length == 1) {
            // Display-list names are the one exception to the shared window below (C3, decoders
            // ruling item 25): they live in the GLSM allocator's space - the same space
            // glIsList and glDeleteLists answer from - so generation, query and deletion can
            // never split. The allocator hands out a contiguous range, which Minecraft relies
            // on (RenderGlobal's star lists are base, base+1, base+2). The GLSM seat owns
            // the range ruling: zero generates nothing and returns 0, a negative range
            // records GL_INVALID_VALUE and returns 0.
            int range = (int) c[0];
            return GLSMDraws.glGenLists(range);
        }
        if ("glCreateShaderProgramv".equals(fn.name)) {
            // Scalar-return form whose pointer argument is an INPUT (the shader source
            // strings): the program name is the return value. This seat used to fall
            // through to the array form below, which reads the last pointer as an out[]
            // and wrote the string count's worth of fresh names over the caller's
            // source pointers, returning 0 - the call always failed and corrupted its
            // input. The program family has one id space (family 5), as at the
            // glCreateProgram seat inside the scalar branch.
            int id = GLSMPrograms.glCreateProgram();
            GlsmNameLedger.current().addName(id, GlsmNameLedger.NameKind.PROGRAM);
            return id;
        }
        if (fn.ret == R_INT && fn.args.length <= 1 && lastPointerArg(fn) < 0) {
            // Scalar-return form (glCreateShader, glCreateProgram): the id is the return value.
            int range = 1;
            if ("glCreateShader".equals(fn.name) || "glCreateShaderObjectARB".equals(fn.name)) {
                // The program family has one id space, the converter's (family 5): a name from
                // the shared window would be a second space for the same object.
                int id = GLSMPrograms.glCreateShader((int) c[0]);
                GlsmNameLedger.current().addName(id, GlsmNameLedger.NameKind.SHADER);
                return id;
            }
            if ("glCreateProgram".equals(fn.name) || "glCreateProgramObjectARB".equals(fn.name)) {
                int id = GLSMPrograms.glCreateProgram();
                GlsmNameLedger.current().addName(id, GlsmNameLedger.NameKind.PROGRAM);
                return id;
            }
            GlsmNameLedger.NameKind kind = GlsmNameLedger.kindForGenerateName(fn.name);
            if (kind == GlsmNameLedger.NameKind.BUFFER) {
                int first = 0;
                for (int i = 0; i < range; i++) {
                    int name = reserveFreshBufferName();
                    if (i == 0) first = name;
                    GlsmNameLedger.current().addName(name, kind);
                }
                return first;
            }
            int scalar = RenderObjectIds.reserve(range);
            for (int i = 0; i < range; i++) {
                GlsmNameLedger.current().addName(scalar + i, kind);
            }
            return scalar;
        }
        if (fn.ret == R_LONG) {
            // Sync object (glFenceSync): ids come from the 64-bit space, and ONLY from
            // there. This seat used to also register the truncated int in the name ledger;
            // isObject's isLiveSync branch already answers for a sync, so the int entry
            // only made the type-specific answers (glIsTexture and kin, which read the
            // int set) true for a sync object - and it was never removed on glDeleteSync,
            // leaking the name for the rest of the run.
            long sync = GlsmNameLedger.current().newSync();
            return sync;
        }
        // Array form (glGenTextures, glCreateTextures...): the out[] is the LAST pointer arg; the count is the
        // int immediately before it.
        int outIndex = lastPointerArg(fn);
        if (outIndex < 0) {
            int scalar = RenderObjectIds.reserve(1);
            GlsmNameLedger.current().addName(scalar, GlsmNameLedger.kindForGenerateName(fn.name));
            return scalar;
        }
        long out = c[outIndex];
        if (out == 0L) {
            return 0L;
        }
        int n = countFromArgs(fn, c, outIndex);
        GlsmNameLedger.NameKind kind = GlsmNameLedger.kindForGenerateName(fn.name);
        for (int i = 0; i < n; i++) {
            int name = kind == GlsmNameLedger.NameKind.BUFFER
                    ? reserveFreshBufferName() : RenderObjectIds.reserve(1);
            GlsmNameLedger.current().addName(name, kind);
            MemoryUtil.memPutInt(out + (long) i * 4L, name);
        }
        return 0L;
    }

    private static int lastPointerArg(GlFn fn) {
        for (int i = fn.args.length - 1; i >= 0; i--) {
            if (fn.args[i] == GlFunctionTable.A_PTR) {
                return i;
            }
        }
        return -1;
    }

    /** The count before the out array: the last int arg before the out pointer, or 1 when there is none. */
    private static int countFromArgs(GlFn fn, long[] c, int outIndex) {
        for (int i = outIndex - 1; i >= 0; i--) {
            if (fn.args[i] == GlFunctionTable.A_INT || fn.args[i] == GlFunctionTable.A_UINT) {
                return (int) c[i];
            }
        }
        return 1;
    }

    /**
     * Deletion, ported from the monolith's dispatch: the ledger entry goes, and each kind's
     * records settle with it - textures through {@link #forgetTexture}, buffer storage
     * through {@link #forgetBuffer}, framebuffers through {@link #forgetFramebuffer}, VAO and
     * renderbuffer state through {@link #forgetVertexArray} / {@link #forgetRenderbuffer}
     * (client-array records plus the owning GLSM/executor seats), list ranges through
     * {@link #deleteListsRange}. Program and shader names also retire in the converter
     * (family 5's seat), whose records carry the lowered forms.
     */
    private void delete(GlFn fn, long[] c) {
        String family = coreDeleteName(fn.name);
        if (fn.args.length == 2 && fn.args[0] == GlFunctionTable.A_INT && fn.args[1] == GlFunctionTable.A_PTR) {
            int count = (int) c[0];
            long names = c[1];
            if (names == 0L) {
                return;
            }
            boolean buffers = "glDeleteBuffers".equals(family);
            boolean framebuffers = "glDeleteFramebuffers".equals(family);
            boolean vertexArrays = "glDeleteVertexArrays".equals(family);
            boolean renderbuffers = "glDeleteRenderbuffers".equals(family);
            boolean textures = "glDeleteTextures".equals(family);
            boolean samplers = "glDeleteSamplers".equals(family);
            for (int i = 0; i < count; i++) {
                int name = MemoryUtil.memGetInt(names + (long) i * 4L);
                // Kind-aware: this delete retires only its own family's claim, so a
                // number another family still holds (a shader on a texture's number)
                // keeps its existence answer.
                GlsmNameLedger.current().removeName(name,
                        GlsmNameLedger.kindForDeleteName(fn.name));
                if (vertexArrays) {
                    forgetVertexArray(name);
                }
                if (renderbuffers) {
                    forgetRenderbuffer(name);
                }
                if (textures) {
                    forgetTexture(name);
                }
                if (buffers) {
                    forgetBuffer(name);
                }
                if (framebuffers) {
                    forgetFramebuffer(name);
                }
                if (samplers) {
                    GLSMTextures.glDeleteSamplers(name);
                }
            }
            return;
        }
        if ("glDeleteLists".equals(fn.name)) {
            // Display-list names are a range of their own: glDeleteLists(list, range) retires range names, and each one
            // that this provider compiled owns payload buffers that go with it (#394). The name is retired too, so
            // glIsList answers false afterwards (#395).
            deleteListsRange((int) c[0], (int) c[1]);
            return;
        }
        if (fn.args.length == 1) {
            if (fn.args[0] == GlFunctionTable.A_LONG) {
                GlsmNameLedger.current().removeSync(c[0]);
                GLSMBuffers.glDeleteSync(c[0]);
            } else {
                int name = (int) c[0];
                GlsmNameLedger.current().removeName(name,
                        GlsmNameLedger.kindForDeleteName(fn.name));
                if ("glDeleteBuffers".equals(family)) {
                    forgetBuffer(name);
                }
                if ("glDeleteProgram".equals(family)) {
                    GLSMPrograms.glDeleteProgram(name);
                }
                if ("glDeleteShader".equals(family)) {
                    GLSMPrograms.glDeleteShader(name);
                }
                if ("glDeleteVertexArrays".equals(family)) {
                    forgetVertexArray(name);
                }
                if ("glDeleteRenderbuffers".equals(family)) {
                    forgetRenderbuffer(name);
                }
                if ("glDeleteTextures".equals(family)) {
                    forgetTexture(name);
                }
                if ("glDeleteFramebuffers".equals(family)) {
                    forgetFramebuffer(name);
                }
                if ("glDeleteSamplers".equals(family)) {
                    GLSMTextures.glDeleteSamplers(name);
                }
            }
        }
    }

    /**
     * Retires a buffer's storage and its bindings.
     * <p>
     * Deleting a buffer left the byte store holding its direct memory and the bindings still
     * naming it, so a later {@code glMapBuffer} answered with a pointer into the deleted
     * buffer's storage and every delete-then-create cycle kept another megabyte alive (#386).
     */
    private void forgetBuffer(int name) {
        NativeGeometryBuffer nativeBuffer = NativeGeometryBuffer.find(name);
        if (nativeBuffer != null) nativeBuffer.close();
        if (NativeGeometryBuffer.boundId() == name) NativeGeometryBuffer.unbind();
        GlsmBufferState.current().removeStorage(name);
        BufferStorageRecord.current().forget(name);
        PixelUnpackState.current().forgetFallbackStorage(name);
        if (this.pixelPackBuffer == name) {
            this.pixelPackBuffer = 0;
        }
        if (PixelUnpackState.current().pixelUnpackBuffer() == name) {
            PixelUnpackState.current().pixelUnpackBuffer(0);
        }
        GlsmBufferState.current().unbindName(name);
        GLSMBuffers.glDeleteBuffers(name);
    }

    /** Retires a VAO's client-array, GLSM and executor state. */
    private static void forgetVertexArray(int name) {
        if (name == 0) {
            return;
        }
        GlsmClientArrayState.current().removeAttribs(name);
        if (GlsmClientArrayState.current().boundVertexArray() == name) {
            GlsmClientArrayState.current().bindVertexArray(0);
        }
        GLSMVertexInput.glDeleteVertexArrays(name);
    }

    /** Retires a renderbuffer's client-array, GLSM and executor record and its framebuffer attachments. */
    private static void forgetRenderbuffer(int name) {
        if (name == 0) {
            return;
        }
        GlsmClientArrayState.current().removeRenderbufferSize(name);
        if (GlsmClientArrayState.current().boundRenderbuffer() == name) {
            GlsmClientArrayState.current().bindRenderbuffer(0);
        }
        GLSMFramebuffer.glDeleteRenderbuffers(name);
    }

    /**
     * Settles one texture name through the capture store and GLSM: the capture context drops
     * its records and notifies the renderer; GLSM clears the parameter cache, unbinds and
     * detaches, and defers the executor deletion (flushed by the texture lifetime). The caller
     * has already retired the name ledger claim.
     */
    private static void forgetTexture(int name) {
        if (name == 0) {
            return;
        }
        // The GLSM/executor deletion must run inside a dispatcher excursion so its
        // outcome publishes back to the register and the table at the exit; a route
        // that reaches this seat from outside one (the generic array/scalar delete
        // routes' extension spellings) opens its own here. Nested entries pair with
        // exits at depth and add no second register sync.
        DirectGlDispatcher.enterLane3();
        try {
            CaptureUploadContext.current().deleteTextureRecords(name);
            FramebufferAttachmentTable.current().textureDeleted(name);
            GLSMTextures.glDeleteTextures(name);
            forgetTextureBindings(name);
        } finally {
            DirectGlDispatcher.exitLane3();
        }
    }

    /**
     * Clears the published bindings of a deleted texture name from the single-table
     * household, the register and the executor's binding map. A GL texture delete
     * unbinds the name on every unit, and a stale slot here would be republished by
     * the next {@code syncToHousehold()} (the entry adoption seeds both the register
     * and the native texture ledger from the table), resurrecting the deleted name.
     */
    private static void forgetTextureBindings(int name) {
        org.soutalab.facet.vulkan.lane2.RenderStateTable table =
                org.soutalab.facet.vulkan.lane2.RenderStateTable.current();
        for (int unit = 0; unit < org.soutalab.facet.vulkan.lane2.RenderStateTable.TEXTURE_UNITS; unit++) {
            if (table.boundTextureId(unit) != name) {
                continue;
            }
            table.bindTexture(unit, 0);
            DirectGlExecutor.EXECUTOR.bindTextureUnit(unit, 0);
        }
        org.soutalab.facet.core.state.LightStateRegister register = DirectGlDispatcher.register();
        if (register != null && register.boundTextureId() == name) {
            register.setBoundTextureId(0);
        }
    }

    /** Retires a framebuffer's attachment record and binding, and notifies the backend. */
    private void forgetFramebuffer(int name) {
        if (name == 0) return;
        int color = org.soutalab.facet.vulkan.FramebufferAttachmentTable.current().colorTexture(name);
        Object backend = FacetBackends.current();
        Lane2ImmediateRecorder vulkan = vulkanBackend();
            if (vulkan != null) {
            vulkan.facet$rawFramebufferDeleted(name, color);
        }
        org.soutalab.facet.vulkan.FramebufferAttachmentTable.current().framebufferDeleted(name);
        FramebufferBindings.current().forgetName(name);
        GLSMFramebuffer.glDeleteFramebuffers(name);
    }

    /** Retires a display-list range: the model capture's lists and the names. */
    private void deleteListsRange(int first, int range) {
        VulkanModelQuadCapture.listsDeleted(first, range);
        for (int i = 0; i < range; i++) {
            GlsmNameLedger.current().removeName(first + i);
        }
        GLSMDraws.glDeleteLists(first, range);
    }

    private long zeroAnswer(GlFn fn, long[] c) {
        switch (fn.name) {
            case "glRenderMode": return GLSMDraws.glRenderMode((int) c[0]);
            case "glGetUniformLocation": case "glGetUniformLocationARB":
                return GLSMPrograms.glGetUniformLocation((int) c[0], cString(c[1]));
            case "glGetAttribLocation":
                return GLSMPrograms.glGetAttribLocation((int) c[0], cString(c[1]));
            default: return 0L;
        }
    }

    /** The buffer a target-form call names: the bound buffer, with the pixel and array seats resolved. */
    int boundBuffer(int target) {
        switch (target) {
            case 0x8892: // GL_ARRAY_BUFFER
                return NativeGeometryBuffer.boundId();
            case 0x88EB: // GL_PIXEL_PACK_BUFFER
                return this.pixelPackBuffer;
            case 0x88EC: // GL_PIXEL_UNPACK_BUFFER
                return PixelUnpackState.current().pixelUnpackBuffer();
            default:
                return GlsmBufferState.current().bound(target);
        }
    }

    private int bufferFor(GlFn fn, long[] c) {
        return fn.namedObject ? (int) c[0] : boundBuffer((int) c[0]);
    }

    /** Writes into the storage {@code glBufferData} allocated, which is what the mirrored meshes are read from. */
    private void bufferSubDataFor(int name, long offset, long size, long data) {
        DirectGlCaptureBufferRoutes.bufferSubData(name, offset, size, data);
    }

    private long mapBuffer(GlFn fn, long[] c) {
        boolean range = fn.args.length == 4;
        return DirectGlCaptureBufferRoutes.mapBuffer(bufferFor(fn, c), range,
                range ? c[1] : 0L, range ? c[2] : 0L, (int) (range ? c[3] : 0L));
    }

    private long unmapBuffer(GlFn fn, long[] c) {
        // The owner's unmap is BufferStorageRecord.unmap, whose own branch is the
        // one this dispatch used to duplicate: a mirror name (no native buffer)
        // records the unmap as its only observable flush point (generation +
        // full-range dirty, shadow-diff-sync ruling, 2026-12-01), and a native
        // buffer unmaps directly. Both doors therefore answer identically.
        return DirectGlCaptureBufferRoutes.unmapBuffer(bufferFor(fn, c)) ? 1L : 0L;
    }

    private void bufferData(GlFn fn, long[] c) {
        // The capture-span census takes its call-time copy before any Facet
        // read of the payload, so its image is the guest's bytes at the call
        // itself (DIAG-R287-B-LEG section 6's prescription).
        if (CaptureSpanDump.enabled()) {
            CaptureSpanDump.noteBufferData(bufferFor(fn, c), c[1], c[2]);
        }
        // The seat producer first: the byte store and logical size the mirrors read.
        BufferStorageRecord.current().bufferDataFor(bufferFor(fn, c), c[1], c[2]);
        int target = (int) c[0];
        long size = c[1];
        long data = c[2];
        int usage = (int) c[3];
        if (fn.namedObject) {
            if (data != 0L) {
                GLSMBuffers.glNamedBufferData(target, bytes(data, (int) Math.min(size, Integer.MAX_VALUE - 8)), usage);
            } else {
                GLSMBuffers.glNamedBufferData(target, size, usage);
            }
        } else {
            GLSMBuffers.nglBufferData(target, size, data, usage);
        }
    }

    private void statusAnswer(GlFn fn, long[] c) {
        if (fn.name.equals("glGetFramebufferAttachmentParameteriv")
                || fn.name.equals("glGetFramebufferAttachmentParameterivEXT")
                || fn.name.equals("glGetFramebufferAttachmentParameterivARB")
                || fn.name.equals("glGetNamedFramebufferAttachmentParameteriv")) {
            // (target-or-fbo, attachment, pname, params*) - the one status row whose out slot is c[3].
            // Answered from the attachment table, as the shipped stub answered it: a colour
            // attachment the game itself reported reads back with its texture.
            if (c[3] != 0L) {
                MemoryUtil.memPutInt(c[3], framebufferAttachmentAnswer(
                        fn.name.startsWith("glGetNamed"), (int) c[0], (int) c[1], (int) c[2]));
            }
            return;
        }
        if (fn.name.startsWith("glGetTexLevelParameter")) {
            // (target, level, pname, params*) - the one status row whose out slot is c[3] besides
            // the framebuffer-attachment one above. The generic arm below would write through
            // c[2], which here holds the pname itself. The answer is the recorded level parameter
            // of the texture the target resolves to, as the shipped stub answered it.
            if (c[3] != 0L) {
                int value = DirectGlCaptureTexLevelQuery.texLevelParam((int) c[0], (int) c[1], (int) c[2]);
                if (fn.name.endsWith("fv")) {
                    MemoryUtil.memPutFloat(c[3], value);
                } else {
                    MemoryUtil.memPutInt(c[3], value);
                }
            }
            return;
        }
        if (fn.name.equals("glGetPointerv")) {
            // (pname, params*) - the one status row whose out slot is c[1].
            // The generic arm below would read c[2] as the out pointer and
            // drop the call silently: no answer written, no error recorded
            // for an undefined pname. The GLSM seat owns the validation; a
            // refused pname writes nothing, a defined one writes its
            // address (0 when no pointer is installed).
            long address = GLSMVertexInput.glGetPointerv((int) c[0]);
            if (address >= 0L && c[1] != 0L) {
                MemoryUtil.memPutLong(c[1], address);
            }
            return;
        }
        long out = c[2];
        if (out == 0L) {
            return;
        }
        int obj = (int) c[0];
        int pname = (int) c[1];
        switch (fn.name) {
            case "glGetProgramiv":
                MemoryUtil.memPutInt(out, GLSMPrograms.glGetProgrami(obj, pname));
                return;
            case "glGetShaderiv":
                MemoryUtil.memPutInt(out, GLSMPrograms.glGetShaderi(obj, pname));
                return;
            case "glGetObjectParameterivARB": case "glGetObjectParameteriARB":
                GLSMPrograms.glGetObjectParameterARB(obj, pname, MemoryUtil.memIntBuffer(out, 1));
                return;
            case "glGetFramebufferParameteriv":
                MemoryUtil.memPutInt(out, GLSMFramebuffer.glGetFramebufferParameteri(obj, pname));
                return;
            case "glGetNamedFramebufferParameteriv":
                MemoryUtil.memPutInt(out, GLSMFramebuffer.glGetNamedFramebufferParameteri(obj, pname));
                return;
            case "glGetBufferParameteriv": case "glGetBufferParameterivARB":
                MemoryUtil.memPutInt(out, bufferParameterAnswer(obj, pname));
                return;
            case "glGetVertexAttribiv":
                getVertexAttribiv(obj, pname, out);
                return;
            case "glGetVertexAttribPointerv":
                getVertexAttribPointer(obj, pname, out);
                return;
            case "glGetTextureParameteriv":
            case "glGetTextureParameterfv":
            case "glGetTextureParameterIiv":
            case "glGetTextureParameterIuiv":
                DirectGlCaptureQueryRouter.getTextureParameter(fn.name, obj, pname, out);
                return;
            case "glGetTexParameteriv":
            case "glGetTexParameterfv":
            case "glGetTexParameterIiv":
            case "glGetTexParameterIuiv":
                if (pname == 0x1004) { // GL_TEXTURE_BORDER_COLOR - four components
                    getTexParameter(fn.name, obj, pname, out);
                } else if (fn.name.endsWith("fv")) {
                    MemoryUtil.memPutFloat(out, GLSMTextures.glGetTexParameterf(obj, pname));
                } else {
                    MemoryUtil.memPutInt(out, GLSMTextures.glGetTexParameteri(obj, pname));
                }
                return;
            case "glGetSamplerParameteriv": case "glGetSamplerParameterIiv": case "glGetSamplerParameterIuiv":
                if (pname == 0x1004) {
                    int[] v = GLSMTextures.facet$getSamplerBorderColorIScratch(obj);
                    for (int i = 0; i < 4; i++) MemoryUtil.memPutInt(out + 4L * i, v[i]);
                } else {
                    MemoryUtil.memPutInt(out, GLSMTextures.glGetSamplerParameteri(obj, pname));
                }
                return;
            case "glGetSamplerParameterfv":
                if (pname == 0x1004) {
                    float[] v = GLSMTextures.facet$getSamplerBorderColorScratch(obj);
                    for (int i = 0; i < 4; i++) MemoryUtil.memPutFloat(out + 4L * i, v[i]);
                } else {
                    MemoryUtil.memPutFloat(out, GLSMTextures.glGetSamplerParameterf(obj, pname));
                }
                return;
            case "glGetQueryObjectiv":
                MemoryUtil.memPutInt(out, GLSMQueries.glGetQueryObjecti(obj, pname));
                return;
            case "glGetActiveUniform":
                GLSMPrograms.glGetActiveUniform(obj, (int) c[1],
                        c[3] == 0L ? null : MemoryUtil.memIntBuffer(c[3], 1),
                        c[4] == 0L ? null : MemoryUtil.memIntBuffer(c[4], 1),
                        c[5] == 0L ? null : MemoryUtil.memIntBuffer(c[5], 1),
                        c[6] == 0L ? null : MemoryUtil.memByteBuffer(c[6], (int) c[2]));
                return;
            case "glGetActiveAttrib":
                GLSMPrograms.glGetActiveAttrib(obj, (int) c[1],
                        c[3] == 0L ? null : MemoryUtil.memIntBuffer(c[3], 1),
                        c[4] == 0L ? null : MemoryUtil.memIntBuffer(c[4], 1),
                        c[5] == 0L ? null : MemoryUtil.memIntBuffer(c[5], 1),
                        c[6] == 0L ? null : MemoryUtil.memByteBuffer(c[6], (int) c[2]));
                return;
            case "glGetAttachedShaders": case "glGetAttachedObjectsARB":
                GLSMPrograms.glGetAttachedShaders(obj,
                        c[2] == 0L ? null : MemoryUtil.memIntBuffer(c[2], 1),
                        c[3] == 0L ? null : MemoryUtil.memIntBuffer(c[3], 64));
                return;
            default:
                MemoryUtil.memPutInt(out, 0);
        }
    }

    /**
     * The dispatch's buffer-parameter answer. GL_BUFFER_SIZE comes from the record seat
     * this dispatch's own bufferData writes ({@link BufferStorageRecord} / the native
     * buffer), as the named route already answers it: the executor's record is blind to
     * natively bound buffers, so a raw glBufferData against one answered 0 there. Other
     * parameters stay with the executor's record.
     */
    private int bufferParameterAnswer(int target, int pname) {
        if (pname != 0x8764) { // GL_BUFFER_SIZE
            return GLSMBuffers.glGetBufferParameteri(target, pname);
        }
        int name = boundBuffer(target);
        if (name == 0) {
            return 0;
        }
        return (int) DirectGlCaptureBufferQuery.bufferSize(name);
    }

    private void infoLogAnswer(GlFn fn, long[] c) {
        String log;
        switch (fn.name) {
            case "glGetShaderInfoLog":
                log = GLSMPrograms.glGetShaderInfoLog((int) c[0]);
                break;
            case "glGetProgramInfoLog":
                log = GLSMPrograms.glGetProgramInfoLog((int) c[0]);
                break;
            case "glGetShaderSource": case "glGetShaderSourceARB":
                log = GLSMPrograms.glGetShaderSource((int) c[0]);
                break;
            default:
                log = GLSMPrograms.glGetProgramInfoLog((int) c[0]);
                break;
        }
        writeLog(c[1], c[2], c[3], log == null ? "" : log);
    }

    /** Writes an info log in GL shape: ASCII bytes, a NUL when room remains, and the byte count (sans NUL). */
    private static void writeLog(long bufSize, long lengthPtr, long logPtr, String log) {
        int capacity = (int) bufSize;
        byte[] ascii = log.getBytes(StandardCharsets.US_ASCII);
        int written = Math.min(ascii.length, Math.max(0, capacity - 1));
        if (logPtr != 0L && capacity > 0) {
            ByteBuffer target = MemoryUtil.memByteBuffer(logPtr, capacity);
            target.put(ascii, 0, written);
            if (written < capacity) {
                target.put((byte) 0);
            }
        }
        if (lengthPtr != 0L) {
            MemoryUtil.memPutInt(lengthPtr, written);
        }
    }


    // ---- duty 3: the glGet* composite router --------------------------------------------------
    //
    // Ported from the monolith's GlStateQueries with the monolith removed: each pname is
    // answered by the seat that owns the record - the raster seat, the texture bindings, the
    // buffer state, the HAL framebuffer seats, the backend's mirrors, the Lane 2 register -
    // and no pname falls through to a bulk zero. The static forms are the hint doors' surface:
    // the same router answers the transformer's LWJGL3 query natives.

    /** {@return the scalar answer for a tracked pname}, or {@link Integer#MIN_VALUE} when untracked. */
    public static int getInteger(int pname) {
        return DirectGlCaptureQueryRouter.getInteger(pname);
    }

    /**
     * The indexed half of the router, for LWJGL3's replaced {@code glGetIntegeri_v} /
     * {@code glGetInteger64i_v} natives.
     */
    public static int getIntegerIndexed(int pname, int index) {
        return DirectGlCaptureQueryRouter.getIntegerIndexed(pname, index);
    }

    /**
     * Answers tracked integer state for LWJGL3's replaced native query.
     *
     * @return whether the pname was answered
     */
    public static boolean getIntegers(int pname, long out) {
        return DirectGlCaptureQueryRouter.getIntegers(pname, out);
    }

    /** The same float router for LWJGL3's replaced native query. */
    public static void getFloats(int pname, long out, boolean asDouble) {
        DirectGlCaptureQueryRouter.getFloats(pname, out, asDouble);
    }

    /** {@return whether the boolean query was answered}; the caller's buffer receives one byte per component. */
    public static boolean getBooleans(int pname, long out) {
        return DirectGlCaptureQueryRouter.getBooleans(pname, out);
    }

    /** {@return the value a texture parameter query answers}: the record, or GL's initial state. */
    public static int textureParameterValue(int textureName, int pname) {
        return DirectGlCaptureQueryRouter.textureParameterValue(textureName, pname);
    }

    /** The buffer-object query for the transformer's natives: GL_BUFFER_SIZE, everything else 0. */
    public static void getBufferParameter(String name, int target, int pname, long out) {
        DirectGlCaptureQueryRouter.getBufferParameter(name, target, pname, out);
    }

    /** The non-DSA tex-parameter query for the transformer's natives: (target, pname, out). */
    public static void getTexParameter(String name, int target, int paramPname, long out) {
        DirectGlCaptureQueryRouter.getTexParameter(name, target, paramPname, out);
    }

    /** The DSA tex-parameter query for the transformer's natives: (texture, pname, out). */
    public static void getTextureParameter(String name, int textureName, int paramPname, long out) {
        DirectGlCaptureQueryRouter.getTextureParameter(name, textureName, paramPname, out);
    }

    /**
     * R-287 bundle 3 (DESIGN-R287-RESIDUAL-BY-NEON-2026-12-03 §3.4 Rx 2): under
     * {@code GL_ZERO_TO_ONE} a guest that replaces {@code gluPerspective} with
     * its own reversed-Z matrix (FP2's {@code MatrixHelper.reversedZ}, a raw
     * {@code glMultMatrix}) has no mixin owner feeding the Lane 2 mirror - the
     * one-owner rule above leaves the mirror holding the forward matrix
     * {@code applyDerivedProjection} wrote, and the guest reads that forward
     * matrix back through {@code glGetFloat(GL_PROJECTION_MATRIX)}. So while
     * ZERO_TO_ONE is in force and the active mode is GL_PROJECTION, the raw
     * multiply/load is applied to the Lane 2 mirror as well. The
     * GluProjectionMixin guard keeps a real {@code gluPerspective} call (whose
     * HEAD hook already fed the mirror) from being applied twice. In forward
     * mode and for MODELVIEW/TEXTURE nothing changes.
     */
    /**
     * The one shared conversion scratch for the double form of
     * {@link #propagateMatrixToLane2Mirror}: refilled from the guest's double
     * buffer on every call and consumed synchronously by the mirror's
     * {@code loadMatrix}/{@code multiplyMatrix}, which copy the sixteen floats
     * into their own stacks on both the table and non-table paths and never
     * retain the argument. The GL dispatch that reaches this seat is confined
     * to the render thread, and neither consumer re-enters this conversion, so
     * one static scratch is safe and removes one {@code float[16]} allocation
     * per mirrored double matrix call.
     */
    private static final float[] MATRIX_MIRROR_DOUBLE_SCRATCH = new float[16];

    /** {@return the shared scratch refilled with {@code doubles} narrowed to floats}. */
    static float[] facet$matrixMirrorDoubleScratch(java.nio.DoubleBuffer doubles) {
        for (int i = 0; i < 16; i++) {
            MATRIX_MIRROR_DOUBLE_SCRATCH[i] = (float) doubles.get(i);
        }
        return MATRIX_MIRROR_DOUBLE_SCRATCH;
    }

    private static void propagateMatrixToLane2Mirror(GlFn fn, long address, boolean load) {
        if (org.soutalab.facet.vulkan.ClipControlState.current().depthMode()
                != org.soutalab.facet.vulkan.ClipControlState.ZERO_TO_ONE) {
            return;
        }
        Lane2StateMirror mirror = Lane2StateMirror.current();
        if (mirror.matrixMode() != 0x1701 || Boolean.TRUE.equals(Lane2StateMirror.GLU_PERSPECTIVE_ACTIVE.get())) {
            return;
        }
        if (fn.name.endsWith("d")) {
            float[] floats = facet$matrixMirrorDoubleScratch(MemoryUtil.memDoubleBuffer(address, 16));
            if (load) {
                mirror.immediate().loadMatrix(floats);
            } else {
                mirror.immediate().multiplyMatrix(floats);
            }
        } else if (load) {
            mirror.immediate().loadMatrixBuffer(MemoryUtil.memFloatBuffer(address, 16));
        } else {
            mirror.immediate().multiplyMatrixBuffer(MemoryUtil.memFloatBuffer(address, 16));
        }
    }


    /**
     * The tex-image producer the dispatch lands on. The 2D form files the upload with
     * the capture store (family 3, seat B). The 1D and 3D forms take the converter
     * route instead, with their own argument slots: the capture store is a 2D mirror
     * whose slot reading assumes the 2D layout (it read a 1D call's border as its
     * height and a 3D call's depth as its border), and a volume has no place in it -
     * so these two branch to the GLSM door the transformed callers already use, which
     * is also the only road to the sink's sampled images.
     */
    private void texImagePixels(GlFn fn, long[] c) {
        if ("glTexImage1D".equals(fn.name)) {
            GLSMTextures.glTexImage1D((int) c[0], (int) c[1], (int) c[2], (int) c[3], (int) c[4],
                    (int) c[5], (int) c[6],
                    uploadPixels(c[7], texBytes((int) c[5], (int) c[6], (int) c[3], 1)));
            return;
        }
        if ("glTexImage3D".equals(fn.name)) {
            GLSMTextures.glTexImage3D((int) c[0], (int) c[1], (int) c[2], (int) c[3], (int) c[4],
                    (int) c[5], (int) c[6], (int) c[7], (int) c[8],
                    uploadPixels(c[9], texBytes((int) c[7], (int) c[8], (int) c[3], (int) c[4])
                            * Math.max(1, (int) c[5])));
            return;
        }
        VulkanTextureRegistry.captureStore().texImagePixels(CaptureUploadContext.current(), fn.name, c);
    }

    private void callLists(long[] c) {
        GLSMDraws.glCallLists((int) c[0], (int) c[1], c[2]);
    }

    /**
     * C2(b) (DECODERS ruling, ruling item 25 section 3.2): with no VBO bound, a raw client
     * pointer resolves against the owned range the game published for this draw
     * ({@link ClientArrayRange}) into a direct buffer over exactly the readable remainder
     * (native byte order, position 0), so the {@code GLSMVertexInput} ByteBuffer overload
     * stores it as the VAO's client pointer. Unregistered or out-of-range addresses resolve
     * to null and keep the VBO-offset path unchanged: the buffer is only ever built over the
     * range the game's own publication vouched for, never over unverified memory.
     */
    static ByteBuffer resolveClientArrayPointer(long pointer) {
        if (pointer == 0L || GLStateManager.getBoundVBO() != 0) {
            return null;
        }
        // #1822 next88: the range is read synchronously below and never
        // retained, so the peek goes through the allocation-free slot view
        // instead of the copying peekPublished().
        final long[] range = ClientArrayRange.facet$peekPublishedSlot();
        if (range == null || !ClientArrayRange.covers(range[0], range[1], pointer, 1)) {
            return null;
        }
        final long remaining = range[0] + range[1] - pointer;
        if (remaining <= 0L || remaining > Integer.MAX_VALUE) {
            return null;
        }
        return MemoryUtil.memByteBuffer(pointer, (int) remaining);
    }

    private void vertexPointer(GlFn fn, long[] c) {
        switch (fn.name) {
            case "glVertexPointer": {
                recordVertexPointer((int) c[0], (int) c[1], (int) c[2], c[3]);
                final ByteBuffer client = resolveClientArrayPointer(c[3]);
                if (client != null) {
                    GLSMVertexInput.glVertexPointer((int) c[0], (int) c[1], (int) c[2], client);
                } else {
                    GLSMVertexInput.glVertexPointer((int) c[0], (int) c[1], (int) c[2], c[3]);
                }
                break;
            }
            case "glNormalPointer": {
                GlsmClientArrayState.current().setClientPointer(0x8075, 3, (int) c[0], (int) c[1], c[2],
                        NativeGeometryBuffer.boundId());
                final ByteBuffer client = resolveClientArrayPointer(c[2]);
                if (client != null) {
                    GLSMVertexInput.glNormalPointer((int) c[0], (int) c[1], client);
                } else {
                    GLSMVertexInput.glNormalPointer((int) c[0], (int) c[1], c[2]);
                }
                break;
            }
            case "glColorPointer": {
                GlsmClientArrayState.current().setClientPointer(0x8076, (int) c[0], (int) c[1], (int) c[2], c[3],
                        NativeGeometryBuffer.boundId());
                final ByteBuffer client = resolveClientArrayPointer(c[3]);
                if (client != null) {
                    GLSMVertexInput.glColorPointer((int) c[0], (int) c[1], (int) c[2], client);
                } else {
                    GLSMVertexInput.glColorPointer((int) c[0], (int) c[1], (int) c[2], c[3]);
                }
                break;
            }
            case "glTexCoordPointer": {
                GlsmClientArrayState.current().setClientPointer(0x8078, (int) c[0], (int) c[1], (int) c[2], c[3],
                        NativeGeometryBuffer.boundId());
                final ByteBuffer client = resolveClientArrayPointer(c[3]);
                if (client != null) {
                    GLSMVertexInput.glTexCoordPointer((int) c[0], (int) c[1], (int) c[2], client);
                } else {
                    GLSMVertexInput.glTexCoordPointer((int) c[0], (int) c[1], (int) c[2], c[3]);
                }
                break;
            }
            default:
                break;
        }
    }

    /**
     * The legacy vertex pointer's two records of one fact (the Hint door keeps both): the
     * client-pointer record the draw decode reads, and attribute 0's per-VAO record the
     * attrib queries read. Neither may drift from the other.
     */
    private static void recordVertexPointer(int size, int type, int stride, long pointer) {
        GlsmClientArrayState.Pointer vertex = GlsmClientArrayState.current().clientPointer(0x8074, true);
        vertex.size = size;
        vertex.type = type;
        vertex.stride = stride;
        vertex.offset = pointer;
        vertex.normalized = false;
        vertex.integer = false;
        GlsmClientArrayState.VaoAttrib attrib = GlsmClientArrayState.current().boundAttribs()[0];
        attrib.size = size;
        attrib.type = type;
        attrib.stride = stride;
        attrib.offset = pointer;
        attrib.normalized = false;
        attrib.integer = false;
        attrib.pointerSet = true;
        attrib.buffer = NativeGeometryBuffer.boundId();
    }

    /** Attribute 0's per-VAO record is the live legacy pointer after a VAO swap: mirror it back. */
    private static void syncVertexPointerRecord() {
        GlsmClientArrayState.VaoAttrib attrib = GlsmClientArrayState.current().boundAttribs()[0];
        GlsmClientArrayState.Pointer vertex = GlsmClientArrayState.current().clientPointer(0x8074, true);
        vertex.size = attrib.size;
        vertex.type = attrib.type;
        vertex.stride = attrib.stride;
        vertex.offset = attrib.offset;
        vertex.normalized = attrib.normalized;
        vertex.integer = attrib.integer;
    }

    /** The generic attribute pointer's per-VAO record (the Hint door writes the same fields). */
    static void recordVertexAttribPointer(int index, int size, int type, boolean normalized,
            int stride, long pointer) {
        if (index < 0 || index >= GlsmClientArrayState.MAX_VERTEX_ATTRIBS) {
            return;
        }
        GlsmClientArrayState.VaoAttrib attrib = GlsmClientArrayState.current().boundAttribs()[index];
        attrib.size = size;
        attrib.type = type;
        attrib.stride = stride;
        attrib.offset = pointer;
        attrib.normalized = normalized;
        attrib.integer = false;
        attrib.pointerSet = true;
        attrib.buffer = NativeGeometryBuffer.boundId();
        if (index == 0) {
            syncVertexPointerRecord();
        }
    }

    /** The generic attribute enable's per-VAO record; index 0 also feeds the capability record. */
    static void recordVertexAttribEnabled(int index, boolean enabled) {
        if (index >= 0 && index < GlsmClientArrayState.MAX_VERTEX_ATTRIBS) {
            GlsmClientArrayState.current().boundAttribs()[index].enabled = enabled;
        }
        if (index == 0) {
            setCapability(0x8622, enabled);
        }
    }

    // ---- the SEM_NOOP name router (DirectGlCaptureNoopRouter, #449) ---------------------------

    /**
     * {@return whether the converter implements the named entry point, in the conservative sense
     * the mod-profile contract may rely on: the name is registered in the function table with a
     * substantive semantics, or it carries a direct route. A SEM_NOOP row the legacy name switch
     * mirrors into state is deliberately not claimed here - the predicate may under-claim, never
     * over-claim, because a profile's required set is checked against it before the profile may
     * fire.
     */
    public static boolean isImplemented(String name) {
        Integer id = DirectGlCaptureFunctionTable.ids().get(name);
        if (id == null) {
            return false;
        }
        GlFn row = DirectGlCaptureFunctionTable.table().get(id.intValue());
        return row.semantics != SEM_NOOP || DirectGlCaptureNoopRouter.hasDirectRoute(name);
    }

    private long routeNoopByName(GlFn fn, long[] c) {
        return DirectGlCaptureNoopRouter.route(this, fn, c);
    }

    /** Returns how many unimplemented {@code SEM_NOOP} calls arrived for {@code name}. */
    public static long unimplementedNoopArrivals(String name) {
        return DirectGlCaptureNoopRouter.unimplementedNoopArrivals(name);
    }

}
