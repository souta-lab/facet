package org.soutalab.facet.core;

/**
 * The GL-less window hint, in its own class so the transformer can call it without loading the target's classes.
 * <p>
 * Measured 2026-10-15: the mixin that used to do this cannot be relied on. In the 268-mod E2E pack RandomPatches'
 * tweak initialisation defines {@code org.lwjgl.opengl.Display} at 8.975 s (leg {@code gv-e2e-268-xlog},
 * {@code -Xlog:class+load=info}), while Mixin prepares its configurations - both the JSON lists and the plugin's
 * {@code getMixins()} list - in one deferred pass that runs at 9.837 s. A mixin registered after its target class
 * is defined can never apply, so the stub was never installed and the window was created with a real GL 4.6
 * context.
 * <p>
 * The transformer chain has no such race: it is registered when the coremod loads, before any of this. The call
 * below is placed immediately before {@code GLFW.glfwCreateWindow} in {@code Display.create}, which is after
 * {@code glfwInit} (GLFW only permits the init-related calls before it, and {@code glfwInit} resets window hints to
 * their defaults) and before the window exists. It is idempotent and does nothing when GL-less is opted out.
 */
public final class FacetGllessHint {
    private static boolean applied;

    /** Instrument lines already printed, by their own key: the once-only state lives here, not in system properties. */
    private static final java.util.Set<String> NOTED_ONCE = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static void noteHintOnce(String key, String line) {
        if (!NOTED_ONCE.add(key)) return;
        System.out.println(line);
    }

    private FacetGllessHint() {
    }

    // ---- FACET_CAPS_PROBE (IMGUNIT-DESIGN-2026-11-17 section 1.3) --------------------------------------------
    // One-shot per surface: the first time this hint answers a glGetIntegerv, print the four capability flags the
    // image-unit verdict reads - OpenGL33 / OpenGL42 / GL_ARB_shader_image_load_store /
    // GL_EXT_shader_image_load_store - from BOTH capabilities objects a consumer can hold: LWJGL3's
    // GL.getCapabilities() and LWJGL2's GLContext.getCapabilities() (the object GLSM's GLStateManager.preInit
    // takes). Reflection only, and never throws: a surface whose capabilities do not exist yet is retried on a
    // later call, and a surface that cannot be read at all reports itself unavailable once instead of failing
    // the query it rode in on.
    private static boolean probingCaps;
    private static volatile boolean capsProbeAllDone;
    private static volatile boolean voxelMapAbsent;
    private static Class<?> voxelMapGlUtilsClass;

    static void noteCapsProbe() {
        if (vanillaFramebufferDepth > 0 && NOTED_ONCE.add("FACET_VOXEL_FBO_DEPTH")) {
            System.out.println("[Facet] FACET_VOXEL_FBO_DEPTH vanillaDepth=" + vanillaFramebufferDepth
                    + " (a probe found the vanilla bracket depth non-zero)");
        }
        if (capsProbeAllDone || probingCaps) {
            return;
        }
        probingCaps = true;
        try {
            boolean lwjgl3 = probeCapabilities("lwjgl3", "org.lwjgl.opengl.GL", "getCapabilities");
            boolean lwjgl2 = probeCapabilities("lwjgl2", "org.lwjgl.opengl.GLContext", "getCapabilities")
                    || probeCapabilities("lwjgl2", "org.lwjglx.opengl.GLContext", "getCapabilities");
            noteVoxelMapFboState();
            if (lwjgl3 && lwjgl2 && (voxelMapAbsent || NOTED_ONCE.contains("FACET_VOXEL_FBO"))) {
                capsProbeAllDone = true;
            }
        } finally {
            probingCaps = false;
        }
    }

    private static boolean probeCapabilities(String surface, String holderClass, String getter) {
        String key = "FACET_CAPS_PROBE." + surface;
        if (NOTED_ONCE.contains(key)) {
            return true;
        }
        Object caps;
        try {
            Class<?> holder = Class.forName(holderClass, false, FacetGllessHint.class.getClassLoader());
            caps = holder.getMethod(getter).invoke(null);
        } catch (Throwable unavailable) {
            return false; // not created yet (or no such surface in this JVM): a later query retries
        }
        if (caps == null) {
            return false;
        }
        if (!NOTED_ONCE.add(key)) return true;
        StringBuilder line = new StringBuilder("[Facet] FACET_CAPS_PROBE surface=").append(surface)
                .append(" caps=").append(caps.getClass().getName());
        for (String flag : new String[] {"OpenGL33", "OpenGL42", "GL_ARB_shader_image_load_store",
                "GL_EXT_shader_image_load_store", "OpenGL14", "GL_EXT_framebuffer_object",
                "GL_ARB_framebuffer_object"}) {
            line.append(' ').append(flag).append('=').append(capabilityFlag(caps, flag));
        }
        System.out.println(line.toString());
        return true;
    }

    /**
     * One-shot read of VoxelMap's GLUtils statics (item 19): the mod freezes
     * {@code fboEnabled} at class load from the LWJGL2 capabilities, and whether
     * that read saw the advertised framebuffer-object flag - and which texture
     * name its FBO holds - decides which render path the minimap takes. Absent
     * mod, absent fields and a not-yet-loaded class all stay silent.
     */
    private static void noteVoxelMapFboState() {
        if (voxelMapAbsent || NOTED_ONCE.contains("FACET_VOXEL_FBO")) return;
        try {
            Class<?> glUtils = voxelMapGlUtilsClass;
            if (glUtils == null) {
                try {
                    glUtils = Class.forName("com.mamiyaotaru.voxelmap.util.GLUtils", false,
                            FacetGllessHint.class.getClassLoader());
                    voxelMapGlUtilsClass = glUtils;
                } catch (ClassNotFoundException absent) {
                    voxelMapAbsent = true;
                    return;
                }
            }
            // An uninitialised class reads as all-default: only a state the class
            // initializer or setupFBO could have written (a flag up, or a name
            // allocated) is a state worth printing, and only it consumes the note.
            boolean initialized = false;
            try {
                initialized = glUtils.getField("fboTextureID").getInt(null) != 0;
            } catch (Throwable ignored) {
            }
            if (!initialized) return;
            if (!NOTED_ONCE.add("FACET_VOXEL_FBO")) return;
            StringBuilder line = new StringBuilder("[Facet] FACET_VOXEL_FBO");
            for (String field : new String[] {"fboEnabled", "openGL14Enabled", "hasAlphaBits"}) {
                try {
                    line.append(' ').append(field).append('=')
                            .append(glUtils.getField(field).getBoolean(null));
                } catch (Throwable unreadable) {
                    line.append(' ').append(field).append("=unreadable");
                }
            }
            for (String field : new String[] {"fboID", "fboTextureID"}) {
                try {
                    line.append(' ').append(field).append('=')
                            .append(glUtils.getField(field).getInt(null));
                } catch (Throwable unreadable) {
                    line.append(' ').append(field).append("=unreadable");
                }
            }
            line.append(" vanillaDepth=").append(vanillaFramebufferDepth);
            System.out.println(line.toString());
            if (vanillaFramebufferDepth > 0 && NOTED_ONCE.add("FACET_VOXEL_FBO_DEPTH")) {
                System.out.println("[Facet] FACET_VOXEL_FBO_DEPTH vanillaDepth=" + vanillaFramebufferDepth
                        + " (a later probe found the vanilla bracket depth non-zero)");
            }
        } catch (Throwable absent) {
            // no VoxelMap in this run
        }
    }

    private static String capabilityFlag(Object caps, String field) {
        try {
            return String.valueOf(caps.getClass().getField(field).getBoolean(caps));
        } catch (Throwable unreadable) {
            return "unreadable";
        }
    }


    /** {@return whether this host carries the SDL3 LWJGL binding}, which only the 0.7 generation does. */
    private static boolean sdl3Present() {
        try {
            Class.forName("org.lwjgl.sdl.SDL", false, FacetGllessHint.class.getClassLoader());
            return true;
        } catch (Throwable absent) {
            return false;
        }
    }

    /**
     * Writes {@code count} fresh non-zero names into the caller's buffer, for the array forms of the generators
     * ({@code glGenTextures(int n, IntBuffer)}, {@code glGenBuffers}, {@code glGenFramebuffers} and the rest).
     * <p>
     * The array forms differ from the single-id ones in a way that makes them safe to answer here: the count is an
     * argument, so the number of bytes the caller allocated is known from the signature, unlike the query functions
     * where only the caller knows. A no-op would leave the buffer as it was - for LWJGL's own wrappers that is a
     * zeroed stack buffer, so every caller would receive texture, buffer and framebuffer name 0, which is exactly the
     * "no object" answer that makes correct callers fail (measured on {@code glGenLists} in the 268-mod pack).
     */
    public static void glGenNames(int count, long out) {
        if (out == 0L || count <= 0) {
            return;
        }
        for (int i = 0; i < count; i++) {
            org.lwjgl.system.MemoryUtil.memPutInt(out + (long) i * 4L, glGenName());
        }
    }

    /**
     * The kind-aware form of the array generators, for the families the name ledger
     * classifies (textures, buffers, framebuffers and the rest of
     * {@code GlsmNameLedger.kindForGenerateName}'s table). The transformer rewrites a
     * classified generator to this entry carrying the kind constant of the function it
     * rewrote - the one place the original function name survives - so every name handed
     * out here enters the ledger with its kind, and this surface's own glIs* answers
     * (which consult the ledger alone) stop answering false for names this surface
     * itself issued (seam census C-2). Unclassified generators keep the plain form
     * above: their families have no kind query either, and display-list names in
     * particular never enter the ledger by design.
     */
    public static void glGenNames(int count, long out, int kind) {
        if (out == 0L || count <= 0) {
            return;
        }
        org.soutalab.facet.vulkan.GlsmNameLedger.NameKind ledgerKind = kindOfOrdinal(kind);
        if (ledgerKind == org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.TEXTURE) {
            // Raw texture generation retires the deferred texture deletes, the same
            // lifetime point GLSMTextures.glGenTextures serves on the GLSM path.
            org.soutalab.facet.glcompat.GLSMTextureLifetime.flushDeferredTextureDeletes();
        }
        for (int i = 0; i < count; i++) {
            int name = glGenName();
            org.soutalab.facet.vulkan.GlsmNameLedger.current().addName(name, ledgerKind);
            org.lwjgl.system.MemoryUtil.memPutInt(out + (long) i * 4L, name);
        }
    }

    /** The ledger kind an ordinal carried from the transformer names, or UNKNOWN when out of range. */
    private static org.soutalab.facet.vulkan.GlsmNameLedger.NameKind kindOfOrdinal(int kind) {
        org.soutalab.facet.vulkan.GlsmNameLedger.NameKind[] kinds =
                org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.values();
        return kind >= 0 && kind < kinds.length ? kinds[kind]
                : org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.UNKNOWN;
    }

    /**
     * A fresh, non-zero object name for the {@code glGen*} and {@code glCreate*} families.
     * <p>
     * Measured 2026-10-15 (leg {@code gv-e2e-268-fix128w}, the 268-mod pack): after the atlas was built the pack died
     * with {@code java.lang.IllegalStateException: glGenLists returned an ID of 0 for a count of 1, GL error (0): No
     * error code reported}, which is vanilla's own check in {@code GLAllocation.generateDisplayLists} - it treats a
     * zero id as failure and reads the error code to explain it, and this renderer reports no error, so the message
     * ends up saying nothing. The same shape applies to every generator: the id is the caller's handle, 0 means "no
     * object", and a replacement that answers the type's zero makes correct callers fail.
     * <p>
     * The ids are opaque here - this renderer keeps its own resources and ignores display lists, textures and buffers
     * created through the GL surface - so all that is required is that they are non-zero and distinct.
     */
    public static int glGenName() {
        return glGenNames(1);
    }

    /**
     * {@return the first of {@code range} contiguous names}, from the one window the stub owns.
     *
     * <p>The names the transformer hands out and the names the stub hands out have to come from the same counter: they
     * are keys into the same mirrors, and two windows both starting at 1 means two different resources can share a name.
     * Before provider installation, reserve from the same native identity allocator to avoid an early-name collision.
     */
    public static int glGenNames(int range) {
        return org.soutalab.facet.vulkan.RenderObjectIds.reserve(range);
    }

    /** The maximum texture size this renderer claims, in one place for every surface that has to answer it. */
    public static int claimedMaxTextureSize() {
        return 16384;
    }

    /** The GL-less renderer's name, for GL_RENDERER. */
    private static final String IDENTITY = "Facet (GL-less Vulkan)";

    /**
     * One NUL-terminated off-heap copy per queried name, kept so the addresses stay valid. {@code glGetString} can be
     * called every frame, so allocating per call would leak.
     */
    private static final java.util.Map<Integer, java.nio.ByteBuffer> STRINGS = new java.util.HashMap<>();
    private static final java.util.Map<Integer, Long> STRING_ADDRESSES = new java.util.HashMap<>();

    /**
     * The address of the NUL-terminated string for a {@code glGetString} name, for LWJGL3's pointer-returning
     * {@code nglGetString}.
     * <p>
     * Measured 2026-10-15, in two steps. The first version emitted {@code MemoryUtil.memASCII(CharSequence)} expecting
     * a {@code long}, and LWJGL 3.4.1's overload returns a {@code ByteBuffer} - every leg died at 8-15 s with
     * {@code NoSuchMethodError}. The second returned one identity string for every name, and the cohort leg then died
     * at 24.8 s with {@code java.lang.RuntimeException: Failed to parse the OpenGL version.} - thrown by Cleanroom's
     * own Kirino patch ({@code com.cleanroommc.kirino.KirinoClientCore}), which parses {@code glGetString(GL_VERSION)}
     * and cannot parse a renderer name.
     * <p>
     * So the answers are per name and deliberately the same strings {@code GlsmFrontend} gives the LWJGL2 surface -
     * the {@code GlContextTerms} version string for GL_VERSION ({@code "3.3.0 Facet"} by default, the version
     * whose gates are all backed, per the stub's own note; the core terms when a core-profile context was
     * requested at creation, per {@code GlContextTerms}),
     * the empty string for GL_EXTENSIONS (the one extension this seat used to name,
     * {@code GL_ARB_shader_image_load_store}, is refused by the Lane 3 compiler - the entry
     * points are recorded, but no program that uses them compiles, so the extension is not
     * advertised; the state tracker's own string answer is the same empty string),
     * the terms' shading-language string for the shading language -
     * because the two GL surfaces have to agree: one of them being parseable and the other not is a crash, not a
     * difference of opinion.
     */
    public static synchronized long glStringPointer(int pname) {
        Long cached = STRING_ADDRESSES.get(Integer.valueOf(pname));
        if (cached != null) {
            return cached.longValue();
        }
        String value;
        switch (pname) {
            case 0x1F00: // GL_VENDOR
                value = "Facet";
                break;
            case 0x1F01: // GL_RENDERER
                value = IDENTITY;
                break;
            case 0x1F02: // GL_VERSION - must stay parseable: Cleanroom's Kirino patch reads it
                value = org.soutalab.facet.glcompat.capture.GlContextTerms.versionString();
                break;
            case 0x1F03: // GL_EXTENSIONS - the capture entry's whitelist, the same names the
                // capability flags claim; naming nothing rebuilt those flags false when the
                // game recreated its capabilities from this string (item 19, 2026-12-11)
                value = org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.advertisedExtensionsString();
                noteHintOnce("FACET_EXT_ANSWER.lwjgl3", "[Facet] FACET_EXT_ANSWER surface=lwjgl3 extensions="
                        + value + " count="
                        + org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.advertisedExtensions().size());
                break;
            case 0x8B8C: // GL_SHADING_LANGUAGE_VERSION
                // From the one terms, like the version string above: this seat used to answer a
                // fixed "1.20" (the GLSL of the old 3.0 floor) even when the terms reported
                // 3.3 - the GL45 advertising disposition (2026-11-30) made it follow the terms.
                // 0x821B is not here: it is GL_MAJOR_VERSION, an integer query (the capture
                // entry's integer path answers it from the same terms) - it used to sit in
                // this switch mislabeled as GL_SHADING_LANGUAGE_VERSION_ARB, which is 0x8B8C
                // itself (issue #438).
                value = org.soutalab.facet.glcompat.capture.GlContextTerms.current().glslVersionString();
                break;
            default:
                value = "";
                break;
        }
        java.nio.ByteBuffer bytes = org.lwjgl.system.MemoryUtil.memASCII(value);
        long address = org.lwjgl.system.MemoryUtil.memAddress(bytes);
        STRINGS.put(Integer.valueOf(pname), bytes);
        STRING_ADDRESSES.put(Integer.valueOf(pname), Long.valueOf(address));
        return address;
    }

    /**
     * LWJGL3's info-log natives: a program whose recorded link failed carries that failure as its log;
     * anything else carries the empty log. Writing the empty answer matters because the caller
     * allocates a buffer of {@code maxLength} and LWJGL turns it into a String - an untouched buffer
     * would be read as whatever the allocation held. The object arrives with the call since the
     * glstatus LWJGL3 wiring: before that the native route dropped it and no log could be answered
     * but the empty one, so a caller that threw on a false LINK_STATUS threw with no reason attached.
     */
    public static void glGetShaderInfoLog(int object, int maxLength, long lengthPtr, long logPtr) {
        int written = 0;
        if (logPtr != 0L) {
            written = org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry
                    .writeInfoLog(object, maxLength, logPtr);
        }
        if (lengthPtr != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(lengthPtr, written);
        }
    }

    public static void glGetProgramInfoLog(int object, int maxLength, long lengthPtr, long logPtr) {
        glGetShaderInfoLog(object, maxLength, lengthPtr, logPtr);
    }

    /**
     * {@code glUseProgram}: the program a mod's shader draw is decoded under.
     * <p>
     * The stub has tracked this since its table was written, but no route reached the setter, so the transformer's
     * bare-return fallback answered the native and the tracked program stayed 0. The backend's "a custom shader program
     * is bound" refusal is the only thing that keeps a batch the immediate pipeline cannot reproduce out of the frame,
     * and it reads this value - so without the route the refusal was unreachable and a mod's full-screen composite was
     * drawn with the world transform instead.
     */
    public static void glUseProgram(int program) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.useProgram(program);
    }

    /**
     * {@code glCreateShader}: a fresh name, with its stage recorded in the registry. The generic name generator
     * the transformer falls back to discards the type argument, and the registry then had to guess the stage
     * from the source text at link time - a guess a comment could overturn. Recording it here costs the link
     * nothing and makes the classification the caller's own statement.
     */
    public static int glCreateShader(int type) {
        int shader = org.soutalab.facet.glcompat.GLSMPrograms.glCreateShader(type);
        // The program machine's counter is not a ledger registration seat, so without
        // this the name the caller was just handed answers this surface's glIsShader
        // false (seam census C-2). The capture entry registers its own create seat the
        // same way; addName is a set add, so a name both surfaces see stays one entry.
        org.soutalab.facet.vulkan.GlsmNameLedger.current().addName(shader,
                org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.SHADER);
        return shader;
    }

    /**
     * {@code glShaderSource}: the strings GL would concatenate, kept so a mod's program can be lowered and run natively
     * (the converter's program machine, via GLSMPrograms). {@code lengths} 0 or a negative entry means the
     * string is NUL-terminated.
     */
    public static void glShaderSource(int shader, int count, long strings, long lengths) {
        if (strings == 0L || count <= 0) {
            return;
        }
        StringBuilder source = new StringBuilder();
        for (int i = 0; i < count; i++) {
            long text = org.lwjgl.system.MemoryUtil.memGetAddress(strings + (long) i * org.lwjgl.system.Pointer.POINTER_SIZE);
            if (text == 0L) {
                continue;
            }
            int length = lengths == 0L ? -1 : org.lwjgl.system.MemoryUtil.memGetInt(lengths + 4L * i);
            source.append(length < 0
                    ? org.lwjgl.system.MemoryUtil.memUTF8(text)
                    : org.lwjgl.system.MemoryUtil.memUTF8(text, length));
        }
        org.soutalab.facet.glcompat.GLSMPrograms.glShaderSource(shader, source.toString());
    }

    public static void glCompileShader(int shader) {
        org.soutalab.facet.glcompat.GLSMPrograms.glCompileShader(shader);
    }

    public static void glAttachShader(int program, int shader) {
        org.soutalab.facet.glcompat.GLSMPrograms.glAttachShader(program, shader);
    }

    /**
     * {@code glCreateProgram}: a fresh program name from the converter's program machine
     * (via GLSMPrograms), not from the stub's name generator. A generated name has no record
     * in the program store, so the routed attach/link calls that follow it silently land on
     * nothing and a draw binding the program is dropped as having no program (measured:
     * glprobe (b), one drop per frame on the bound id).
     */
    public static int glCreateProgram() {
        int program = org.soutalab.facet.glcompat.GLSMPrograms.glCreateProgram();
        // Ledger registration, as in glCreateShader above (seam census C-2): the
        // program machine's own counter never enters the name ledger, so this
        // surface's glIsProgram answered false for its own programs.
        org.soutalab.facet.vulkan.GlsmNameLedger.current().addName(program,
                org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.PROGRAM);
        return program;
    }

    public static void glLinkProgram(int program) {
        org.soutalab.facet.glcompat.GLSMPrograms.glLinkProgram(program);
    }

    public static void glDeleteProgram(int program) {
        // The ledger retirement the capture entry's delete seat performs for its own
        // surface: the program machine's delete never touches the ledger, so a name
        // registered at glCreateProgram above would otherwise stay live forever.
        org.soutalab.facet.vulkan.GlsmNameLedger.current().removeName(program);
        org.soutalab.facet.glcompat.GLSMPrograms.glDeleteProgram(program);
    }

    private static int boundProgram() {
        return org.soutalab.facet.vulkan.lane2.Lane2StateMirror.current().register().activeProgramId();
    }

    /** The scalar uniform setters: the values belong to the program currently bound, as in GL. */
    public static void glUniform1f(int location, float x) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniform1f(location, x);
    }

    public static void glUniform2f(int location, float x, float y) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniform2f(location, x, y);
    }

    public static void glUniform3f(int location, float x, float y, float z) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniform3f(location, x, y, z);
    }

    public static void glUniform4f(int location, float x, float y, float z, float w) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniform4f(location, x, y, z, w);
    }

    public static void glUniform1i(int location, int x) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniform1i(location, x);
    }

    public static void glUniform2i(int location, int x, int y) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniform2i(location, x, y);
    }

    public static void glUniform3i(int location, int x, int y, int z) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniform3i(location, x, y, z);
    }

    public static void glUniform4i(int location, int x, int y, int z, int w) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniform4i(location, x, y, z, w);
    }

    /** DSA program-addressed scalar uniforms (e231): values belong to the named program, bound or not. */
    public static void glProgramUniform1f(int program, int location, float x) {
        org.soutalab.facet.glcompat.GLSMPrograms.glProgramUniform1f(program, location, x);
    }

    public static void glProgramUniform2f(int program, int location, float x, float y) {
        org.soutalab.facet.glcompat.GLSMPrograms.glProgramUniform2f(program, location, x, y);
    }

    public static void glProgramUniform3f(int program, int location, float x, float y, float z) {
        org.soutalab.facet.glcompat.GLSMPrograms.glProgramUniform3f(program, location, x, y, z);
    }

    public static void glProgramUniform4f(int program, int location, float x, float y, float z, float w) {
        org.soutalab.facet.glcompat.GLSMPrograms.glProgramUniform4f(program, location, x, y, z, w);
    }

    public static void glProgramUniform1i(int program, int location, int x) {
        org.soutalab.facet.glcompat.GLSMPrograms.glProgramUniform1i(program, location, x);
    }

    public static void glProgramUniform2i(int program, int location, int x, int y) {
        org.soutalab.facet.glcompat.GLSMPrograms.glProgramUniform2i(program, location, x, y);
    }

    public static void glProgramUniform3i(int program, int location, int x, int y, int z) {
        org.soutalab.facet.glcompat.GLSMPrograms.glProgramUniform3i(program, location, x, y, z);
    }

    public static void glProgramUniform4i(int program, int location, int x, int y, int z, int w) {
        org.soutalab.facet.glcompat.GLSMPrograms.glProgramUniform4i(program, location, x, y, z, w);
    }

    /** {@code nglProgramUniform{1..4}fv} and {@code nglProgramUniformMatrix{2,3,4,2x3,2x4,3x2,3x4,4x2,4x3}fv}. */
    public static void glProgramUniformFloatv(int program, int location, int count, long values,
                                              int components, boolean transpose, int columns, int rows) {
        if (values == 0L || count <= 0) {
            return;
        }
        if (columns > 0) {
            java.nio.FloatBuffer buffer =
                    org.lwjgl.system.MemoryUtil.memFloatBuffer(values, count * columns * rows);
            org.soutalab.facet.glcompat.GLSMPrograms.glProgramUniformMatrix(
                    program, location, columns, rows, transpose, buffer, count);
            return;
        }
        java.nio.FloatBuffer buffer =
                org.lwjgl.system.MemoryUtil.memFloatBuffer(values, count * components);
        org.soutalab.facet.glcompat.GLSMPrograms.glProgramUniformFloatv(
                program, location, count, components, buffer);
    }

    /** {@code nglProgramUniform{1..4}iv}. */
    public static void glProgramUniformIntv(int program, int location, int count, long values,
                                            int components) {
        if (values == 0L || count <= 0) {
            return;
        }
        java.nio.IntBuffer buffer = org.lwjgl.system.MemoryUtil.memIntBuffer(values, count * components);
        org.soutalab.facet.glcompat.GLSMPrograms.glProgramUniformIntv(
                program, location, count, components, buffer);
    }

    /** {@code nglGetProgramUniform{iv,fv}}: a real readback of the named program's block. */
    public static void glGetProgramUniformPtr(int program, int location, long params, boolean floats) {
        if (params == 0L) {
            return;
        }
        if (floats) {
            org.soutalab.facet.glcompat.GLSMPrograms.glGetProgramUniformfv(
                    program, location, org.lwjgl.system.MemoryUtil.memFloatBuffer(params, 16));
        } else {
            org.soutalab.facet.glcompat.GLSMPrograms.glGetProgramUniformiv(
                    program, location, org.lwjgl.system.MemoryUtil.memIntBuffer(params, 16));
        }
    }


    /**
     * The pointer forms ({@code nglUniform{1..4}fv}, {@code nglUniformMatrix{2..4}fv}): {@code components} is the
     * element size the route passes, so one helper serves every spelling. A transposed matrix is stored as GL would
     * read it (column-major).
     */
    public static void glUniformFloatv(int location, int count, long values, int components, boolean transpose,
                                       int matrixSide) {
        if (values == 0L || count <= 0) {
            return;
        }
        java.nio.FloatBuffer buffer = org.lwjgl.system.MemoryUtil.memFloatBuffer(values, count * components);
        if (matrixSide > 0) {
            switch (matrixSide) {
                case 2: org.soutalab.facet.glcompat.GLSMPrograms.glUniformMatrix2(location, transpose, buffer); break;
                case 3: org.soutalab.facet.glcompat.GLSMPrograms.glUniformMatrix3(location, transpose, buffer); break;
                default: org.soutalab.facet.glcompat.GLSMPrograms.glUniformMatrix4(location, transpose, buffer); break;
            }
            return;
        }
        float[] flat = new float[count * components];
        buffer.get(flat);
        switch (components) {
            case 1: org.soutalab.facet.glcompat.GLSMPrograms.glUniform1(location, flat); break;
            case 2: org.soutalab.facet.glcompat.GLSMPrograms.glUniform2(location, java.nio.FloatBuffer.wrap(flat)); break;
            case 3: org.soutalab.facet.glcompat.GLSMPrograms.glUniform3(location, flat); break;
            default: org.soutalab.facet.glcompat.GLSMPrograms.glUniform4(location, flat); break;
        }
    }

    /** {@code nglUniform{1..4}iv}. */
    public static void glUniformIntv(int location, int count, long values, int components) {
        if (values == 0L || count <= 0) {
            return;
        }
        java.nio.IntBuffer buffer = org.lwjgl.system.MemoryUtil.memIntBuffer(values, count * components);
        switch (components) {
            case 1: org.soutalab.facet.glcompat.GLSMPrograms.glUniform1(location, buffer); break;
            case 2: org.soutalab.facet.glcompat.GLSMPrograms.glUniform2(location, buffer); break;
            case 3: org.soutalab.facet.glcompat.GLSMPrograms.glUniform3(location, buffer); break;
            default: org.soutalab.facet.glcompat.GLSMPrograms.glUniform4(location, buffer); break;
        }
    }

    /** The DSA spellings of the texture-parameter setter (the first argument is the texture name). */
    public static void glTextureParameteri(int texture, int pname, int value) {
        org.soutalab.facet.vulkan.CaptureUploadContext.current().setTextureParameter(texture, pname, value, "transformer");
    }

    public static void glTextureParameterf(int texture, int pname, float value) {
        org.soutalab.facet.vulkan.CaptureUploadContext.current().setTextureParameterFloat(texture, pname, value, "transformer");
    }

    public static void glTextureParameterPointer(int texture, int pname, long values, boolean floats) {
        if (values == 0L) {
            return;
        }
        if (pname == 0x1004) { // GL_TEXTURE_BORDER_COLOR - the one four-component vector pname
            if (floats) {
                org.soutalab.facet.vulkan.CaptureUploadContext.current().setTextureBorderColor(texture,
                        org.lwjgl.system.MemoryUtil.memGetFloat(values),
                        org.lwjgl.system.MemoryUtil.memGetFloat(values + 4L),
                        org.lwjgl.system.MemoryUtil.memGetFloat(values + 8L),
                        org.lwjgl.system.MemoryUtil.memGetFloat(values + 12L), "transformer");
            } else {
                org.soutalab.facet.vulkan.CaptureUploadContext.current().setTextureBorderColor(texture,
                        org.lwjgl.system.MemoryUtil.memGetInt(values) / (float) Integer.MAX_VALUE,
                        org.lwjgl.system.MemoryUtil.memGetInt(values + 4L) / (float) Integer.MAX_VALUE,
                        org.lwjgl.system.MemoryUtil.memGetInt(values + 8L) / (float) Integer.MAX_VALUE,
                        org.lwjgl.system.MemoryUtil.memGetInt(values + 12L) / (float) Integer.MAX_VALUE,
                        "transformer");
            }
            return;
        }
        if (floats) {
            org.soutalab.facet.vulkan.CaptureUploadContext.current().setTextureParameterFloat(texture, pname,
                    org.lwjgl.system.MemoryUtil.memGetFloat(values), "transformer");
        } else {
            org.soutalab.facet.vulkan.CaptureUploadContext.current().setTextureParameter(texture, pname,
                    org.lwjgl.system.MemoryUtil.memGetInt(values), "transformer");
        }
    }

    /** The unsigned-int pointer spelling of the texture-parameter setter, for glTexParameterIuiv. */
    public static void glTexParameterIuivPointer(int target, int pname, long values) {
        if (values == 0L) {
            return;
        }
        if (pname == 0x1004) { // GL_TEXTURE_BORDER_COLOR - unsigned normalized components
            org.soutalab.facet.vulkan.CaptureUploadContext.current().setTextureBorderColorBound(target,
                    unsignedColor(org.lwjgl.system.MemoryUtil.memGetInt(values)),
                    unsignedColor(org.lwjgl.system.MemoryUtil.memGetInt(values + 4L)),
                    unsignedColor(org.lwjgl.system.MemoryUtil.memGetInt(values + 8L)),
                    unsignedColor(org.lwjgl.system.MemoryUtil.memGetInt(values + 12L)), "transformer");
            return;
        }
        org.soutalab.facet.vulkan.CaptureUploadContext.current().setTextureParameterBound(target, pname,
                org.lwjgl.system.MemoryUtil.memGetInt(values), "transformer");
    }

    /** The DSA unsigned-int pointer spelling, for glTextureParameterIuiv. */
    public static void glTextureParameterIuivPointer(int texture, int pname, long values) {
        if (values == 0L) {
            return;
        }
        if (pname == 0x1004) { // GL_TEXTURE_BORDER_COLOR - unsigned normalized components
            org.soutalab.facet.vulkan.CaptureUploadContext.current().setTextureBorderColor(texture,
                    unsignedColor(org.lwjgl.system.MemoryUtil.memGetInt(values)),
                    unsignedColor(org.lwjgl.system.MemoryUtil.memGetInt(values + 4L)),
                    unsignedColor(org.lwjgl.system.MemoryUtil.memGetInt(values + 8L)),
                    unsignedColor(org.lwjgl.system.MemoryUtil.memGetInt(values + 12L)), "transformer");
            return;
        }
        org.soutalab.facet.vulkan.CaptureUploadContext.current().setTextureParameter(texture, pname,
                org.lwjgl.system.MemoryUtil.memGetInt(values), "transformer");
    }

    private static float unsignedColor(int bits) {
        return ((long) bits & 0xFFFFFFFFL) / (float) 0xFFFFFFFFL;
    }

    /** The float and pointer spellings of the texture-parameter setter, as glTexParameterf/iv/fv/Iiv/Iuiv. */
    public static void glTexParameterf(int target, int pname, float value) {
        org.soutalab.facet.vulkan.CaptureUploadContext.current().setTextureParameterBoundFloat(target, pname, value, "transformer");
    }

    public static void glTexParameterPointer(int target, int pname, long values, boolean floats) {
        if (values == 0L) {
            return;
        }
        if (pname == 0x1004) { // GL_TEXTURE_BORDER_COLOR - the one four-component vector pname
            if (floats) {
                org.soutalab.facet.vulkan.CaptureUploadContext.current().setTextureBorderColorBound(target,
                        org.lwjgl.system.MemoryUtil.memGetFloat(values),
                        org.lwjgl.system.MemoryUtil.memGetFloat(values + 4L),
                        org.lwjgl.system.MemoryUtil.memGetFloat(values + 8L),
                        org.lwjgl.system.MemoryUtil.memGetFloat(values + 12L), "transformer");
            } else {
                org.soutalab.facet.vulkan.CaptureUploadContext.current().setTextureBorderColorBound(target,
                        org.lwjgl.system.MemoryUtil.memGetInt(values) / (float) Integer.MAX_VALUE,
                        org.lwjgl.system.MemoryUtil.memGetInt(values + 4L) / (float) Integer.MAX_VALUE,
                        org.lwjgl.system.MemoryUtil.memGetInt(values + 8L) / (float) Integer.MAX_VALUE,
                        org.lwjgl.system.MemoryUtil.memGetInt(values + 12L) / (float) Integer.MAX_VALUE,
                        "transformer");
            }
            return;
        }
        if (floats) {
            org.soutalab.facet.vulkan.CaptureUploadContext.current().setTextureParameterBoundFloat(target, pname,
                    org.lwjgl.system.MemoryUtil.memGetFloat(values), "transformer");
        } else {
            org.soutalab.facet.vulkan.CaptureUploadContext.current().setTextureParameterBound(target, pname,
                    org.lwjgl.system.MemoryUtil.memGetInt(values), "transformer");
        }
    }

    /** Raw buffer readback into the caller's address. */
    public static void glGetBufferSubData(int target, long offset, long size, long out) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.readBufferRoute(target, offset, size, out);
    }

    public static void glGetNamedBufferSubData(int name, long offset, long size, long out) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.readNamedBufferRoute(name, offset, size, out);
    }

    /** Raw buffer-to-buffer copies. */
    public static void glCopyBufferSubData(int readTarget, int writeTarget, long readOffset, long writeOffset,
            long size) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.copyBufferRoute(readTarget, writeTarget, readOffset,
                writeOffset, size);
    }

    public static void glCopyNamedBufferSubData(int readBuffer, int writeBuffer, long readOffset, long writeOffset,
            long size) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.copyNamedBufferRoute(readBuffer, writeBuffer, readOffset,
                writeOffset, size);
    }

    /**
     * Raw {@code glDelete*}: the object-name and array spellings, forwarded to the stub's delete families.
     * The names retire from the name ledger here as well as in the capture entry's delete
     * seat: the families this surface registers at generation time (seam census C-2) must
     * retire on this surface too, whichever of the two raw-GL surfaces serves the delete
     * (their runtime split is not statically decidable, census T-1), and the capture seat's
     * own retirement is a set remove, so retiring twice is a no-op. The texture and
     * framebuffer routes already retire in this class for the same reason.
     */
    public static void glDeleteObjects(String name, int count, long names) {
        if (names != 0L && count > 0) {
            int bounded = Math.min(count, 1 << 16);
            for (int i = 0; i < bounded; i++) {
                int retired = org.lwjgl.system.MemoryUtil.memGetInt(names + (long) i * 4L);
                org.soutalab.facet.vulkan.GlsmNameLedger.current().removeName(retired);
            }
        }
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.deleteObjects(name, count, names);
    }

    public static void glDeleteObject(String name, int object) {
        org.soutalab.facet.vulkan.GlsmNameLedger.current().removeName(object);
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.deleteObject(name, object);
    }

    /** Raw {@code glNamedFramebufferTexture}: the DSA spelling of the colour-attachment record. */
    public static void glNamedFramebufferTexture(int framebuffer, int attachment, int texture, int level) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.namedFramebufferTexture(framebuffer, attachment, texture, level);
    }

    /** The int-returning texture-parameter query (bound or named). */
    public static int glGetTextureParameterInt(int targetOrName, int pname, boolean named) {
        return org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getTextureParameterInt(targetOrName, pname, named);
    }

    /** Raw {@code glGetTextureParameter*}: the named texture-parameter record. */
    public static void glGetTextureParameterNamed(int texture, int pname, long out, boolean floats) {
        if (out == 0L) {
            return;
        }
        if (pname == 0x1004) { // GL_TEXTURE_BORDER_COLOR - four components
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getTextureParameter(
                    floats ? "glGetTextureParameterfv" : "glGetTextureParameteriv", texture, pname, out);
            return;
        }
        int value = org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.textureParameterValue(texture, pname);
        if (floats) {
            org.lwjgl.system.MemoryUtil.memPutFloat(out, value);
        } else {
            org.lwjgl.system.MemoryUtil.memPutInt(out, value);
        }
    }

    /** Raw {@code glGetTextureParameterIuiv}: unsigned normalized border-color readback. */
    public static void glGetTextureParameterIuivNamed(int texture, int pname, long out) {
        if (out == 0L) {
            return;
        }
        if (pname == 0x1004) { // GL_TEXTURE_BORDER_COLOR - four unsigned normalized components
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getTextureParameter(
                    "glGetTextureParameterIuiv", texture, pname, out);
            return;
        }
        org.lwjgl.system.MemoryUtil.memPutInt(out,
                org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.textureParameterValue(texture, pname));
    }

    /** Raw {@code glGetTextureLevelParameteriv/i64v}: the named level extent. */
    public static void glGetTexLevelParameterNamed(int texture, int level, int pname, long out, boolean wide) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getTexLevelParameterNamed(texture, level, pname, out, wide);
    }

    /** The DSA sub-image form: a patch into the named texture's mirror. */
    public static void glTexSubImageNamed(int texture, int level, int x, int y, int width, int height, int format, int type,
            long pixels) {
        if (texture > 0) {
            org.soutalab.facet.vulkan.VulkanTextureRegistry.captureStore().texSubImageForName(org.soutalab.facet.vulkan.CaptureUploadContext.current(), texture, level, x, y, width, height, format,
                    type, pixels);
        }
    }

    /**
     * The EXT direct-state-access image form ({@code glTextureImage2DEXT}): the whole image, filed under the
     * named texture the same way the bound {@link #glTexImage2D} files it under the bound one. The extra
     * {@code target} slot is the texture's own target, which the store only needs for its proxy check.
     */
    public static void glTexImageNamed(int texture, int target, int level, int internal, int width, int height, int border,
            int format, int type, long pixels) {
        if (texture > 0) {
            org.soutalab.facet.vulkan.VulkanTextureRegistry.captureStore().texImageForName(
                    org.soutalab.facet.vulkan.CaptureUploadContext.current(), texture, target, level, internal, width,
                    height, border, format, type, pixels);
        }
    }

    /**
     * Raw {@code glCompressedTexImage2D}: the capture store records the level's extent and counts the payload
     * as unconverted (it does not decode BC blocks - the converter's BC image is the GLSM frontend's side).
     * Without this route the call fell to the counted fallback and not even the extent was recorded.
     */
    public static void glCompressedTexImage2D(int target, int level, int internal, int width, int height, int border,
            int imageSize, long data) {
        org.soutalab.facet.vulkan.VulkanTextureRegistry.captureStore().compressedTexImage(
                org.soutalab.facet.vulkan.CaptureUploadContext.current(), target, level, internal, width, height,
                border, imageSize, data);
    }

    // Raw 3D texture remainder (e187 census): the GLStateManager/GLSMTextures seats
    // already existed and the 2D spellings are routed, but these 3D natives had no
    // raw route, so a mod uploading a compressed volume, patching a named volume, or
    // copying into a volume slice straight through LWJGL fell into the counted
    // fallback and the level never arrived. Compressed forms carry their payload
    // size explicitly; the DSA form's size follows from format/type/extent.

    /** A raw {@code glCompressedTexImage3D}: defines a compressed volume level. */
    public static void glCompressedTexImage3DPtr(int target, int level, int internal, int width,
            int height, int depth, int border, int imageSize, long data) {
        org.soutalab.facet.glcompat.GLStateManager.glCompressedTexImage3D(target, level, internal,
                width, height, depth, border, tex3dUploadPixels(data, imageSize));
    }

    /** A raw {@code glCompressedTexSubImage3D}: patches a compressed sub-volume. */
    public static void glCompressedTexSubImage3DPtr(int target, int level, int xoffset, int yoffset,
            int zoffset, int width, int height, int depth, int format, int imageSize, long data) {
        org.soutalab.facet.glcompat.GLStateManager.glCompressedTexSubImage3D(target, level, xoffset,
                yoffset, zoffset, width, height, depth, format, tex3dUploadPixels(data, imageSize));
    }

    /** A raw {@code glCompressedTextureSubImage3D}: the DSA compressed sub-volume patch. */
    public static void glCompressedTextureSubImage3DPtr(int texture, int level, int xoffset,
            int yoffset, int zoffset, int width, int height, int depth, int format, int imageSize,
            long data) {
        org.soutalab.facet.glcompat.GLStateManager.glCompressedTextureSubImage3D(texture, level,
                xoffset, yoffset, zoffset, width, height, depth, format,
                tex3dUploadPixels(data, imageSize));
    }

    /** A raw {@code glTextureSubImage3D}: the DSA sub-volume patch into a named texture. */
    public static void glTextureSubImage3DPtr(int texture, int level, int xoffset, int yoffset,
            int zoffset, int width, int height, int depth, int format, int type, long pixels) {
        long size = (long) tex3dUploadBytes(format, type, width, height) * Math.max(0, depth);
        org.soutalab.facet.glcompat.GLStateManager.glTextureSubImage3D(texture, level, xoffset,
                yoffset, zoffset, width, height, depth, format, type,
                tex3dUploadPixels(pixels, (int) Math.min(size, Integer.MAX_VALUE - 8)));
    }

    /** A raw {@code glCopyTexSubImage3D}: copies framebuffer pixels into a volume slice. */
    public static void glCopyTexSubImage3D(int target, int level, int xoffset, int yoffset,
            int zoffset, int x, int y, int width, int height) {
        org.soutalab.facet.glcompat.GLSMTextures.glCopyTexSubImage3D(target, level, xoffset,
                yoffset, zoffset, x, y, width, height);
    }

    /** Bytes one uncompressed tex image of this shape carries, honouring unpack row length. */
    private static int tex3dUploadBytes(int format, int type, int width, int height) {
        int comps;
        switch (format) {
            case 0x1903: case 0x1906: case 0x1909: case 0x1902: case 0x8D94: comps = 1; break;
            case 0x190A: case 0x8227: case 0x84F9: comps = 2; break;
            case 0x1907: comps = 3; break;
            default: comps = 4; break;
        }
        int typeSize;
        switch (type) {
            case 0x1403: case 0x1402: case 0x140B: typeSize = 2; break;
            case 0x1405: case 0x1404: case 0x1406: typeSize = 4; break;
            case 0x1407: typeSize = 8; break;
            default: typeSize = 1; break;
        }
        int row = Math.max(width,
                org.soutalab.facet.vulkan.PixelUnpackState.current().unpackRowLength());
        long size = (long) comps * typeSize * ((long) row * Math.max(0, height - 1) + width);
        return (int) Math.max(1L, Math.min(size, Integer.MAX_VALUE - 8));
    }

    /** The upload payload as the seat's ByteBuffer; null when the span cannot be resolved. */
    private static java.nio.ByteBuffer tex3dUploadPixels(long address, int size) {
        if (size <= 0) {
            return null;
        }
        int unpack = org.soutalab.facet.vulkan.PixelUnpackState.current().pixelUnpackBuffer();
        if (unpack > 0) {
            java.nio.ByteBuffer storage =
                    org.soutalab.facet.vulkan.PixelUnpackState.current().storage(unpack);
            if (storage == null || address < 0L || address + size > storage.capacity()) {
                return null;
            }
            java.nio.ByteBuffer view = storage.duplicate();
            view.position((int) address);
            view.limit((int) address + size);
            return view.slice();
        }
        return address == 0L ? null : org.lwjgl.system.MemoryUtil.memByteBuffer(address, size);
    }

    /** The DSA immutable-storage form: the texture is named instead of bound. */
    public static void glTexStorageNamed(int texture, int levels, int internalFormat, int width, int height) {
        if (texture > 0 && levels > 0 && width > 0 && height > 0) {
            org.soutalab.facet.vulkan.CaptureUploadContext.current().recordExtentForName(texture, 0, internalFormat, width, height);
        }
    }

    /** Raw immutable texture storage: records the level-0 extent the texture queries answer. */
    public static void glTexStorage2D(int target, int levels, int internalFormat, int width, int height) {
        if (levels > 0 && width > 0 && height > 0) {
            org.soutalab.facet.vulkan.CaptureUploadContext.current().recordExtent(target, 0, internalFormat, width, height);
        }
    }

    public static void glTexStorage3D(int target, int levels, int internalFormat, int width, int height, int depth) {
        if (levels > 0 && width > 0 && height > 0) {
            org.soutalab.facet.vulkan.CaptureUploadContext.current().recordExtent(target, 0, internalFormat, width, height);
        }
    }

    /** Raw buffer storage/sub-data and VAO binding: the stub's buffer mirrors are fed from here. */
    public static void glBufferStorage(int target, long size, long data, int flags) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.bufferDataRoute(target, size, data);
    }

    public static void glNamedBufferData(int name, long size, long data, int usage) {
        org.soutalab.facet.vulkan.BufferStorageRecord.current().bufferDataFor(name, size, data);
    }

    public static void glNamedBufferStorage(int name, long size, long data, int flags) {
        org.soutalab.facet.vulkan.BufferStorageRecord.current().bufferDataFor(name, size, data);
    }

    public static void glBufferSubData(int target, long offset, long size, long data) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.bufferSubDataRoute(target, offset, size, data);
    }

    public static void glNamedBufferSubData(int name, long offset, long size, long data) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.namedBufferSubDataRoute(name, offset, size, data);
    }

    public static void glBindVertexArray(int array) {
        // Attribute state belongs to the VAO: binding swaps which per-attribute array is live.
        org.soutalab.facet.vulkan.GlsmClientArrayState.current().bindVertexArray(array);
        org.soutalab.facet.vulkan.GlsmClientArrayState.current().bindAttribs(array);
        syncVertexPointer(org.soutalab.facet.vulkan.GlsmClientArrayState.current().boundAttribs()[0]);
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMVertexInput.glBindVertexArray(array);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    /** Raw display-list surface: list base, batched call, delete range and the compiled-name test. */
    public static void glListBase(int base) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.listBaseRoute(base);
    }

    public static void glCallLists(int count, int type, long lists) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.callListsRoute(count, type, lists);
    }

    public static void glDeleteLists(int list, int range) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.deleteListsRoute(list, range);
    }

    public static boolean glIsList(int list) {
        return org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.isListRoute(list);
    }

    /** Raw {@code glIsTexture/glIsBuffer/...}: whether the object name was generated by this stub. */
    public static boolean glIsObject(int name) {
        return name != 0 && (org.soutalab.facet.vulkan.GlsmNameLedger.current().isLive(name)
                || org.soutalab.facet.vulkan.GlsmNameLedger.current().isLiveSync(name));
    }

    // The kind vocabulary of the typed name ledger, mirrored as constants so the
    // native transformer's rewrites can carry the queried kind as a field load
    // instead of a magic number. The values are the ledger enum's ordinals; the
    // contract test pins them against the enum so the two can never drift.
    public static final int KIND_TEXTURE = org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.TEXTURE.ordinal();
    public static final int KIND_BUFFER = org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.BUFFER.ordinal();
    public static final int KIND_FRAMEBUFFER = org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.FRAMEBUFFER.ordinal();
    public static final int KIND_RENDERBUFFER = org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.RENDERBUFFER.ordinal();
    public static final int KIND_VERTEX_ARRAY = org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.VERTEX_ARRAY.ordinal();
    public static final int KIND_SHADER = org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.SHADER.ordinal();
    public static final int KIND_PROGRAM = org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.PROGRAM.ordinal();
    public static final int KIND_QUERY = org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.QUERY.ordinal();
    public static final int KIND_SAMPLER = org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.SAMPLER.ordinal();
    public static final int KIND_PROGRAM_PIPELINE = org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.PROGRAM_PIPELINE.ordinal();
    public static final int KIND_TRANSFORM_FEEDBACK = org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.TRANSFORM_FEEDBACK.ordinal();

    /**
     * Kind-aware {@code glIs*}: the queried kind is one of the KIND_* constants
     * (a {@code GlsmNameLedger.NameKind} ordinal). A name the ledger has tagged
     * answers by kind alone, so a program name no longer answers glIsShader true.
     * An untagged name keeps the flat existence answer of {@link #glIsObject} -
     * classification lands seat by seat and never flips an unclassified name
     * from true to false (ruling 2026-11-30 on the typed ledger design).
     */
    public static boolean glIsObjectOfKind(int kind, int name) {
        if (name == 0) {
            return false;
        }
        org.soutalab.facet.vulkan.GlsmNameLedger ledger =
                org.soutalab.facet.vulkan.GlsmNameLedger.current();
        org.soutalab.facet.vulkan.GlsmNameLedger.NameKind actual = ledger.kindOf(name);
        if (actual != org.soutalab.facet.vulkan.GlsmNameLedger.NameKind.UNKNOWN) {
            return actual.ordinal() == kind;
        }
        return ledger.isLive(name) || ledger.isLiveSync(name);
    }

    /** Raw {@code glIsSync}: the sync-name test. */
    public static boolean glIsSync(long sync) {
        return sync != 0L && org.soutalab.facet.vulkan.GlsmNameLedger.current().isLiveSync(sync);
    }

    /** Raw {@code glPixelStorei/glPixelStoref}: the pixel-store state the texture capture reads rows with. */
    public static void glPixelStorei(int pname, int value) {
        org.soutalab.facet.glcompat.GLSMTextures.glPixelStorei(pname, value);
    }

    public static void glPixelStoref(int pname, float value) {
        org.soutalab.facet.glcompat.GLSMTextures.glPixelStoref(pname, value);
    }

    /**
     * LWJGL3's {@code glGetLightfv}: answered from the lighting mirror the payload is built from. GL reports the
     * position the driver stored - already transformed by the modelview at set time - which is what the mirror holds.
     */
    public static void glGetLightfv(int light, int pname, long out) {
        // Seat validation first: an invalid light/pname records
        // GL_INVALID_ENUM and a null pointer GL_INVALID_VALUE, writing
        // nothing, exactly as the GLSM getter; only a valid query is
        // answered from the mirror below.
        if (org.soutalab.facet.glcompat.GLSMLighting.refuseLightQuery(light, pname, out != 0L)) {
            return;
        }
        int index = light - 0x4000; // GL_LIGHT0
        var state = org.soutalab.facet.vulkan.FacetBackends.current()
                instanceof org.soutalab.facet.vulkan.VulkanBackendAdapter vulkan ? vulkan : null;
        if (state == null || index < 0 || index >= 2) {
            // Only as many components as this pname has: GL_SPOT_CUTOFF and the attenuation terms are single floats,
            // and writing four into a one-float buffer is an overwrite the driver would never do.
            int components = lightComponents(pname);
            for (int i = 0; i < components; i++) {
                org.lwjgl.system.MemoryUtil.memPutFloat(out + (long) i * 4L, 0.0f);
            }
            return;
        }
        if (pname == 0x1203) { // GL_POSITION - a directional light's w is 0
            float[] directions = state.facet$lightDirections();
            org.lwjgl.system.MemoryUtil.memPutFloat(out, directions[index * 3]);
            org.lwjgl.system.MemoryUtil.memPutFloat(out + 4L, directions[index * 3 + 1]);
            org.lwjgl.system.MemoryUtil.memPutFloat(out + 8L, directions[index * 3 + 2]);
            org.lwjgl.system.MemoryUtil.memPutFloat(out + 12L, 0.0f);
            return;
        }
        if (pname == 0x1201) { // GL_DIFFUSE
            float[] diffuse = state.facet$lightDiffuse();
            org.lwjgl.system.MemoryUtil.memPutFloat(out, diffuse[index * 3]);
            org.lwjgl.system.MemoryUtil.memPutFloat(out + 4L, diffuse[index * 3 + 1]);
            org.lwjgl.system.MemoryUtil.memPutFloat(out + 8L, diffuse[index * 3 + 2]);
            org.lwjgl.system.MemoryUtil.memPutFloat(out + 12L, 1.0f);
            return;
        }
        // GL_AMBIENT/SPECULAR per light are not carried by the payload; GL's initial value is black, alpha 1. The
        // scalar spot/attenuation terms keep their single-component width.
        int components = lightComponents(pname);
        for (int i = 0; i < components; i++) {
            org.lwjgl.system.MemoryUtil.memPutFloat(out + (long) i * 4L, 0.0f);
        }
        if (components == 4) {
            org.lwjgl.system.MemoryUtil.memPutFloat(out + 12L, 1.0f);
        }
    }

    /** How many floats a valid {@code glGetLightfv} pname writes (undefined pnames are refused before this). */
    private static int lightComponents(int pname) {
        switch (pname) {
            case 0x1200: // GL_AMBIENT
            case 0x1202: // GL_SPECULAR
                return 4;
            case 0x1204: // GL_SPOT_DIRECTION
                return 3;
            default: // SPOT_CUTOFF, SPOT_EXPONENT, CONSTANT/LINEAR/QUADRATIC_ATTENUATION and unknowns
                return 1;
        }
    }

    /** Raw {@code glPointSize}: validated by the GLSM front and recorded for the point-size queries. */
    public static void glPointSize(float size) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glPointSize(size);
    }

    /** Raw {@code glSampleCoverage}: recorded in the GLSM sample-coverage seat. */
    public static void glSampleCoverage(float value, boolean invert) {
        org.soutalab.facet.vulkan.NativeRasterState.glSampleCoverage(value, invert);
    }

    /** Raw {@code glProvokingVertex}: recorded in the GLSM provoking-vertex seat (q-1185). */
    public static void glProvokingVertex(int mode) {
        org.soutalab.facet.vulkan.NativeRasterState.glProvokingVertex(mode);
    }

    /** Raw {@code glClampColor}: recorded in the GLSM clamp-color seat (q-1185). */
    public static void glClampColor(int target, int mode) {
        org.soutalab.facet.vulkan.NativeRasterState.glClampColor(target, mode);
    }

    /** Raw {@code glLineWidth}: validated by the GLSM front and recorded for the line-width queries. */
    public static void glLineWidth(float width) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glLineWidth(width);
    }

    /**
     * Indexed blend/colour-mask state: index 0 is the single target this renderer has.
     * Every indexed call goes through the same production capture route the raw dispatch
     * uses (DirectGlCaptureEntry's indexed helpers), so display-list recording and replay
     * see the indexed command rather than the unindexed broadcast, and the native/table
     * mirrors follow execution only: inside GL_COMPILE the call is recorded and the live
     * seats stay untouched. Index 0 writes both seats, exactly as the capture route's
     * unindexed cases do (DirectGlCaptureEntry SEM_BLEND_*): the GLSM seat feeds the
     * executor, the native raster seat feeds this entry's own queries and the attrib
     * snapshot. Writing only the native seat left the executor on stale blend state for
     * transformer-routed callers (q-1171). Indices above 0 affect only their own draw
     * buffer in the executor and never move the scalar buffer-0 seats.
     */
    public static void glBlendFuncIndexed(int index, int src, int dst) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry
                .blendFuncSeparateIndexed(index, src, dst, src, dst);
    }

    public static void glBlendFuncSeparateIndexed(int index, int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry
                .blendFuncSeparateIndexed(index, srcRgb, dstRgb, srcAlpha, dstAlpha);
    }

    public static void glBlendEquationIndexed(int index, int mode) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry
                .blendEquationIndexed(index, mode, mode);
    }

    public static void glBlendEquationSeparateIndexed(int index, int modeRgb, int modeAlpha) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry
                .blendEquationIndexed(index, modeRgb, modeAlpha);
    }

    public static void glColorMaskIndexed(int index, boolean red, boolean green, boolean blue, boolean alpha) {
        // q-1169: write both seats (executor tracker + native raster), as the unindexed
        // setter does; writing only the raster seat left Lane3 clears/draws unmasked.
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.colorMaskIndexed(index, red, green, blue, alpha);
    }

    /** Indexed enables: index 0 takes the scalar seats; higher indices keep their own record (q-1164). */
    public static void glEnableIndexed(int capability, int index, boolean enabled) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.setCapabilityIndexed(capability, index, enabled);
    }

    public static boolean glIsEnabledIndexed(int capability, int index) {
        return org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.sharedEnabledIndexed(capability, index);
    }

    /** Raw {@code glGetLightiv}: the light record in integer components, the shape GL's int query writes. */
    public static void glGetLightiv(int light, int pname, long out) {
        if (org.soutalab.facet.glcompat.GLSMLighting.refuseLightQuery(light, pname, out != 0L)) {
            return;
        }
        int index = light - 0x4000;
        var state = org.soutalab.facet.vulkan.FacetBackends.current()
                instanceof org.soutalab.facet.vulkan.VulkanBackendAdapter vulkan ? vulkan : null;
        if (state != null && index >= 0 && index < 2 && pname == 0x1203) {
            float[] directions = state.facet$lightDirections();
            for (int i = 0; i < 3; i++) {
                org.lwjgl.system.MemoryUtil.memPutInt(out + (long) i * 4L,
                        Math.round(directions[index * 3 + i]));
            }
            org.lwjgl.system.MemoryUtil.memPutInt(out + 12L, 0);
            return;
        }
        if (state != null && index >= 0 && index < 2 && pname == 0x1201) {
            float[] diffuse = state.facet$lightDiffuse();
            for (int i = 0; i < 3; i++) {
                org.lwjgl.system.MemoryUtil.memPutInt(out + (long) i * 4L, Math.round(diffuse[index * 3 + i]));
            }
            org.lwjgl.system.MemoryUtil.memPutInt(out + 12L, 1);
            return;
        }
        int components = pname == 0x1200 || pname == 0x1202 ? 4 : pname == 0x1204 ? 3 : 1;
        for (int i = 0; i < components; i++) {
            org.lwjgl.system.MemoryUtil.memPutInt(out + (long) i * 4L, 0);
        }
    }

    /** Raw {@code glGetMaterialiv}: the same zero components as the float form, in integer width. */
    public static void glGetMaterialiv(int face, int pname, long out) {
        if (org.soutalab.facet.glcompat.GLSMLighting.refuseMaterialQuery(face, pname, out != 0L)) {
            return;
        }
        int components = pname == 0x1601 ? 1 : pname == 0x1603 ? 3 : 4;
        for (int i = 0; i < components; i++) {
            org.lwjgl.system.MemoryUtil.memPutInt(out + (long) i * 4L, 0);
        }
    }

    /** Raw {@code glGetMaterialfv}: the material face this lighting model does not carry answers black/zero. */
    public static void glGetMaterialfv(int face, int pname, long out) {
        if (org.soutalab.facet.glcompat.GLSMLighting.refuseMaterialQuery(face, pname, out != 0L)) {
            return;
        }
        int components;
        switch (pname) {
            case 0x1601: // GL_SHININESS
                components = 1;
                break;
            case 0x1603: // GL_COLOR_INDEXES
                components = 3;
                break;
            default: // AMBIENT, DIFFUSE, SPECULAR, EMISSION (AMBIENT_AND_DIFFUSE is refused above)
                components = 4;
                break;
        }
        for (int i = 0; i < components; i++) {
            org.lwjgl.system.MemoryUtil.memPutFloat(out + (long) i * 4L, 0.0f);
        }
    }

    /**
     * Raw {@code glLightfv}: every pname to the GLSMLighting seat (q-1201; the route
     * used to mirror only position/diffuse to the backend and drop the rest), plus the
     * backend position/diffuse mirror the group payload reads for lights 0/1.
     */
    public static void glLightfv(int light, int pname, long address) {
        int components = org.soutalab.facet.glcompat.GLSMLighting.lightParamComponents(pname);
        // No hint-level guard: an invalid light/pname or a null pointer goes
        // to the seat (empty buffer when there is nothing safe to read),
        // which records GL_INVALID_ENUM / GL_INVALID_VALUE exactly as the
        // GLSM spelling does instead of vanishing here with GL_NO_ERROR.
        // The backend mirror below still runs only for a valid call.
        org.soutalab.facet.glcompat.GLSMLighting.glLight(light, pname,
                components > 0 && address != 0L
                        ? org.lwjgl.system.MemoryUtil.memFloatBuffer(address, components)
                        : java.nio.FloatBuffer.allocate(0));
        if (components == 0 || address == 0L || light < 0x4000 || light >= 0x4008) {
            return;
        }
        int index = light - 0x4000; // GL_LIGHT0
        if (index >= 2) {
            return;
        }
        var backend = org.soutalab.facet.vulkan.FacetBackends.current();
        if (backend == null) {
            return;
        }
        if (pname == 0x1203) { // GL_POSITION
            backend.setLightPosition(index,
                    org.lwjgl.system.MemoryUtil.memGetFloat(address),
                    org.lwjgl.system.MemoryUtil.memGetFloat(address + 4L),
                    org.lwjgl.system.MemoryUtil.memGetFloat(address + 8L));
        } else if (pname == 0x1201) { // GL_DIFFUSE
            backend.setLightDiffuse(index,
                    org.lwjgl.system.MemoryUtil.memGetFloat(address),
                    org.lwjgl.system.MemoryUtil.memGetFloat(address + 4L),
                    org.lwjgl.system.MemoryUtil.memGetFloat(address + 8L));
        }
    }

    /** Raw {@code glLightiv}: the integer spelling of {@link #glLightfv} (seat only). */
    public static void glLightiv(int light, int pname, long address) {
        int components = org.soutalab.facet.glcompat.GLSMLighting.lightParamComponents(pname);
        org.soutalab.facet.glcompat.GLSMLighting.glLight(light, pname,
                components > 0 && address != 0L
                        ? org.lwjgl.system.MemoryUtil.memIntBuffer(address, components)
                        : java.nio.IntBuffer.allocate(0));
    }

    /** Raw {@code glMaterialfv}: ambient/diffuse/specular/emission/shininess to the seat. */
    public static void glMaterialfv(int face, int pname, long address) {
        int components = org.soutalab.facet.glcompat.GLSMLighting.materialParamComponents(pname);
        org.soutalab.facet.glcompat.GLSMLighting.glMaterial(face, pname,
                components > 0 && address != 0L
                        ? org.lwjgl.system.MemoryUtil.memFloatBuffer(address, components)
                        : java.nio.FloatBuffer.allocate(0));
    }

    /** Raw {@code glMaterialiv}: the integer spelling of {@link #glMaterialfv}. */
    public static void glMaterialiv(int face, int pname, long address) {
        int components = org.soutalab.facet.glcompat.GLSMLighting.materialParamComponents(pname);
        org.soutalab.facet.glcompat.GLSMLighting.glMaterial(face, pname,
                components > 0 && address != 0L
                        ? org.lwjgl.system.MemoryUtil.memIntBuffer(address, components)
                        : java.nio.IntBuffer.allocate(0));
    }

    /**
     * Raw {@code glLightModelfv}: every pname to the GLSMLighting seat (q-1201), plus
     * the backend scene-ambient mirror the lit evaluation multiplies the vertex colour by.
     */
    public static void glLightModelfv(int pname, long address) {
        int components = org.soutalab.facet.glcompat.GLSMLighting.lightModelParamComponents(pname);
        // Seat first, unguarded, as in glLightfv; the ambient mirror below
        // still runs only for a valid call with a real pointer.
        org.soutalab.facet.glcompat.GLSMLighting.glLightModel(pname,
                components > 0 && address != 0L
                        ? org.lwjgl.system.MemoryUtil.memFloatBuffer(address, components)
                        : java.nio.FloatBuffer.allocate(0));
        if (components == 0 || address == 0L) {
            return;
        }
        if (pname != 0x0B53) { // GL_LIGHT_MODEL_AMBIENT
            return;
        }
        var backend = org.soutalab.facet.vulkan.FacetBackends.current();
        if (backend != null) {
            backend.setLightAmbient(
                    org.lwjgl.system.MemoryUtil.memGetFloat(address),
                    org.lwjgl.system.MemoryUtil.memGetFloat(address + 4L),
                    org.lwjgl.system.MemoryUtil.memGetFloat(address + 8L));
        }
    }

    /** Raw {@code glLightModeliv}: the integer spelling of {@link #glLightModelfv} (seat only). */
    public static void glLightModeliv(int pname, long address) {
        int components = org.soutalab.facet.glcompat.GLSMLighting.lightModelParamComponents(pname);
        org.soutalab.facet.glcompat.GLSMLighting.glLightModel(pname,
                components > 0 && address != 0L
                        ? org.lwjgl.system.MemoryUtil.memIntBuffer(address, components)
                        : java.nio.IntBuffer.allocate(0));
    }

    // Raw lighting scalar setters + shade model (e99): each GLSM seat and its capture route
    // already existed; the transformer answered these names from its no-op set, so a mod
    // setting them straight through GL11 silently kept the last mirrored value. The hint
    // forwards to the same seat the mirrored path writes, unguarded: a bad light/face/pname
    // is refused by the seat with GL_INVALID_ENUM recorded, exactly as the GLSM spelling.

    /** A raw {@code GL11.glLightf}: spot exponent/cutoff and attenuation terms. */
    public static void glLightf(int light, int pname, float param) {
        org.soutalab.facet.glcompat.GLSMLighting.glLightf(light, pname, param);
    }

    /** A raw {@code GL11.glLighti}: the integer spelling of {@link #glLightf}. */
    public static void glLighti(int light, int pname, int param) {
        org.soutalab.facet.glcompat.GLSMLighting.glLighti(light, pname, param);
    }

    /** A raw {@code GL11.glLightModelf}: local-viewer / two-side lighting switches. */
    public static void glLightModelf(int pname, float param) {
        org.soutalab.facet.glcompat.GLSMLighting.glLightModelf(pname, param);
    }

    /** A raw {@code GL11.glLightModeli}: colour control / local-viewer / two-side. */
    public static void glLightModeli(int pname, int param) {
        org.soutalab.facet.glcompat.GLSMLighting.glLightModeli(pname, param);
    }

    /** A raw {@code GL11.glColorMaterial}: which material term the vertex colour replaces. */
    public static void glColorMaterial(int face, int mode) {
        org.soutalab.facet.glcompat.GLSMLighting.glColorMaterial(face, mode);
    }

    /** A raw {@code GL11.glMaterialf}: shininess, the one scalar material term. */
    public static void glMaterialf(int face, int pname, float param) {
        org.soutalab.facet.glcompat.GLSMLighting.glMaterialf(face, pname, param);
    }

    /** A raw {@code GL11.glMateriali}: the integer spelling of {@link #glMaterialf}. */
    public static void glMateriali(int face, int pname, int param) {
        org.soutalab.facet.glcompat.GLSMLighting.glMateriali(face, pname, param);
    }

    /** A raw {@code GL11.glShadeModel}: flat vs smooth interpolation (2.0e4 calls measured). */
    public static void glShadeModel(int mode) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glShadeModel(mode);
    }

    /** A raw {@code GL11.glLineStipple}: the stipple factor/pattern the rasterizer seat carries (e103). */
    public static void glLineStipple(int factor, short pattern) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glLineStipple(factor, pattern);
    }

    /**
     * Raw fog parameter setters. Vanilla reaches fog through the GlStateManager mixin, but a mod that sets it straight
     * through GL leaves the mirror at whatever the last mirrored call wrote. The setters are absolute, so applying the
     * same value twice (mixin and route) is harmless.
     */
    public static void glFogf(int pname, float value) {
        // A refused raw fog call records the GLSM seat's error instead of
        // vanishing in the owner's silent refusal; valid writes proceed
        // exactly as before.
        if (!org.soutalab.facet.glcompat.GLSMFog.refuseRawScalar(pname, value)) {
            org.soutalab.facet.vulkan.ImmediateFogState.current().parameter(pname, value);
        }
    }

    public static void glFogi(int pname, int value) {
        glFogf(pname, value);
    }

    public static void glFogfv(int pname, long address) {
        if (address == 0L) {
            return;
        }
        if (pname == 0x0B66) { // GL_FOG_COLOR
            float red = org.lwjgl.system.MemoryUtil.memGetFloat(address);
            float green = org.lwjgl.system.MemoryUtil.memGetFloat(address + 4L);
            float blue = org.lwjgl.system.MemoryUtil.memGetFloat(address + 8L);
            float alpha = org.lwjgl.system.MemoryUtil.memGetFloat(address + 12L);
            if (!org.soutalab.facet.glcompat.GLSMFog.refuseRawColor(red, green, blue, alpha)) {
                org.soutalab.facet.vulkan.ImmediateFogState.current()
                        .color(red, green, blue, alpha);
            }
            return;
        }
        glFogf(pname, org.lwjgl.system.MemoryUtil.memGetFloat(address));
    }

    public static void glFogiv(int pname, long address) {
        if (address == 0L) {
            return;
        }
        if (pname == 0x0B66) {
            float red = (float) org.lwjgl.system.MemoryUtil.memGetInt(address);
            float green = (float) org.lwjgl.system.MemoryUtil.memGetInt(address + 4L);
            float blue = (float) org.lwjgl.system.MemoryUtil.memGetInt(address + 8L);
            float alpha = (float) org.lwjgl.system.MemoryUtil.memGetInt(address + 12L);
            if (!org.soutalab.facet.glcompat.GLSMFog.refuseRawColor(red, green, blue, alpha)) {
                org.soutalab.facet.vulkan.ImmediateFogState.current()
                        .color(red, green, blue, alpha);
            }
            return;
        }
        glFogf(pname, org.lwjgl.system.MemoryUtil.memGetInt(address));
    }

    /** LWJGL3's buffer-parameter query natives: GL_BUFFER_SIZE comes from the recorded or native buffer. */
    public static void glGetBufferParameteriv(int target, int pname, long params) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getBufferParameter("glGetBufferParameteriv",
                target, pname, params);
    }

    public static void glGetBufferParameteri64v(int target, int pname, long params) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getBufferParameter("glGetBufferParameteri64v",
                target, pname, params);
    }

    /** LWJGL3's tex-parameter query natives: the bind state the stub records answers them. */
    public static void glGetTexParameteriv(int target, int pname, long params) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getTexParameter("glGetTexParameteriv", target, pname, params);
    }

    public static void glGetTexParameterfv(int target, int pname, long params) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getTexParameter("glGetTexParameterfv", target, pname, params);
    }

    public static void glGetTexParameterIiv(int target, int pname, long params) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getTexParameter("glGetTexParameterIiv", target, pname, params);
    }

    public static void glGetTexParameterIuiv(int target, int pname, long params) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getTexParameter("glGetTexParameterIuiv", target, pname, params);
    }

    /** LWJGL3's {@code nglGetBooleanv}: the query family's boolean side. */
    public static void glGetBooleanv(int pname, long params) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getBooleans(pname, params);
    }

    /**
     * A raw {@code glGetPointerv}: the GLSM seat validates the pname and
     * answers the pointer address. A refused pname records
     * {@code GL_INVALID_ENUM} there and leaves the caller's slot untouched;
     * a defined pname writes its address, 0 when no pointer is installed.
     */
    public static void glGetPointerv(int pname, long params) {
        long address = org.soutalab.facet.glcompat.GLSMVertexInput.glGetPointerv(pname);
        if (address >= 0L && params != 0L) {
            org.lwjgl.system.MemoryUtil.memPutLong(params, address);
        }
    }

    /** A raw {@code glIsEnabled}: answered by the same capability record the stub's queries use. */
    public static boolean glIsEnabled(int capability) {
        return org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.sharedEnabled(capability);
    }

    /**
     * Answers the integer queries the game itself validates, writing into the caller's buffer.
     * <p>
     * Measured 2026-10-15 (legs {@code gv-cohort-fix128s} / {@code gv-e2e-268-fix128s}): a replacement that returns
     * the type's zero for everything makes Minecraft throw during startup - {@code glCheckFramebufferStatus}
     * returned "unknown status:0" from {@code Framebuffer.checkFramebufferComplete}, called from
     * {@code Minecraft.init}. gpu-verifier's rule is the general form of it: <b>a zero-returning replacement breaks
     * every query whose result the caller checks</b>, and {@code glGetIntegerv} has eleven call sites inside
     * Minecraft (GL_MAX_TEXTURE_SIZE and friends, where 0 causes a different failure further on).
     * <p>
     * Writing the buffer rather than leaving it alone matters: LWJGL's {@code glGetIntegerv(int, IntBuffer)} is Java
     * and calls this native with the buffer's address, so the caller reads whatever is at that address. The values
     * below are the ones this renderer can honestly claim - a large but finite texture limit, the texture-unit and
     * attribute counts a GL 3.0 profile guarantees - and anything unknown is written as 0 rather than left as
     * uninitialised memory.
     */
    public static void glGetIntegerv(int pname, long params) {
        noteCapsProbe();
        if (params == 0L) {
            return;
        }
        // ActiveRenderInfo unprojects through a four-component viewport. The native replacement must use
        // the same live rectangles/bindings as the callback path, not write one zero into that array.
        if (org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getIntegers(pname, params)) {
            return;
        }
        int value;
        switch (pname) {
            case 0x0D33: // GL_MAX_TEXTURE_SIZE - the device limit, from the scalar the stub answers
                value = org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getInteger(pname);
                break;
            case 0x8872: // GL_MAX_TEXTURE_IMAGE_UNITS - the stub's TEXTURE_UNITS_PER_STAGE, for the
                // window before the stub provider is installed (TEXUNIT-DESIGN-2026-11-17)
                value = 32;
                break;
            case 0x8B4C: // GL_MAX_VERTEX_TEXTURE_IMAGE_UNITS - same per-stage count
                value = 32;
                break;
            case 0x8F39: // GL_MAX_COMBINED_IMAGE_UNITS_AND_FRAGMENT_OUTPUTS - served image units
                // plus writable fragment outputs, from the capture entry's one constant
                // (issue #438: this pname is not a texture count - the combined texture
                // count is 0x8B4D below)
                value = org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry
                        .COMBINED_IMAGE_UNITS_AND_FRAGMENT_OUTPUTS;
                break;
            case 0x84FF: // GL_MAX_TEXTURE_MAX_ANISOTROPY - the published device cap
                // (GlAnisotropyCap), the same answer the capture router gives; this seat is
                // the pre-provider window, where no device has published yet and the cap
                // honestly reads 1
                value = org.soutalab.facet.vulkan.GlAnisotropyCap.maxTextureMaxAnisotropyInt();
                break;
            case 0x8CDF: // GL_MAX_COLOR_ATTACHMENTS - the MRT ledger size, the stub's COLOR_ATTACHMENT_SLOTS:
                // a chain target holds a colour image per slot and a pass is built with that many attachments
                value = 8;
                break;
            case 0x8824: // GL_MAX_DRAW_BUFFERS - the same ledger
                value = 8;
                break;
            case 0x8B4D: // GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS as LWJGL2 names it (GL20's constant
                // is 35661) - the stub's TEXTURE_UNITS_COMBINED, as on 0x8F39 above; the geometry
                // limit's own pname (0x8C29) stays unanswered, geometry not being a lowered stage
                value = 64;
                break;
            case 0x8869: // GL_MAX_VERTEX_ATTRIBS
                value = 16;
                break;
            case 0x8DFB: // GL_MAX_VERTEX_UNIFORM_VECTORS
                value = 1024;
                break;
            case 0x8DFD: // GL_MAX_FRAGMENT_UNIFORM_VECTORS
                value = 1024;
                break;
            case 0x80E8: // GL_MAX_ELEMENTS_VERTICES - recommended hint matching GL_MAX_ELEMENTS_INDICES;
                // DirectGlDrawAssembler.drawRangeElements passes count through, so the hint is a safe floor
            case 0x80E9: // GL_MAX_ELEMENTS_INDICES - the indexed decode's own bound is far above this
                value = 4096;
                break;
            case 0x8B4A: // GL_MAX_VERTEX_UNIFORM_COMPONENTS
            case 0x8B49: // GL_MAX_FRAGMENT_UNIFORM_COMPONENTS
                value = 4096;
                break;
            case 0x0D3A: // GL_MAX_VIEWPORT_DIMS - two limits
                org.lwjgl.system.MemoryUtil.memPutInt(params, 16384);
                org.lwjgl.system.MemoryUtil.memPutInt(params + 4L, 16384);
                return;
            case 0x0D3B: // GL_MAX_CLIENT_ATTRIB_STACK_DEPTH - single value, matching the bounded stack
                value = 16;
                break;
            case 0x821D: // GL_NUM_EXTENSIONS - the whitelist count, matching the string answer
                value = org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.advertisedExtensions().size();
                break;
            case 0x8F38: // GL_MAX_IMAGE_UNITS - the served count, from the capture entry's one
                // constant (issue #437): the Lane 3 compiler refuses storage images, so no
                // image unit is consumable whatever the binding ledger's size
                value = org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.IMAGE_UNITS_SERVED;
                noteHintOnce("FACET_IMGUNIT_ANSWER.lwjgl3", "[Facet] FACET_IMGUNIT_ANSWER pname=0x8f38 value="
                        + value);
                break;
            case 0x0B33: // GL_LIST_INDEX - the display list glNewList opened, 0 when none is
                // This is the answer the model capture reads to decide whether a quad belongs to a list. The
                // capture refuses a quad whose list is 0, and a model compiles its display list exactly once
                // (ModelRenderer.render only calls compileDisplayList while `compiled` is false, and the quads
                // only run inside it), so answering 0 here costs that model its only chance to be captured -
                // which is what `captured=0` in the leg reports was.
                value = listIndex;
                break;
            case 0x0B30: // GL_LIST_MODE - GL_COMPILE (0x1300) or GL_COMPILE_AND_EXECUTE (0x1301); 0 when none is open
                value = listIndex == 0 ? 0 : listMode;
                break;
            default:
                value = 0;
                break;
        }
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.noteTextureUnitAnswer(pname, value);
        org.lwjgl.system.MemoryUtil.memPutInt(params, value);
    }

    /**
     * The display list {@code glNewList} opened, or 0 when none is.
     *
     * <p>Tracked here rather than in {@code GlsmFrontend} because this class is the layer the transformer actually
     * delegates to: the stub's provider carries only the capability query (the function census from the leg shows
     * four {@code glGetIntegerv} and two {@code glGetError} and nothing else), while every other native goes through
     * {@code FacetGllessNativeTransformer} and lands in the methods here.
     */
    private static volatile int listIndex;
    /** The mode {@link #listIndex} was opened with; only {@code GL_LIST_MODE} reads it. */
    private static volatile int listMode;

    /** {@return the list being compiled, for the capture that has to file a quad under it}. */
    public static int listIndex() {
        return listIndex;
    }

    /**
     * Opens a display list, as {@code glNewList(int list, int mode)} does.
     *
     * <p>A name of zero is not a list - the spec makes {@code glNewList(0)} GL_INVALID_VALUE - and recording under it
     * would file quads where no {@code glCallList} can reach them.
     */
    public static void glNewList(int list, int mode) {
        nativeNewList(list, mode);
        org.soutalab.facet.glcompat.DisplayListManager.glNewList(list, mode);
    }

    /** Native vanilla compilation tracks its own geometry; it does not use the Mod GL compiler. */
    public static void nativeNewList(int list, int mode) {
        noteDisplayListCall();
        NEW_LIST_CALLS.incrementAndGet();
        listIndex = list;
        listMode = mode;
        // Publish the open list to the shared register before glNewList returns to its
        // caller (G2-07, NEON ruling 2026-11-28): the non-terrain lane reads only the
        // register to keep its hands off batches belonging to a list being compiled.
        // This is the single aggregation point both system-1 entries converge on -
        // GlStateManager.glNewList via FacetModelCapture, and the transformer's raw
        // glNewList below. A name of zero is not a list and is never registered.
        if (list > 0) {
            org.soutalab.facet.vulkan.lane2.Lane2StateMirror.current().register()
                    .setCompilingListId(list);
        }
        // The model capture takes a generation per compile, notified here directly (E4-b2 point 5,
        // NEON door ruling 2026-11-28: the stub door facet$noteListOpened is removed; the capture
        // reads the open list from the register publish above, not from the stub - G2-07). A mod's raw
        // glNewList reaches only this point, and without the notification its recompiled list kept the
        // mesh built from the old contents.
        if (list > 0) {
            org.soutalab.facet.vulkan.VulkanModelQuadCapture.listCompileStarted(list);
        }
    }

    /** Closes the open display list, as {@code glEndList()} does. */
    public static void glEndList() {
        // The close publish inside nativeEndList must land even when the manager's close
        // throws, so the register cannot wedge at a non-zero list (G2-07 ruling).
        try {
            org.soutalab.facet.glcompat.DisplayListManager.glEndList();
        } finally {
            nativeEndList();
        }
    }

    public static void nativeEndList() {
        noteDisplayListCall();
        END_LIST_CALLS.incrementAndGet();
        listIndex = 0;
        listMode = 0;
        // The compilation is closed: the register's compiling id returns to 0. This
        // path has no nesting (the hint's listIndex is a single slot), so the restore
        // value is always 0 here; nested restore lives in the converter's manager.
        org.soutalab.facet.vulkan.lane2.Lane2StateMirror.current().register()
                .setCompilingListId(0);
    }

    /**
     * Arrival counts for the three display-list calls.
     *
     * <p>The stub's {@code FACET_FN_CENSUS} cannot answer whether these reach the transformer: it counts the
     * stub's own trampoline, which by design carries only the capability query (four {@code glGetIntegerv} and two
     * {@code glGetError} on every leg so far), while the display-list calls travel the transformer's path. Without
     * a counter here a silent run cannot be told apart from a transformer that never saw the class - and that is
     * exactly the open question, because a coremod's transformer only applies to classes loaded after it is
     * registered, and {@code org.lwjgl.opengl.GL11} is loaded very early.
     */
    private static final java.util.concurrent.atomic.AtomicLong NEW_LIST_CALLS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong END_LIST_CALLS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong CALL_LIST_CALLS =
            new java.util.concurrent.atomic.AtomicLong();

    /** {@return the display-list arrival counts, one line, for the stub's exit hook to print}. */
    public static String displayListCensus() {
        return "glNewList=" + NEW_LIST_CALLS.get() + " glEndList=" + END_LIST_CALLS.get()
                + " glCallList=" + CALL_LIST_CALLS.get() + " listIndex=" + listIndex
                + " lastCalled=" + lastCalledList;
    }

    /** {@return whether any display-list call reached the transformer}. */
    public static boolean sawDisplayListCall() {
        return NEW_LIST_CALLS.get() > 0L || END_LIST_CALLS.get() > 0L || CALL_LIST_CALLS.get() > 0L;
    }

    /** {@return whether a display list is currently open}. */
    public static boolean isCompilingList() {
        return listIndex != 0;
    }

    /**
     * Executes a display list, as {@code glCallList(int list)} does.
     *
     * <p>Recorded rather than drawn here: the geometry of a compiled list was captured while it was compiled
     * ({@code VulkanModelQuadCapture} files a quad under {@link #listIndex}), so what a replay has to do is hand
     * that captured geometry to the renderer again. The name is kept so the renderer can ask which list is being
     * drawn, and {@link #lastCalledList} is what the capture reads for that.
     */
    public static void glCallList(int list) {
        noteDisplayListCall();
        CALL_LIST_CALLS.incrementAndGet();
        lastCalledList = list;
        // The replay runs inside a Lane 3 excursion, like every other route that
        // reaches the converter from here (the batched glCallLists goes through
        // callListsRoute, which opens one): the excursion's entry sync is what
        // seeds the converter's tracked matrix stacks from the register/mirror,
        // and a replay's draws upload those stacks. Without the excursion this
        // route alone read whatever the stacks happened to hold - in the real
        // run, identity (glprobe seat C).
        // Wave 17: skip Lane-3 register sync when no list is being recorded and the target list
        // has no compiled commands (e.g. vanilla sky/empty lists), avoiding 1 wasted excursion/frame.
        if (!org.soutalab.facet.glcompat.DisplayListManager.hasExecutableWork(list)) {
            return;
        }
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.DisplayListManager.glCallList(list);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    /**
     * The texture-env writes, routed to the stub's per-unit state. {@code RenderLivingBase.setBrightness} writes the
     * hurt overlay through {@code GlStateManager.glTexEnv*}, which under lwjglx delegates to the real
     * {@code org.lwjgl.opengl.GL11} natives - the ones this transformer replaces. Without these the write dies in
     * the replaced body: measured on legs {@code plain-hurt3}/{@code plain-hurt4}, where the hurt zombie rendered
     * untinted and the stub recorded zero COMBINE writes.
     */
    public static void glTexEnvi(int target, int pname, int param) {
        // Seat first, unguarded: a refused call records its GL error
        // there exactly as the GLSM spelling does, and the native
        // mirror below runs only for a call the seat accepted.
        if (org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexEnvi(target, pname, param)) {
            org.soutalab.facet.vulkan.NativeTextureEnvironment.current().parameter(target, pname, param);
        }
    }

    /** {@code nglTexEnvf}: the float form of the same write. */
    public static void glTexEnvf(int target, int pname, float param) {
        if (org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexEnvf(target, pname, param)) {
            org.soutalab.facet.vulkan.NativeTextureEnvironment.current()
                    .parameter(target, pname, Math.round(param));
        }
    }

    /** {@code nglTexEnvfv}: the float-pointer form of the same write. */
    public static void glTexEnvPtr(int target, int pname, long values) {
        // A null pointer or a non-TEXTURE_ENV target goes to the seat
        // (empty buffer when there is nothing safe to read) so the
        // refusal records GL_INVALID_VALUE / GL_INVALID_ENUM instead of
        // vanishing here; the mirror runs only when accepted.
        int components = pname == 0x2201 ? 4 : 1; // GL_TEXTURE_ENV_COLOR carries four
        boolean accepted = org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexEnv(target, pname,
                values != 0L
                        ? org.lwjgl.system.MemoryUtil.memFloatBuffer(values, components)
                        : java.nio.FloatBuffer.allocate(0));
        if (!accepted || values == 0L || target != 0x2300) { // GL_TEXTURE_ENV
            return;
        }
        org.soutalab.facet.vulkan.NativeTextureEnvironment env =
                org.soutalab.facet.vulkan.NativeTextureEnvironment.current();
        if (pname == 0x2201) { // GL_TEXTURE_ENV_COLOR
            env.color(target, pname, org.lwjgl.system.MemoryUtil.memGetFloat(values),
                    org.lwjgl.system.MemoryUtil.memGetFloat(values + 4L),
                    org.lwjgl.system.MemoryUtil.memGetFloat(values + 8L),
                    org.lwjgl.system.MemoryUtil.memGetFloat(values + 12L));
        } else {
            env.parameter(target, pname, Math.round(org.lwjgl.system.MemoryUtil.memGetFloat(values)));
        }
    }

    /**
     * {@code nglTexEnviv}: the int-pointer form of the same write. Distinct
     * from the float form above: routing int arrays through
     * {@code memFloatBuffer} read their bits as floats and corrupted the
     * stored value and its refusals.
     */
    public static void glTexEnvPtrI(int target, int pname, long values) {
        int components = pname == 0x2201 ? 4 : 1; // GL_TEXTURE_ENV_COLOR carries four
        boolean accepted = org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexEnv(target, pname,
                values != 0L
                        ? org.lwjgl.system.MemoryUtil.memIntBuffer(values, components)
                        : java.nio.IntBuffer.allocate(0));
        if (!accepted || values == 0L || target != 0x2300 || pname == 0x2201) {
            return;
        }
        org.soutalab.facet.vulkan.NativeTextureEnvironment.current()
                .parameter(target, pname, org.lwjgl.system.MemoryUtil.memGetInt(values));
    }

    /** {@code nglGetTexEnvi(II)I}: the int-returning form of the same read. */
    public static int glGetTexEnvI(int target, int pname) {
        // Validate through the seat (a refused getter records its error
        // unconditionally); the value still answers from the native seat.
        int seatValue = org.soutalab.facet.glcompat.GLSMTexEnvGen.glGetTexEnvi(target, pname);
        return target == 0x2300 // GL_TEXTURE_ENV
                ? org.soutalab.facet.vulkan.NativeTextureEnvironment.current().activeParameter(target, pname)
                : seatValue;
    }

    /** {@code nglGetTexEnvi}/{@code nglGetTexEnviv}: the int read-back, through the out pointer. */
    public static void glGetTexEnvInt(int target, int pname, long out) {
        if (out == 0L) {
            return;
        }
        java.nio.IntBuffer scratch = java.nio.IntBuffer.allocate(4);
        if (!org.soutalab.facet.glcompat.GLSMTexEnvGen.glGetTexEnv(target, pname, scratch)) {
            return;
        }
        if (target == 0x2300 && pname != 0x2201) { // GL_TEXTURE_ENV, scalar pname
            org.lwjgl.system.MemoryUtil.memPutInt(out,
                    org.soutalab.facet.vulkan.NativeTextureEnvironment.current()
                            .activeParameter(target, pname));
        } else {
            int components = pname == 0x2201 ? 4 : 1;
            for (int i = 0; i < components; i++) {
                org.lwjgl.system.MemoryUtil.memPutInt(out + (long) i * 4L, scratch.get(i));
            }
        }
    }

    /** {@code nglGetTexEnvfv}: the float read-back, four floats through the out pointer. */
    public static void glGetTexEnvFloats(int target, int pname, long out) {
        // Seat validation first (scratch buffer): a refused getter
        // records its error and writes nothing through the pointer.
        java.nio.FloatBuffer scratch = java.nio.FloatBuffer.allocate(4);
        boolean accepted = org.soutalab.facet.glcompat.GLSMTexEnvGen.glGetTexEnv(target, pname, scratch);
        if (!accepted || out == 0L) {
            return;
        }
        if (target != 0x2300) { // GL_TEXTURE_ENV; POINT_SPRITE answers from the seat scratch
            org.lwjgl.system.MemoryUtil.memPutFloat(out, scratch.get(0));
            return;
        }
        org.soutalab.facet.vulkan.NativeTextureEnvironment env =
                org.soutalab.facet.vulkan.NativeTextureEnvironment.current();
        if (pname == 0x2201) { // GL_TEXTURE_ENV_COLOR
            for (int i = 0; i < 4; i++) {
                org.lwjgl.system.MemoryUtil.memPutFloat(out + (long) i * 4L, env.colorComponent(i));
            }
        } else {
            org.lwjgl.system.MemoryUtil.memPutFloat(out, env.activeParameter(target, pname));
        }
    }

    /** {@code nglGetTexGeniv}: the int read-back (mode is one value), through the out pointer. */
    public static void glGetTexGenInt(int coord, int pname, long out) {
        if (out != 0L) {
            org.soutalab.facet.glcompat.GLSMTexEnvGen.glGetTexGen(coord, pname,
                    org.lwjgl.system.MemoryUtil.memIntBuffer(out, 4));
        }
    }

    /** {@code nglGetTexGenfv}: mode (one float) or object/eye plane (four floats). */
    public static void glGetTexGenFloats(int coord, int pname, long out) {
        if (out != 0L) {
            org.soutalab.facet.glcompat.GLSMTexEnvGen.glGetTexGen(coord, pname,
                    org.lwjgl.system.MemoryUtil.memFloatBuffer(out, 4));
        }
    }

    /** {@code nglGetTexGendv}: mode (one double) or object/eye plane (four doubles). */
    public static void glGetTexGenDoubles(int coord, int pname, long out) {
        if (out != 0L) {
            org.soutalab.facet.glcompat.GLSMTexEnvGen.glGetTexGen(coord, pname,
                    org.lwjgl.system.MemoryUtil.memDoubleBuffer(out, 4));
        }
    }

    /** {@code nglGetClipPlane}: the eye-space plane equation, four doubles through the out pointer. */
    public static void glGetClipPlanePtr(int plane, long out) {
        // A null out pointer converges on the GLSM guard as an empty
        // buffer instead of being dropped here, so an undefined plane
        // still records GL_INVALID_ENUM and a defined one records
        // GL_INVALID_VALUE.
        org.soutalab.facet.glcompat.GLSMRasterizer.glGetClipPlane(plane,
                out != 0L ? org.lwjgl.system.MemoryUtil.memDoubleBuffer(out, 4)
                        : java.nio.DoubleBuffer.allocate(0));
    }

    /**
     * Calls of each native the transformer rewrote, when {@code -Dfacet.glless.census=true} made it count them.
     *
     * <p>The question this answers is "which vanilla or mod drawing still goes nowhere", and no existing counter could:
     * the stub's no-op census only sees the calls that reach the stub's trampoline, and under GL-less the transformer
     * rewrites the natives first (measured on leg gv-cohort-cloud1: the log carries no FACET_NOOP_CENSUS line at all).
     * The cloud and sky paths are the measured example - Forge's CloudRenderer draws its VBO through
     * {@code VertexBuffer.drawArrays -> glDrawArrays}, and the sky dome, the stars and the horizon plane take the same
     * route - so this names them and their neighbours instead of leaving the hole to be found one call site at a time.
     */
    private static final java.util.Map<String, java.util.concurrent.atomic.AtomicLong> REWRITTEN_CALLS =
            new java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>();

    /** Records one call of a native the transformer rewrote. Emitted only when the census switch is on. */
    public static void noteRewritten(String name) {
        java.util.concurrent.atomic.AtomicLong count = REWRITTEN_CALLS.get(name);
        if (count == null) {
            count = REWRITTEN_CALLS.computeIfAbsent(name, key -> new java.util.concurrent.atomic.AtomicLong());
        }
        count.incrementAndGet();
        noteDisplayListCall();
        // The matrix natives that are NOT routed are invisible in the stub: they reach emitDefaultReturn and the mirror
        // never sees them. The stride-48 draw's refusal named "the mirrored projection is the identity", so the call
        // that should have set it has to be named. Three lines, only under the census, only for matrix-family names.
        if ((name.contains("Matrix") || name.contains("Frustum") || name.contains("Ortho"))
                && MATRIX_NATIVE_NAMES.size() < 8 && MATRIX_NATIVE_NAMES.add(name)) {
            StackTraceElement[] trace = new Throwable().getStackTrace();
            StringBuilder callers = new StringBuilder();
            for (int i = 2; i < Math.min(trace.length, 10); i++) {
                if (i > 2) callers.append(" <- ");
                callers.append(trace[i].getClassName()).append('.').append(trace[i].getMethodName());
            }
            System.out.println("[Facet] FACET_MATRIX_NATIVE name=" + name + " callers=[" + callers + "]");
        }
    }

    /** First calls of each matrix-family native, for the bounded {@link #noteRewritten} report. */
    private static final java.util.Set<String> MATRIX_NATIVE_NAMES =
            java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<String>());

    /** {@return the rewritten-native census, largest first, for the exit line}. */
    public static String rewriteCensus() {
        java.util.List<java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong>> entries =
                new java.util.ArrayList<java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong>>(
                        REWRITTEN_CALLS.entrySet());
        entries.sort((a, b) -> Long.compare(b.getValue().get(), a.getValue().get()));
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < entries.size() && i < 40; i++) {
            if (i > 0) {
                line.append(' ');
            }
            line.append(entries.get(i).getKey()).append('=').append(entries.get(i).getValue().get());
        }
        return "names=" + entries.size() + " [" + line + "]";
    }

    /**
     * Calls of each rewritten native, attributed to the caller that issued them, when
     * {@code -Dfacet.glless.callerCensus=true} made the transformer emit {@link #noteCaller} at the head of
     * every rewritten body.
     *
     * <p>The name census ({@link #rewriteCensus}) answers "which natives does the run call". In a large pack the
     * question that follows is "whose are they": which mod issued a direct GL call, and for a tile-entity renderer
     * usually which entity, because the renderer's class is named for the tile it draws. The rewritten body
     * executes inside the caller's own stack, so the issuing class is still on it here. The stub's trampoline
     * cannot offer this - its stack starts at the libffi closure, the Java caller already unwound through the
     * native hop - and neither can the surface census, which counts names only. An unrouted name in this census
     * carries its issuers with it, which is what decides whether a silent zero answer has a victim at all.
     */
    private static final java.util.Map<String, java.util.concurrent.atomic.AtomicLong> CALLER_COUNTS =
            new java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>();

    /** Distinct (command, caller) pairs tracked before later pairs fall into the untracked bucket. */
    private static final int MAX_CALLER_PAIRS = 8192;

    /** Calls whose (command, caller) pair arrived after the pair bound, counted rather than tracked. */
    private static final java.util.concurrent.atomic.AtomicLong UNTRACKED_CALLER_CALLS =
            new java.util.concurrent.atomic.AtomicLong();

    /** The code-source file each caller class was loaded from, resolved once per class. */
    private static final java.util.Map<Class<?>, String> CALLER_SOURCES =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, String>();

    /**
     * Records one call of a rewritten native under the caller that issued it.
     *
     * <p>The caller is the first stack frame outside the interception machinery: this class, the LWJGL classes
     * (the rewritten body, its wrappers and the lwjglx delegation shim) and the JDK walk machinery are skipped,
     * and what remains is the class that called into LWJGL - a mod's renderer, a vanilla class, or
     * {@code GlStateManager} when the call arrived through it, which is itself the attribution for that path.
     *
     * <p>The resolution is cached at the two levels that make it repeatable. The walk stops at that first
     * external frame (StackWalker is lazy, so the frames past it are never materialised), and the caller's code
     * source - the jar file the class was loaded from - is resolved once per class. What remains per call is the
     * short walk, one map lookup on the composed key and one increment. This is a diagnostic instrument for
     * census legs, not a steady-state counter: the walk is the price, and the switch stays off outside them.
     * Emitted by the transformer only, under {@code facet.glless.callerCensus}.
     */
    public static void noteCaller(String command) {
        noteDisplayListCall();
        String caller = callerFrame();
        String key = command + " <- " + caller;
        java.util.concurrent.atomic.AtomicLong count = CALLER_COUNTS.get(key);
        if (count == null) {
            if (CALLER_COUNTS.size() >= MAX_CALLER_PAIRS) {
                UNTRACKED_CALLER_CALLS.incrementAndGet();
                return;
            }
            count = CALLER_COUNTS.computeIfAbsent(key, k -> new java.util.concurrent.atomic.AtomicLong());
        }
        count.incrementAndGet();
    }

    /** {@return the issuing caller of a rewritten native, as {@code class.method [code-source file]}}. */
    private static String callerFrame() {
        try {
            java.lang.StackWalker.StackFrame frame = java.lang.StackWalker
                    .getInstance(java.lang.StackWalker.Option.RETAIN_CLASS_REFERENCE)
                    .walk(frames -> frames.filter(f -> {
                        Class<?> declaring = f.getDeclaringClass();
                        if (declaring == FacetGllessHint.class) {
                            return false;
                        }
                        String name = declaring.getName();
                        return !name.startsWith("org.lwjgl.") && !name.startsWith("org.lwjglx.")
                                && !name.startsWith("java.") && !name.startsWith("jdk.");
                    }).findFirst().orElse(null));
            if (frame == null) {
                return "<unknown> [?]";
            }
            Class<?> declaring = frame.getDeclaringClass();
            return declaring.getName() + "." + frame.getMethodName() + " [" + callerSource(declaring) + "]";
        } catch (Throwable ignored) {
            // Attribution must never break the call it observes.
            return "<unknown> [?]";
        }
    }

    /** {@return the file name of the code source {@code caller} was loaded from, resolved once per class}. */
    private static String callerSource(Class<?> caller) {
        String source = CALLER_SOURCES.get(caller);
        if (source != null) {
            return source;
        }
        String resolved = "?";
        try {
            java.security.CodeSource codeSource = caller.getProtectionDomain().getCodeSource();
            if (codeSource != null && codeSource.getLocation() != null) {
                String path = codeSource.getLocation().getPath();
                int slash = path.lastIndexOf('/');
                resolved = slash >= 0 && slash + 1 < path.length() ? path.substring(slash + 1) : path;
                if (resolved.isEmpty()) {
                    resolved = "?";
                }
            }
        } catch (Throwable ignored) {
            // A class whose source cannot be named is still a caller; the class name carries the record.
        }
        CALLER_SOURCES.putIfAbsent(caller, resolved);
        return resolved;
    }

    /** {@return the caller-attributed census, largest first, for the exit line}. */
    public static String callerCensus() {
        java.util.List<java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong>> entries =
                new java.util.ArrayList<java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong>>(
                        CALLER_COUNTS.entrySet());
        entries.sort((a, b) -> Long.compare(b.getValue().get(), a.getValue().get()));
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < entries.size() && i < 100; i++) {
            if (i > 0) {
                line.append(' ');
            }
            line.append(entries.get(i).getKey()).append('=').append(entries.get(i).getValue().get());
        }
        return "pairs=" + entries.size() + " untracked=" + UNTRACKED_CALLER_CALLS.get() + " [" + line + "]";
    }

    /**
     * Calls of each window-layer GL entry point the window guard answered, by entry name.
     *
     * <p>The guard ({@code FacetGllessWindowGlTransformer}) replaces GLFW's swap/context-current and SDL's GL
     * swap/make-current with a call here, because in GL-less mode those calls have no presenter role and would
     * otherwise execute in the real GL driver against a {@code GLFW_NO_API} window - the hole item 349's
     * diagnosis named in the NVIDIA world-join crash (issue #423). The first hit of each name prints its caller
     * stack, so the log names whoever attempts one instead of the next crash doing it. One line per name per
     * process is the limiter: the counts carry the rest, and {@link #windowGlCensus()} prints them on the shared
     * exit line. Measured on the item-352 fixture leg: the one caller in the shipped path is Cleanroom's own
     * window builder, which calls {@code SDL_GL_MakeCurrent} three times during window creation - the window
     * layer's own context bookkeeping, answered here so it never crosses into the driver; the swaps recorded
     * zero in that leg.
     */
    private static final java.util.Map<String, java.util.concurrent.atomic.AtomicLong> WINDOW_GL_CALLS =
            new java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>();

    /** Entry names whose first hit already printed its caller stack. */
    private static final java.util.Set<String> WINDOW_GL_FIRST_HITS =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /** Records one guarded window-layer GL call. Emitted by the window guard's replacement bodies only. */
    public static void noteWindowGlCall(String entry) {
        java.util.concurrent.atomic.AtomicLong count = WINDOW_GL_CALLS.get(entry);
        if (count == null) {
            count = WINDOW_GL_CALLS.computeIfAbsent(entry, key -> new java.util.concurrent.atomic.AtomicLong());
        }
        count.incrementAndGet();
        if (WINDOW_GL_FIRST_HITS.add(entry)) {
            // Registers the shared exit-line hook, so the counts print at shutdown even in a run whose
            // display-list and rewritten-native censuses never fire.
            noteDisplayListCall();
            StackTraceElement[] trace = new Throwable().getStackTrace();
            StringBuilder callers = new StringBuilder();
            int taken = 0;
            for (int i = 1; i < trace.length && taken < 8; i++) {
                String caller = trace[i].getClassName();
                if (caller.equals(FacetGllessHint.class.getName()) || caller.startsWith("org.lwjgl.glfw.")
                        || caller.startsWith("org.lwjgl.sdl.")) {
                    continue;
                }
                if (taken > 0) {
                    callers.append(" <- ");
                }
                callers.append(caller).append('.').append(trace[i].getMethodName());
                taken++;
            }
            System.out.println("[Facet] FACET_WINDOW_GL entry=" + entry + " firstHit callers=[" + callers + "]");
        }
    }

    /** {@return the window-layer GL census, largest first, for the exit line}. */
    public static String windowGlCensus() {
        java.util.List<java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong>> entries =
                new java.util.ArrayList<java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong>>(
                        WINDOW_GL_CALLS.entrySet());
        entries.sort((a, b) -> Long.compare(b.getValue().get(), a.getValue().get()));
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) {
                line.append(' ');
            }
            line.append(entries.get(i).getKey()).append('=').append(entries.get(i).getValue().get());
        }
        return "names=" + entries.size() + " [" + line + "]";
    }

    /** Counts per unrouted native id; sized to the transformer's tracking bound. */
    private static final int[] UNROUTED_COUNTS = new int[4096];
    private static final java.util.concurrent.atomic.AtomicInteger UNROUTED_TOTAL =
            new java.util.concurrent.atomic.AtomicInteger();
    private static volatile boolean surfaceReported;

    /** Calls after which the surface report prints once during the run, so a log always carries it. */
    static final int SURFACE_REPORT_CALLS = 20000;

    /** {@return the per-id call counts of natives that no route answered}, for the surface report. */
    public static int[] unroutedCounts() {
        return UNROUTED_COUNTS;
    }

    /** Counts per surface-noop native id; sized to the transformer's tracking bound, like the unrouted counts. */
    private static final int[] SURFACE_NOOP_COUNTS = new int[4096];

    /** {@return the per-id call counts of natives the transformer's no-op set answered}, for the surface report. */
    public static int[] surfaceNoopCounts() {
        return SURFACE_NOOP_COUNTS;
    }

    /**
     * Notes one call to a native the transformer's no-op set answered with a plain return.
     * <p>
     * A separate census from {@link #noteUnrouted}: a no-op-set answer is a route decision, not a missing
     * route, and folding the two together would make the unrouted line read as if these calls had no answer
     * at all. What the set costs - which state a mod set and the renderer never read - is this count's
     * question, and until it existed the set's calls were counted nowhere by default.
     */
    public static void noteSurfaceNoop(int id) {
        if (id < 0 || id >= SURFACE_NOOP_COUNTS.length) {
            return;
        }
        SURFACE_NOOP_COUNTS[id]++;
    }

    /**
     * Notes one call to a native the transformer's zero-writer answered, so the renderer's silent answers are counted
     * per name rather than inferred from a picture that is missing something.
     */
    public static void noteUnrouted(int id) {
        if (id < 0 || id >= UNROUTED_COUNTS.length) {
            return;
        }
        UNROUTED_COUNTS[id]++;
        UNROUTED_TOTAL.incrementAndGet();
        if (!surfaceReported && UNROUTED_TOTAL.get() >= SURFACE_REPORT_CALLS) {
            surfaceReported = true;
            org.soutalab.facet.core.FacetGllessNativeTransformer.printSurfaceReport("in-run");
        }
    }

    /** Registers the exit line once, on the first arrival. A run that never reaches these calls stays silent. */
    private static void noteDisplayListCall() {
        if (hooked) {
            return;
        }
        synchronized (FacetGllessHint.class) {
            if (hooked) {
                return;
            }
            hooked = true;
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                // FileDescriptor.out, not System.out: Forge routes System.out into Log4j and Log4j's own shutdown
                // hook stops the appenders, so a line printed that way appears only when this hook wins the race.
                // Measured on the stub's census: one run in three. FileDescriptor.out is the file the process was
                // started with and stays writable through teardown.
                try {
                    // Closing this wrapper would close stdout for the entire game and other shutdown hooks.
                    java.io.PrintStream out = new java.io.PrintStream(
                            new java.io.FileOutputStream(java.io.FileDescriptor.out), true);
                    out.println("FACET_HINT_DISPLAY_LISTS " + displayListCensus());
                    if (!REWRITTEN_CALLS.isEmpty()) {
                        out.println("FACET_TRANSFORM_CENSUS " + rewriteCensus());
                    }
                    if (!CALLER_COUNTS.isEmpty()) {
                        out.println("FACET_GL_CALLERS " + callerCensus());
                    }
                    if (!WINDOW_GL_CALLS.isEmpty()) {
                        out.println("FACET_WINDOW_GL " + windowGlCensus());
                    }
                } catch (Throwable ignored) {
                    // A census that cannot be printed must not take the process down on its way out.
                }
            }, "facet-hint-census"));
        }
    }

    private static volatile boolean hooked;

    /** The last list {@code glCallList} named, 0 before any call. */
    private static volatile int lastCalledList;

    /** {@return the list {@code glCallList} last named}. */
    public static int lastCalledList() {
        return lastCalledList;
    }

    /**
     * Records a texture parameter, as {@code glTexParameteri(target, pname, value)} does.
     *
     * <p>Vanilla sets the filters this way ({@code TextureUtil}'s own {@code GlStateManager.glTexParameteri} calls), and
     * the registry's sampler asks the stub for what was recorded before it falls back to inferring the filter from the
     * upload's shape. Nothing was recorded under GL-less - the calls were rewritten to a no-op - so a magnified item
     * texture was sampled LINEAR and the item looked blurred. The stub resolves which texture the parameter belongs to.
     */
    public static void glTexParameteri(int target, int pname, int value) {
        org.soutalab.facet.vulkan.CaptureUploadContext.current().setTextureParameterBound(target, pname, value, "transformer");
    }

    /**
     * Serves a texture copy, as {@code glCopyTexSubImage2D(target, level, xoffset, yoffset, x, y, width, height)} does.
     *
     * <p>The main menu's panorama is built this way: {@code GuiMainMenu.renderSkybox} unbinds the framebuffer, draws its
     * cube faces, then copies the result into a 256x256 texture five times to blur it. The stub's copy case is what
     * turns that into a mirror patch through the frame target, and the transformer used to drop the call before it
     * arrived - the panorama texture was then rejected as having no game pixels.
     */
    public static void glCopyTexSubImage2D(int target, int level, int xoffset, int yoffset, int x, int y, int width,
            int height) {
        org.soutalab.facet.vulkan.CaptureUploadContext.current().noteTextureCopy("glCopyTexSubImage2D", target, level, xoffset, yoffset, x, y,
                width, height);
    }

    /**
     * Serves a texture-to-texture copy, as {@code glCopyImageSubData} does.
     *
     * <p>FoamFix's fast animation path copies the current frame from its own frame-strip texture into the atlas
     * level this way every tick. Both textures are captured uploads in the stub, so unlike the framebuffer
     * copies above this one is served in full; before the route existed the call was rewritten to a no-op and
     * the animated sprites froze on their first frame.
     */
    public static void glCopyImageSubData(int srcName, int srcTarget, int srcLevel, int srcX, int srcY, int srcZ,
            int dstName, int dstTarget, int dstLevel, int dstX, int dstY, int dstZ, int width, int height,
            int depth) {
        org.soutalab.facet.vulkan.CaptureUploadContext.current().copyImageSubData(srcName, srcTarget, srcLevel, srcX,
                srcY, srcZ, dstName, dstTarget, dstLevel, dstX, dstY, dstZ, width, height, depth);
    }

    /** Serves a copy, as {@code glCopyTexImage2D(target, level, internalFormat, x, y, width, height, border)} does. */
    public static void glCopyTexImage2D(int target, int level, int internalFormat, int x, int y, int width, int height) {
        org.soutalab.facet.vulkan.CaptureUploadContext ctx = org.soutalab.facet.vulkan.CaptureUploadContext.current();
        if (ctx.isDepthInternalFormat(internalFormat)) {
            ctx.recordExtent(target, level, internalFormat, width, height);
            if (ctx.depthCopiesSkipped() == 0) {
                System.out.println("[Facet] FACET_DEPTH_COPY_SKIPPED internalFormat=0x"
                        + Integer.toHexString(internalFormat) + " " + width + "x" + height
                        + " (a depth copy is not read back; the size is recorded)");
            }
            ctx.noteDepthCopySkipped();
            return;
        }
        ctx.noteTextureCopy("glCopyTexImage2D", target, level, 0, 0, x, y, width, height);
    }

    /**
     * The transformer's form: it hands every one of the GL entry point's eight arguments over, so this is the overload
     * its {@code (IIIIIIII)V} call resolves to. Only the 7-argument one existed, and the first mod to copy through
     * {@code GL11.glCopyTexImage2D} died with NoSuchMethodError (The Betweenlands' depth-buffer blit, in ATM3). The
     * border must be 0 in GL; nothing else is defined, so it carries no information here.
     */
    public static void glCopyTexImage2D(int target, int level, int internalFormat, int x, int y, int width, int height,
            int border) {
        glCopyTexImage2D(target, level, internalFormat, x, y, width, height);
    }

    /**
     * The client-array/VBO draw family, as {@code VertexBuffer} issues it.
     *
     * <p>{@code bindBuffer -> glEnableClientState/glVertexPointer -> glDrawArrays} is how the sky dome, the stars, the
     * horizon plane and Forge's {@code CloudRenderer} draw; the stub decodes that call shape, and the transformer used
     * to drop the calls before it. The cloud leg's census names the size of the hole: {@code glDrawArrays=6220},
     * {@code nglVertexPointer=5332}, {@code glEnableClientState=7117}, {@code glBindBuffer=12474}.
     */
    public static void glDrawArrays(int mode, int first, int count) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.drawArraysRoute(mode, first, count);
    }

    /**
     * Instanced draws this hint would not forward, by entry point and kind: {@code count} for an instance
     * count other than 0 or 1, {@code baseInstance} for a base instance the uninstanced forward cannot
     * honour. Counted here because the surface report aggregates from this class, as it does for the
     * unrouted census.
     */
    private static final java.util.Map<String, java.util.concurrent.atomic.AtomicLong> UNSUPPORTED_INSTANCED =
            new java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>();
    private static final java.util.Set<String> UNSUPPORTED_INSTANCED_LOGGED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Notes one instanced draw that was not forwarded whole, with one log line per (name, kind). */
    public static void noteUnsupportedInstanced(String name, String kind) {
        String key = name + "/" + kind;
        java.util.concurrent.atomic.AtomicLong counter = UNSUPPORTED_INSTANCED.get(key);
        if (counter == null) {
            counter = new java.util.concurrent.atomic.AtomicLong();
            java.util.concurrent.atomic.AtomicLong existing = UNSUPPORTED_INSTANCED.putIfAbsent(key, counter);
            if (existing != null) {
                counter = existing;
            }
        }
        counter.incrementAndGet();
        if (UNSUPPORTED_INSTANCED_LOGGED.add(key)) {
            System.out.println("[Facet] FACET_UNSUPPORTED_INSTANCED " + name + " kind=" + kind
                    + " (per-instance attributes are not carried; the call is not drawn)");
        }
    }

    /** {@return the unsupported-instanced counts as one line body, or empty when none arrived}. */
    public static String unsupportedInstancedSummary() {
        if (UNSUPPORTED_INSTANCED.isEmpty()) {
            return "";
        }
        StringBuilder line = new StringBuilder();
        long total = 0L;
        for (java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong> entry
                : new java.util.TreeMap<String, java.util.concurrent.atomic.AtomicLong>(
                        UNSUPPORTED_INSTANCED).entrySet()) {
            if (line.length() > 0) {
                line.append(' ');
            }
            line.append(entry.getKey()).append('=').append(entry.getValue().get());
            total += entry.getValue().get();
        }
        return "dropped=" + total + " [" + line + "]";
    }

    /**
     * Instanced draws. Instancing needs per-instance attributes this renderer does not carry, but instanceCount 1 is
     * simply the uninstanced call - the shape some mods emit per object - so that case forwards instead of vanishing.
     * Any other count is dropped and counted by name: the drop used to be silent, so a mod instancing its draws
     * lost the geometry with no line anywhere naming the entry point that lost it. instanceCount 0 is GL's
     * empty draw and is not counted - nothing was asked for. A non-zero baseInstance on a forwarded draw is
     * counted as a narrowing under its own kind: the draw happens, the base instance does not.
     */
    public static void glDrawArraysInstanced(int mode, int first, int count, int instanceCount) {
        if (instanceCount != 0) {
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.drawArraysInstancedRoute(mode, first, count, instanceCount);
        }
    }

    public static void glMultiDrawArrays(int mode, long firsts, long counts, int drawcount) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.multiDrawArraysRoute(mode, firsts, counts, drawcount);
    }

    public static void glMultiDrawElements(int mode, long counts, int type, long indices, int drawcount) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.multiDrawElementsRoute(mode, counts, type, indices, drawcount);
    }

    // The execution families the fp2 acceptance leg's surface census named as absorbed
    // (rerun 10: glDispatchCompute / glMemoryBarrier / glBindBufferBase /
    // nglMultiDrawElementsIndirect / glClipControl, all counted unrouted while the
    // converter's seats for them already existed). Each entry forwards to the capture
    // route of the same name, like the draw entries above.

    public static void glDispatchCompute(int numGroupsX, int numGroupsY, int numGroupsZ) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.dispatchComputeRoute(numGroupsX, numGroupsY,
                numGroupsZ);
    }

    public static void glDispatchComputeIndirect(long indirect) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.dispatchComputeIndirectRoute(indirect);
    }

    public static void glMemoryBarrier(int barriers) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.memoryBarrierRoute(barriers);
    }

    /** The ByRegion form keeps the full barrier: the region only ever permits ordering less. */
    public static void glMemoryBarrierByRegion(int barriers) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.memoryBarrierRoute(barriers);
    }

    /**
     * The texture barrier keeps its own door: the call is by definition the
     * ordering of texture fetches against prior writes, and the capture route
     * delivers it under GL's texture-fetch barrier bit, the bit that names
     * exactly that ordering in glMemoryBarrier.
     */
    public static void glTextureBarrier() {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.textureBarrierRoute();
    }

    public static void glBindBufferBase(int target, int index, int buffer) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.bindBufferBaseRoute(target, index, buffer);
    }

    public static void glBindBufferRange(int target, int index, int buffer, long offset, long size) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.bindBufferRangeRoute(target, index, buffer,
                offset, size);
    }

    public static void glBindBuffersBase(int target, int first, int count, long buffers) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.bindBuffersBaseRoute(target, first, count,
                buffers);
    }

    public static void glBindBuffersRange(int target, int first, int count, long buffers, long offsets,
            long sizes) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.bindBuffersRangeRoute(target, first, count,
                buffers, offsets, sizes);
    }

    public static void glDrawArraysIndirect(int mode, long indirect) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.drawArraysIndirectRoute(mode, indirect);
    }

    public static void glDrawElementsIndirect(int mode, int type, long indirect) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.drawElementsIndirectRoute(mode, type, indirect);
    }

    public static void glMultiDrawArraysIndirect(int mode, long indirect, int drawcount, int stride) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.multiDrawArraysIndirectRoute(mode, indirect,
                drawcount, stride);
    }

    public static void glMultiDrawElementsIndirect(int mode, int type, long indirect, int drawcount,
            int stride) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.multiDrawElementsIndirectRoute(mode, type,
                indirect, drawcount, stride);
    }

    public static void glMultiDrawArraysIndirectCount(int mode, long indirect, long drawcount, int maxdrawcount,
            int stride) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.multiDrawArraysIndirectCountRoute(mode,
                indirect, drawcount, maxdrawcount, stride);
    }

    public static void glMultiDrawElementsIndirectCount(int mode, int type, long indirect, long drawcount,
            int maxdrawcount, int stride) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.multiDrawElementsIndirectCountRoute(mode,
                type, indirect, drawcount, maxdrawcount, stride);
    }

    public static void glClipControl(int origin, int depthMode) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.clipControlRoute(origin, depthMode);
    }

    public static void glDrawElementsInstanced(int mode, int count, int type, long indices, int instanceCount) {
        if (instanceCount != 0) {
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.drawElementsInstancedRoute(mode, count, type, indices, instanceCount);
        }
    }

    public static void glDrawArraysInstancedBaseInstance(int mode, int first, int count, int instanceCount,
            int baseInstance) {
        if (instanceCount != 0) {
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.drawArraysInstancedRoute(mode, first, count, instanceCount);
            if (baseInstance != 0) {
                noteUnsupportedInstanced("glDrawArraysInstancedBaseInstance", "baseInstance");
            }
        }
    }

    public static void glDrawElementsInstancedBaseVertex(int mode, int count, int type, long indices,
            int instanceCount, int baseVertex) {
        if (instanceCount == 1) {
            glDrawElementsBaseVertex(mode, count, type, indices, baseVertex);
        } else if (instanceCount != 0) {
            noteUnsupportedInstanced("glDrawElementsInstancedBaseVertex", "count");
        }
    }

    public static void glDrawElementsInstancedBaseVertexBaseInstance(int mode, int count, int type, long indices,
            int instanceCount, int baseVertex, int baseInstance) {
        if (instanceCount == 1) {
            glDrawElementsBaseVertex(mode, count, type, indices, baseVertex);
            if (baseInstance != 0) {
                noteUnsupportedInstanced("glDrawElementsInstancedBaseVertexBaseInstance", "baseInstance");
            }
        } else if (instanceCount != 0) {
            noteUnsupportedInstanced("glDrawElementsInstancedBaseVertexBaseInstance", "count");
        }
    }

    /** Binds an array buffer, as {@code glBindBuffer(target, name)} does. */
    public static void glBindBuffer(int target, int name) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.bindBufferRoute(target, name);
    }

    /**
     * Binds a texture, as {@code glBindTexture(target, name)} does. The call used to be dropped whole by the no-op
     * trampoline, so a mod's raw {@code GL11.glBindTexture} left no record anywhere: the upload that followed was
     * filed under whatever texture the game last bound, and the name was later refused "no mirror". Recording it
     * in the Native ledger alone was the next, still incomplete form: the converter's fragment key and sampler
     * resolution read the GLSM unit state and the excursion-seeded binding map, neither of which a Native-only
     * record reaches, so the draw that followed sampled the seed's stale name (the glprobe checker, bound as one
     * name and drawn against another). The route writes every ledger from the one seat.
     */
    public static void glBindTexture(int target, int texture) {
        org.soutalab.facet.vulkan.CaptureUploadContext.facet$bindCensus("hint", target, texture);
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.bindTextureRoute(target, texture);
    }

    /**
     * Selects the active texture unit, as {@code glActiveTexture(unit)} does. The Native-only record this used
     * to make left the converter's unit where the last excursion seeded it, so a raw caller's binds landed on a
     * unit its draws never read; the route crosses with the bind.
     */
    public static void glActiveTexture(int unit) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.activeTextureRoute(unit);
    }

    /**
     * Deletes texture names, as {@code glDeleteTextures(count, namesPointer)} does, settling each
     * name's capture records and GLSM/executor state through the capture entry's shared route.
     */
    public static void glDeleteTextures(int count, long names) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.deleteTexturesRoute(count, names);
    }

    /** A deleted bound draw FBO becomes the default framebuffer before the stub forgets it. */
    public static void glDeleteFramebuffers(int count, long names) {
        if (names == 0L) return;
        for (int i = 0; i < count; i++) {
            int name = org.lwjgl.system.MemoryUtil.memGetInt(names + (long) i * 4L);
            if (name != 0 && name == rawDrawFramebuffer) {
                if (vanillaFramebufferDepth == 0) {
                    org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.registerRawFramebuffer(0);
                }
                rawDrawFramebuffer = 0;
                break;
            }
        }
        if (names != 0L) {
            for (int i = 0; i < count; i++) {
                int name = org.lwjgl.system.MemoryUtil.memGetInt(names + (long) i * 4L);
                org.soutalab.facet.vulkan.GlsmNameLedger.current().removeName(name);
                org.soutalab.facet.vulkan.FramebufferBindings.current().forgetName(name);
                int color = org.soutalab.facet.vulkan.FramebufferAttachmentTable.current().colorTexture(name);
                var backend = org.soutalab.facet.vulkan.FacetBackends.current();
                if (backend instanceof org.soutalab.facet.vulkan.VulkanBackendAdapter vulkan) {
                    vulkan.facet$rawFramebufferDeleted(name, color);
                }
                org.soutalab.facet.vulkan.FramebufferAttachmentTable.current().framebufferDeleted(name);
            }
        }
    }

    /** Enables a client array, as {@code glEnableClientState(capability)} does. */
    public static void glEnableClientState(int capability) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.setCapability(capability, true);
        // Wave 16: GLSMVertexInput.glEnableClientState only updates ctx().vaos and ShaderManager
        // client flags; it never reads or mutates RenderStateTable / LightStateRegister / lighting,
        // so wrapping it in a full Lane 3 register round-trip is pure overhead (~40/frame on Vanilla).
        org.soutalab.facet.glcompat.GLSMVertexInput.glEnableClientState(capability);
    }

    /** Disables a client array, as {@code glDisableClientState(capability)} does. */
    public static void glDisableClientState(int capability) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.setCapability(capability, false);
        org.soutalab.facet.glcompat.GLSMVertexInput.glDisableClientState(capability);
    }

    /** The generic attribute pointer, recorded for index 0 (the position attribute the decoder reads). */
    public static void glVertexAttribPointer(int index, int size, int type, boolean normalized, int stride, long pointer) {
        if (index < 0 || index >= org.soutalab.facet.vulkan.GlsmClientArrayState.MAX_VERTEX_ATTRIBS) {
            return;
        }
        org.soutalab.facet.vulkan.GlsmClientArrayState.VaoAttrib attrib =
                org.soutalab.facet.vulkan.GlsmClientArrayState.current().boundAttribs()[index];
        attrib.size = size;
        attrib.type = type;
        attrib.stride = stride;
        attrib.offset = pointer;
        attrib.normalized = normalized;
        attrib.integer = false;
        attrib.pointerSet = true;
        attrib.buffer = org.soutalab.facet.vulkan.NativeGeometryBuffer.boundId();
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMVertexInput.glVertexAttribPointer(index, size, type, normalized, stride, pointer);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
        if (index == 0) {
            syncVertexPointer(attrib);
        }
    }

    /** Keeps the legacy vertex-pointer record in step with attribute 0's generic pointer. */
    private static void syncVertexPointer(org.soutalab.facet.vulkan.GlsmClientArrayState.VaoAttrib position) {
        org.soutalab.facet.vulkan.GlsmClientArrayState.Pointer vertex =
                org.soutalab.facet.vulkan.GlsmClientArrayState.current().clientPointer(0x8074, true);
        vertex.size = position.size;
        vertex.type = position.type;
        vertex.stride = position.stride;
        vertex.offset = position.offset;
        vertex.normalized = position.normalized;
        vertex.integer = position.integer;
    }

    /** The integer attribute pointer, recorded for index 0 so the state queries answer it. */
    public static void glVertexAttribIPointer(int index, int size, int type, int stride, long pointer) {
        if (index < 0 || index >= org.soutalab.facet.vulkan.GlsmClientArrayState.MAX_VERTEX_ATTRIBS) {
            return;
        }
        org.soutalab.facet.vulkan.GlsmClientArrayState.VaoAttrib attrib =
                org.soutalab.facet.vulkan.GlsmClientArrayState.current().boundAttribs()[index];
        attrib.size = size;
        attrib.type = type;
        attrib.stride = stride;
        attrib.offset = pointer;
        attrib.normalized = false;
        attrib.integer = true;
        attrib.pointerSet = true;
        attrib.buffer = org.soutalab.facet.vulkan.NativeGeometryBuffer.boundId();
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMVertexInput.glVertexAttribIPointer(index, size, type, stride, pointer);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
        if (index == 0) {
            syncVertexPointer(attrib);
        }
    }

    /** The instancing divisor of a generic attribute, recorded with the bound VAO's attribute. */
    public static void glVertexAttribDivisor(int index, int divisor) {
        if (index >= 0 && index < org.soutalab.facet.vulkan.GlsmClientArrayState.MAX_VERTEX_ATTRIBS) {
            org.soutalab.facet.vulkan.GlsmClientArrayState.current().boundAttribs()[index].divisor = divisor;
        }
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMVertexInput.glVertexAttribDivisor(index, divisor);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    /** Attribute-array enables, recorded per attribute in the bound VAO; index 0 also feeds the position enable. */
    public static void glEnableVertexAttribArray(int index, boolean enabled) {
        if (index >= 0 && index < org.soutalab.facet.vulkan.GlsmClientArrayState.MAX_VERTEX_ATTRIBS) {
            org.soutalab.facet.vulkan.GlsmClientArrayState.current().boundAttribs()[index].enabled = enabled;
        }
        if (index == 0) {
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.setCapability(0x8622, enabled);
        }
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            if (enabled) {
                org.soutalab.facet.glcompat.GLSMVertexInput.glEnableVertexAttribArray(index);
            } else {
                org.soutalab.facet.glcompat.GLSMVertexInput.glDisableVertexAttribArray(index);
            }
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    /** Sets the client vertex-array pointer, as {@code glVertexPointer(size, type, stride, pointer)} does. */
    public static void glVertexPointer(int size, int type, int stride, long pointer) {
        org.soutalab.facet.vulkan.GlsmClientArrayState.Pointer vertex =
                org.soutalab.facet.vulkan.GlsmClientArrayState.current().clientPointer(0x8074, true);
        vertex.size = size;
        vertex.type = type;
        vertex.stride = stride;
        vertex.offset = pointer;
        vertex.normalized = false;
        vertex.integer = false;
        org.soutalab.facet.vulkan.GlsmClientArrayState.VaoAttrib attrib =
                org.soutalab.facet.vulkan.GlsmClientArrayState.current().boundAttribs()[0];
        attrib.size = size;
        attrib.type = type;
        attrib.stride = stride;
        attrib.offset = pointer;
        attrib.normalized = false;
        attrib.integer = false;
        attrib.pointerSet = true;
        attrib.buffer = org.soutalab.facet.vulkan.NativeGeometryBuffer.boundId();
        org.soutalab.facet.glcompat.GLSMVertexInput.glVertexPointer(size, type, stride, pointer);
    }

    /** Sets the split texture-coordinate pointer, as {@code glTexCoordPointer(size, type, stride, pointer)} does. */
    public static void glTexCoordPointer(int size, int type, int stride, long pointer) {
        org.soutalab.facet.vulkan.GlsmClientArrayState.current().setClientPointer(0x8078, size, type, stride,
                pointer, org.soutalab.facet.vulkan.NativeGeometryBuffer.boundId());
        org.soutalab.facet.glcompat.GLSMVertexInput.glTexCoordPointer(size, type, stride, pointer);
    }

    /** Sets the split colour pointer, as {@code glColorPointer(size, type, stride, pointer)} does. */
    public static void glColorPointer(int size, int type, int stride, long pointer) {
        org.soutalab.facet.vulkan.GlsmClientArrayState.current().setClientPointer(0x8076, size, type, stride,
                pointer, org.soutalab.facet.vulkan.NativeGeometryBuffer.boundId());
        org.soutalab.facet.glcompat.GLSMVertexInput.glColorPointer(size, type, stride, pointer);
    }

    /** Sets the split normal pointer, as {@code glNormalPointer(type, stride, pointer)} does. */
    public static void glNormalPointer(int type, int stride, long pointer) {
        org.soutalab.facet.vulkan.GlsmClientArrayState.current().setClientPointer(0x8075, 3, type, stride,
                pointer, org.soutalab.facet.vulkan.NativeGeometryBuffer.boundId());
        org.soutalab.facet.glcompat.GLSMVertexInput.glNormalPointer(type, stride, pointer);
    }

    /**
     * The texture upload family: every texture's pixels arrive through these two, and under GL-less they were dropped.
     * The measured case is the 268-mod E2E pack's block atlas (GL 353): the stub captured no upload, the mirror never
     * became full, the terrain pass refused its batches, and the frame's lower half was drawn by nobody.
     */
    public static void glTexImage2D(int target, int level, int internal, int width, int height, int border, int format,
            int type, long pixels) {
        // Dispatch census (#1608, q-1651): name-resolved, seated before the capture entry.
        org.soutalab.facet.vulkan.CaptureUploadContext.current().facet$dispatchCensus("hint", "glTexImage2D", target, level, 0, 0, width, height);
        org.soutalab.facet.vulkan.VulkanTextureRegistry.captureStore().texImagePixels(
                org.soutalab.facet.vulkan.CaptureUploadContext.current(), "glTexImage2D", target, level, internal,
                width, height, border, format, type, pixels);
    }

    /** Sub-image writes, the other half of the same family. */
    public static void glTexSubImage2D(int target, int level, int xOffset, int yOffset, int width, int height,
            int format, int type, long pixels) {
        // Dispatch census (#1608, q-1651): name-resolved, seated before the capture entry.
        org.soutalab.facet.vulkan.CaptureUploadContext.current().facet$dispatchCensus("hint", "glTexSubImage2D", target, level, xOffset, yOffset,
                        width, height);
        org.soutalab.facet.vulkan.VulkanTextureRegistry.captureStore().texSubImage(
                org.soutalab.facet.vulkan.CaptureUploadContext.current(), target, level, xOffset, yOffset, width,
                height, format, type, pixels);
    }

    /**
     * A raw framebuffer's colour attachment. The vanilla path is already linked by {@code FramebufferMixin}; a mod
     * that creates its own framebuffer with raw GL has no such object, so without this route nothing knows which image
     * its draws went into and every batch sampling it is refused - the 268-mod E2E pack measures 62 such batches per
     * run for texture 506.
     */
    public static void glFramebufferTexture2D(int target, int attachment, int textarget, int texture, int level) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.framebufferTexture2DRoute(target, attachment, textarget,
                texture, level);
        // Bounded census of raw attachments: which framebuffer took which colour texture, and the identity its draws
        // will use. Xaero's radar icons move one framebuffer between its own texture and the icon atlas, and the
        // near-player icons are still missing with the texture identity on (xaero-radar-icons evidence).
        if (RAW_ATTACH_LOGS < 64 && attachment == 0x8CE0) {
            RAW_ATTACH_LOGS++;
            System.out.println("[Facet] FACET_RAW_ATTACH framebuffer=" + rawDrawFramebuffer + " texture=" + texture
                    + " level=" + level + " vanillaDepth=" + vanillaFramebufferDepth + " identity=0x"
                    + Long.toHexString(org.soutalab.facet.vulkan.RenderTargetRegistry.rawTargetIdentity(
                            rawDrawFramebuffer, texture)));
        }
        // No bind report from here any more: the stub's attach record registers the framebuffer with the
        // renderer itself (records + pair + shared-depth borrow, without moving the current target).
    }

    /**
     * The rest of the raw framebuffer attachment family (e174 census): only the 2D spelling above
     * was routed, so a mod attaching a layered/1D/3D texture or a renderbuffer, or blitting between
     * its own framebuffers, fell into the counted fallback and the attachment/blit silently vanished.
     * Seats and capture cases already exist (GLSMFramebuffer / DirectGlCaptureEntry); only the raw
     * route was missing. Direct seat forwards, matching the capture surface.
     */
    public static void glFramebufferTexture(int target, int attachment, int texture, int level) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glFramebufferTexture(target, attachment, texture, level);
    }

    public static void glFramebufferTexture1D(int target, int attachment, int textarget, int texture, int level) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glFramebufferTexture1D(target, attachment, textarget, texture, level);
    }

    public static void glFramebufferTexture3D(int target, int attachment, int textarget, int texture, int level,
            int zoffset) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glFramebufferTexture3D(target, attachment, textarget, texture,
                level, zoffset);
    }

    public static void glFramebufferTextureLayer(int target, int attachment, int texture, int level, int layer) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glFramebufferTextureLayer(target, attachment, texture, level, layer);
    }

    public static void glFramebufferTextureFace(int target, int attachment, int texture, int level, int face) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glFramebufferTextureFace(target, attachment, texture, level, face);
    }

    public static void glFramebufferRenderbuffer(int target, int attachment, int renderbuffertarget, int renderbuffer) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glFramebufferRenderbuffer(target, attachment, renderbuffertarget,
                renderbuffer);
    }

    public static void glBlitFramebuffer(int srcX0, int srcY0, int srcX1, int srcY1, int dstX0, int dstY0, int dstX1,
            int dstY1, int mask, int filter) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glBlitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1,
                dstY1, mask, filter);
    }

    /**
     * Raised by FramebufferMixin while a vanilla {@code Framebuffer} method runs: those already report their binds to
     * the renderer with the object's own identity, and the raw bind they make inside must not report a second one.
     */
    public static int vanillaFramebufferDepth;

    private static final int GL_READ_FRAMEBUFFER = 0x8CA8;

    /** FACET_RAW_ATTACH lines printed so far. */
    private static int RAW_ATTACH_LOGS;

    /** The draw framebuffer the last raw bind named; 0 is the default framebuffer. */
    private static int rawDrawFramebuffer;

    /** Which framebuffer is bound; the attachment record above is filed under it. */
    public static void glBindFramebuffer(int target, int framebuffer) {
        // The registration this bind makes with the renderer lives in the stub's bind record now (the backend's
        // facet$registerRawFramebuffer): every raw bind lands there, including the ones this class's old
        // report never saw. Inside a vanilla bracket the mixin reports the object's own identity, so the stub's
        // registration is suppressed for the bracket's duration instead.
        boolean suppressed = vanillaFramebufferDepth > 0;
        if (suppressed) {
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.pushBindReportSuppression();
        }
        try {
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.bindFramebufferRoute(target, framebuffer);
        } finally {
            if (suppressed) {
                org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.popBindReportSuppression();
            }
        }
        if (target != GL_READ_FRAMEBUFFER
                && org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.isValidFramebufferTarget(target)) {
            rawDrawFramebuffer = framebuffer;
        }
    }

    /**
     * A framebuffer-pixel read, as {@code glReadPixels(x, y, width, height, format, type, pixels)} does.
     * <p>
     * Without the route every caller's buffer stayed zeroed - a no-op that reads as transparent black rather than a
     * failure, which is what ScreenShotHelper's screenshots and the fixture's format-2 readback measured.
     */
    public static void glReadPixels(int x, int y, int width, int height, int format, int type, long pixels) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.readPixels(x, y, width, height, format, type, pixels);
    }

    /**
     * {@code glGetTexImage(target, level, format, type, pixels)}, the read the game's own screenshot uses.
     * <p>
     * Measured: ScreenShotHelper takes this branch whenever framebuffers are enabled, so a GL-less run's screenshot
     * never touched the {@code glReadPixels} route and its buffer stayed zeroed - a black PNG.
     */
    public static void glGetTexImage(int target, int level, int format, int type, long pixels) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getTexImage(target, level, format, type, pixels);
    }

    /**
     * The raw matrix call a vanilla GlStateManager method is about to make, set by its mixin hook (which has already
     * mirrored it); 0 when none. The raw route skips exactly one call of that kind and clears it, so nothing can
     * accumulate - a depth counter here grew without bound because some hooked methods never reached their RETURN.
     */
    public static int vanillaMatrixCall;
    public static final int MATRIX_PUSH = 1, MATRIX_POP = 2, MATRIX_MODE = 3, MATRIX_IDENTITY = 4, MATRIX_ORTHO = 5,
            MATRIX_TRANSLATE = 6, MATRIX_SCALE = 7, MATRIX_ROTATE = 8, MATRIX_FRUSTUM = 10;

    /**
     * {@return the backend to mirror a raw GL11 matrix call into}, or null when the call is the one a vanilla
     * GlStateManager method just mirrored itself, or there is no backend.
     * <p>
     * Mods that call {@code GL11.glPushMatrix/glPopMatrix/glRotatef} themselves - Xaero's Minimap pushes and pops the
     * projection that way around its framebuffer pass - reached no mirror at all: the natives were no-ops, so the HUD
     * after the minimap kept the minimap's projection and drew in the wrong place.
     */
    private static org.soutalab.facet.vulkan.FacetBackend rawMatrix(int kind) {
        // The one-shot flag, read cheaply. Reading the caller frame here instead was measured at 29.2 ms of warm frame
        // against 4.3 ms with the flag: glPushMatrix/glPopMatrix/glTranslate run per model and per entity, and a stack
        // walk on each of them costs more than the whole frame. The flag's stale case (a GlStateManager method whose
        // native call never arrives) is real but rare, and it can be cleared by the mixin's own return hook rather than
        // paid for on every matrix call.
        if (vanillaMatrixCall != 0) {
            boolean vanilla = vanillaMatrixCall == kind;
            vanillaMatrixCall = 0;
            if (vanilla) {
                return null;
            }
        }
        return org.soutalab.facet.vulkan.FacetBackends.current();
    }

    public static void glPushMatrix() {
        var backend = rawMatrix(MATRIX_PUSH);
        if (backend != null) backend.pushMatrix();
    }

    public static void glPopMatrix() {
        var backend = rawMatrix(MATRIX_POP);
        if (backend != null) backend.popMatrix();
    }

    private static final boolean HINT_MATRIX_TRACE = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.matrixTrace");
    /**
     * {@code GL_MATRIX_MODE}, kept here as well as in the mirror.
     * <p>
     * GL's matrix mode is state of the context, not of this renderer's mirror object, and the mirror is per backend
     * instance: a mod that sets PROJECTION and then multiplies across a point where the backend was replaced (the
     * mod-reload path does exactly that) had its multiply land on the new backend's default MODELVIEW while the mode
     * switch stayed on the old one. The measured symptom was a projection multiply arriving with m00=0.03 (an ortho)
     * and the backend recording mode=MODELVIEW. Re-applying this value before a matrix operation is a few counter
     * increments and makes the stack independent of instance lifetime.
     */
    private static volatile int lastMatrixMode = 5888;

    /** The GlStateManager multMatrix kind, so its mirrored call is not applied twice. */
    public static final int MATRIX_MULT = 9;
    private static int hintMatrixDumps;

    public static void glMatrixMode(int mode) {
        if (!org.soutalab.facet.glcompat.GLSMMatrices.validMatrixMode(mode)) {
            // An undefined mode is GL_INVALID_ENUM and must not move the raw
            // backend or the mirror: route it through the GLSM owner, which
            // records the refusal/display-list convention and keeps state.
            org.soutalab.facet.glcompat.GLSMMatrices.glMatrixMode(mode);
            return;
        }
        lastMatrixMode = mode;
        var backend = rawMatrix(MATRIX_MODE);
        if (backend != null) backend.matrixMode(mode);
        if (HINT_MATRIX_TRACE && hintMatrixDumps < 8) {
            // Whether the route is reached at all: the backend-side trace showed no projection multiply, and this says
            // whether the mode switch that should precede it ever arrived.
            hintMatrixDumps++;
            StringBuilder callers = new StringBuilder();
            StackTraceElement[] trace = new Throwable().getStackTrace();
            for (int i = 2; i < Math.min(trace.length, 9); i++) {
                if (i > 2) callers.append(" <- ");
                callers.append(trace[i].getClassName()).append('.').append(trace[i].getMethodName());
                if (callers.length() > 170) break;
            }
            System.out.println("[Facet] FACET_HINT_MATRIXMODE mode=" + mode + " applied=" + (backend != null)
                    + " callers=[" + callers + "]");
        }
    }

    public static void glLoadIdentity() {
        var backend = rawMatrix(MATRIX_IDENTITY);
        if (backend != null) backend.loadIdentity();
    }

    public static void glOrtho(double left, double right, double bottom, double top, double near, double far) {
        var backend = rawMatrix(MATRIX_ORTHO);
        if (backend != null) backend.ortho(left, right, bottom, top, near, far);
    }

    public static void glTranslated(double x, double y, double z) {
        var backend = rawMatrix(MATRIX_TRANSLATE);
        if (backend != null) backend.translate(x, y, z);
    }

    public static void glScaled(double x, double y, double z) {
        var backend = rawMatrix(MATRIX_SCALE);
        if (backend != null) backend.scale((float) x, (float) y, (float) z);
    }

    public static void glRotated(double angle, double x, double y, double z) {
        var backend = rawMatrix(MATRIX_ROTATE);
        if (backend != null) backend.rotate((float) angle, (float) x, (float) y, (float) z);
    }

    /**
     * R-287: raw {@code nglMultMatrixf}/{@code nglMultMatrixd}/{@code nglLoadMatrixf}/{@code nglLoadMatrixd}
     * routes for glless mode. Under {@code GL_ZERO_TO_ONE} on {@code GL_PROJECTION}, a guest such as FP2's
     * {@code MatrixHelper.reversedZ} installs its reversed-Z projection with a raw {@code GL11.glMultMatrix},
     * which never passes through {@code GlStateManager} or {@code DirectGlCaptureEntry.SEM_MULT_MATRIX} in
     * glless mode. Outside {@code ZERO_TO_ONE} or {@code GL_PROJECTION} (or inside {@code Project.gluPerspective}
     * or {@code GlStateManager.multMatrix}), this route is a no-op so forward-Z single-owner invariants stay intact.
     */
    public static void glMultMatrixf(long address) {
        applyRawProjectionMatrix(address, false, false);
    }

    public static void glMultMatrixd(long address) {
        applyRawProjectionMatrix(address, true, false);
    }

    public static void glLoadMatrixf(long address) {
        applyRawProjectionMatrix(address, false, true);
    }

    public static void glLoadMatrixd(long address) {
        applyRawProjectionMatrix(address, true, true);
    }

    private static void applyRawProjectionMatrix(long address, boolean isDouble, boolean load) {
        var backend = load ? org.soutalab.facet.vulkan.FacetBackends.current() : rawMatrix(MATRIX_MULT);
        if (address == 0L) {
            return;
        }
        if (org.soutalab.facet.vulkan.ClipControlState.current().depthMode()
                != org.soutalab.facet.vulkan.ClipControlState.ZERO_TO_ONE) {
            return;
        }
        org.soutalab.facet.vulkan.lane2.Lane2StateMirror mirror =
                org.soutalab.facet.vulkan.lane2.Lane2StateMirror.current();
        if (mirror.matrixMode() != 0x1701
                || Boolean.TRUE.equals(org.soutalab.facet.vulkan.lane2.Lane2StateMirror.GLU_PERSPECTIVE_ACTIVE.get())) {
            return;
        }
        if (!load && backend == null && org.soutalab.facet.vulkan.FacetBackends.current() != null) {
            // Skipped by rawMatrix(MATRIX_MULT): came from GlStateManager.multMatrix which already mirrored it.
            return;
        }
        if (isDouble) {
            java.nio.DoubleBuffer doubles = org.lwjgl.system.MemoryUtil.memDoubleBuffer(address, 16);
            float[] floats = new float[16];
            for (int i = 0; i < 16; i++) {
                floats[i] = (float) doubles.get(i);
            }
            if (load) {
                org.soutalab.facet.glcompat.GLSMMatrices.glLoadMatrix(doubles.duplicate());
                if (backend != null) {
                    backend.loadIdentity();
                    backend.multiplyMatrix(java.nio.FloatBuffer.wrap(floats));
                } else {
                    mirror.immediate().loadMatrix(floats);
                }
            } else {
                org.soutalab.facet.glcompat.GLSMMatrices.glMultMatrix(doubles.duplicate());
                if (backend != null) {
                    backend.multiplyMatrix(java.nio.FloatBuffer.wrap(floats));
                } else {
                    mirror.immediate().multiplyMatrix(floats);
                }
            }
        } else {
            java.nio.FloatBuffer floats = org.lwjgl.system.MemoryUtil.memFloatBuffer(address, 16);
            if (load) {
                org.soutalab.facet.glcompat.GLSMMatrices.glLoadMatrix(floats.duplicate());
                if (backend != null) {
                    backend.loadIdentity();
                    backend.multiplyMatrix(floats);
                } else {
                    mirror.immediate().loadMatrixBuffer(floats);
                }
            } else {
                org.soutalab.facet.glcompat.GLSMMatrices.glMultMatrix(floats.duplicate());
                if (backend != null) {
                    backend.multiplyMatrix(floats);
                } else {
                    mirror.immediate().multiplyMatrixBuffer(floats);
                }
            }
        }
    }

    /**
     * A raw {@code GL11.glColor*} call: the same two destinations {@code GlStateManager.color}'s hook feeds, the font's
     * current colour and the backend's colour mirror.
     * <p>
     * The natives were no-ops, so a Mod that set its colour through GL11 itself drew with whatever colour vanilla last
     * set: GVCLib's exhaust sets {@code glColor4f(1, 1, 1, throttle * 0.03)} and drew opaque - a black and green sheet
     * across the screen where OpenGL draws a faint plume (E2E leg a4-bounds-b, group fmt=9 texture=233). A vanilla
     * {@code GlStateManager.color} that reaches here after its hook only sets the same value again, which is harmless:
     * unlike a matrix operation, a colour does not accumulate.
     */
    public static void glColor4f(float red, float green, float blue, float alpha) {
        org.soutalab.facet.impl.font.FacetFontGlyphCapture.currentColor(red, green, blue, alpha);
        // The legacy immediate capture keeps its own current colour: glBegin geometry carries the colour at vertex
        // time, and the mirror's colour is state the batch path reads later.
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
                try {
                    org.soutalab.facet.glcompat.GLSMCurrentAttribs.glColor4f(red, green, blue, alpha);
                } finally {
                    org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
                }
        var backend = org.soutalab.facet.vulkan.FacetBackends.current();
        if (backend != null) backend.setColor(red, green, blue, alpha);
        // Keep GlStateManager's colour cache honest. 1.12.2's `GlStateManager.color` only reaches GL when the value
        // differs from its cached ColorState, and a Mod that sets its colour through GL11 itself changes GL's current
        // colour without that cache knowing. The next `GlStateManager.color` with the value the cache already holds is
        // then elided and the Mod's colour stays in force - measured on Supersymmetry's title screen, whose black
        // `glColor3f(0,0,0)` fill runs before every image: CustomMainMenu's `GlStateManager.color(1,1,1,1)` was
        // elided, so the slideshow background (1920x1080), the banner (10000x450) and the frame were all recorded with
        // colour 0,0,0,1 and drawn black (`FACET_LEGACY_RUN ... colour=0.0,0.0,0.0,1.0`), while the button images -
        // which follow a colour the cache did not already hold - were drawn white. Setting the cache to the colour GL
        // actually holds makes the next same-value call emit, which is the call the game meant to make. A call that
        // does not change the cache elides here, so a vanilla colour costs nothing extra and cannot recurse: the
        // re-entry runs after the cache already holds this value.
        try {
            net.minecraft.client.renderer.GlStateManager.color(red, green, blue, alpha);
        } catch (Throwable absent) {
            // The CPU contract's probe runs the transformed LWJGL surface in a plain JVM: the game's cache is not on
            // that classpath, and its absence is a property of the probe rather than a renderer fault.
        }
    }

    // ---- legacy immediate mode, routed by the transformer ----
    public static void glLegacyBegin(int mode) {
        // DP-26: while the font capture's window is open, a vanilla FontRenderer begin belongs to
        // the capture, not the converter - suppress it (and count it) instead of double-drawing.
        if (org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.isFontWindowActive()) {
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.noteFontWindowSuppressed();
            return;
        }
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMDraws.glBegin(mode);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    public static void glLegacyEnd() {
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMDraws.glEnd();
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    public static void glLegacyVertex3f(float x, float y, float z) {
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMDraws.glVertex3f(x, y, z);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    /** {@code glVertex2f}: the two-component spelling flat legacy geometry uses; z stays at GL's current zero. */
    public static void glLegacyVertex2f(float x, float y) {
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMDraws.glVertex2f(x, y);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    /** {@code glVertex2d}, narrowed to the float layout. */
    public static void glLegacyVertex2d(double x, double y) {
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMDraws.glVertex2d(x, y);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    /** {@code glVertex3d}: the double spelling a mod uses when it rounds its own positions. */
    public static void glLegacyVertex3d(double x, double y, double z) {
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMDraws.glVertex3d(x, y, z);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    /** {@code glVertex4f}: the capture projects by {@code w}, as GL does. */
    public static void glLegacyVertex4f(float x, float y, float z, float w) {
        if (w == 0.0f) {
            return; // a vertex with w=0 has no finite position
        }
        if (w != 1.0f) {
            x /= w;
            y /= w;
            z /= w;
        }
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMDraws.glVertex3f(x, y, z);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    /** {@code glVertex4d}, narrowed before the projection. */
    public static void glLegacyVertex4d(double x, double y, double z, double w) {
        glLegacyVertex4f((float) x, (float) y, (float) z, (float) w);
    }

    /** {@code glVertex2i}: the integer spelling GL rounds to float. */
    public static void glLegacyVertex2i(int x, int y) {
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMDraws.glVertex2i(x, y);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    public static void glLegacyVertex3i(int x, int y, int z) {
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMDraws.glVertex3i(x, y, z);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    /** {@code glVertex4i}: the capture projects by {@code w}, as the float spelling does. */
    public static void glLegacyVertex4i(int x, int y, int z, int w) {
        glLegacyVertex4f(x, y, z, w);
    }

    /** {@code glVertex2s}: a {@code (SS)V} caller leaves the shorts sign-extended in int locals. */
    public static void glLegacyVertex2s(int x, int y) {
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMDraws.glVertex2f(x, y);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    public static void glLegacyVertex3s(int x, int y, int z) {
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMDraws.glVertex3f(x, y, z);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    /** {@code glVertex4s}: short locals arrive sign-extended; projects by {@code w} like the other 4-forms. */
    public static void glLegacyVertex4s(int x, int y, int z, int w) {
        glLegacyVertex4f(x, y, z, w);
    }

    /**
     * {@code glVertex2fv/3fv/4fv} and the dv/iv/sv spellings: the pointer is the first component of one
     * vertex, and the count says how many components the call names. The texcoord family already routes
     * its buffer forms; a vertex spelling left unrouted loses the vertex itself, not just its state.
     */
    public static void glLegacyVertexV(int type, int count, long address) {
        if (address == 0L || count < 2) {
            return;
        }
        float x = facet$legacyCoord(type, address, 0);
        float y = facet$legacyCoord(type, address, 1);
        if (count == 2) {
            glLegacyVertex2f(x, y);
        } else if (count == 3) {
            glLegacyVertex3f(x, y, facet$legacyCoord(type, address, 2));
        } else {
            glLegacyVertex4f(x, y, facet$legacyCoord(type, address, 2), facet$legacyCoord(type, address, 3));
        }
    }

    public static void glLegacyTexCoord2f(float u, float v) {
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMCurrentAttribs.glTexCoord2f(u, v);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    public static void glLegacyTexCoord2d(double u, double v) {
        glLegacyTexCoord2f((float) u, (float) v);
    }

    /** {@code glTexCoord2i}/{@code glTexCoord2s}: narrowed to the float coordinate the capture stores. */
    public static void glLegacyTexCoord2i(int u, int v) {
        glLegacyTexCoord2f(u, v);
    }

    public static void glLegacyTexCoord2s(int u, int v) {
        glLegacyTexCoord2f(u, v);
    }

    /**
     * {@code glMultiTexCoord2f}: unit 0 is the coordinate every immediate layout here carries, so it is the same call as
     * {@code glTexCoord2f}; any other unit is counted rather than written into that one pair.
     */
    public static void glLegacyMultiTexCoord2f(int unit, float u, float v) {
        // Wave 17: units 0 and 1 only update current texcoord / lightmap attributes without touching
        // GL raster or lighting state registers, so they do not need a Lane-3 register sync round-trip.
        if (unit == 0x84C0 || unit == 0x84C1) {
            org.soutalab.facet.glcompat.GLSMCurrentAttribs.glMultiTexCoord2f(unit, u, v);
            return;
        }
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMCurrentAttribs.glMultiTexCoord2f(unit, u, v);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    // ---- the other component counts and widths of the same current-value coordinate ----
    //
    // The two-component float spelling is not the only way a mod sets its texture coordinate. GL defines
    // glTexCoord1/2/3/4 x b/s/i/f/d (and the buffer forms) as writes to one current set, and a spelling left on the
    // generic no-op keeps the previous UV - the wrong-atlas-region class the two-component routes were added for. The
    // immediate layouts here carry exactly one (s, t) pair, so every spelling converges on {@code texCoord}: a
    // one-component call leaves t at zero (GL's default for the components it does not name), and the third and fourth
    // components have no consumer in a two-component layout. That last part is a limitation worth naming: a
    // {@code glTexCoord4f} with q != 1 is a projected coordinate, and the projection is not applied here because the
    // capture stores nothing to apply it with. It is still strictly less wrong than dropping the call.

    /** {@code glTexCoord1f}: s, with GL's default t of zero. */
    public static void glLegacyTexCoordF(float s, float t) {
        glLegacyTexCoord2f(s, t);
    }

    /** {@code glTexCoord1d}/{@code glTexCoord3d}/{@code glTexCoord4d}, narrowed before the write. */
    public static void glLegacyTexCoordD(double s, double t) {
        glLegacyTexCoordF((float) s, (float) t);
    }

    /** {@code glTexCoord1i}/{@code glTexCoord3i}/{@code glTexCoord4i}; short locals arrive sign-extended. */
    public static void glLegacyTexCoordI(int s, int t) {
        glLegacyTexCoordF((float) s, (float) t);
    }

    /** The multi-texture forms of the same rule: unit 0 is the pair, every other unit is counted by the stub. */
    public static void glLegacyMultiTexCoordF(int unit, float s, float t) {
        glLegacyMultiTexCoord2f(unit, s, t);
    }

    public static void glLegacyMultiTexCoordD(int unit, double s, double t) {
        glLegacyMultiTexCoordF(unit, (float) s, (float) t);
    }

    public static void glLegacyMultiTexCoordI(int unit, int s, int t) {
        glLegacyMultiTexCoordF(unit, (float) s, (float) t);
    }

    /** Species of the buffer forms below: the type the pointer's first components are stored as. */
    public static final int LEGACY_COORD_FLOAT = 1;
    public static final int LEGACY_COORD_DOUBLE = 2;
    public static final int LEGACY_COORD_INT = 3;
    public static final int LEGACY_COORD_SHORT = 4;

    /**
     * {@code glTexCoord1fv/2fv/3fv/4fv} and the dv/iv/sv spellings: the pointer is the first component of one current
     * coordinate, and the count says how many components the call names. Everything past the second is not carried by
     * these layouts, exactly as in the scalar routes above.
     */
    public static void glLegacyTexCoordV(int type, int count, long address) {
        if (address == 0L || count <= 0) {
            return;
        }
        glLegacyTexCoordF(facet$legacyCoord(type, address, 0),
                count > 1 ? facet$legacyCoord(type, address, 1) : 0.0F);
    }

    /** The multi-texture buffer forms; unit 0 reaches the pair and any other unit is counted. */
    public static void glLegacyMultiTexCoordV(int unit, int type, int count, long address) {
        if (address == 0L || count <= 0) {
            return;
        }
        glLegacyMultiTexCoordF(unit, facet$legacyCoord(type, address, 0),
                count > 1 ? facet$legacyCoord(type, address, 1) : 0.0F);
    }

    /** One component of a buffer-form coordinate, read at its own width and narrowed to the captured float. */
    private static float facet$legacyCoord(int type, long address, int index) {
        switch (type) {
            case LEGACY_COORD_FLOAT:
                return org.lwjgl.system.MemoryUtil.memGetFloat(address + (long) index * 4L);
            case LEGACY_COORD_DOUBLE:
                return (float) org.lwjgl.system.MemoryUtil.memGetDouble(address + (long) index * 8L);
            case LEGACY_COORD_INT:
                return (float) org.lwjgl.system.MemoryUtil.memGetInt(address + (long) index * 4L);
            case LEGACY_COORD_SHORT:
                return (float) org.lwjgl.system.MemoryUtil.memGetShort(address + (long) index * 2L);
            default:
                return 0.0F;
        }
    }

    /** {@code glRectf}: one complete quad, expanded by the capture into four texcoord/vertex pairs. */
    public static void glLegacyRectf(float x1, float y1, float x2, float y2) {
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMDraws.glBegin(7); // GL_QUADS
            org.soutalab.facet.glcompat.GLSMCurrentAttribs.glTexCoord2f(0.0f, 0.0f);
            org.soutalab.facet.glcompat.GLSMDraws.glVertex3f(x1, y1, 0.0f);
            org.soutalab.facet.glcompat.GLSMCurrentAttribs.glTexCoord2f(1.0f, 0.0f);
            org.soutalab.facet.glcompat.GLSMDraws.glVertex3f(x2, y1, 0.0f);
            org.soutalab.facet.glcompat.GLSMCurrentAttribs.glTexCoord2f(1.0f, 1.0f);
            org.soutalab.facet.glcompat.GLSMDraws.glVertex3f(x2, y2, 0.0f);
            org.soutalab.facet.glcompat.GLSMCurrentAttribs.glTexCoord2f(0.0f, 1.0f);
            org.soutalab.facet.glcompat.GLSMDraws.glVertex3f(x1, y2, 0.0f);
            org.soutalab.facet.glcompat.GLSMDraws.glEnd();
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    /** {@code glRectd}, narrowed to the float layout the capture stores. */
    public static void glLegacyRectd(double x1, double y1, double x2, double y2) {
        glLegacyRectf((float) x1, (float) y1, (float) x2, (float) y2);
    }

    /** {@code glRecti}: GL rounds the corners to float, which is what the layout carries. */
    public static void glLegacyRecti(int x1, int y1, int x2, int y2) {
        glLegacyRectf(x1, y1, x2, y2);
    }

    /** {@code glRects}: a {@code (SSSS)V} caller leaves the shorts sign-extended in int locals. */
    public static void glLegacyRects(int x1, int y1, int x2, int y2) {
        glLegacyRectf(x1, y1, x2, y2);
    }

    /** {@code glColor4ub}: the bytes are unsigned and map to [0, 1], as GL does. */
    public static void glColor4ub(byte red, byte green, byte blue, byte alpha) {
        glColor4f((red & 0xFF) / 255.0F, (green & 0xFF) / 255.0F, (blue & 0xFF) / 255.0F, (alpha & 0xFF) / 255.0F);
    }

    /** {@code glColor3fv/glColor4fv}: the float-buffer spellings LWJGL's array overloads call natively. */
    public static void glColor3fv(long address) {
        if (address == 0L) {
            return;
        }
        glColor4f(org.lwjgl.system.MemoryUtil.memGetFloat(address),
                org.lwjgl.system.MemoryUtil.memGetFloat(address + 4L),
                org.lwjgl.system.MemoryUtil.memGetFloat(address + 8L), 1.0F);
    }

    public static void glColor4fv(long address) {
        if (address == 0L) {
            return;
        }
        glColor4f(org.lwjgl.system.MemoryUtil.memGetFloat(address),
                org.lwjgl.system.MemoryUtil.memGetFloat(address + 4L),
                org.lwjgl.system.MemoryUtil.memGetFloat(address + 8L),
                org.lwjgl.system.MemoryUtil.memGetFloat(address + 12L));
    }

    /** {@code glColor3bv/glColor4bv/3ubv/4ubv}: the byte-buffer spellings, scaled like glColor4ub. */
    public static void glColor3bv(long address) {
        if (address == 0L) {
            return;
        }
        glColor4b(org.lwjgl.system.MemoryUtil.memGetByte(address),
                org.lwjgl.system.MemoryUtil.memGetByte(address + 1L),
                org.lwjgl.system.MemoryUtil.memGetByte(address + 2L), (byte) -1);
    }

    public static void glColor4bv(long address) {
        if (address == 0L) {
            return;
        }
        glColor4b(org.lwjgl.system.MemoryUtil.memGetByte(address),
                org.lwjgl.system.MemoryUtil.memGetByte(address + 1L),
                org.lwjgl.system.MemoryUtil.memGetByte(address + 2L),
                org.lwjgl.system.MemoryUtil.memGetByte(address + 3L));
    }

    public static void glColor3ubv(long address) {
        if (address == 0L) {
            return;
        }
        glColor4ub(org.lwjgl.system.MemoryUtil.memGetByte(address),
                org.lwjgl.system.MemoryUtil.memGetByte(address + 1L),
                org.lwjgl.system.MemoryUtil.memGetByte(address + 2L), (byte) -1);
    }

    public static void glColor4ubv(long address) {
        if (address == 0L) {
            return;
        }
        glColor4ub(org.lwjgl.system.MemoryUtil.memGetByte(address),
                org.lwjgl.system.MemoryUtil.memGetByte(address + 1L),
                org.lwjgl.system.MemoryUtil.memGetByte(address + 2L),
                org.lwjgl.system.MemoryUtil.memGetByte(address + 3L));
    }

    /**
     * {@code glColor4b/glColor3b}: the same scaling the callers of glColor4ub expect. GL's signed normalization maps
     * -128..127 onto the same 0..255 byte range, and the game-side colour writers fill these bytes as unsigned values,
     * so the unsigned interpretation is what keeps a mod's colour matching its own glColor4ub spelling.
     */
    /** One integer colour component as GL's [0, 1] float, read unsigned at its own width. */
    private static float colourComponent(byte value) {
        return (value & 0xFF) / 255.0F;
    }

    private static float colourComponent(short value) {
        return (value & 0xFFFF) / 65535.0F;
    }

    private static float colourComponent(int value) {
        // Through a long: the top bit of the int would otherwise make the division negative.
        return (float) ((value & 0xFFFFFFFFL) / 4294967295.0);
    }

    public static void glColor4b(byte red, byte green, byte blue, byte alpha) {
        glColor4f(colourComponent(red),
                colourComponent(green),
                colourComponent(blue),
                colourComponent(alpha));
    }

    /**
     * {@code glColor4s/glColor4us}: the short widths, scaled by 65535 through the same rule as the byte and int ones.
     * <p>
     * Reading them as unsigned is what makes {@code (short) 65535} white: a Java caller has no unsigned short, so the
     * bit pattern is how it writes the maximum, exactly as {@code (byte) 255} is how it writes white to glColor4ub.
     * <p>
     * The parameters are {@code int} because that is what a {@code (SSSS)V} caller leaves in its locals, and the
     * transformer's integer emitter loads exactly those: the narrowing back to {@code short} is where the width, and
     * therefore the scale, is decided.
     */
    public static void glColor4s(int red, int green, int blue, int alpha) {
        glColor4f(colourComponent((short) red),
                colourComponent((short) green),
                colourComponent((short) blue),
                colourComponent((short) alpha));
    }

    public static void glColor4us(int red, int green, int blue, int alpha) {
        glColor4s(red, green, blue, alpha);
    }

    /**
     * {@code glColor4i/glColor4ui}: the 32-bit widths, scaled by 2^32-1. {@code -1} is 0xFFFFFFFF and therefore white,
     * which is the value a caller writes when it means the maximum of an unsigned int.
     */
    public static void glColor4i(int red, int green, int blue, int alpha) {
        glColor4f(colourComponent(red),
                colourComponent(green),
                colourComponent(blue),
                colourComponent(alpha));
    }

    public static void glColor4ui(int red, int green, int blue, int alpha) {
        glColor4i(red, green, blue, alpha);
    }

    /**
     * The short/int buffer spellings, which are what LWJGL's {@code ShortBuffer}/{@code IntBuffer} overloads call.
     * Each reads its own width and funnels into the scalar form above, so one scale rule covers the whole family; the
     * 3-component forms take GL's default alpha of 1.
     */
    public static void glColor3sv(long address) {
        if (address == 0L) {
            return;
        }
        glColor4s(org.lwjgl.system.MemoryUtil.memGetShort(address),
                org.lwjgl.system.MemoryUtil.memGetShort(address + 2L),
                org.lwjgl.system.MemoryUtil.memGetShort(address + 4L), -1);
    }

    public static void glColor4sv(long address) {
        if (address == 0L) {
            return;
        }
        glColor4s(org.lwjgl.system.MemoryUtil.memGetShort(address),
                org.lwjgl.system.MemoryUtil.memGetShort(address + 2L),
                org.lwjgl.system.MemoryUtil.memGetShort(address + 4L),
                org.lwjgl.system.MemoryUtil.memGetShort(address + 6L));
    }

    public static void glColor3usv(long address) {
        if (address == 0L) {
            return;
        }
        glColor4us(org.lwjgl.system.MemoryUtil.memGetShort(address),
                org.lwjgl.system.MemoryUtil.memGetShort(address + 2L),
                org.lwjgl.system.MemoryUtil.memGetShort(address + 4L), -1);
    }

    public static void glColor4usv(long address) {
        if (address == 0L) {
            return;
        }
        glColor4us(org.lwjgl.system.MemoryUtil.memGetShort(address),
                org.lwjgl.system.MemoryUtil.memGetShort(address + 2L),
                org.lwjgl.system.MemoryUtil.memGetShort(address + 4L),
                org.lwjgl.system.MemoryUtil.memGetShort(address + 6L));
    }

    public static void glColor3iv(long address) {
        if (address == 0L) {
            return;
        }
        glColor4i(org.lwjgl.system.MemoryUtil.memGetInt(address),
                org.lwjgl.system.MemoryUtil.memGetInt(address + 4L),
                org.lwjgl.system.MemoryUtil.memGetInt(address + 8L), -1);
    }

    public static void glColor4iv(long address) {
        if (address == 0L) {
            return;
        }
        glColor4i(org.lwjgl.system.MemoryUtil.memGetInt(address),
                org.lwjgl.system.MemoryUtil.memGetInt(address + 4L),
                org.lwjgl.system.MemoryUtil.memGetInt(address + 8L),
                org.lwjgl.system.MemoryUtil.memGetInt(address + 12L));
    }

    public static void glColor3uiv(long address) {
        if (address == 0L) {
            return;
        }
        glColor4ui(org.lwjgl.system.MemoryUtil.memGetInt(address),
                org.lwjgl.system.MemoryUtil.memGetInt(address + 4L),
                org.lwjgl.system.MemoryUtil.memGetInt(address + 8L), -1);
    }

    public static void glColor4uiv(long address) {
        if (address == 0L) {
            return;
        }
        glColor4ui(org.lwjgl.system.MemoryUtil.memGetInt(address),
                org.lwjgl.system.MemoryUtil.memGetInt(address + 4L),
                org.lwjgl.system.MemoryUtil.memGetInt(address + 8L),
                org.lwjgl.system.MemoryUtil.memGetInt(address + 12L));
    }

    /** {@code glColor3dv/glColor4dv}: the double-buffer spellings, narrowed to the float mirror. */
    public static void glColor3dv(long address) {
        if (address == 0L) {
            return;
        }
        glColor4f((float) org.lwjgl.system.MemoryUtil.memGetDouble(address),
                (float) org.lwjgl.system.MemoryUtil.memGetDouble(address + 8L),
                (float) org.lwjgl.system.MemoryUtil.memGetDouble(address + 16L), 1.0F);
    }

    public static void glColor4dv(long address) {
        if (address == 0L) {
            return;
        }
        glColor4f((float) org.lwjgl.system.MemoryUtil.memGetDouble(address),
                (float) org.lwjgl.system.MemoryUtil.memGetDouble(address + 8L),
                (float) org.lwjgl.system.MemoryUtil.memGetDouble(address + 16L),
                (float) org.lwjgl.system.MemoryUtil.memGetDouble(address + 24L));
    }

    /**
     * A raw {@code GL11.glAlphaFunc}: cutout rendering reads the comparison, and a mod that sets it straight through
     * GL11 (the ATM3 pack's mods do - 2583 calls in one world leg) had it answered with a zero, so the mirror kept
     * whichever comparison the last GlStateManager call left.
     */
    /**
     * Raw current-attribute setters with no vertex-format consumer here ({@code glIndex*},
     * {@code glFogCoord*}): the GLSM seat tracks the values so the matching queries answer what the
     * mod set instead of the initial value the VOID_NOOPS answer left behind.
     */
    public static void glIndexd(double index) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glIndexd(index);
    }

    public static void glIndexf(float index) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glIndexf(index);
    }

    public static void glIndexi(int index) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glIndexi(index);
    }

    public static void glIndexs(short index) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glIndexs(index);
    }

    public static void glIndexub(byte index) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glIndexub(index);
    }

    public static void glFogCoordf(float coord) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glFogCoordf(coord);
    }

    public static void glFogCoordd(double coord) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glFogCoordd(coord);
    }

    // Buffer (ngl pointer) spellings of the same setters (e109 union): read the single value and
    // forward to the scalar seat above.
    public static void glFogCoordfv(long address) {
        if (address != 0L) glFogCoordf(org.lwjgl.system.MemoryUtil.memGetFloat(address));
    }

    public static void glFogCoorddv(long address) {
        if (address != 0L) glFogCoordd(org.lwjgl.system.MemoryUtil.memGetDouble(address));
    }

    public static void glIndexfv(long address) {
        if (address != 0L) glIndexf(org.lwjgl.system.MemoryUtil.memGetFloat(address));
    }

    public static void glIndexdv(long address) {
        if (address != 0L) glIndexd(org.lwjgl.system.MemoryUtil.memGetDouble(address));
    }

    public static void glIndexiv(long address) {
        if (address != 0L) glIndexi(org.lwjgl.system.MemoryUtil.memGetInt(address));
    }

    public static void glIndexsv(long address) {
        if (address != 0L) glIndexs(org.lwjgl.system.MemoryUtil.memGetShort(address));
    }

    public static void glIndexubv(long address) {
        if (address != 0L) glIndexub(org.lwjgl.system.MemoryUtil.memGetByte(address));
    }

    /**
     * Raw {@code glRasterPos*}: the same guard refusal the mirrored GLStateManager path gives, so a
     * mod calling it raw is told (once) instead of having the call silently dropped while the
     * raster queries keep answering GL's initial values.
     */
    public static void glArrayElement(int index) {
        org.soutalab.facet.glcompat.GLSMDraws.glArrayElement(index);
    }

    public static void glRasterPos2f(float x, float y) {
        org.soutalab.facet.glcompat.GLSMDraws.glRasterPos2f(x, y);
    }

    public static void glRasterPos2d(double x, double y) {
        org.soutalab.facet.glcompat.GLSMDraws.glRasterPos2d(x, y);
    }

    public static void glRasterPos2i(int x, int y) {
        org.soutalab.facet.glcompat.GLSMDraws.glRasterPos2i(x, y);
    }

    public static void glRasterPos3f(float x, float y, float z) {
        org.soutalab.facet.glcompat.GLSMDraws.glRasterPos3f(x, y, z);
    }

    public static void glRasterPos3d(double x, double y, double z) {
        org.soutalab.facet.glcompat.GLSMDraws.glRasterPos3d(x, y, z);
    }

    public static void glRasterPos3i(int x, int y, int z) {
        org.soutalab.facet.glcompat.GLSMDraws.glRasterPos3i(x, y, z);
    }

    public static void glRasterPos4f(float x, float y, float z, float w) {
        org.soutalab.facet.glcompat.GLSMDraws.glRasterPos4f(x, y, z, w);
    }

    public static void glRasterPos4d(double x, double y, double z, double w) {
        org.soutalab.facet.glcompat.GLSMDraws.glRasterPos4d(x, y, z, w);
    }

    public static void glRasterPos4i(int x, int y, int z, int w) {
        org.soutalab.facet.glcompat.GLSMDraws.glRasterPos4i(x, y, z, w);
    }

    /** Raw glWindowPos and conditional-render/release-compiler verbs (e228): forwarded to the GLSMDraws seats. */
    public static void glWindowPos2d(double x, double y) {
        org.soutalab.facet.glcompat.GLSMDraws.glWindowPos2d(x, y);
    }

    public static void glWindowPos2f(float x, float y) {
        org.soutalab.facet.glcompat.GLSMDraws.glWindowPos2f(x, y);
    }

    public static void glWindowPos2i(int x, int y) {
        org.soutalab.facet.glcompat.GLSMDraws.glWindowPos2i(x, y);
    }

    public static void glWindowPos2s(short x, short y) {
        org.soutalab.facet.glcompat.GLSMDraws.glWindowPos2s(x, y);
    }

    public static void glWindowPos3d(double x, double y, double z) {
        org.soutalab.facet.glcompat.GLSMDraws.glWindowPos3d(x, y, z);
    }

    public static void glWindowPos3f(float x, float y, float z) {
        org.soutalab.facet.glcompat.GLSMDraws.glWindowPos3f(x, y, z);
    }

    public static void glWindowPos3i(int x, int y, int z) {
        org.soutalab.facet.glcompat.GLSMDraws.glWindowPos3i(x, y, z);
    }

    public static void glWindowPos3s(short x, short y, short z) {
        org.soutalab.facet.glcompat.GLSMDraws.glWindowPos3s(x, y, z);
    }

    public static void glWindowPos2dv(long address) {
        org.soutalab.facet.glcompat.GLSMDraws.glWindowPos2dv(address);
    }

    public static void glWindowPos2fv(long address) {
        org.soutalab.facet.glcompat.GLSMDraws.glWindowPos2fv(address);
    }

    public static void glWindowPos2iv(long address) {
        org.soutalab.facet.glcompat.GLSMDraws.glWindowPos2iv(address);
    }

    public static void glWindowPos2sv(long address) {
        org.soutalab.facet.glcompat.GLSMDraws.glWindowPos2sv(address);
    }

    public static void glWindowPos3dv(long address) {
        org.soutalab.facet.glcompat.GLSMDraws.glWindowPos3dv(address);
    }

    public static void glWindowPos3fv(long address) {
        org.soutalab.facet.glcompat.GLSMDraws.glWindowPos3fv(address);
    }

    public static void glWindowPos3iv(long address) {
        org.soutalab.facet.glcompat.GLSMDraws.glWindowPos3iv(address);
    }

    public static void glWindowPos3sv(long address) {
        org.soutalab.facet.glcompat.GLSMDraws.glWindowPos3sv(address);
    }

    public static void glBeginConditionalRender(int id, int mode) {
        org.soutalab.facet.glcompat.GLSMDraws.glBeginConditionalRender(id, mode);
    }

    public static void glEndConditionalRender() {
        org.soutalab.facet.glcompat.GLSMDraws.glEndConditionalRender();
    }

    public static void glReleaseShaderCompiler() {
        org.soutalab.facet.glcompat.GLSMDraws.glReleaseShaderCompiler();
    }

    /** Raw texture-view/multisample/APPLE-range/LPointer verbs (e232): forwarded to the GLSMDraws guard seats. */
    public static void glTextureView(int texture, int target, int origtexture, int internalformat,
            int minlevel, int numlevels, int minlayer, int numlayers) {
        org.soutalab.facet.glcompat.GLSMDraws.glTextureView(texture, target, origtexture, internalformat,
                minlevel, numlevels, minlayer, numlayers);
    }

    public static void glTexImage2DMultisample(int target, int samples, int internalformat,
            int width, int height, boolean fixedsamplelocations) {
        org.soutalab.facet.glcompat.GLSMDraws.glTexImage2DMultisample(target, samples, internalformat,
                width, height, fixedsamplelocations);
    }

    public static void glVertexArrayRangeAPPLE(int size, long pointer) {
        org.soutalab.facet.glcompat.GLSMDraws.glVertexArrayRangeAPPLE(size, pointer);
    }

    public static void glVertexArrayRangeEXT(int size, long pointer) {
        org.soutalab.facet.glcompat.GLSMDraws.glVertexArrayRangeEXT(size, pointer);
    }

    public static void glFlushVertexArrayRangeAPPLE(int length, long pointer) {
        org.soutalab.facet.glcompat.GLSMDraws.glFlushVertexArrayRangeAPPLE(length, pointer);
    }

    public static void glFlushVertexArrayRangeEXT(int length, long pointer) {
        org.soutalab.facet.glcompat.GLSMDraws.glFlushVertexArrayRangeEXT(length, pointer);
    }

    public static void glClientStorageAPPLE(int pname) {
        org.soutalab.facet.glcompat.GLSMDraws.glClientStorageAPPLE(pname);
    }

    public static void glDrawElementArrayAPPLE(int mode, int first, int count) {
        org.soutalab.facet.glcompat.GLSMDraws.glDrawElementArrayAPPLE(mode, first, count);
    }

    public static void glDrawRangeElementArrayAPPLE(int mode, int start, int end, int first, int count) {
        org.soutalab.facet.glcompat.GLSMDraws.glDrawRangeElementArrayAPPLE(mode, start, end, first, count);
    }

    public static void glMultiDrawElementArrayAPPLE(int mode, long first, long count, int primcount) {
        org.soutalab.facet.glcompat.GLSMDraws.glMultiDrawElementArrayAPPLE(mode, first, count, primcount);
    }

    public static void glMultiDrawRangeElementArrayAPPLE(int mode, int start, int end,
            long first, long count, int primcount) {
        org.soutalab.facet.glcompat.GLSMDraws.glMultiDrawRangeElementArrayAPPLE(mode, start, end,
                first, count, primcount);
    }

    public static void glVertexAttribLPointer(int index, int size, int type, boolean normalized,
            int stride, long pointer) {
        org.soutalab.facet.glcompat.GLSMDraws.glVertexAttribLPointer(index, size, type, normalized,
                stride, pointer);
    }

    /** Float twin of glGetTexLevelParameteriv (e232): same measured answer, written as float. */
    public static void glGetTexLevelParameterfv(int target, int level, int pname, long params) {
        int measured = org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.texLevelSize(target, level, pname);
        int value = org.soutalab.facet.vulkan.TextureLevelAnswer.withFallback(measured, pname);
        if (params == 0L) {
            return;
        }
        org.lwjgl.system.MemoryUtil.memPutFloat(params, (float) value);
    }

    /**
     * Named float level-parameter query (e232): the recorded level extent as a float, mirroring the
     * named int form. It used to write zero unconditionally, so a caller measuring a mip level
     * through the DSA float spelling divided by zero where the int spelling answered the record.
     */
    public static void glGetTextureLevelParameterfv(int texture, int level, int pname, long params) {
        if (params == 0L) {
            return;
        }
        int measured = org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry
                .texLevelSizeNamed(texture, level, pname);
        org.lwjgl.system.MemoryUtil.memPutFloat(params, (float) measured);
    }

    /** Double generic-attrib query (e232): written zero answer (no LPointer seat exists). */
    public static void glGetVertexAttribLdv(int index, int pname, long params) {
        if (params == 0L) {
            return;
        }
        org.lwjgl.system.MemoryUtil.memPutDouble(params, 0.0d);
    }

    /**
     * Raw transform-feedback / program-pipeline getter remainder (q-1267):
     * the varying declaration forwards to the GLSMDraws guard seat, and the
     * queries write the truthful empty answers for an engine with no TF
     * capture and no separable-program execution (not active, not paused,
     * no active program, empty log) instead of leaving caller buffers
     * untouched for LWJGL to read as uninitialised memory.
     */
    public static void glTransformFeedbackVaryings(int program, CharSequence[] varyings, int bufferMode) {
        org.soutalab.facet.glcompat.GLSMDraws.glTransformFeedbackVaryings(program, varyings, bufferMode);
    }

    public static void glTransformFeedbackVaryingsNative(int program, int count, long varyings, int bufferMode) {
        org.soutalab.facet.glcompat.GLSMDraws.glTransformFeedbackVaryings(program, null, bufferMode);
    }

    public static void glGetTransformFeedbackPipelineiv(int object, int pname, long params) {
        if (params != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(params, 0);
        }
    }

    public static void glGetProgramPipelineInfoLog(int pipeline, int bufSize, long length, long infoLog) {
        if (length != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(length, 0);
        }
        if (infoLog != 0L && bufSize > 0) {
            org.lwjgl.system.MemoryUtil.memPutByte(infoLog, (byte) 0);
        }
    }

    /**
     * Raw transform-feedback / program-pipeline verbs (e205 census): forwarded
     * to the GLSMDraws guard seats so a mod using them raw is told by name
     * instead of having the capture or pipeline draw silently counted away.
     */
    public static void glBindTransformFeedback(int target, int id) {
        org.soutalab.facet.glcompat.GLSMDraws.glBindTransformFeedback(target, id);
    }

    public static void glBeginTransformFeedback(int primitiveMode) {
        org.soutalab.facet.glcompat.GLSMDraws.glBeginTransformFeedback(primitiveMode);
    }

    public static void glEndTransformFeedback() {
        org.soutalab.facet.glcompat.GLSMDraws.glEndTransformFeedback();
    }

    public static void glPauseTransformFeedback() {
        org.soutalab.facet.glcompat.GLSMDraws.glPauseTransformFeedback();
    }

    public static void glResumeTransformFeedback() {
        org.soutalab.facet.glcompat.GLSMDraws.glResumeTransformFeedback();
    }

    public static void glDrawTransformFeedback(int mode, int id) {
        org.soutalab.facet.glcompat.GLSMDraws.glDrawTransformFeedback(mode, id);
    }

    public static void glDrawTransformFeedbackStream(int mode, int id, int stream) {
        org.soutalab.facet.glcompat.GLSMDraws.glDrawTransformFeedbackStream(mode, id, stream);
    }

    public static void glDrawTransformFeedbackInstanced(int mode, int id, int instanceCount) {
        org.soutalab.facet.glcompat.GLSMDraws.glDrawTransformFeedbackInstanced(mode, id, instanceCount);
    }

    public static void glDrawTransformFeedbackStreamInstanced(int mode, int id, int stream,
            int instanceCount) {
        org.soutalab.facet.glcompat.GLSMDraws.glDrawTransformFeedbackStreamInstanced(mode, id, stream,
                instanceCount);
    }

    public static void glBindProgramPipeline(int pipeline) {
        org.soutalab.facet.glcompat.GLSMDraws.glBindProgramPipeline(pipeline);
    }

    public static void glUseProgramStages(int pipeline, int stages, int program) {
        org.soutalab.facet.glcompat.GLSMDraws.glUseProgramStages(pipeline, stages, program);
    }

    public static void glActiveShaderProgram(int pipeline, int program) {
        org.soutalab.facet.glcompat.GLSMDraws.glActiveShaderProgram(pipeline, program);
    }

    public static void glValidateProgramPipeline(int pipeline) {
        org.soutalab.facet.glcompat.GLSMDraws.glValidateProgramPipeline(pipeline);
    }

    public static void glAlphaFunc(int func, float reference) {
        if (org.soutalab.facet.glcompat.GLSMDepthStencilAlpha.isComparisonFunc(func)
                && !Float.isNaN(reference)) {
            var backend = org.soutalab.facet.vulkan.FacetBackends.current();
            if (backend != null) backend.setAlphaFunc(func, reference);
            if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
                org.soutalab.facet.vulkan.lane2.RenderStateTable.current().setAlphaFunc(func, reference);
            }
            // Same reason as glDepthFunc: glPushAttrib(GL_COLOR_BUFFER_BIT) saves the comparison, and the stack that puts
            // it back is the stub's.
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.noteAlphaFunc(func, reference);
        }
        // GLSM owns the alpha comparison and enable the FFP fragment keys and CompatUniformManager read; the
        // backend mirror above is the Lane 2 draw seat and does not move it. A refused enum or NaN reference
        // still goes here so the refusal (and its error/display-list convention) lives in the GLSM owner.
        org.soutalab.facet.glcompat.GLSMDepthStencilAlpha.glAlphaFunc(func, reference);
    }

        /** Releases a sync id, as {@code glDeleteSync} does; the transformer used to answer this with a zero. */
    public static void glDeleteSync(long sync) {
        org.soutalab.facet.vulkan.GlsmNameLedger.current().removeSync(sync);
    }

    /**
     * A raw {@code GL11.glDepthFunc}: the pipelines carry the comparison, and mods and Immersive Railroading's own
     * passes set it straight through GL11. The state mirror has the value; without this route the call was answered
     * with a zero and the mirror kept whichever comparison the last mirrored call left.
     */
    public static void glDepthFunc(int func) {
        if (!org.soutalab.facet.glcompat.GLSMDepthStencilAlpha.isComparisonFunc(func)) {
            // Refuse before touching the backend/attrib mirrors; GLSM records
            // the invalid enum and leaves the recorded comparison unchanged.
            org.soutalab.facet.glcompat.GLSMDepthStencilAlpha.glDepthFunc(func);
            return;
        }
        var backend = org.soutalab.facet.vulkan.FacetBackends.current();
        if (backend != null) backend.depthFunc(func);
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            org.soutalab.facet.vulkan.lane2.RenderStateTable.current().setDepthFunc(func);
        }
        // The stub keeps the same value for its attribute stack: a glPushAttrib(GL_DEPTH_BUFFER_BIT) has to be able
        // to put the comparison back, and the stub is what owns that stack (the backend's mirror is what it reads
        // while one is installed, but a push may outlive the backend whose mirror it took the value from).
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.noteDepthFunc(func);
        org.soutalab.facet.glcompat.GLSMDepthStencilAlpha.glDepthFunc(func);
    }

        /** A raw {@code GL11.glDepthMask}, for the same reason as {@link #glColor4f}: canopies and overlays set it raw. */
    /** A raw {@code glFramebufferParameteri}: the no-attachments FBO default-shape ledger. */
    public static void glFramebufferParameteri(int target, int pname, int param) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glFramebufferParameteri(target, pname, param);
    }

    /** A raw {@code glNamedFramebufferParameteri}: the DSA spelling of the same ledger. */
    public static void glNamedFramebufferParameteri(int framebuffer, int pname, int param) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glNamedFramebufferParameteri(framebuffer, pname, param);
    }

    /** Raw {@code glGetFramebufferParameteriv}/{@code glGetNamedFramebufferParameteriv} readback. */
    public static void glGetFramebufferParameter(int targetOrFramebuffer, int pname, long params, boolean named) {
        if (params == 0L) return;
        int value = named
                ? org.soutalab.facet.glcompat.GLSMFramebuffer.glGetNamedFramebufferParameteri(targetOrFramebuffer, pname)
                : org.soutalab.facet.glcompat.GLSMFramebuffer.glGetFramebufferParameteri(targetOrFramebuffer, pname);
        org.lwjgl.system.MemoryUtil.memPutInt(params, value);
    }

    public static void glDepthMask(boolean mask) {
        org.soutalab.facet.glcompat.GLSMDepthStencilAlpha.glDepthMask(mask);
    }

    // Raw sampler/texture-unit setters (e94 census): each GLSM seat and its capture route
    // already existed; the transformer had no raw route, so a mod calling them straight
    // through GL33/GL45 fell into the counted fallback. The hint forwards to the same seat
    // the mirrored path writes, so readback and rendering agree.

    /** A raw {@code GL33.glBindSampler}: binds a sampler object to a texture unit. */
    public static void glBindSampler(int unit, int sampler) {
        org.soutalab.facet.glcompat.GLSMTextures.glBindSampler(unit, sampler);
    }

    /** A raw {@code GL33.glSamplerParameteri}: an integer sampler parameter. */
    public static void glSamplerParameteri(int sampler, int pname, int param) {
        org.soutalab.facet.glcompat.GLSMTextures.glSamplerParameteri(sampler, pname, param);
    }

    /** A raw {@code GL33.glSamplerParameterf}: a float sampler parameter. */
    public static void glSamplerParameterf(int sampler, int pname, float param) {
        org.soutalab.facet.glcompat.GLSMTextures.glSamplerParameterf(sampler, pname, param);
    }

    // Vector spellings (e163): the GLSM seats and capture routes already existed (e97), but the
    // transformer had no raw route for the pointer forms, so a mod setting wrap/filter/border
    // through glSamplerParameter{iv,Iiv,Iuiv,fv} straight through GL33 fell into the counted
    // fallback and the seat kept the last mirrored value. GL_TEXTURE_BORDER_COLOR (0x1004) is
    // the only four-component pname; every other sampler pname takes one value, matching the
    // capture route's read width.
    /** A raw {@code glSamplerParameteriv/Iiv/Iuiv} pointer form: integer sampler parameters. */
    public static void glSamplerParameterivPtr(int sampler, int pname, long params) {
        if (params == 0L) return;
        int n = pname == 0x1004 ? 4 : 1;
        int[] values = new int[n];
        for (int i = 0; i < n; i++) values[i] = org.lwjgl.system.MemoryUtil.memGetInt(params + 4L * i);
        org.soutalab.facet.glcompat.GLSMTextures.glSamplerParameteriv(sampler, pname, values);
    }

    /** A raw {@code glSamplerParameterfv} pointer form: float sampler parameters. */
    public static void glSamplerParameterfvPtr(int sampler, int pname, long params) {
        if (params == 0L) return;
        int n = pname == 0x1004 ? 4 : 1;
        float[] values = new float[n];
        for (int i = 0; i < n; i++) values[i] = org.lwjgl.system.MemoryUtil.memGetFloat(params + 4L * i);
        org.soutalab.facet.glcompat.GLSMTextures.glSamplerParameterfv(sampler, pname, values);
    }

    /** A raw {@code GL30.glGenerateMipmap}: regenerates the bound texture's mip chain. */
    public static void glGenerateMipmap(int target) {
        org.soutalab.facet.glcompat.GLSMTextures.glGenerateMipmap(target);
    }

    /** Raw ARB/NV bindless-texture handle verbs (e254): forwarded to the GLSMTextures seats. */
    public static long glGetTextureHandleARB(int texture) {
        return org.soutalab.facet.glcompat.GLSMTextures.glGetTextureHandle(texture);
    }

    public static long glGetTextureHandleNV(int texture) {
        return org.soutalab.facet.glcompat.GLSMTextures.glGetTextureHandle(texture);
    }

    public static long glGetTextureSamplerHandleARB(int texture, int sampler) {
        return org.soutalab.facet.glcompat.GLSMTextures.glGetTextureSamplerHandle(texture, sampler);
    }

    public static long glGetTextureSamplerHandleNV(int texture, int sampler) {
        return org.soutalab.facet.glcompat.GLSMTextures.glGetTextureSamplerHandle(texture, sampler);
    }

    public static long glGetImageHandleARB(int texture, int level, boolean layered, int layer, int format) {
        return org.soutalab.facet.glcompat.GLSMTextures.glGetImageHandle(texture, level, layered, layer, format);
    }

    public static long glGetImageHandleNV(int texture, int level, boolean layered, int layer, int format) {
        return org.soutalab.facet.glcompat.GLSMTextures.glGetImageHandle(texture, level, layered, layer, format);
    }

    public static void glMakeTextureHandleResidentARB(long handle) {
        org.soutalab.facet.glcompat.GLSMTextures.glMakeTextureHandleResident(handle);
    }

    public static void glMakeTextureHandleResidentNV(long handle) {
        org.soutalab.facet.glcompat.GLSMTextures.glMakeTextureHandleResident(handle);
    }

    public static void glMakeTextureHandleNonResidentARB(long handle) {
        org.soutalab.facet.glcompat.GLSMTextures.glMakeTextureHandleNonResident(handle);
    }

    public static void glMakeTextureHandleNonResidentNV(long handle) {
        org.soutalab.facet.glcompat.GLSMTextures.glMakeTextureHandleNonResident(handle);
    }

    public static void glMakeImageHandleResidentARB(long handle, int access) {
        org.soutalab.facet.glcompat.GLSMTextures.glMakeImageHandleResident(handle, access);
    }

    public static void glMakeImageHandleResidentNV(long handle, int access) {
        org.soutalab.facet.glcompat.GLSMTextures.glMakeImageHandleResident(handle, access);
    }

    public static void glMakeImageHandleNonResidentARB(long handle) {
        org.soutalab.facet.glcompat.GLSMTextures.glMakeImageHandleNonResident(handle);
    }

    public static void glMakeImageHandleNonResidentNV(long handle) {
        org.soutalab.facet.glcompat.GLSMTextures.glMakeImageHandleNonResident(handle);
    }

    public static boolean glIsTextureHandleResidentARB(long handle) {
        return org.soutalab.facet.glcompat.GLSMTextures.glIsTextureHandleResident(handle);
    }

    public static boolean glIsTextureHandleResidentNV(long handle) {
        return org.soutalab.facet.glcompat.GLSMTextures.glIsTextureHandleResident(handle);
    }

    public static boolean glIsImageHandleResidentARB(long handle) {
        return org.soutalab.facet.glcompat.GLSMTextures.glIsImageHandleResident(handle);
    }

    public static boolean glIsImageHandleResidentNV(long handle) {
        return org.soutalab.facet.glcompat.GLSMTextures.glIsImageHandleResident(handle);
    }

    public static void glUniformHandleui64ARB(int location, long value) {
        org.soutalab.facet.glcompat.GLSMTextures.glUniformHandleui64(location, value);
    }

    public static void glUniformHandleui64NV(int location, long value) {
        org.soutalab.facet.glcompat.GLSMTextures.glUniformHandleui64(location, value);
    }

    public static void glProgramUniformHandleui64ARB(int program, int location, long value) {
        org.soutalab.facet.glcompat.GLSMTextures.glProgramUniformHandleui64(program, location, value);
    }

    public static void glProgramUniformHandleui64NV(int program, int location, long value) {
        org.soutalab.facet.glcompat.GLSMTextures.glProgramUniformHandleui64(program, location, value);
    }

    public static void nglUniformHandleui64vARB(int location, int count, long address) {
        org.soutalab.facet.glcompat.GLSMTextures.glUniformHandleui64v(location, count, address);
    }

    public static void nglUniformHandleui64vNV(int location, int count, long address) {
        org.soutalab.facet.glcompat.GLSMTextures.glUniformHandleui64v(location, count, address);
    }

    public static void nglProgramUniformHandleui64vARB(int program, int location, int count, long address) {
        org.soutalab.facet.glcompat.GLSMTextures.glProgramUniformHandleui64v(program, location, count, address);
    }

    public static void nglProgramUniformHandleui64vNV(int program, int location, int count, long address) {
        org.soutalab.facet.glcompat.GLSMTextures.glProgramUniformHandleui64v(program, location, count, address);
    }

    /** A raw {@code GL45.glBindTextureUnit}: binds a texture to a unit without moving the active unit. */
    public static void glBindTextureUnit(int unit, int texture) {
        org.soutalab.facet.glcompat.GLSMTextures.glBindTextureUnit(unit, texture);
    }

    /** A raw {@code GL31.glUniformBlockBinding}: assigns a uniform block to a binding point. */
    public static void glUniformBlockBinding(int program, int blockIndex, int binding) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniformBlockBinding(program, blockIndex, binding);
    }

    /** A raw {@code GL11.glRenderMode}: the return value reports hits/feedback size, so it must reach the seat. */
    public static int glRenderMode(int mode) {
        return org.soutalab.facet.glcompat.GLSMDraws.glRenderMode(mode);
    }

    /** A raw {@code GL11.glPassThrough}: writes a marker token into the feedback buffer. */
    public static void glPassThrough(float token) {
        org.soutalab.facet.glcompat.GLSMDraws.glPassThrough(token);
    }

    /** A raw {@code GL11.glSelectBuffer}: routed to the seat, which warns selection is not emulated. */
    public static void glSelectBuffer(int size, long buffer) {
        if (size <= 0 || buffer == 0L) return;
        org.soutalab.facet.glcompat.GLSMDraws.glSelectBuffer(
                org.lwjgl.system.MemoryUtil.memIntBuffer(buffer, size));
    }

    /** A raw {@code GL11.glFeedbackBuffer}: hands the feedback buffer to the seat. */
    public static void glFeedbackBuffer(int size, int type, long buffer) {
        if (size <= 0 || buffer == 0L) return;
        org.soutalab.facet.glcompat.GLSMDraws.glFeedbackBuffer(type,
                org.lwjgl.system.MemoryUtil.memFloatBuffer(buffer, size));
    }

    /** A raw {@code GL11.glInitNames}: name-stack stub seat (deliberate, selection not emulated). */
    public static void glInitNames() {
        org.soutalab.facet.glcompat.GLSMDraws.glInitNames();
    }

    /** A raw {@code GL11.glPushName}: name-stack stub seat. */
    public static void glPushName(int name) {
        org.soutalab.facet.glcompat.GLSMDraws.glPushName(name);
    }

    /** A raw {@code GL11.glPopName}: name-stack stub seat. */
    public static void glPopName() {
        org.soutalab.facet.glcompat.GLSMDraws.glPopName();
    }

    /** A raw {@code GL11.glLoadName}: name-stack stub seat. */
    public static void glLoadName(int name) {
        org.soutalab.facet.glcompat.GLSMDraws.glLoadName(name);
    }

    // Raw GL43 vertex-binding family and image-unit binding: the GLSM seats served the
    // mirrored path, but no raw route answered these spellings, so a mod setting up a VAO
    // through GL43 (or binding an image unit through GL42) straight through LWJGL fell into
    // the counted fallback and the seat kept its previous state (e166 census).
    public static void glBindVertexBuffer(int bindingindex, int buffer, long offset, int stride) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glBindVertexBuffer(bindingindex, buffer, offset, stride);
    }

    public static void glVertexAttribBinding(int attribindex, int bindingindex) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glVertexAttribBinding(attribindex, bindingindex);
    }

    public static void glVertexAttribFormat(int attribindex, int size, int type, boolean normalized, int relativeoffset) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glVertexAttribFormat(attribindex, size, type, normalized, relativeoffset);
    }

    public static void glVertexAttribIFormat(int attribindex, int size, int type, int relativeoffset) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glVertexAttribIFormat(attribindex, size, type, relativeoffset);
    }

    public static void glBindImageTexture(int unit, int texture, int level, boolean layered, int layer, int access, int format) {
        org.soutalab.facet.glcompat.GLSMTextures.glBindImageTexture(unit, texture, level, layered, layer, access, format);
    }

    /** A raw {@code GL15.glBeginQuery}: starts the occlusion/timer query the result routes answer for. */
    public static void glBeginQuery(int target, int id) {
        org.soutalab.facet.glcompat.GLSMQueries.glBeginQuery(target, id);
    }

    /** A raw {@code GL15.glEndQuery}: closes the active query on {@code target}. */
    public static void glEndQuery(int target) {
        org.soutalab.facet.glcompat.GLSMQueries.glEndQuery(target);
    }

    /** A raw {@code GL33.glQueryCounter}: records the timer counter into the query object. */
    public static void glQueryCounter(int id, int target) {
        org.soutalab.facet.glcompat.GLSMQueries.glQueryCounter(id, target);
    }

    /** A raw {@code GL11.glFlush}: submits pending work without waiting for completion. */
    public static void glFlush() {
        org.soutalab.facet.glcompat.GLSMDraws.glFlush();
    }

    /** A raw {@code GL11.glFinish}: the synchronisation point mods wait on before reading back. */
    public static void glFinish() {
        org.soutalab.facet.glcompat.GLSMDraws.glFinish();
    }

    /**
     * Raw program-setup remainder (e230): attribute/fragment-output location
     * binding forwards to the existing GLSMPrograms seats (only the raw route
     * was missing); indexed output binding, shader-storage block binding,
     * subroutine selection and non-square uniform matrices forward to guard
     * seats that refuse by name. The introspection queries write the truthful
     * empty answers (GL_INVALID_INDEX per uniform name, zeroed integers,
     * empty names) instead of leaving caller buffers untouched.
     */
    public static void glBindAttribLocation(int program, int index, CharSequence name) {
        org.soutalab.facet.glcompat.GLSMPrograms.glBindAttribLocation(program, index, name);
    }

    public static void glBindAttribLocationNative(int program, int index, long name) {
        glBindAttribLocation(program, index, name == 0L ? null : org.lwjgl.system.MemoryUtil.memUTF8(name));
    }

    public static void glBindFragDataLocation(int program, int colorNumber, CharSequence name) {
        org.soutalab.facet.glcompat.GLSMPrograms.glBindFragDataLocation(program, colorNumber, name);
    }

    public static void glBindFragDataLocationNative(int program, int colorNumber, long name) {
        glBindFragDataLocation(program, colorNumber,
                name == 0L ? null : org.lwjgl.system.MemoryUtil.memUTF8(name));
    }

    public static void glBindFragDataLocationIndexed(int program, int colorNumber, int index, CharSequence name) {
        org.soutalab.facet.glcompat.GLSMPrograms.glBindFragDataLocationIndexed(program, colorNumber, index, name);
    }

    public static void glBindFragDataLocationIndexedNative(int program, int colorNumber, int index, long name) {
        glBindFragDataLocationIndexed(program, colorNumber, index,
                name == 0L ? null : org.lwjgl.system.MemoryUtil.memUTF8(name));
    }

    public static void glShaderStorageBlockBinding(int program, int storageBlockIndex, int storageBlockBinding) {
        org.soutalab.facet.glcompat.GLSMPrograms.glShaderStorageBlockBinding(
                program, storageBlockIndex, storageBlockBinding);
    }

    public static void glUniformSubroutinesiv(int shaderType, java.nio.IntBuffer indices) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniformSubroutinesiv(shaderType, indices);
    }

    public static void glUniformSubroutinesivNative(int shaderType, int count, long indices) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniformSubroutinesiv(shaderType, null);
    }

    public static void glUniformMatrix2x3fv(int location, boolean transpose, java.nio.FloatBuffer value) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniformMatrixNonSquarefv("glUniformMatrix2x3fv");
    }

    public static void glUniformMatrix2x3fvNative(int location, int count, boolean transpose, long value) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniformMatrixNonSquarefv("glUniformMatrix2x3fv");
    }

    public static void glUniformMatrix2x4fv(int location, boolean transpose, java.nio.FloatBuffer value) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniformMatrixNonSquarefv("glUniformMatrix2x4fv");
    }

    public static void glUniformMatrix2x4fvNative(int location, int count, boolean transpose, long value) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniformMatrixNonSquarefv("glUniformMatrix2x4fv");
    }

    public static void glUniformMatrix3x2fv(int location, boolean transpose, java.nio.FloatBuffer value) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniformMatrixNonSquarefv("glUniformMatrix3x2fv");
    }

    public static void glUniformMatrix3x2fvNative(int location, int count, boolean transpose, long value) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniformMatrixNonSquarefv("glUniformMatrix3x2fv");
    }

    public static void glUniformMatrix3x4fv(int location, boolean transpose, java.nio.FloatBuffer value) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniformMatrixNonSquarefv("glUniformMatrix3x4fv");
    }

    public static void glUniformMatrix3x4fvNative(int location, int count, boolean transpose, long value) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniformMatrixNonSquarefv("glUniformMatrix3x4fv");
    }

    public static void glUniformMatrix4x2fv(int location, boolean transpose, java.nio.FloatBuffer value) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniformMatrixNonSquarefv("glUniformMatrix4x2fv");
    }

    public static void glUniformMatrix4x2fvNative(int location, int count, boolean transpose, long value) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniformMatrixNonSquarefv("glUniformMatrix4x2fv");
    }

    public static void glUniformMatrix4x3fv(int location, boolean transpose, java.nio.FloatBuffer value) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniformMatrixNonSquarefv("glUniformMatrix4x3fv");
    }

    public static void glUniformMatrix4x3fvNative(int location, int count, boolean transpose, long value) {
        org.soutalab.facet.glcompat.GLSMPrograms.glUniformMatrixNonSquarefv("glUniformMatrix4x3fv");
    }

    public static void glGetUniformIndices(int program, CharSequence[] uniformNames,
            java.nio.IntBuffer uniformIndices) {
        if (uniformIndices == null) {
            return;
        }
        int count = Math.min(uniformNames == null ? 0 : uniformNames.length, uniformIndices.remaining());
        for (int i = 0; i < count; i++) {
            uniformIndices.put(uniformIndices.position() + i, -1); // GL_INVALID_INDEX
        }
    }

    public static void glGetUniformIndicesNative(int program, int uniformCount, long uniformNames,
            long uniformIndices) {
        if (uniformIndices == 0L || uniformCount <= 0) {
            return;
        }
        int bounded = Math.min(uniformCount, 1 << 16);
        for (int i = 0; i < bounded; i++) {
            org.lwjgl.system.MemoryUtil.memPutInt(uniformIndices + (long) i * 4L, -1); // GL_INVALID_INDEX
        }
    }

    public static void glGetActiveAtomicCounterBufferiv(int program, int bufferIndex, int pname,
            java.nio.IntBuffer params) {
        if (params != null && params.hasRemaining()) {
            params.put(params.position(), 0);
        }
    }

    public static void glGetActiveAtomicCounterBufferivNative(int program, int bufferIndex, int pname,
            long params) {
        if (params != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(params, 0);
        }
    }

    public static void glGetActiveSubroutineUniformiv(int program, int shaderType, int index, int pname,
            java.nio.IntBuffer values) {
        if (values != null && values.hasRemaining()) {
            values.put(values.position(), 0);
        }
    }

    public static void glGetActiveSubroutineUniformivNative(int program, int shaderType, int index, int pname,
            long values) {
        if (values != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(values, 0);
        }
    }

    public static void glGetProgramStageiv(int program, int shaderType, int pname, java.nio.IntBuffer values) {
        if (values != null && values.hasRemaining()) {
            values.put(values.position(), 0);
        }
    }

    public static void glGetProgramStageivNative(int program, int shaderType, int pname, long values) {
        if (values != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(values, 0);
        }
    }

    public static void glGetActiveSubroutineUniformName(int program, int shaderType, int index, int bufSize,
            java.nio.IntBuffer length, java.nio.ByteBuffer name) {
        if (length != null && length.hasRemaining()) {
            length.put(length.position(), 0);
        }
        if (name != null && bufSize > 0 && name.hasRemaining()) {
            name.put(name.position(), (byte) 0);
        }
    }

    public static void glGetActiveSubroutineUniformNameNative(int program, int shaderType, int index, int bufSize,
            long length, long name) {
        glGetSubroutineNameEmpty(bufSize, length, name);
    }

    public static void glGetActiveSubroutineName(int program, int shaderType, int index, int bufSize,
            java.nio.IntBuffer length, java.nio.ByteBuffer name) {
        if (length != null && length.hasRemaining()) {
            length.put(length.position(), 0);
        }
        if (name != null && bufSize > 0 && name.hasRemaining()) {
            name.put(name.position(), (byte) 0);
        }
    }

    public static void glGetActiveSubroutineNameNative(int program, int shaderType, int index, int bufSize,
            long length, long name) {
        glGetSubroutineNameEmpty(bufSize, length, name);
    }

    private static void glGetSubroutineNameEmpty(int bufSize, long length, long name) {
        if (length != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(length, 0);
        }
        if (name != 0L && bufSize > 0) {
            org.lwjgl.system.MemoryUtil.memPutByte(name, (byte) 0);
        }
    }

    /** A raw {@code glColorTable}: ARB_imaging guard seat (e229). */
    public static void glColorTable(int target, int internalformat, int width, int format, int type, java.nio.ByteBuffer data) {
        org.soutalab.facet.glcompat.GLSMDraws.glColorTable(target, internalformat, width, format, type, data);
    }

    /** A raw {@code nColorTable} (pointer form): ARB_imaging guard seat (e229). */
    public static void glColorTablePtr(int target, int internalformat, int width, int format, int type, long data) {
        org.soutalab.facet.glcompat.GLSMDraws.glColorTable(target, internalformat, width, format, type, null);
    }

    /** A raw {@code glColorSubTable}: ARB_imaging guard seat (e229). */
    public static void glColorSubTable(int target, int start, int count, int format, int type, java.nio.ByteBuffer data) {
        org.soutalab.facet.glcompat.GLSMDraws.glColorSubTable(target, start, count, format, type, data);
    }

    /** A raw {@code nColorSubTable} (pointer form): ARB_imaging guard seat (e229). */
    public static void glColorSubTablePtr(int target, int start, int count, int format, int type, long data) {
        org.soutalab.facet.glcompat.GLSMDraws.glColorSubTable(target, start, count, format, type, null);
    }

    /** A raw {@code glCopyColorTable}: ARB_imaging guard seat (e229). */
    public static void glCopyColorTable(int target, int internalformat, int x, int y, int width) {
        org.soutalab.facet.glcompat.GLSMDraws.glCopyColorTable(target, internalformat, x, y, width);
    }

    /** A raw {@code glCopyColorSubTable}: ARB_imaging guard seat (e229). */
    public static void glCopyColorSubTable(int target, int start, int x, int y, int width) {
        org.soutalab.facet.glcompat.GLSMDraws.glCopyColorSubTable(target, start, x, y, width);
    }

    /** A raw {@code glGetColorTable}: ARB_imaging guard seat (e229). */
    public static void glGetColorTable(int target, int format, int type, java.nio.ByteBuffer data) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetColorTable(target, format, type, data);
    }

    /** A raw {@code nGetColorTable} (pointer form): ARB_imaging guard seat (e229). */
    public static void glGetColorTablePtr(int target, int format, int type, long data) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetColorTable(target, format, type, null);
    }

    /** A raw {@code glGetColorTableParameteriv}: ARB_imaging guard seat (e229). */
    public static void glGetColorTableParameteriv(int target, int pname, java.nio.IntBuffer params) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetColorTableParameteriv(target, pname, params);
    }

    /** A raw {@code nGetColorTableParameteriv} (pointer form): ARB_imaging guard seat (e229). */
    public static void glGetColorTableParameterivPtr(int target, int pname, long params) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetColorTableParameteriv(target, pname, null);
        if (params != 0L) org.lwjgl.system.MemoryUtil.memPutInt(params, 0);
    }

    /** A raw {@code glGetColorTableParameterfv}: ARB_imaging guard seat (e229). */
    public static void glGetColorTableParameterfv(int target, int pname, java.nio.FloatBuffer params) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetColorTableParameterfv(target, pname, params);
    }

    /** A raw {@code nGetColorTableParameterfv} (pointer form): ARB_imaging guard seat (e229). */
    public static void glGetColorTableParameterfvPtr(int target, int pname, long params) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetColorTableParameterfv(target, pname, null);
        if (params != 0L) org.lwjgl.system.MemoryUtil.memPutFloat(params, 0.0f);
    }

    /** A raw {@code glConvolutionFilter1D}: ARB_imaging guard seat (e229). */
    public static void glConvolutionFilter1D(int target, int internalformat, int width, int format, int type, java.nio.ByteBuffer image) {
        org.soutalab.facet.glcompat.GLSMDraws.glConvolutionFilter1D(target, internalformat, width, format, type, image);
    }

    /** A raw {@code nConvolutionFilter1D} (pointer form): ARB_imaging guard seat (e229). */
    public static void glConvolutionFilter1DPtr(int target, int internalformat, int width, int format, int type, long image) {
        org.soutalab.facet.glcompat.GLSMDraws.glConvolutionFilter1D(target, internalformat, width, format, type, null);
    }

    /** A raw {@code glConvolutionFilter2D}: ARB_imaging guard seat (e229). */
    public static void glConvolutionFilter2D(int target, int internalformat, int width, int height, int format, int type, java.nio.ByteBuffer image) {
        org.soutalab.facet.glcompat.GLSMDraws.glConvolutionFilter2D(target, internalformat, width, height, format, type, image);
    }

    /** A raw {@code nConvolutionFilter2D} (pointer form): ARB_imaging guard seat (e229). */
    public static void glConvolutionFilter2DPtr(int target, int internalformat, int width, int height, int format, int type, long image) {
        org.soutalab.facet.glcompat.GLSMDraws.glConvolutionFilter2D(target, internalformat, width, height, format, type, null);
    }

    /** A raw {@code glConvolutionParameterf}: ARB_imaging guard seat (e229). */
    public static void glConvolutionParameterf(int target, int pname, float param) {
        org.soutalab.facet.glcompat.GLSMDraws.glConvolutionParameterf(target, pname, param);
    }

    /** A raw {@code glConvolutionParameteri}: ARB_imaging guard seat (e229). */
    public static void glConvolutionParameteri(int target, int pname, int param) {
        org.soutalab.facet.glcompat.GLSMDraws.glConvolutionParameteri(target, pname, param);
    }

    /** A raw {@code glConvolutionParameterfv}: ARB_imaging guard seat (e229). */
    public static void glConvolutionParameterfv(int target, int pname, java.nio.FloatBuffer params) {
        org.soutalab.facet.glcompat.GLSMDraws.glConvolutionParameterfv(target, pname, params);
    }

    /** A raw {@code nConvolutionParameterfv} (pointer form): ARB_imaging guard seat (e229). */
    public static void glConvolutionParameterfvPtr(int target, int pname, long params) {
        org.soutalab.facet.glcompat.GLSMDraws.glConvolutionParameterfv(target, pname, null);
    }

    /** A raw {@code glConvolutionParameteriv}: ARB_imaging guard seat (e229). */
    public static void glConvolutionParameteriv(int target, int pname, java.nio.IntBuffer params) {
        org.soutalab.facet.glcompat.GLSMDraws.glConvolutionParameteriv(target, pname, params);
    }

    /** A raw {@code nConvolutionParameteriv} (pointer form): ARB_imaging guard seat (e229). */
    public static void glConvolutionParameterivPtr(int target, int pname, long params) {
        org.soutalab.facet.glcompat.GLSMDraws.glConvolutionParameteriv(target, pname, null);
    }

    /** A raw {@code glCopyConvolutionFilter1D}: ARB_imaging guard seat (e229). */
    public static void glCopyConvolutionFilter1D(int target, int internalformat, int x, int y, int width) {
        org.soutalab.facet.glcompat.GLSMDraws.glCopyConvolutionFilter1D(target, internalformat, x, y, width);
    }

    /** A raw {@code glCopyConvolutionFilter2D}: ARB_imaging guard seat (e229). */
    public static void glCopyConvolutionFilter2D(int target, int internalformat, int x, int y, int width, int height) {
        org.soutalab.facet.glcompat.GLSMDraws.glCopyConvolutionFilter2D(target, internalformat, x, y, width, height);
    }

    /** A raw {@code glGetConvolutionFilter}: ARB_imaging guard seat (e229). */
    public static void glGetConvolutionFilter(int target, int format, int type, java.nio.ByteBuffer image) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetConvolutionFilter(target, format, type, image);
    }

    /** A raw {@code nGetConvolutionFilter} (pointer form): ARB_imaging guard seat (e229). */
    public static void glGetConvolutionFilterPtr(int target, int format, int type, long image) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetConvolutionFilter(target, format, type, null);
    }

    /** A raw {@code glGetConvolutionParameterfv}: ARB_imaging guard seat (e229). */
    public static void glGetConvolutionParameterfv(int target, int pname, java.nio.FloatBuffer params) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetConvolutionParameterfv(target, pname, params);
    }

    /** A raw {@code nGetConvolutionParameterfv} (pointer form): ARB_imaging guard seat (e229). */
    public static void glGetConvolutionParameterfvPtr(int target, int pname, long params) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetConvolutionParameterfv(target, pname, null);
        if (params != 0L) org.lwjgl.system.MemoryUtil.memPutFloat(params, 0.0f);
    }

    /** A raw {@code glGetConvolutionParameteriv}: ARB_imaging guard seat (e229). */
    public static void glGetConvolutionParameteriv(int target, int pname, java.nio.IntBuffer params) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetConvolutionParameteriv(target, pname, params);
    }

    /** A raw {@code nGetConvolutionParameteriv} (pointer form): ARB_imaging guard seat (e229). */
    public static void glGetConvolutionParameterivPtr(int target, int pname, long params) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetConvolutionParameteriv(target, pname, null);
        if (params != 0L) org.lwjgl.system.MemoryUtil.memPutInt(params, 0);
    }

    /** A raw {@code glSeparableFilter2D}: ARB_imaging guard seat (e229). */
    public static void glSeparableFilter2D(int target, int internalformat, int width, int height, int format, int type, java.nio.ByteBuffer row, java.nio.ByteBuffer column) {
        org.soutalab.facet.glcompat.GLSMDraws.glSeparableFilter2D(target, internalformat, width, height, format, type, row, column);
    }

    /** A raw {@code nSeparableFilter2D} (pointer form): ARB_imaging guard seat (e229). */
    public static void glSeparableFilter2DPtr(int target, int internalformat, int width, int height, int format, int type, long row, long column) {
        org.soutalab.facet.glcompat.GLSMDraws.glSeparableFilter2D(target, internalformat, width, height, format, type, null, null);
    }

    /** A raw {@code glGetSeparableFilter}: ARB_imaging guard seat (e229). */
    public static void glGetSeparableFilter(int target, int format, int type, java.nio.ByteBuffer row, java.nio.ByteBuffer column, java.nio.ByteBuffer span) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetSeparableFilter(target, format, type, row, column, span);
    }

    /** A raw {@code nGetSeparableFilter} (pointer form): ARB_imaging guard seat (e229). */
    public static void glGetSeparableFilterPtr(int target, int format, int type, long row, long column, long span) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetSeparableFilter(target, format, type, null, null, null);
    }

    /** A raw {@code glHistogram}: ARB_imaging guard seat (e229). */
    public static void glHistogram(int target, int width, int internalformat, boolean sink) {
        org.soutalab.facet.glcompat.GLSMDraws.glHistogram(target, width, internalformat, sink);
    }

    /** A raw {@code glResetHistogram}: ARB_imaging guard seat (e229). */
    public static void glResetHistogram(int target) {
        org.soutalab.facet.glcompat.GLSMDraws.glResetHistogram(target);
    }

    /** A raw {@code glGetHistogram}: ARB_imaging guard seat (e229). */
    public static void glGetHistogram(int target, boolean reset, int format, int type, java.nio.ByteBuffer values) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetHistogram(target, reset, format, type, values);
    }

    /** A raw {@code nGetHistogram} (pointer form): ARB_imaging guard seat (e229). */
    public static void glGetHistogramPtr(int target, boolean reset, int format, int type, long values) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetHistogram(target, reset, format, type, null);
    }

    /** A raw {@code glGetHistogramParameterfv}: ARB_imaging guard seat (e229). */
    public static void glGetHistogramParameterfv(int target, int pname, java.nio.FloatBuffer params) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetHistogramParameterfv(target, pname, params);
    }

    /** A raw {@code nGetHistogramParameterfv} (pointer form): ARB_imaging guard seat (e229). */
    public static void glGetHistogramParameterfvPtr(int target, int pname, long params) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetHistogramParameterfv(target, pname, null);
        if (params != 0L) org.lwjgl.system.MemoryUtil.memPutFloat(params, 0.0f);
    }

    /** A raw {@code glGetHistogramParameteriv}: ARB_imaging guard seat (e229). */
    public static void glGetHistogramParameteriv(int target, int pname, java.nio.IntBuffer params) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetHistogramParameteriv(target, pname, params);
    }

    /** A raw {@code nGetHistogramParameteriv} (pointer form): ARB_imaging guard seat (e229). */
    public static void glGetHistogramParameterivPtr(int target, int pname, long params) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetHistogramParameteriv(target, pname, null);
        if (params != 0L) org.lwjgl.system.MemoryUtil.memPutInt(params, 0);
    }

    /** A raw {@code glMinmax}: ARB_imaging guard seat (e229). */
    public static void glMinmax(int target, int internalformat, boolean sink) {
        org.soutalab.facet.glcompat.GLSMDraws.glMinmax(target, internalformat, sink);
    }

    /** A raw {@code glResetMinmax}: ARB_imaging guard seat (e229). */
    public static void glResetMinmax(int target) {
        org.soutalab.facet.glcompat.GLSMDraws.glResetMinmax(target);
    }

    /** A raw {@code glGetMinmax}: ARB_imaging guard seat (e229). */
    public static void glGetMinmax(int target, boolean reset, int format, int type, java.nio.ByteBuffer values) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetMinmax(target, reset, format, type, values);
    }

    /** A raw {@code nGetMinmax} (pointer form): ARB_imaging guard seat (e229). */
    public static void glGetMinmaxPtr(int target, boolean reset, int format, int type, long values) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetMinmax(target, reset, format, type, null);
    }

    /** A raw {@code glGetMinmaxParameterfv}: ARB_imaging guard seat (e229). */
    public static void glGetMinmaxParameterfv(int target, int pname, java.nio.FloatBuffer params) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetMinmaxParameterfv(target, pname, params);
    }

    /** A raw {@code nGetMinmaxParameterfv} (pointer form): ARB_imaging guard seat (e229). */
    public static void glGetMinmaxParameterfvPtr(int target, int pname, long params) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetMinmaxParameterfv(target, pname, null);
        if (params != 0L) org.lwjgl.system.MemoryUtil.memPutFloat(params, 0.0f);
    }

    /** A raw {@code glGetMinmaxParameteriv}: ARB_imaging guard seat (e229). */
    public static void glGetMinmaxParameteriv(int target, int pname, java.nio.IntBuffer params) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetMinmaxParameteriv(target, pname, params);
    }

    /** A raw {@code nGetMinmaxParameteriv} (pointer form): ARB_imaging guard seat (e229). */
    public static void glGetMinmaxParameterivPtr(int target, int pname, long params) {
        org.soutalab.facet.glcompat.GLSMDraws.glGetMinmaxParameteriv(target, pname, null);
        if (params != 0L) org.lwjgl.system.MemoryUtil.memPutInt(params, 0);
    }
    /** A raw {@code GL11.glMap1d} (buffer form): evaluator guard seat. */
    public static void glMap1d(int target, double u1, double u2, int stride, int order,
            java.nio.DoubleBuffer points) {
        org.soutalab.facet.glcompat.GLSMDraws.glMap1d(target, u1, u2, stride, order, points);
    }

    /** A raw {@code GL11.nglMap1d} (pointer form): evaluator guard seat. */
    public static void glMap1dPtr(int target, double u1, double u2, int stride, int order, long points) {
        org.soutalab.facet.glcompat.GLSMDraws.glMap1d(target, u1, u2, stride, order, null);
    }

    /** A raw {@code GL11.glMap1f} (buffer form): evaluator guard seat. */
    public static void glMap1f(int target, float u1, float u2, int stride, int order,
            java.nio.FloatBuffer points) {
        org.soutalab.facet.glcompat.GLSMDraws.glMap1f(target, u1, u2, stride, order, points);
    }

    /** A raw {@code GL11.nglMap1f} (pointer form): evaluator guard seat. */
    public static void glMap1fPtr(int target, float u1, float u2, int stride, int order, long points) {
        org.soutalab.facet.glcompat.GLSMDraws.glMap1f(target, u1, u2, stride, order, null);
    }

    /** A raw {@code GL11.glMap2d} (buffer form): evaluator guard seat. */
    public static void glMap2d(int target, double u1, double u2, int ustride, int uorder,
            double v1, double v2, int vstride, int vorder, java.nio.DoubleBuffer points) {
        org.soutalab.facet.glcompat.GLSMDraws.glMap2d(target, u1, u2, ustride, uorder,
                v1, v2, vstride, vorder, points);
    }

    /** A raw {@code GL11.nglMap2d} (pointer form): evaluator guard seat. */
    public static void glMap2dPtr(int target, double u1, double u2, int ustride, int uorder,
            double v1, double v2, int vstride, int vorder, long points) {
        org.soutalab.facet.glcompat.GLSMDraws.glMap2d(target, u1, u2, ustride, uorder,
                v1, v2, vstride, vorder, null);
    }

    /** A raw {@code GL11.glMap2f} (buffer form): evaluator guard seat. */
    public static void glMap2f(int target, float u1, float u2, int ustride, int uorder,
            float v1, float v2, int vstride, int vorder, java.nio.FloatBuffer points) {
        org.soutalab.facet.glcompat.GLSMDraws.glMap2f(target, u1, u2, ustride, uorder,
                v1, v2, vstride, vorder, points);
    }

    /** A raw {@code GL11.nglMap2f} (pointer form): evaluator guard seat. */
    public static void glMap2fPtr(int target, float u1, float u2, int ustride, int uorder,
            float v1, float v2, int vstride, int vorder, long points) {
        org.soutalab.facet.glcompat.GLSMDraws.glMap2f(target, u1, u2, ustride, uorder,
                v1, v2, vstride, vorder, null);
    }

    /** A raw {@code GL11.glMapGrid1d}: evaluator guard seat. */
    public static void glMapGrid1d(int un, double u1, double u2) {
        org.soutalab.facet.glcompat.GLSMDraws.glMapGrid1d(un, u1, u2);
    }

    /** A raw {@code GL11.glMapGrid1f}: evaluator guard seat. */
    public static void glMapGrid1f(int un, float u1, float u2) {
        org.soutalab.facet.glcompat.GLSMDraws.glMapGrid1f(un, u1, u2);
    }

    /** A raw {@code GL11.glMapGrid2d}: evaluator guard seat. */
    public static void glMapGrid2d(int un, double u1, double u2, int vn, double v1, double v2) {
        org.soutalab.facet.glcompat.GLSMDraws.glMapGrid2d(un, u1, u2, vn, v1, v2);
    }

    /** A raw {@code GL11.glMapGrid2f}: evaluator guard seat. */
    public static void glMapGrid2f(int un, float u1, float u2, int vn, float v1, float v2) {
        org.soutalab.facet.glcompat.GLSMDraws.glMapGrid2f(un, u1, u2, vn, v1, v2);
    }

    /** A raw {@code GL11.glEvalCoord1d}: evaluator guard seat. */
    public static void glEvalCoord1d(double u) {
        org.soutalab.facet.glcompat.GLSMDraws.glEvalCoord1d(u);
    }

    /** A raw {@code GL11.glEvalCoord1f}: evaluator guard seat. */
    public static void glEvalCoord1f(float u) {
        org.soutalab.facet.glcompat.GLSMDraws.glEvalCoord1f(u);
    }

    /** A raw {@code GL11.glEvalCoord1dv} (buffer form): evaluator guard seat. */
    public static void glEvalCoord1dv(java.nio.DoubleBuffer u) {
        org.soutalab.facet.glcompat.GLSMDraws.glEvalCoord1d(u == null ? 0.0 : u.get(u.position()));
    }

    /** A raw {@code GL11.nglEvalCoord1dv} (pointer form): evaluator guard seat. */
    public static void glEvalCoord1dvPtr(long u) {
        org.soutalab.facet.glcompat.GLSMDraws.glEvalCoord1d(0.0);
    }

    /** A raw {@code GL11.glEvalCoord1fv} (buffer form): evaluator guard seat. */
    public static void glEvalCoord1fv(java.nio.FloatBuffer u) {
        org.soutalab.facet.glcompat.GLSMDraws.glEvalCoord1f(u == null ? 0.0f : u.get(u.position()));
    }

    /** A raw {@code GL11.nglEvalCoord1fv} (pointer form): evaluator guard seat. */
    public static void glEvalCoord1fvPtr(long u) {
        org.soutalab.facet.glcompat.GLSMDraws.glEvalCoord1f(0.0f);
    }

    /** A raw {@code GL11.glEvalCoord2d}: evaluator guard seat. */
    public static void glEvalCoord2d(double u, double v) {
        org.soutalab.facet.glcompat.GLSMDraws.glEvalCoord2d(u, v);
    }

    /** A raw {@code GL11.glEvalCoord2f}: evaluator guard seat. */
    public static void glEvalCoord2f(float u, float v) {
        org.soutalab.facet.glcompat.GLSMDraws.glEvalCoord2f(u, v);
    }

    /** A raw {@code GL11.glEvalCoord2dv} (buffer form): evaluator guard seat. */
    public static void glEvalCoord2dv(java.nio.DoubleBuffer u) {
        org.soutalab.facet.glcompat.GLSMDraws.glEvalCoord2d(0.0, 0.0);
    }

    /** A raw {@code GL11.nglEvalCoord2dv} (pointer form): evaluator guard seat. */
    public static void glEvalCoord2dvPtr(long u) {
        org.soutalab.facet.glcompat.GLSMDraws.glEvalCoord2d(0.0, 0.0);
    }

    /** A raw {@code GL11.glEvalCoord2fv} (buffer form): evaluator guard seat. */
    public static void glEvalCoord2fv(java.nio.FloatBuffer u) {
        org.soutalab.facet.glcompat.GLSMDraws.glEvalCoord2f(0.0f, 0.0f);
    }

    /** A raw {@code GL11.nglEvalCoord2fv} (pointer form): evaluator guard seat. */
    public static void glEvalCoord2fvPtr(long u) {
        org.soutalab.facet.glcompat.GLSMDraws.glEvalCoord2f(0.0f, 0.0f);
    }

    /** A raw {@code GL11.glEvalMesh1}: evaluator guard seat. */
    public static void glEvalMesh1(int mode, int i1, int i2) {
        org.soutalab.facet.glcompat.GLSMDraws.glEvalMesh1(mode, i1, i2);
    }

    /** A raw {@code GL11.glEvalMesh2}: evaluator guard seat. */
    public static void glEvalMesh2(int mode, int i1, int i2, int j1, int j2) {
        org.soutalab.facet.glcompat.GLSMDraws.glEvalMesh2(mode, i1, i2, j1, j2);
    }

    /** A raw {@code GL11.glEvalPoint1}: evaluator guard seat. */
    public static void glEvalPoint1(int i) {
        org.soutalab.facet.glcompat.GLSMDraws.glEvalPoint1(i);
    }

    /** A raw {@code GL11.glEvalPoint2}: evaluator guard seat. */
    public static void glEvalPoint2(int i, int j) {
        org.soutalab.facet.glcompat.GLSMDraws.glEvalPoint2(i, j);
    }

    /** A raw {@code GL11.glPrioritizeTextures} (buffer form): advisory, explicit no-op seat. */
    public static void glPrioritizeTextures(java.nio.IntBuffer textures,
            java.nio.FloatBuffer priorities) {
        org.soutalab.facet.glcompat.GLSMDraws.glPrioritizeTextures(textures, priorities);
    }

    /** A raw {@code GL11.nglPrioritizeTextures} (pointer form): advisory, explicit no-op seat. */
    public static void glPrioritizeTexturesPtr(int n, long textures, long priorities) {
        org.soutalab.facet.glcompat.GLSMDraws.glPrioritizeTextures(null, null);
    }

    /** A raw {@code GL11.glAreTexturesResident} (buffer form): all resident by construction. */
    public static boolean glAreTexturesResident(java.nio.IntBuffer textures,
            java.nio.ByteBuffer residences) {
        return org.soutalab.facet.glcompat.GLSMDraws.glAreTexturesResident(textures, residences);
    }

    /** A raw {@code GL11.nglAreTexturesResident} (pointer form): all resident by construction. */
    public static boolean glAreTexturesResidentPtr(int n, long textures, long residences) {
        if (residences != 0L) {
            for (int i = 0; i < n; i++) {
                org.lwjgl.system.MemoryUtil.memPutByte(residences + i, (byte) 1);
            }
        }
        return true;
    }

    // Raw KHR_debug / GL43 debug family (e185 census): the GLSMDraws seats existed
    // (explicit no-ops in the executor, like the invalidate family), but the transformer
    // had no raw route, so a mod labelling objects or pushing debug groups straight
    // through GL43/KHRDebug/ARBDebugOutput fell into the counted fallback and was
    // reported as unmapped instead of reaching its seat.

    /** A raw {@code GL43.glObjectLabel} CharSequence form. */
    public static void glObjectLabel(int identifier, int name, CharSequence label) {
        org.soutalab.facet.glcompat.GLSMDraws.glObjectLabel(identifier, name, label);
    }

    /** A raw {@code GL43.glObjectLabel} buffer form; the label is UTF-8 in the buffer. */
    public static void glObjectLabel(int identifier, int name, java.nio.ByteBuffer label) {
        glObjectLabel(identifier, name,
                label == null ? null : org.lwjgl.system.MemoryUtil.memUTF8(label));
    }

    /** A raw {@code GL43.nglObjectLabel} pointer form; a negative length is NUL-terminated. */
    public static void glObjectLabelPtr(int identifier, int name, int length, long label) {
        glObjectLabel(identifier, name, label == 0L ? null
                : length < 0 ? org.lwjgl.system.MemoryUtil.memUTF8(label)
                        : org.lwjgl.system.MemoryUtil.memUTF8(label, length));
    }

    /** A raw {@code GL43.glPushDebugGroup} CharSequence form. */
    public static void glPushDebugGroup(int source, int id, CharSequence message) {
        org.soutalab.facet.glcompat.GLSMDraws.glPushDebugGroup(source, id, message);
    }

    /** A raw {@code GL43.glPushDebugGroup} buffer form; the message is UTF-8 in the buffer. */
    public static void glPushDebugGroup(int source, int id, java.nio.ByteBuffer message) {
        glPushDebugGroup(source, id,
                message == null ? null : org.lwjgl.system.MemoryUtil.memUTF8(message));
    }

    /** A raw {@code GL43.nglPushDebugGroup} pointer form; a negative length is NUL-terminated. */
    public static void glPushDebugGroupPtr(int source, int id, int length, long message) {
        glPushDebugGroup(source, id, message == 0L ? null
                : length < 0 ? org.lwjgl.system.MemoryUtil.memUTF8(message)
                        : org.lwjgl.system.MemoryUtil.memUTF8(message, length));
    }

    /** A raw {@code GL43.glPopDebugGroup}. */
    public static void glPopDebugGroup() {
        org.soutalab.facet.glcompat.GLSMDraws.glPopDebugGroup();
    }

    /** A raw {@code GL43.glDebugMessageInsert} CharSequence form (ARB spelling shares it). */
    public static void glDebugMessageInsert(int source, int type, int id, int severity,
            CharSequence buf) {
        org.soutalab.facet.glcompat.GLSMDraws.glDebugMessageInsert(source, type, id, severity, buf);
    }

    /** A raw {@code GL43.glDebugMessageInsert} buffer form; the message is UTF-8 in the buffer. */
    public static void glDebugMessageInsert(int source, int type, int id, int severity,
            java.nio.ByteBuffer buf) {
        glDebugMessageInsert(source, type, id, severity,
                buf == null ? null : org.lwjgl.system.MemoryUtil.memUTF8(buf));
    }

    /** A raw {@code GL43.nglDebugMessageInsert} pointer form; a negative length is NUL-terminated. */
    public static void glDebugMessageInsertPtr(int source, int type, int id, int severity,
            int length, long buf) {
        glDebugMessageInsert(source, type, id, severity, buf == 0L ? null
                : length < 0 ? org.lwjgl.system.MemoryUtil.memUTF8(buf)
                        : org.lwjgl.system.MemoryUtil.memUTF8(buf, length));
    }

    /** A raw {@code GL43.glDebugMessageControl} buffer form (ARB spelling shares it). */
    public static void glDebugMessageControl(int source, int type, int severity,
            java.nio.IntBuffer ids, boolean enabled) {
        org.soutalab.facet.glcompat.GLSMDraws.glDebugMessageControl(
                source, type, severity, ids, enabled);
    }

    /** A raw {@code GL43.glDebugMessageControl} count form: no id list is supplied. */
    public static void glDebugMessageControl(int source, int type, int severity, int count,
            boolean enabled) {
        glDebugMessageControl(source, type, severity, (java.nio.IntBuffer) null, enabled);
    }

    /** A raw {@code GL43.glDebugMessageControl} array form. */
    public static void glDebugMessageControl(int source, int type, int severity, int[] ids,
            boolean enabled) {
        glDebugMessageControl(source, type, severity,
                ids == null ? null : java.nio.IntBuffer.wrap(ids), enabled);
    }

    /** A raw {@code GL43.nglDebugMessageControl} pointer form. */
    public static void glDebugMessageControlPtr(int source, int type, int severity, int count,
            long ids, boolean enabled) {
        glDebugMessageControl(source, type, severity,
                ids == 0L || count <= 0 ? null
                        : org.lwjgl.system.MemoryUtil.memIntBuffer(ids, count),
                enabled);
    }

    /** A raw {@code GL11.glClearAccum}: routed to the seat, which guards the unsupported FFP op. */
    public static void glClearAccum(float red, float green, float blue, float alpha) {
        org.soutalab.facet.glcompat.GLSMDraws.glClearAccum(red, green, blue, alpha);
    }

    /** A raw {@code GL11.glPixelZoom}: routed to the seat, which guards the unsupported FFP op. */
    public static void glPixelZoom(float xfactor, float yfactor) {
        org.soutalab.facet.glcompat.GLSMDraws.glPixelZoom(xfactor, yfactor);
    }

    /** A raw {@code GL11.glPixelMapfv}: routed to the seat, which guards the unsupported FFP op. */
    public static void glPixelMapfv(int map, int mapsize, long values) {
        org.soutalab.facet.glcompat.GLSMDraws.glPixelMapfv(map, mapsize, values);
    }

    /** A raw {@code GL11.glPixelMapuiv}: routed to the seat, which guards the unsupported FFP op. */
    public static void glPixelMapuiv(int map, int mapsize, long values) {
        org.soutalab.facet.glcompat.GLSMDraws.glPixelMapuiv(map, mapsize, values);
    }

    /** A raw {@code GL11.glPixelMapusv}: routed to the seat, which guards the unsupported FFP op. */
    public static void glPixelMapusv(int map, int mapsize, long values) {
        org.soutalab.facet.glcompat.GLSMDraws.glPixelMapusv(map, mapsize, values);
    }

    /** A raw {@code GL11.glCopyPixels}: routed to the seat, which guards the unsupported FFP op. */
    public static void glCopyPixels(int x, int y, int width, int height, int type) {
        org.soutalab.facet.glcompat.GLSMDraws.glCopyPixels(x, y, width, height, type);
    }

    /** A raw {@code GL11.glDrawPixels}: routed to the seat, which guards the unsupported FFP op. */
    public static void glDrawPixels(int width, int height, int format, int type, long pixels) {
        org.soutalab.facet.glcompat.GLSMDraws.glDrawPixels(width, height, format, type, pixels);
    }

    /** A raw {@code GL11.glBitmap}: routed to the seat, which guards the unsupported FFP op. */
    public static void glBitmap(int width, int height, float xorig, float yorig,
            float xmove, float ymove, long bitmap) {
        org.soutalab.facet.glcompat.GLSMDraws.glBitmap(width, height, xorig, yorig, xmove, ymove, bitmap);
    }

    /** A raw {@code EXTCompiledVertexArray.glLockArraysEXT}: routed to the guard seat. */
    public static void glLockArraysEXT(int first, int count) {
        org.soutalab.facet.glcompat.GLSMDraws.glLockArraysEXT(first, count);
    }

    /** A raw {@code EXTCompiledVertexArray.glUnlockArraysEXT}: routed to the guard seat. */
    public static void glUnlockArraysEXT() {
        org.soutalab.facet.glcompat.GLSMDraws.glUnlockArraysEXT();
    }

    // Raw state setters (q-1187): each GLSM seat and its capture route already existed; the
    // transformer answered these names from its no-op set, so a mod setting them straight
    // through GL11/GL31 silently kept whichever value the last mirrored call left. The hint
    // forwards to the same seat the mirrored path writes, so readback and rendering agree.

    /** A raw {@code GL11.glDrawBuffer}: selects the colour attachment later clears and draws land in. */
    public static void glDrawBuffer(int mode) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glDrawBuffer(mode);
    }

    /** A raw {@code glNamedFramebufferDrawBuffer}: the DSA spelling of the same draw-buffer selection. */
    public static void glNamedFramebufferDrawBuffer(int framebuffer, int mode) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glNamedFramebufferDrawBuffer(framebuffer, mode);
    }

    /** A raw {@code GL11.glReadBuffer}: selects the attachment later pixel reads take from. */
    public static void glReadBuffer(int mode) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glReadBuffer(mode);
    }

    /** A raw {@code GL11.glLogicOp}: the colour logic operation the blend seat carries. */
    public static void glLogicOp(int opcode) {
        org.soutalab.facet.glcompat.GLSMBlend.glLogicOp(opcode);
    }

    /** A raw {@code GL11.glHint}: rasterizer hints (fog/perspective correction and friends). */
    public static void glHint(int target, int mode) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glHint(target, mode);
    }

    /** A raw {@code GL31.glPrimitiveRestartIndex}: the index value that restarts a primitive strip. */
    public static void glPrimitiveRestartIndex(int index) {
        org.soutalab.facet.glcompat.GLSMDraws.glPrimitiveRestartIndex(index);
    }

    /** A raw {@code GL20.glDrawBuffers}: selects which attachments later draws and clears land in. */
    public static void glDrawBuffersPtr(int count, long bufs) {
        if (count <= 0 || bufs == 0L) return;
        org.soutalab.facet.glcompat.GLSMFramebuffer.glDrawBuffers(
                org.lwjgl.system.MemoryUtil.memIntBuffer(bufs, count));
    }

    /** A raw {@code GL14.glSecondaryColor3f}: the colour-sum input the FFP shaders read. */
    public static void glSecondaryColor3f(float red, float green, float blue) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glSecondaryColor3f(red, green, blue);
    }

    /** A raw {@code GL14.glSecondaryColor3d}: the double spelling of the same seat. */
    public static void glSecondaryColor3d(double red, double green, double blue) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glSecondaryColor3d(red, green, blue);
    }

    /** A raw {@code GL14.glSecondaryColor3b}: the signed-byte spelling of the same seat. */
    public static void glSecondaryColor3b(byte red, byte green, byte blue) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glSecondaryColor3b(red, green, blue);
    }

    /** A raw {@code GL14.glSecondaryColor3ub}: the unsigned-byte spelling of the same seat. */
    public static void glSecondaryColor3ub(byte red, byte green, byte blue) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glSecondaryColor3ub(red, green, blue);
    }

    /** A raw {@code GL14.glSecondaryColor3s}: the signed-short spelling of the same seat. */
    public static void glSecondaryColor3s(short red, short green, short blue) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glSecondaryColor3s(red, green, blue);
    }

    /** A raw {@code GL14.glSecondaryColor3us}: the unsigned-short spelling of the same seat. */
    public static void glSecondaryColor3us(short red, short green, short blue) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glSecondaryColor3us(red, green, blue);
    }

    /** A raw {@code GL14.glSecondaryColor3i}: the signed-int spelling of the same seat. */
    public static void glSecondaryColor3i(int red, int green, int blue) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glSecondaryColor3i(red, green, blue);
    }

    /** A raw {@code GL14.glSecondaryColor3ui}: the unsigned-int spelling of the same seat. */
    public static void glSecondaryColor3ui(int red, int green, int blue) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glSecondaryColor3ui(red, green, blue);
    }

    // The buffer spellings LWJGL's Buffer overloads call: each reads its own width at the
    // pointer and funnels into the scalar form above, so one scale rule covers the family.
    // A null pointer is GL's no-value and leaves the seat untouched, as the colour readers do.

    public static void glSecondaryColor3bv(long address) {
        if (address == 0L) return;
        glSecondaryColor3b(org.lwjgl.system.MemoryUtil.memGetByte(address),
                org.lwjgl.system.MemoryUtil.memGetByte(address + 1L),
                org.lwjgl.system.MemoryUtil.memGetByte(address + 2L));
    }

    public static void glSecondaryColor3sv(long address) {
        if (address == 0L) return;
        glSecondaryColor3s(org.lwjgl.system.MemoryUtil.memGetShort(address),
                org.lwjgl.system.MemoryUtil.memGetShort(address + 2L),
                org.lwjgl.system.MemoryUtil.memGetShort(address + 4L));
    }

    public static void glSecondaryColor3iv(long address) {
        if (address == 0L) return;
        glSecondaryColor3i(org.lwjgl.system.MemoryUtil.memGetInt(address),
                org.lwjgl.system.MemoryUtil.memGetInt(address + 4L),
                org.lwjgl.system.MemoryUtil.memGetInt(address + 8L));
    }

    public static void glSecondaryColor3fv(long address) {
        if (address == 0L) return;
        glSecondaryColor3f(org.lwjgl.system.MemoryUtil.memGetFloat(address),
                org.lwjgl.system.MemoryUtil.memGetFloat(address + 4L),
                org.lwjgl.system.MemoryUtil.memGetFloat(address + 8L));
    }

    public static void glSecondaryColor3dv(long address) {
        if (address == 0L) return;
        glSecondaryColor3d(org.lwjgl.system.MemoryUtil.memGetDouble(address),
                org.lwjgl.system.MemoryUtil.memGetDouble(address + 8L),
                org.lwjgl.system.MemoryUtil.memGetDouble(address + 16L));
    }

    public static void glSecondaryColor3ubv(long address) {
        if (address == 0L) return;
        glSecondaryColor3ub(org.lwjgl.system.MemoryUtil.memGetByte(address),
                org.lwjgl.system.MemoryUtil.memGetByte(address + 1L),
                org.lwjgl.system.MemoryUtil.memGetByte(address + 2L));
    }

    public static void glSecondaryColor3usv(long address) {
        if (address == 0L) return;
        glSecondaryColor3us(org.lwjgl.system.MemoryUtil.memGetShort(address),
                org.lwjgl.system.MemoryUtil.memGetShort(address + 2L),
                org.lwjgl.system.MemoryUtil.memGetShort(address + 4L));
    }

    public static void glSecondaryColor3uiv(long address) {
        if (address == 0L) return;
        glSecondaryColor3ui(org.lwjgl.system.MemoryUtil.memGetInt(address),
                org.lwjgl.system.MemoryUtil.memGetInt(address + 4L),
                org.lwjgl.system.MemoryUtil.memGetInt(address + 8L));
    }

    // Raw generic vertex attributes: the GLSMCurrentAttribs seat existed for the mirrored
    // path, but no raw route answered these spellings, so a mod setting a constant attribute
    // straight through GL20 kept the executor's default (0, 0, 0, 1) (e155 census).
    public static void glVertexAttrib1s(int index, short v0) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib1s(index, v0);
    }

    public static void glVertexAttrib1f(int index, float v0) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib1f(index, v0);
    }

    public static void glVertexAttrib1d(int index, double v0) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib1d(index, v0);
    }

    public static void glVertexAttrib2s(int index, short v0, short v1) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib2s(index, v0, v1);
    }

    public static void glVertexAttrib2f(int index, float v0, float v1) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib2f(index, v0, v1);
    }

    public static void glVertexAttrib2d(int index, double v0, double v1) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib2d(index, v0, v1);
    }

    public static void glVertexAttrib3s(int index, short v0, short v1, short v2) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib3s(index, v0, v1, v2);
    }

    public static void glVertexAttrib3f(int index, float v0, float v1, float v2) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib3f(index, v0, v1, v2);
    }

    public static void glVertexAttrib3d(int index, double v0, double v1, double v2) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib3d(index, v0, v1, v2);
    }

    public static void glVertexAttrib4s(int index, short v0, short v1, short v2, short v3) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib4s(index, v0, v1, v2, v3);
    }

    public static void glVertexAttrib4f(int index, float v0, float v1, float v2, float v3) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib4f(index, v0, v1, v2, v3);
    }

    public static void glVertexAttrib4d(int index, double v0, double v1, double v2, double v3) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib4d(index, v0, v1, v2, v3);
    }

    public static void glVertexAttrib4Nub(int index, byte v0, byte v1, byte v2, byte v3) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib4Nub(index, v0, v1, v2, v3);
    }

    // Raw generic vertex attributes, vector and integer spellings (e222, q-1226; the scalar
    // float spellings are #1019). The GLSMCurrentAttribs seat existed for the mirrored path,
    // but no raw route answered these names, so a mod setting a constant attribute through
    // them kept the executor's default (0, 0, 0, 1). GL fills unnamed components from
    // (0, 0, 0, 1); the seat's 2f/3f/4f writes apply that fill, so each spelling narrows to
    // the matching write. The integer spellings convert to float because the executor's
    // generic-attribute store is float-only: values past 2^24 lose exactness, which is the
    // seat's stated limit, not a silent drop. A null pointer leaves the seat untouched.

    private static void vertexAttribFill(int index, float v0, float v1, float v2, float v3,
            int components) {
        switch (components) {
            case 1:
                org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib2f(index, v0, 0.0f);
                break;
            case 2:
                org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib2f(index, v0, v1);
                break;
            case 3:
                org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib3f(index, v0, v1, v2);
                break;
            default:
                org.soutalab.facet.glcompat.GLSMCurrentAttribs.glVertexAttrib4f(index, v0, v1, v2, v3);
                break;
        }
    }

    // Component kinds for the vector readers: width in bytes plus the conversion GL applies.
    private static final int ATTRIB_BYTE = 0;
    private static final int ATTRIB_SHORT = 1;
    private static final int ATTRIB_INT = 2;
    private static final int ATTRIB_FLOAT = 3;
    private static final int ATTRIB_DOUBLE = 4;
    private static final int ATTRIB_UBYTE = 5;
    private static final int ATTRIB_USHORT = 6;
    private static final int ATTRIB_UINT = 7;
    private static final int ATTRIB_NBYTE = 8;
    private static final int ATTRIB_NSHORT = 9;
    private static final int ATTRIB_NINT = 10;
    private static final int ATTRIB_NUBYTE = 11;
    private static final int ATTRIB_NUSHORT = 12;
    private static final int ATTRIB_NUINT = 13;

    private static float vertexAttribComponent(long address, int kind) {
        switch (kind) {
            case ATTRIB_BYTE:
                return org.lwjgl.system.MemoryUtil.memGetByte(address);
            case ATTRIB_SHORT:
                return org.lwjgl.system.MemoryUtil.memGetShort(address);
            case ATTRIB_INT:
                return org.lwjgl.system.MemoryUtil.memGetInt(address);
            case ATTRIB_FLOAT:
                return org.lwjgl.system.MemoryUtil.memGetFloat(address);
            case ATTRIB_DOUBLE:
                return (float) org.lwjgl.system.MemoryUtil.memGetDouble(address);
            case ATTRIB_UBYTE:
                return org.lwjgl.system.MemoryUtil.memGetByte(address) & 0xFF;
            case ATTRIB_USHORT:
                return org.lwjgl.system.MemoryUtil.memGetShort(address) & 0xFFFF;
            case ATTRIB_UINT:
                return (float) (org.lwjgl.system.MemoryUtil.memGetInt(address) & 0xFFFFFFFFL);
            case ATTRIB_NBYTE:
                return Math.max(-1.0f, org.lwjgl.system.MemoryUtil.memGetByte(address) / 127.0f);
            case ATTRIB_NSHORT:
                return Math.max(-1.0f, org.lwjgl.system.MemoryUtil.memGetShort(address) / 32767.0f);
            case ATTRIB_NINT:
                return Math.max(-1.0f, org.lwjgl.system.MemoryUtil.memGetInt(address) / 2147483647.0f);
            case ATTRIB_NUBYTE:
                return (org.lwjgl.system.MemoryUtil.memGetByte(address) & 0xFF) / 255.0f;
            case ATTRIB_NUSHORT:
                return (org.lwjgl.system.MemoryUtil.memGetShort(address) & 0xFFFF) / 65535.0f;
            default:
                return (float) ((org.lwjgl.system.MemoryUtil.memGetInt(address) & 0xFFFFFFFFL)
                        / 4294967295.0);
        }
    }

    private static void vertexAttribV(int index, long address, int components, int kind) {
        if (address == 0L) return;
        int width = kind == ATTRIB_BYTE || kind == ATTRIB_UBYTE || kind == ATTRIB_NBYTE
                || kind == ATTRIB_NUBYTE ? 1
                : kind == ATTRIB_SHORT || kind == ATTRIB_USHORT || kind == ATTRIB_NSHORT
                        || kind == ATTRIB_NUSHORT ? 2
                : kind == ATTRIB_DOUBLE ? 8 : 4;
        float[] values = {0.0f, 0.0f, 0.0f, 1.0f};
        for (int i = 0; i < components; i++) {
            values[i] = vertexAttribComponent(address + (long) i * width, kind);
        }
        vertexAttribFill(index, values[0], values[1], values[2], values[3], components);
    }

    public static void glVertexAttrib1sv(int index, long address) { vertexAttribV(index, address, 1, ATTRIB_SHORT); }
    public static void glVertexAttrib1fv(int index, long address) { vertexAttribV(index, address, 1, ATTRIB_FLOAT); }
    public static void glVertexAttrib1dv(int index, long address) { vertexAttribV(index, address, 1, ATTRIB_DOUBLE); }
    public static void glVertexAttrib2sv(int index, long address) { vertexAttribV(index, address, 2, ATTRIB_SHORT); }
    public static void glVertexAttrib2fv(int index, long address) { vertexAttribV(index, address, 2, ATTRIB_FLOAT); }
    public static void glVertexAttrib2dv(int index, long address) { vertexAttribV(index, address, 2, ATTRIB_DOUBLE); }
    public static void glVertexAttrib3sv(int index, long address) { vertexAttribV(index, address, 3, ATTRIB_SHORT); }
    public static void glVertexAttrib3fv(int index, long address) { vertexAttribV(index, address, 3, ATTRIB_FLOAT); }
    public static void glVertexAttrib3dv(int index, long address) { vertexAttribV(index, address, 3, ATTRIB_DOUBLE); }
    public static void glVertexAttrib4sv(int index, long address) { vertexAttribV(index, address, 4, ATTRIB_SHORT); }
    public static void glVertexAttrib4fv(int index, long address) { vertexAttribV(index, address, 4, ATTRIB_FLOAT); }
    public static void glVertexAttrib4dv(int index, long address) { vertexAttribV(index, address, 4, ATTRIB_DOUBLE); }
    public static void glVertexAttrib4bv(int index, long address) { vertexAttribV(index, address, 4, ATTRIB_BYTE); }
    public static void glVertexAttrib4iv(int index, long address) { vertexAttribV(index, address, 4, ATTRIB_INT); }
    public static void glVertexAttrib4ubv(int index, long address) { vertexAttribV(index, address, 4, ATTRIB_UBYTE); }
    public static void glVertexAttrib4usv(int index, long address) { vertexAttribV(index, address, 4, ATTRIB_USHORT); }
    public static void glVertexAttrib4uiv(int index, long address) { vertexAttribV(index, address, 4, ATTRIB_UINT); }
    public static void glVertexAttrib4Nbv(int index, long address) { vertexAttribV(index, address, 4, ATTRIB_NBYTE); }
    public static void glVertexAttrib4Nsv(int index, long address) { vertexAttribV(index, address, 4, ATTRIB_NSHORT); }
    public static void glVertexAttrib4Niv(int index, long address) { vertexAttribV(index, address, 4, ATTRIB_NINT); }
    public static void glVertexAttrib4Nubv(int index, long address) { vertexAttribV(index, address, 4, ATTRIB_NUBYTE); }
    public static void glVertexAttrib4Nusv(int index, long address) { vertexAttribV(index, address, 4, ATTRIB_NUSHORT); }
    public static void glVertexAttrib4Nuiv(int index, long address) { vertexAttribV(index, address, 4, ATTRIB_NUINT); }

    public static void glVertexAttribI1i(int index, int v0) { vertexAttribFill(index, v0, 0.0f, 0.0f, 1.0f, 1); }
    public static void glVertexAttribI2i(int index, int v0, int v1) { vertexAttribFill(index, v0, v1, 0.0f, 1.0f, 2); }
    public static void glVertexAttribI3i(int index, int v0, int v1, int v2) { vertexAttribFill(index, v0, v1, v2, 1.0f, 3); }
    public static void glVertexAttribI4i(int index, int v0, int v1, int v2, int v3) { vertexAttribFill(index, v0, v1, v2, v3, 4); }
    public static void glVertexAttribI1ui(int index, int v0) { vertexAttribFill(index, (float) (v0 & 0xFFFFFFFFL), 0.0f, 0.0f, 1.0f, 1); }
    public static void glVertexAttribI2ui(int index, int v0, int v1) { vertexAttribFill(index, (float) (v0 & 0xFFFFFFFFL), (float) (v1 & 0xFFFFFFFFL), 0.0f, 1.0f, 2); }
    public static void glVertexAttribI3ui(int index, int v0, int v1, int v2) { vertexAttribFill(index, (float) (v0 & 0xFFFFFFFFL), (float) (v1 & 0xFFFFFFFFL), (float) (v2 & 0xFFFFFFFFL), 1.0f, 3); }
    public static void glVertexAttribI4ui(int index, int v0, int v1, int v2, int v3) { vertexAttribFill(index, (float) (v0 & 0xFFFFFFFFL), (float) (v1 & 0xFFFFFFFFL), (float) (v2 & 0xFFFFFFFFL), (float) (v3 & 0xFFFFFFFFL), 4); }

    public static void glVertexAttribI1iv(int index, long address) { vertexAttribV(index, address, 1, ATTRIB_INT); }
    public static void glVertexAttribI2iv(int index, long address) { vertexAttribV(index, address, 2, ATTRIB_INT); }
    public static void glVertexAttribI3iv(int index, long address) { vertexAttribV(index, address, 3, ATTRIB_INT); }
    public static void glVertexAttribI4iv(int index, long address) { vertexAttribV(index, address, 4, ATTRIB_INT); }
    public static void glVertexAttribI1uiv(int index, long address) { vertexAttribV(index, address, 1, ATTRIB_UINT); }
    public static void glVertexAttribI2uiv(int index, long address) { vertexAttribV(index, address, 2, ATTRIB_UINT); }
    public static void glVertexAttribI3uiv(int index, long address) { vertexAttribV(index, address, 3, ATTRIB_UINT); }
    public static void glVertexAttribI4uiv(int index, long address) { vertexAttribV(index, address, 4, ATTRIB_UINT); }

    /** Maps the bound buffer's storage, as {@code glMapBuffer}/{@code glMapBufferRange} do; 0 is GL's NULL. */
    public static long glMapBuffer(int target, boolean range, long offset, long length, int access) {
        return org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mapBufferRoute(target, range, offset, length, access);
    }

    /** Raw {@code glGetNamedBufferParameteriv/i64v}: the named size query. */
    public static void glGetNamedBufferParameter(int name, int pname, long out, boolean wide) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getNamedBufferParameter(name, pname, out, wide);
    }

    /** Raw {@code glClearBufferData/SubData} and named forms: the zero fill of a buffer range. */
    public static void glClearBuffer(int targetOrName, boolean named, long offset, long size, long data) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.clearBufferRoute(targetOrName, named, offset, size, data);
    }

    /** The DSA mapping forms, where the buffer name is the first argument. */
    public static long glMapNamedBuffer(int name, boolean range, long offset, long length, int access) {
        return org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mapNamedBufferRoute(name, range, offset, length, access);
    }

    public static boolean glUnmapNamedBuffer(int name) {
        return org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.unmapNamedBufferRoute(name);
    }

    /** Unmaps the bound buffer, as {@code glUnmapBuffer} does. */
    public static boolean glUnmapBuffer(int target) {
        return org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.unmapBufferRoute(target);
    }

    /** Mirrors array-buffer storage, as {@code glBufferData(target, size, data, usage)} does. */
    public static void glBufferData(int target, long size, long data, int usage) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.bufferDataRoute(target, size, data);
    }

    /** Keeps the viewport query and the draw grouping key consistent after resize and offscreen passes. */
    public static void glViewport(int x, int y, int width, int height) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glViewport(x, y, width, height);
        if (!org.soutalab.facet.glcompat.GLSMRasterizer.isValidViewport(width, height)
                || org.soutalab.facet.glcompat.DisplayListManager.getRecordMode()
                        == org.soutalab.facet.glcompat.DisplayListManager.RecordMode.COMPILE) {
            return;
        }
        org.soutalab.facet.vulkan.FacetBackend backend =
                org.soutalab.facet.vulkan.FacetBackends.current();
        if (backend != null) {
            backend.viewport(x, y, width, height);
        }
    }

    /**
     * Raw {@code glDepthRange}/{@code glDepthRangef}: the GLSM seat tracks the range the
     * GL_DEPTH_RANGE query answers from and forwards it to the executor, instead of the
     * VOID_NOOPS answer leaving the mirrored range at whatever GlStateManager last set.
     */
    public static void glDepthRange(double near, double far) {
        org.soutalab.facet.glcompat.GLSMDepthStencilAlpha.glDepthRange(near, far);
    }

    public static void glDepthRangef(float near, float far) {
        org.soutalab.facet.glcompat.GLSMDepthStencilAlpha.glDepthRange(near, far);
    }

    /** Indexed viewport (glViewportIndexedf, q-1182): index 0 also takes the scalar seat. */
    public static void glViewportIndexed(int index, float x, float y, float width, float height) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.viewportIndexed(index, x, y, width, height);
    }

    /** Indexed scissor box (glScissorIndexed, q-1182): index 0 also takes the scalar seat. */
    public static void glScissorIndexed(int index, int x, int y, int width, int height) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.scissorIndexed(index, x, y, width, height);
    }

    /** Indexed depth range (glDepthRangeIndexed, q-1182): index 0 also takes the scalar seat. */
    public static void glDepthRangeIndexed(int index, double near, double far) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.depthRangeIndexed(index, near, far);
    }

    /** Indexed sample mask word (glSampleMaski, q-1182). */
    public static void glSampleMaski(int index, int mask) {
        org.soutalab.facet.vulkan.GlsmIndexedRasterState.current().sampleMaski(index, mask);
    }

    /** Minimum sample shading fraction (glMinSampleShading, q-1182). */
    public static void glMinSampleShading(float value) {
        // Only an accepted (finite) write reaches the GLSM scalar seat; a
        // refused NaN/Infinity moves no state on either record.
        if (org.soutalab.facet.vulkan.GlsmIndexedRasterState.current().minSampleShading(value)) {
            org.soutalab.facet.glcompat.GLSMRasterizer.glMinSampleShading(value);
        }
    }

    // Indexed array/vector spellings (q-1209): the scalar indexed seats above existed
    // (q-1182) but the v/Arrayv forms had no raw route, so a mod writing viewports,
    // scissor boxes or depth ranges through GL41 fell into the counted fallback.
    // Each element forwards to the same scalar indexed seat, index 0 included.

    /** A raw {@code GL41.nglViewportIndexedv}: one viewport from a float pointer. */
    public static void glViewportIndexedvPtr(int index, long v) {
        if (v == 0L) return;
        glViewportIndexed(index,
                org.lwjgl.system.MemoryUtil.memGetFloat(v),
                org.lwjgl.system.MemoryUtil.memGetFloat(v + 4L),
                org.lwjgl.system.MemoryUtil.memGetFloat(v + 8L),
                org.lwjgl.system.MemoryUtil.memGetFloat(v + 12L));
    }

    /** A raw {@code GL41.glViewportIndexedv}: one viewport from a FloatBuffer. */
    public static void glViewportIndexedv(int index, java.nio.FloatBuffer v) {
        if (v == null || v.remaining() < 4) return;
        int p = v.position();
        glViewportIndexed(index, v.get(p), v.get(p + 1), v.get(p + 2), v.get(p + 3));
    }

    /** A raw {@code GL41.nglViewportArrayv}: count viewports from a float pointer. */
    public static void glViewportArrayvPtr(int first, int count, long v) {
        if (v == 0L) return;
        for (int i = 0; i < count; i++) {
            glViewportIndexedvPtr(first + i, v + 16L * i);
        }
    }

    /** A raw {@code GL41.glViewportArrayv}: viewports from a FloatBuffer. */
    public static void glViewportArrayv(int first, java.nio.FloatBuffer v) {
        if (v == null) return;
        int count = v.remaining() / 4;
        int p = v.position();
        for (int i = 0; i < count; i++) {
            glViewportIndexed(first + i, v.get(p + 4 * i), v.get(p + 4 * i + 1),
                    v.get(p + 4 * i + 2), v.get(p + 4 * i + 3));
        }
    }

    /** A raw {@code GL41.nglScissorIndexedv}: one scissor box from an int pointer. */
    public static void glScissorIndexedvPtr(int index, long v) {
        if (v == 0L) return;
        glScissorIndexed(index,
                org.lwjgl.system.MemoryUtil.memGetInt(v),
                org.lwjgl.system.MemoryUtil.memGetInt(v + 4L),
                org.lwjgl.system.MemoryUtil.memGetInt(v + 8L),
                org.lwjgl.system.MemoryUtil.memGetInt(v + 12L));
    }

    /** A raw {@code GL41.glScissorIndexedv}: one scissor box from an IntBuffer. */
    public static void glScissorIndexedv(int index, java.nio.IntBuffer v) {
        if (v == null || v.remaining() < 4) return;
        int p = v.position();
        glScissorIndexed(index, v.get(p), v.get(p + 1), v.get(p + 2), v.get(p + 3));
    }

    /** A raw {@code GL41.nglScissorArrayv}: count scissor boxes from an int pointer. */
    public static void glScissorArrayvPtr(int first, int count, long v) {
        if (v == 0L) return;
        for (int i = 0; i < count; i++) {
            glScissorIndexedvPtr(first + i, v + 16L * i);
        }
    }

    /** A raw {@code GL41.glScissorArrayv}: scissor boxes from an IntBuffer. */
    public static void glScissorArrayv(int first, java.nio.IntBuffer v) {
        if (v == null) return;
        int count = v.remaining() / 4;
        int p = v.position();
        for (int i = 0; i < count; i++) {
            glScissorIndexed(first + i, v.get(p + 4 * i), v.get(p + 4 * i + 1),
                    v.get(p + 4 * i + 2), v.get(p + 4 * i + 3));
        }
    }

    /** A raw {@code GL41.nglDepthRangeArrayv}: count depth ranges from a double pointer. */
    public static void glDepthRangeArrayvPtr(int first, int count, long v) {
        if (v == 0L) return;
        for (int i = 0; i < count; i++) {
            glDepthRangeIndexed(first + i,
                    org.lwjgl.system.MemoryUtil.memGetDouble(v + 16L * i),
                    org.lwjgl.system.MemoryUtil.memGetDouble(v + 16L * i + 8L));
        }
    }

    /** A raw {@code GL41.glDepthRangeArrayv}: depth ranges from a DoubleBuffer. */
    public static void glDepthRangeArrayv(int first, java.nio.DoubleBuffer v) {
        if (v == null) return;
        int count = v.remaining() / 2;
        int p = v.position();
        for (int i = 0; i < count; i++) {
            glDepthRangeIndexed(first + i, v.get(p + 2 * i), v.get(p + 2 * i + 1));
        }
    }

    /** Raw uniform-block introspection: zeroed integer and empty-name answers. */
    public static void glGetActiveUniformInt(int program, int index, int pname, long out) {
        if (out != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(out, 0);
        }
    }

    public static void glGetInternalFormat(int bufSize, long params, boolean wide) {
        if (params == 0L || bufSize <= 0) {
            return;
        }
        int bounded = Math.min(bufSize, 1 << 12);
        for (int i = 0; i < bounded; i++) {
            if (wide) {
                org.lwjgl.system.MemoryUtil.memPutLong(params + (long) i * 8L, 0L);
            } else {
                org.lwjgl.system.MemoryUtil.memPutInt(params + (long) i * 4L, 0);
            }
        }
    }

    public static void glGetProgramResourceName(int program, int programInterface, int index, int bufSize, long length,
            long name) {
        if (length != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(length, 0);
        }
        if (name != 0L && bufSize > 0) {
            org.lwjgl.system.MemoryUtil.memPutByte(name, (byte) 0);
        }
    }

    public static void glGetProgramResourceLength(int bufSize, long length) {
        if (length != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(length, 0);
        }
    }

    public static void glGetActiveUniforms(int count, long out) {
        if (out == 0L || count <= 0) {
            return;
        }
        int bounded = Math.min(count, 1 << 16);
        for (int i = 0; i < bounded; i++) {
            org.lwjgl.system.MemoryUtil.memPutInt(out + (long) i * 4L, 0);
        }
    }

    public static void glGetActiveUniformName(int program, int index, long length, long name, int bufSize) {
        if (length != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(length, 0);
        }
        if (name != 0L && bufSize > 0) {
            org.lwjgl.system.MemoryUtil.memPutByte(name, (byte) 0);
        }
    }

    /** Raw {@code glGetProgramBinary} and {@code glGetShaderPrecisionFormat}: written answers. */
    public static void glGetProgramBinary(int program, int bufSize, long length, long binaryFormat, long binary) {
        if (length != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(length, 0);
        }
        if (binaryFormat != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(binaryFormat, 0);
        }
    }

    public static void glGetShaderPrecisionFormat(int shaderType, int precisionType, long range, long precision) {
        if (range != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(range, 127);
            org.lwjgl.system.MemoryUtil.memPutInt(range + 4L, 127);
        }
        if (precision != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(precision, 23);
        }
    }

    /**
     * Raw ARB {@code glGetInfoLogARB}: a recorded link failure's text for a program the registry knows,
     * else an empty log, with the written length.
     */
    public static void glGetInfoLogARB(int object, int maxLength, long length, long infoLog) {
        int written = 0;
        if (infoLog != 0L && maxLength > 0) {
            written = org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.writeInfoLog(object, maxLength,
                    infoLog);
        }
        if (length != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(length, written);
        }
    }

    /** Raw {@code glGetShaderSource/glGetAttachedShaders}: written empty answers. */
    public static void glGetShaderSource(int shader, int bufSize, long length, long source) {
        if (length != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(length, 0);
        }
        if (source != 0L && bufSize > 0) {
            org.lwjgl.system.MemoryUtil.memPutByte(source, (byte) 0);
        }
    }

    public static void glGetAttachedShaders(int program, int maxCount, long count, long shaders) {
        if (count != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(count, 0);
        }
    }

    /** Raw {@code glGetActiveUniform/Attrib}: no active objects, written rather than left untouched. */
    public static void glGetActiveObject(int program, int index, int bufSize, long length, long size, long type,
            long name) {
        if (length != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(length, 0);
        }
        if (size != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(size, 0);
        }
        if (type != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(type, 0);
        }
        if (name != 0L && bufSize > 0) {
            org.lwjgl.system.MemoryUtil.memPutByte(name, (byte) 0);
        }
    }

    /** Raw {@code glGetTextureImage}: an image readback the renderer cannot produce, zeroed deterministically. */
    public static void glGetTextureImageZero(long pixels, long bytes) {
        if (pixels != 0L && bytes > 0L) {
            org.lwjgl.system.MemoryUtil.memSet(pixels, 0, Math.min(bytes, 64L * 1024L * 1024L));
        }
    }

    /** Raw debug-label queries: no label exists, so the answer is an empty one. */
    public static void glGetObjectLabel(int bufSize, long length, long label) {
        if (length != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(length, 0);
        }
        if (label != 0L && bufSize > 0) {
            org.lwjgl.system.MemoryUtil.memPutByte(label, (byte) 0);
        }
    }

    /** Renderbuffer storage and its size query. */
    public static void glBindRenderbuffer(int target, int renderbuffer) {
        org.soutalab.facet.vulkan.GlsmClientArrayState.current().bindRenderbuffer(renderbuffer);
    }

    public static void glRenderbufferStorage(int width, int height) {
        if (org.soutalab.facet.vulkan.GlsmClientArrayState.current().boundRenderbuffer() > 0
                && width > 0 && height > 0) {
            org.soutalab.facet.vulkan.GlsmClientArrayState.current().renderbufferStorage(
                    org.soutalab.facet.vulkan.GlsmClientArrayState.current().boundRenderbuffer(), width, height);
        }
    }

    public static void glGetRenderbufferParameter(int pname, long out) {
        if (out == 0L) {
            return;
        }
        int[] dims = org.soutalab.facet.vulkan.GlsmClientArrayState.current()
                .renderbufferSize(org.soutalab.facet.vulkan.GlsmClientArrayState.current().boundRenderbuffer());
        int value = 0;
        if (dims != null) {
            if (pname == 0x8D42) {
                value = dims[0]; // GL_RENDERBUFFER_WIDTH
            } else if (pname == 0x8D43) {
                value = dims[1]; // GL_RENDERBUFFER_HEIGHT
            }
        }
        org.lwjgl.system.MemoryUtil.memPutInt(out, value);
    }

    /** Raw {@code glGetSamplerParameter*}: answer from the sampler record (e97), not a zeroed stub. */
    public static void glGetSamplerParameter(int sampler, int pname, long out, boolean asFloat) {
        if (out == 0L) {
            return;
        }
        if (pname == 0x1004) { // GL_TEXTURE_BORDER_COLOR, four components
            if (asFloat) {
                float[] v = org.soutalab.facet.glcompat.GLSMTextures.facet$getSamplerBorderColorScratch(sampler);
                for (int i = 0; i < 4; i++) org.lwjgl.system.MemoryUtil.memPutFloat(out + 4L * i, v[i]);
            } else {
                int[] v = org.soutalab.facet.glcompat.GLSMTextures.facet$getSamplerBorderColorIScratch(sampler);
                for (int i = 0; i < 4; i++) org.lwjgl.system.MemoryUtil.memPutInt(out + 4L * i, v[i]);
            }
        } else if (asFloat) {
            org.lwjgl.system.MemoryUtil.memPutFloat(out,
                    org.soutalab.facet.glcompat.GLSMTextures.glGetSamplerParameterf(sampler, pname));
        } else {
            org.lwjgl.system.MemoryUtil.memPutInt(out,
                    org.soutalab.facet.glcompat.GLSMTextures.glGetSamplerParameteri(sampler, pname));
        }
    }

    /** Raw unmodelled getters: a zeroed output is deterministic, unlike an untouched caller buffer. */
    public static void glZeroOut(long out, int count, boolean wide) {
        if (out == 0L || count <= 0) {
            return;
        }
        for (int i = 0; i < count; i++) {
            if (wide) {
                org.lwjgl.system.MemoryUtil.memPutLong(out + (long) i * 8L, 0L);
            } else {
                org.lwjgl.system.MemoryUtil.memPutInt(out + (long) i * 4L, 0);
            }
        }
    }

    /** Raw {@code glGetQueryObject*}: result and availability answer 1 so culling does not hide everything. */
    public static void glGetQueryObject(int query, int pname, long out, boolean wide) {
        if (out == 0L) {
            return;
        }
        long value = pname == 0x8866 || pname == 0x8867 ? 1L : 0L; // GL_QUERY_RESULT / GL_QUERY_RESULT_AVAILABLE
        if (wide) {
            org.lwjgl.system.MemoryUtil.memPutLong(out, value);
        } else {
            org.lwjgl.system.MemoryUtil.memPutInt(out, (int) value);
        }
    }

    /** Raw {@code glGetVertexAttribfv/dv}: the attribute-0 state in the caller's numeric width. */
    public static void glGetVertexAttribFloats(int index, int pname, long out, boolean asDouble) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getVertexAttribFloats(index, pname, out, asDouble);
    }

    /** Raw {@code glPushAttrib/glPopAttrib}: the tracked server-side capabilities. */
    public static void glPushAttrib(int mask) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.pushAttrib(mask);
    }

    public static void glPopAttrib() {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.popAttrib();
    }

    /** Raw {@code glPushClientAttrib/glPopClientAttrib}: the client vertex-array record. */
    public static void glPushClientAttrib(int mask) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.pushClientAttrib();
    }

    public static void glPopClientAttrib() {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.popClientAttrib();
    }

    /** Raw {@code glDrawElementsBaseVertex}: the indexed decode with an index bias. */
    public static void glDrawElementsBaseVertex(int mode, int count, int type, long indices, int baseVertex) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.drawElementsBaseVertexRoute(mode, count, type, indices, baseVertex);
    }

    /** Raw indexed draws, in the one guarded layout the decoder can serve. */
    public static void glDrawElements(int mode, int count, int type, long indices) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.drawElementsRoute(mode, count, type, indices);
    }

    /** Raw {@code glGetVertexAttribPointerv}: attribute 0 answers the recorded pointer. */
    public static void glGetVertexAttribPointer(int index, int pname, long out) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getVertexAttribPointer(index, pname, out);
    }

    /** Raw {@code glGetVertexAttribiv}: attribute 0 answers the recorded client-array state. */
    public static void glGetVertexAttribiv(int index, int pname, long out) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getVertexAttribiv(index, pname, out);
    }

    /** Raw {@code glGetBooleani_v}: one zeroed GLboolean byte. */
    public static void glGetBooleanIndexed(long out) {
        if (out != 0L) {
            org.lwjgl.system.MemoryUtil.memPutByte(out, (byte) 0);
        }
    }

    /**
     * Raw {@code glGetIntegeri_v}: the indexed query, its index honoured. The router's
     * {@link Integer#MIN_VALUE} is an internal "untracked" signal and is settled to 0 here -
     * the same convention the scalar buffer form already writes - because a caller reads the
     * written word as the answer: fp2's work-group probe took the raw sentinel for a limit
     * and died validating it (FP2-SOFTCACHE-LEG-VERDICTS-2026-11-30).
     */
    public static void glGetIntegerIndexed(int pname, int index, long out) {
        if (out != 0L) {
            int value = org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getIntegerIndexed(pname, index);
            org.lwjgl.system.MemoryUtil.memPutInt(out, value == Integer.MIN_VALUE ? 0 : value);
        }
    }

    /** Raw {@code glGetInteger64v}: the scalar query widened to the 64-bit output, sentinel settled as above. */
    public static void glGetInteger64(int pname, long out) {
        if (out != 0L) {
            int value = org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getInteger(pname);
            org.lwjgl.system.MemoryUtil.memPutLong(out, value == Integer.MIN_VALUE ? 0L : value);
        }
    }

    /** Raw {@code glGetInteger64i_v}: the indexed query widened to the 64-bit output, index honoured. */
    public static void glGetInteger64Indexed(int pname, int index, long out) {
        if (out != 0L) {
            int value = org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getIntegerIndexed(pname, index);
            org.lwjgl.system.MemoryUtil.memPutLong(out, value == Integer.MIN_VALUE ? 0L : value);
        }
    }

    /** Raw {@code glGetSynciv}: the sync objects this stub hands out are always signalled. */
    public static void glGetSynciv(long sync, int pname, int bufSize, long length, long values) {
        if (length != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(length, 1);
        }
        if (values != 0L) {
            org.lwjgl.system.MemoryUtil.memPutInt(values, pname == 0x9114 ? 0x9119 : 0); // GL_SYNC_STATUS -> GL_SIGNALED
        }
    }

    /** Raw framebuffer attachment queries, forwarded to the stub's attachment record. */
    public static void glGetFramebufferAttachmentParameteriv(int target, int attachment, int pname, long out) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.framebufferAttachmentParameter(false, target, attachment,
                pname, out);
    }

    public static void glGetNamedFramebufferAttachmentParameteriv(int framebuffer, int attachment, int pname,
            long out) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.framebufferAttachmentParameter(true, framebuffer, attachment,
                pname, out);
    }

    /** Raw shader/program object parameters: compile, link and validate status answer true. */
    public static void glShaderObjectParameter(int object, int pname, long out) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.shaderObjectParameter(object, pname, out);
    }

    /** Raw {@code glClearBufferfv/fi}: the value-carrying clear forms, routed to the same clear record. */
    public static void glClearBufferfv(int buffer, int drawBuffer, long value) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.clearBufferfvRoute(buffer, drawBuffer, value);
    }

    public static void glClearBufferiv(int buffer, int drawBuffer, long value) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.clearBufferivRoute(buffer, drawBuffer, value);
    }

    public static void glClearBufferuiv(int buffer, int drawBuffer, long value) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.clearBufferuivRoute(buffer, drawBuffer, value);
    }

    public static void glClearBufferfi(int buffer, int drawBuffer, float depth, int stencil) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.clearBufferfiRoute(buffer, drawBuffer, depth, stencil);
    }

    /** A raw GL clear is also a draw-order boundary, even when no GlStateManager wrapper called it. */
    public static void glClear(int mask) {
        org.soutalab.facet.vulkan.FacetBackend backend =
                org.soutalab.facet.vulkan.FacetBackends.current();
        if (backend != null) {
            backend.flushBeforeClear(mask);
        }
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.clearRoute(mask);
    }

    public static void glClearColor(float red, float green, float blue, float alpha) {
        org.soutalab.facet.glcompat.GLSMBlend.glClearColor(red, green, blue, alpha);
    }

    public static void glClearDepth(double depth) {
        org.soutalab.facet.glcompat.GLSMDepthStencilAlpha.glClearDepth(depth);
    }

    public static void glClearStencil(int s) {
        org.soutalab.facet.glcompat.GLSMDepthStencilAlpha.glClearStencil(s);
    }

    public static void glStencilFunc(int func, int ref, int mask) {
        org.soutalab.facet.glcompat.GLSMDepthStencilAlpha.glStencilFunc(func, ref, mask);
    }

    public static void glStencilFuncSeparate(int face, int func, int ref, int mask) {
        org.soutalab.facet.glcompat.GLSMDepthStencilAlpha.glStencilFuncSeparate(face, func, ref, mask);
    }

    public static void glStencilOp(int sfail, int dpfail, int dppass) {
        org.soutalab.facet.glcompat.GLSMDepthStencilAlpha.glStencilOp(sfail, dpfail, dppass);
    }

    public static void glStencilOpSeparate(int face, int sfail, int dpfail, int dppass) {
        org.soutalab.facet.glcompat.GLSMDepthStencilAlpha.glStencilOpSeparate(face, sfail, dpfail, dppass);
    }

    public static void glStencilMask(int mask) {
        org.soutalab.facet.glcompat.GLSMDepthStencilAlpha.glStencilMask(mask);
    }

    public static void glStencilMaskSeparate(int face, int mask) {
        org.soutalab.facet.glcompat.GLSMDepthStencilAlpha.glStencilMaskSeparate(face, mask);
    }

    /** Returns the live mirrored state with the component count implied by pname, not one scalar zero. */
    public static void glGetFloatv(int pname, long params) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getFloats(pname, params, false);
    }

    /** Double-precision output follows the same state/query contract as the float entry point. */
    public static void glGetDoublev(int pname, long params) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.getFloats(pname, params, true);
    }

    /**
     * Answers the shader and program status queries the game validates, writing into the caller's buffer.
     * <p>
     * The same family as {@link #glGetIntegerv}: the caller reads the buffer, and the value decides whether the game
     * treats a shader as usable. Vanilla's {@code RenderGlobal.makeEntityOutlineShader} and {@code ShaderGroup} check
     * {@code GL_COMPILE_STATUS} and {@code GL_LINK_STATUS} and log or throw when they are false, so answering zero
     * would turn every shader into a failed one. The answer itself is the stub's shared one
     * ({@code DirectGlCaptureEntry.shaderProgramQueryAnswer}): a program whose link the registry recorded answers
     * with that link's truth, so a mod's own failure path - Iris's and Embeddium's builders throw on a false
     * LINK_STATUS - fires with the reason in the info log instead of the pack proceeding over passes this renderer
     * refuses by name at prepare. An object with no recorded link keeps the default true, and COMPILE_STATUS is
     * always true: compilation here happens at link, per program, so no per-shader result exists to report.
     */
    public static void glGetShaderProgramiv(int object, int pname, long params) {
        if (params == 0L) {
            return;
        }
        org.lwjgl.system.MemoryUtil.memPutInt(params,
                org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.shaderProgramQueryAnswer(object, pname));
    }

    /**
     * {@return a uniform location for a program and a NUL-terminated name}: for a program the program store has
     * linked, the canonical location of the named member, so two names whose GL-less hashes collide still receive
     * distinct locations and a live member's hash can never alias another member's canonical index (R-169). For an
     * unknown program or a name the program does not carry, a stable non-negative fallback - the shared name hash
     * ({@code GllessLocationHash}) with bit 30 set - which sits above both the canonical range and the store's
     * hash-table key range, so a write through it resolves to no member and drops. Never -1 except for a null name
     * pointer, and the same for the same name, so vanilla's {@code ShaderManager} keeps the uniform. Read straight
     * from the native string; called at shader setup and once per sampler per {@code useShader}.
     */
    public static int glUniformLocation(int program, long name) {
        if (name == 0L) {
            return -1;
        }
        int length = 0;
        while (org.lwjgl.system.MemoryUtil.memGetByte(name + length) != 0) {
            length++;
        }
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = org.lwjgl.system.MemoryUtil.memGetByte(name + i);
        }
        String utf8 = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        int canonical = org.soutalab.facet.glcompat.GLSMPrograms.glGetUniformLocation(program, utf8);
        if (canonical >= 0) {
            return canonical;
        }
        return org.soutalab.facet.glcompat.GllessLocationHash.hash(utf8) | 0x40000000;
    }

    /** {@return the integer answer for the single-value shader and program queries} */
    public static int glGetShaderProgrami(int object, int pname) {
        return org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.shaderProgramQueryAnswer(object, pname);
    }

    /**
     * Returns a fence token for {@code glFenceSync}, which cannot exist without a GL context.
     * <p>
     * Measured 2026-10-15 (leg {@code gv-cohort-fix129}, the first run past the splash and the atlas): the client
     * reached the world and then died in {@code Minecraft.postRender} with
     * {@code RuntimeException: Failed to create fence object} from
     * {@code RenderAheadManager.endFrame(RenderAheadManager.java:41)}, because the generic native fallback answers the
     * type's zero and that class treats zero as failure. The renderer has no GL fences to hand out, so this returns a
     * token that cannot be read as failure.
     * <p>
     * The serialisation that {@code RenderAheadManager} wants is not lost with it. Its fence exists to stop the CPU
     * running ahead of the GPU and to keep a persistently-mapped staging buffer from being overwritten before the
     * frame using it has finished. Under this renderer that bound is the frame-slot fence:
     * {@code VulkanBackendAdapter} acquires a slot per frame and, when the slot's previous submission is still in
     * flight, waits on that slot's own {@code vkWaitForFences} before it may reset and re-record it (the slot-reuse
     * wait, "OPT-08's retirement rule"), with a fixed number of slots. So at most {@code FRAME_SLOTS} submissions can
     * be in flight, which is the same bound the GL fence pair enforced.
     * <p>
     * The token itself comes from the shared ledger window ({@code GlsmNameLedger.newSync}),
     * not a private counter: this class's own {@code glIsSync} and {@code glDeleteSync} consult
     * that ledger, and a private window starting at 1 handed out numbers the ledger had also
     * given to converter-path syncs - a hint fence answered {@code glIsSync} false for itself
     * and could be retired by another path's delete of the same number.
     */
    public static long glFenceSyncId(int condition, int flags) {
        return org.soutalab.facet.vulkan.GlsmNameLedger.current().newSync();
    }

    /**
     * Answers {@code glClientWaitSync} with {@code GL_ALREADY_SIGNALED}.
     * <p>
     * There is no GL fence to wait on, and waiting on a token that will never signal would hang the client thread. The
     * wait the caller wants has already happened on the renderer's side - see {@link #glFenceSyncId} for why the
     * frame-slot fence is that wait - so the honest answer is that this fence is already satisfied.
     */
    public static int glClientWaitSyncStatus(long sync, int flags, long timeout) {
        return 0x911A; // GL_ALREADY_SIGNALED
    }

    /**
     * {@return the answer the int-returning form of the texture level query must give}.
     * <p>
     * LWJGL's {@code glGetTexLevelParameteri} returns the value directly and goes through its own native, so the
     * buffer-writing fix below never saw it. Measured 2026-10-15 (leg gv-cohort-lm1): the light map mirror was never
     * established - {@code lightmapSuppliedOnDemand=0} with {@code lightmapSupplyFailure=[none]} - because
     * {@code textureSize()} asked this way, got zero for both dimensions, and skipped the upload silently. The
     * lightmapped batches were then refused 553 times in a run that presented 563 frames.
     * <p>
     * The answer is the bound texture's own recorded level-0 extent when the stub has one, and 256 otherwise. The fixed
     * 256 is right for the two callers that motivated it (the light map and Forge's cloud texture are 256 square) but
     * wrong for every other texture whose callers divide by it: CustomMainMenu's title screen draws its background
     * with {@code MODE.FILL}, whose cover rectangle and texture coordinates both come from this query, and a 1920x1080
     * slide asked to be 256x256 is drawn at the wrong size. A texture with no record for the queried level (a proxy
     * target, a level the uploads never specified, a name they never saw) keeps the 256, because a wrong-but-usable
     * divisor is what those callers assume and a zero is not.
     */
    public static int glGetTexLevelParameteri(int target, int level, int pname) {
        int measured = org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.texLevelSize(target, level, pname);
        return org.soutalab.facet.vulkan.TextureLevelAnswer.withFallback(measured, pname);
    }
    /**
     * Answers {@code glGetTexLevelParameteriv} for the two queries a caller divides by.
     * <p>
     * Measured 2026-10-15 (leg {@code gv-cohort-fix152}, the first run whose world load returned): the client got past
     * the join and died with {@code ArithmeticException: / by zero} at
     * {@code net.minecraftforge.client.CloudRenderer.render(CloudRenderer.java:326)} - {@code offU = offU % texW} -
     * reached through {@code FMLClientHandler.renderClouds} and {@code RenderGlobal.func_180447_b}. Forge fills those
     * two fields from {@code glGetTexLevelParameteriv(GL_TEXTURE_2D, 0, GL_TEXTURE_WIDTH/HEIGHT)} (CloudRenderer.java
     * 479-480), and the generic zero-writer answered zero, which is not a usable divisor.
     * <p>
     * The value is Forge's own: the same class defines {@code PX_SIZE = 1 / 256F} and its cloud texture is 256 square,
     * so 256 is what that query is asked about rather than a guess. Everything else keeps the zero answer, because for
     * the rest of the queries a caller reads a number it does not divide by, and inventing values for those would be
     * the kind of lying the stub's comments elsewhere refuse.
     */
    public static void glGetTexLevelParameteriv(int target, int level, int pname, long params) {
        int measured = org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.texLevelSize(target, level, pname);
        int value = org.soutalab.facet.vulkan.TextureLevelAnswer.withFallback(measured, pname);
        if (params == 0L) {
            return;
        }
        org.lwjgl.system.MemoryUtil.memPutInt(params, value);
    }

    /**
     * Writes zeros for the single-value "get" functions whose result the caller reads out of its own buffer.
     * <p>
     * The general rule this belongs to, stated by gpu-verifier for this project and by headlessmc for its own GL
     * instrumentation: a replacement that returns the type's zero is fine for a function whose result nobody checks,
     * and wrong for every query the caller validates - and a query that writes into the caller's buffer is worse than
     * wrong, because a no-op leaves <b>uninitialised memory</b> there. The sizes are per function because the number of
     * bytes the caller allocated is not in the signature: writing more than the caller asked for would corrupt the
     * heap, so only the functions whose element count is exactly one are handled here.
     */
    public static void glGetZero(long params, int bytes) {
        if (params == 0L) {
            return;
        }
        for (int i = 0; i < bytes; i++) {
            org.lwjgl.system.MemoryUtil.memPutByte(params + i, (byte) 0);
        }
    }

    /** {@return the element size, in bytes, of a single-value get function, or 0 when it is not one} */
    public static int glGetZeroSize(String name) {
        switch (name) {
            case "nglGetBooleanv":
            case "nglGetBooleanIndexedv":
                return 1;
            case "nglGetIntegerv":
            // nglGetIntegeri_v is routed to the indexed answer; the zero-writer would hide it.
            case "nglGetTexLevelParameteriv":
            case "nglGetTexParameteriv":
            case "nglGetTexParameterIiv":
            case "nglGetTexParameterIuiv":
            case "nglGetBufferParameteriv":
            case "nglGetBufferParameteri64v":
            // nglGetVertexAttribiv (attribute 0) is routed to the client-array record; this would shadow it.
            // nglGetVertexAttribIiv is routed to the client-array record; the zero-writer would shadow it.
            // nglGetVertexAttribIuiv is routed to the client-array record; the zero-writer would shadow it.
            // nglGetSynciv is routed to the sync answer; the zero-writer would hide it.
            // nglGetFramebufferAttachmentParameteriv is routed to the attachment record; the zero-writer would shadow it.
                return 4;
            case "nglGetBufferParameteri64v64":
                return 8;
            case "nglGetFloatv":
            case "nglGetTexParameterfv":
            case "nglGetBufferParameterfv":
            // nglGetVertexAttribfv is routed to the client-array record; the zero-writer would shadow it.
            case "nglGetFramebufferAttachmentParameterfv":
                return 4;
            case "nglGetDoublev":
            // nglGetVertexAttribdv is routed to the client-array record; the zero-writer would shadow it.
                return 8;
            default:
                return 0;
        }
    }

    /**
     * Latches the GL context terms from the creation request in force, called from the transformer
     * immediately after {@code SDL.createWindow()} returns inside {@code Minecraft.init}.
     * <p>
     * This is the only moment the request can be read: it lives in {@code ForgeEarlyConfig}'s fields,
     * and a requester that rewrites them for its own context (Demonica's startup mixin is the measured
     * case) restores the user's values at {@code createDisplay} HEAD - after the window exists, the
     * fields no longer say what was asked for. Reading here - after the requester's own write at the
     * same anchor, before its restore - is what makes the reported version a property of the created
     * context rather than of whoever asks for it later (see {@code GlContextTerms} for the terms
     * themselves, and the transformer class for why the call sits after the invoke, not before it).
     * <p>
     * Never throws into the window creation path: a failed read leaves the terms unlatched, which is
     * the default floor - the run this renderer has always made.
     */
    public static void noteContextRequest() {
        try {
            // Read reflectively: ForgeEarlyConfig is a Cleanroom runtime class, not part of the Forge
            // userdev this module compiles against, so naming it in source does not compile. The fields
            // are public statics written before the window exists (that timing is the point of the call).
            Class<?> config = Class.forName("net.minecraftforge.common.ForgeEarlyConfig");
            int major = config.getField("OPENGL_VERSION_MAJOR").getInt(null);
            int minor = config.getField("OPENGL_VERSION_MINOR").getInt(null);
            boolean compat = config.getField("OPENGL_COMPAT_PROFILE").getBoolean(null);
            boolean wasLatched = org.soutalab.facet.glcompat.capture.GlContextTerms.latched();
            org.soutalab.facet.glcompat.capture.GlContextTerms.noteContextRequest(major, minor, compat);
            org.soutalab.facet.forge.mixin.FacetMixinPlugin.LOGGER.info(
                    "FACET_GL_CONTEXT_TERMS latched: requested={}.{} compat={} -> version={}",
                    Integer.valueOf(major), Integer.valueOf(minor), Boolean.valueOf(compat),
                    org.soutalab.facet.glcompat.capture.GlContextTerms.versionString());
            if (!wasLatched && org.soutalab.facet.glcompat.capture.GlContextTerms.latched() && compat) {
                // A compatibility request resolves to the 3.3.0 floor by design (R-177); name the way out
                // in the log so a mod dying on a higher core version is diagnosable from latest.log alone.
                org.soutalab.facet.forge.mixin.FacetMixinPlugin.LOGGER.info(
                        "FACET_GL_CONTEXT_TERMS hint: this context is reported as OpenGL 3.3.0 because a "
                                + "compatibility profile was requested; mods that require a higher OpenGL version "
                                + "need a core-profile context request");
            }
        } catch (Throwable error) {
            org.soutalab.facet.forge.mixin.FacetMixinPlugin.LOGGER.warn(
                    "FACET_GL_CONTEXT_TERMS latch failed, default terms stand: {}", error.toString());
        }
    }

    /** Called from the injected instruction; never throws into the window creation path. */
    public static void beforeWindowCreation() {
        if (applied) {
            return;
        }
        applied = true;
        if (!sdl3Present()) {
            // Refusing here beats letting the window be created without a client API and dying later in
            // GL.createCapabilities with "There is no OpenGL context current in the current thread", which names
            // neither the version nor this mod. Measured on the 0.6.13 cohort fixture (LWJGL 3.4.1, GLFW, lwjglx).
            String message = "[Facet] this build requires CleanroomMC 0.7.11-alpha (SDL3, LWJGL 3.4.3); the host has no "
                    + "org.lwjgl.sdl.SDL, so it is the GLFW/lwjglx generation, where a GL-less window cannot exist. "
                    + "Use a 0.7.x instance or a build made for the older generation.";
            org.soutalab.facet.forge.mixin.FacetMixinPlugin.LOGGER.error(message);
            throw new IllegalStateException(message);
        }
        try {
            Class.forName("org.lwjgl.glfw.GLFW").getMethod("glfwWindowHint", int.class, int.class)
                    .invoke(null, Integer.valueOf(0x00022001), Integer.valueOf(0));
            org.soutalab.facet.forge.mixin.FacetMixinPlugin.LOGGER.info(
                    "FACET_GLSTUB window hinted GLFW_NO_API before glfwCreateWindow (from the coremod transformer)");
        } catch (Throwable error) {
            // A failed hint must not stop the window: the run is then a hybrid, which the leg's own counters show.
            org.soutalab.facet.forge.mixin.FacetMixinPlugin.LOGGER.warn(
                    "FACET_GLSTUB window hint failed in the transformer path: {}", error.toString());
        }
    }

    /**
     * A raw {@code GL11.glTexGeni}: texture-coordinate generation written straight through GL11,
     * bypassing the GlStateManager mirror. Routed to both seats the mirror maintains: the
     * rendering seat ({@code NativeTexGen}, as the tex-env writes above go to their native seat)
     * and the GLSM ledger seat, so a raw write is visible to both lanes (e132).
     */
    public static void glTexGeni(int coord, int pname, int param) {
        if (org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexGeni(coord, pname, param)) {
            texGenMode(coord, pname, param);
        }
    }

    /** A raw {@code GL11.glTexGenf}: the float form of the same write. */
    public static void glTexGenf(int coord, int pname, float param) {
        if (org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexGenf(coord, pname, param)) {
            texGenMode(coord, pname, Math.round(param));
        }
    }

    /** A raw {@code GL11.glTexGend}: the double form of the same write. */
    public static void glTexGend(int coord, int pname, double param) {
        if (org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexGend(coord, pname, param)) {
            texGenMode(coord, pname, (int) Math.round(param));
        }
    }

    /** A raw {@code GL11.glTexGenfv}: mode or plane through a float buffer, position unmoved. */
    public static void glTexGenfv(int coord, int pname, java.nio.FloatBuffer params) {
        // Seat first: a non-finite plane or undefined coord/pname is
        // refused there before the rendering seat can be mutated.
        boolean accepted = org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexGen(coord, pname,
                params != null ? params : java.nio.FloatBuffer.allocate(0));
        if (accepted && params != null && params.remaining() >= 1) {
            int at = params.position();
            if (pname == 0x2500) { // GL_TEXTURE_GEN_MODE
                texGenMode(coord, pname, Math.round(params.get(at)));
            } else if (params.remaining() >= 4) {
                texGenPlane(coord, pname, params.get(at), params.get(at + 1),
                        params.get(at + 2), params.get(at + 3));
            }
        }
    }

    /** A raw {@code GL11.glTexGeniv}: the int-buffer form of the same write. */
    public static void glTexGeniv(int coord, int pname, java.nio.IntBuffer params) {
        boolean accepted = org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexGen(coord, pname,
                params != null ? params : java.nio.IntBuffer.allocate(0));
        if (accepted && params != null && params.remaining() >= 1 && pname == 0x2500) { // GL_TEXTURE_GEN_MODE
            texGenMode(coord, pname, params.get(params.position()));
        }
    }

    /** A raw {@code GL11.glTexGendv}: the double-buffer form of the same write. */
    public static void glTexGendv(int coord, int pname, java.nio.DoubleBuffer params) {
        boolean accepted = org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexGen(coord, pname,
                params != null ? params : java.nio.DoubleBuffer.allocate(0));
        if (accepted && params != null && params.remaining() >= 1) {
            int at = params.position();
            if (pname == 0x2500) { // GL_TEXTURE_GEN_MODE
                texGenMode(coord, pname, (int) Math.round(params.get(at)));
            } else if (params.remaining() >= 4) {
                texGenPlane(coord, pname, (float) params.get(at), (float) params.get(at + 1),
                        (float) params.get(at + 2), (float) params.get(at + 3));
            }
        }
    }

    /** {@code nglTexGenfv}: the pointer form of the float-buffer write. */
    public static void glTexGenPtrF(int coord, int pname, long values) {
        if (values == 0L) {
            org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexGen(coord, pname,
                    java.nio.FloatBuffer.allocate(0));
            return;
        }
        if (pname == 0x2500) { // GL_TEXTURE_GEN_MODE
            glTexGenf(coord, pname, org.lwjgl.system.MemoryUtil.memGetFloat(values));
        } else {
            java.nio.FloatBuffer plane = org.lwjgl.system.MemoryUtil.memFloatBuffer(values, 4);
            glTexGenfv(coord, pname, plane);
        }
    }

    /** {@code nglTexGeniv}: the pointer form of the int-buffer write. */
    public static void glTexGenPtrI(int coord, int pname, long values) {
        if (values == 0L) {
            org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexGen(coord, pname,
                    java.nio.IntBuffer.allocate(0));
        } else if (pname == 0x2500) { // GL_TEXTURE_GEN_MODE
            glTexGeni(coord, pname, org.lwjgl.system.MemoryUtil.memGetInt(values));
        } else {
            // Plane pnames carry four ints; undefined pnames refuse in the seat.
            glTexGeniv(coord, pname, org.lwjgl.system.MemoryUtil.memIntBuffer(values, 4));
        }
    }

    /** {@code nglTexGendv}: the pointer form of the double-buffer write. */
    public static void glTexGenPtrD(int coord, int pname, long values) {
        if (values == 0L) {
            org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexGen(coord, pname,
                    java.nio.DoubleBuffer.allocate(0));
            return;
        }
        if (pname == 0x2500) { // GL_TEXTURE_GEN_MODE
            glTexGend(coord, pname, org.lwjgl.system.MemoryUtil.memGetDouble(values));
        } else {
            java.nio.DoubleBuffer plane = org.lwjgl.system.MemoryUtil.memDoubleBuffer(values, 4);
            glTexGendv(coord, pname, plane);
        }
    }

    /** GL_S..GL_Q (0x2000..0x2003) onto the rendering seat's coordinate ordinals. */
    private static void texGenMode(int coord, int pname, int mode) {
        if (pname == 0x2500 && coord >= 0x2000 && coord <= 0x2003) { // GL_TEXTURE_GEN_MODE
            org.soutalab.facet.vulkan.NativeTexGen.current().setMode(coord - 0x2000, mode);
        }
    }

    private static void texGenPlane(int coord, int pname, float a, float b, float c, float d) {
        if (coord >= 0x2000 && coord <= 0x2003) {
            org.soutalab.facet.vulkan.NativeTexGen.current().setPlane(coord - 0x2000, pname, a, b, c, d);
        }
    }

    /** A raw {@code GL46.glPolygonOffsetClamp}: the clamped polygon-offset seat. */
    public static void glPolygonOffsetClamp(float factor, float units, float clamp) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glPolygonOffsetClamp(factor, units, clamp);
    }

    /** A raw {@code GL11.glPolygonStipple}: the seat's explicit unsupported report, not silence. */
    public static void glPolygonStipple(java.nio.ByteBuffer pattern) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glPolygonStipple(pattern);
    }

    /** {@code nglPolygonStipple}: the pointer form of the same report. */
    public static void glPolygonStipplePtr(long pattern) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glPolygonStipple(
                pattern == 0L ? null : org.lwjgl.system.MemoryUtil.memByteBuffer(pattern, 128));
    }

    /** A raw {@code GL11.glPolygonMode}: the front/back fill mode the rasterizer seat tracks. */
    public static void glPolygonMode(int face, int mode) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glPolygonMode(face, mode);
    }

    /** A raw {@code GL14.glPointParameterf}: point attenuation/threshold state. */
    public static void glPointParameterf(int pname, float param) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glPointParameterf(pname, param);
    }

    /** A raw {@code GL14.glPointParameteri}: point attenuation/threshold state. */
    public static void glPointParameteri(int pname, int param) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glPointParameteri(pname, param);
    }

    /** A raw {@code GL14.glPointParameterfv}: the buffer form of the point-parameter seat. */
    public static void glPointParameterfv(int pname, java.nio.FloatBuffer params) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glPointParameter(pname, params);
    }

    /** A raw {@code GL14.glPointParameteriv}: the buffer form of the point-parameter seat. */
    public static void glPointParameteriv(int pname, java.nio.IntBuffer params) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glPointParameter(pname, params);
    }

    /** A raw {@code GL11.glClipPlane}: the user clip-plane equation the seat transforms. */
    public static void glClipPlane(int plane, java.nio.DoubleBuffer equation) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glClipPlane(plane, equation);
    }

    /** A raw {@code GL13.glClientActiveTexture}: selects the unit client texcoord state lands on. */
    public static void glClientActiveTexture(int texture) {
        org.soutalab.facet.glcompat.GLSMTextures.glClientActiveTexture(texture);
    }

    /** A raw {@code GL11.glInterleavedArrays}: enables the interleaved client arrays at {@code pointer}. */
    public static void glInterleavedArrays(int format, int stride, long pointer) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glInterleavedArrays(format, stride, pointer);
    }

    /** A raw {@code GL11.glPixelTransferf}: routed to the seat, which guards the unsupported FFP op. */
    public static void glPixelTransferf(int pname, float param) {
        org.soutalab.facet.glcompat.GLSMDraws.glPixelTransferf(pname, param);
    }

    /** A raw {@code GL11.glPixelTransferi}: the integer form of the same write. */
    public static void glPixelTransferi(int pname, int param) {
        org.soutalab.facet.glcompat.GLSMDraws.glPixelTransferi(pname, param);
    }

    /** A raw {@code GL11.glAccum}: routed to the seat, which guards the unsupported FFP op. */
    public static void glAccum(int op, float value) {
        org.soutalab.facet.glcompat.GLSMDraws.glAccum(op, value);
    }


    public static void glBindVertexArrayAPPLE(int array) {
        org.soutalab.facet.glcompat.GLStateManager.glBindVertexArrayAPPLE(array);
    }

    public static void glBindMultiTextureEXT(int texunit, int target, int texture) {
        org.soutalab.facet.glcompat.GLStateManager.glBindMultiTextureEXT(texunit, target, texture);
    }

    public static void glValidateProgram(int program) {
        org.soutalab.facet.glcompat.GLStateManager.glValidateProgram(program);
    }

    public static void glProgramParameteri(int program, int pname, int value) {
        org.soutalab.facet.glcompat.GLSMPrograms.glProgramParameteri(program, pname, value);
    }

    public static void glNamedFramebufferTextureLayer(int framebuffer, int attachment, int texture, int level, int layer) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glNamedFramebufferTextureLayer(framebuffer, attachment, texture, level, layer);
    }

    public static void glNamedFramebufferTextureEXT(int framebuffer, int attachment, int texture, int level) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glNamedFramebufferTextureEXT(framebuffer, attachment, texture, level);
    }

    public static void glNamedFramebufferTexture1DEXT(int framebuffer, int attachment, int textarget, int texture, int level) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glNamedFramebufferTexture1DEXT(framebuffer, attachment, textarget, texture, level);
    }

    public static void glNamedFramebufferTexture2DEXT(int framebuffer, int attachment, int textarget, int texture, int level) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glNamedFramebufferTexture2DEXT(framebuffer, attachment, textarget, texture, level);
    }

    public static void glNamedFramebufferTexture3DEXT(int framebuffer, int attachment, int textarget, int texture, int level, int zoffset) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glNamedFramebufferTexture3DEXT(framebuffer, attachment, textarget, texture, level, zoffset);
    }

    public static void glNamedFramebufferTextureFaceEXT(int framebuffer, int attachment, int texture, int level, int face) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glNamedFramebufferTextureFaceEXT(framebuffer, attachment, texture, level, face);
    }

    public static void glNamedFramebufferRenderbuffer(int framebuffer, int attachment, int renderbuffertarget, int renderbuffer) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glNamedFramebufferRenderbuffer(framebuffer, attachment, renderbuffertarget, renderbuffer);
    }

    public static void glNamedRenderbufferStorage(int renderbuffer, int internalformat, int width, int height) {
        org.soutalab.facet.glcompat.GLSMFramebuffer.glNamedRenderbufferStorage(renderbuffer, internalformat, width, height);
    }

    public static void glGenerateTextureMipmap(int texture) {
        org.soutalab.facet.glcompat.GLStateManager.glGenerateTextureMipmap(texture);
    }

    public static void glCopyTextureSubImage3D(int texture, int level, int xoffset, int yoffset, int zoffset, int x, int y, int width, int height) {
        org.soutalab.facet.glcompat.GLStateManager.glCopyTextureSubImage3D(texture, level, xoffset, yoffset, zoffset, x, y, width, height);
    }

    public static void glEdgeFlagPointer(int stride, long pointer) {
        org.soutalab.facet.vulkan.GlsmClientArrayState.current().setClientPointer(0x8079, 1, 0x1401, stride,
                pointer, org.soutalab.facet.vulkan.NativeGeometryBuffer.boundId());
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMVertexInput.glEdgeFlagPointer(stride, pointer);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    public static void glSecondaryColorPointer(int size, int type, int stride, long pointer) {
        org.soutalab.facet.vulkan.GlsmClientArrayState.current().setClientPointer(0x845E, size, type, stride,
                pointer, org.soutalab.facet.vulkan.NativeGeometryBuffer.boundId());
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMVertexInput.glSecondaryColorPointer(size, type, stride, pointer);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    public static void glFogCoordPointer(int type, int stride, long pointer) {
        org.soutalab.facet.vulkan.GlsmClientArrayState.current().setClientPointer(0x8457, 1, type, stride,
                pointer, org.soutalab.facet.vulkan.NativeGeometryBuffer.boundId());
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMVertexInput.glFogCoordPointer(type, stride, pointer);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    /**
     * The raw current-normal spellings, forwarded to the GLSMCurrentAttribs seats the GlStateManager
     * hooks use. The seat also feeds the immediate recorder while a legacy draw is open, so a normal
     * set between glBegin/glEnd lands on the vertices that follow it.
     */
    public static void glNormal3f(float nx, float ny, float nz) {
        // Wave 16: GLSMCurrentAttribs.glNormal3* only updates ShaderManager current normal,
        // ImmediateModeRecorder, and ctx().dirtyNormalAttrib — never LightStateRegister.
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glNormal3f(nx, ny, nz);
    }

    public static void glNormal3b(byte nx, byte ny, byte nz) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glNormal3b(nx, ny, nz);
    }

    public static void glNormal3s(short nx, short ny, short nz) {
        glNormal3f(nx / 32767.0f, ny / 32767.0f, nz / 32767.0f);
    }

    public static void glNormal3d(double nx, double ny, double nz) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glNormal3d(nx, ny, nz);
    }

    public static void glNormal3i(int nx, int ny, int nz) {
        org.soutalab.facet.glcompat.GLSMCurrentAttribs.glNormal3i(nx, ny, nz);
    }

    public static void glNormal3fv(long address) {
        if (address == 0L) {
            return;
        }
        glNormal3f(org.lwjgl.system.MemoryUtil.memGetFloat(address),
                org.lwjgl.system.MemoryUtil.memGetFloat(address + 4L),
                org.lwjgl.system.MemoryUtil.memGetFloat(address + 8L));
    }

    public static void glEdgeFlag(boolean flag) {
        org.soutalab.facet.glcompat.DirectGlDispatcher.enterLane3();
        try {
            org.soutalab.facet.glcompat.GLSMCurrentAttribs.glEdgeFlag(flag);
        } finally {
            org.soutalab.facet.glcompat.DirectGlDispatcher.exitLane3();
        }
    }

    public static void glEdgeFlagv(long address) {
        if (address == 0L) {
            return;
        }
        glEdgeFlag(org.lwjgl.system.MemoryUtil.memGetByte(address) != 0);
    }

    /** A raw {@code GL30.glUniform1ui}: unsigned-int scalar uniform (the [fi] scalar route never matched ui). */
    public static void glUniform1ui(int location, int x) {
        org.soutalab.facet.glcompat.GLStateManager.glUniform1ui(location, x);
    }

    /** A raw {@code GL30.glUniform2ui}. */
    public static void glUniform2ui(int location, int x, int y) {
        org.soutalab.facet.glcompat.GLStateManager.glUniform2ui(location, x, y);
    }

    /** A raw {@code GL30.glUniform3ui}. */
    public static void glUniform3ui(int location, int x, int y, int z) {
        org.soutalab.facet.glcompat.GLStateManager.glUniform3ui(location, x, y, z);
    }

    /** A raw {@code GL30.glUniform4ui}. */
    public static void glUniform4ui(int location, int x, int y, int z, int w) {
        org.soutalab.facet.glcompat.GLStateManager.glUniform4ui(location, x, y, z, w);
    }

    /** A raw {@code GL40.glUniform1d}: double scalar uniform. */
    public static void glUniform1d(int location, double x) {
        org.soutalab.facet.glcompat.GLStateManager.glUniform1d(location, x);
    }

    public static void glTexStorage1D(int target, int levels, int internalFormat, int width) {
        if (levels > 0 && width > 0) {
            org.soutalab.facet.vulkan.CaptureUploadContext.current().recordExtent(target, 0, internalFormat, width, 1);
        }
    }

    public static void glTexStorageNamed1D(int texture, int levels, int internalFormat, int width) {
        if (texture > 0 && levels > 0 && width > 0) {
            org.soutalab.facet.vulkan.CaptureUploadContext.current().recordExtentForName(texture, 0, internalFormat, width, 1);
        }
    }

    public static void glTexStorageMultisample(int target, int samples, int internalFormat, int width, int height) {
        if (samples > 0 && width > 0 && height > 0) {
            org.soutalab.facet.vulkan.CaptureUploadContext.current().recordExtent(target, 0, internalFormat, width, height);
        }
    }

    public static void glTexStorageNamedMultisample(int texture, int samples, int internalFormat, int width, int height) {
        if (texture > 0 && samples > 0 && width > 0 && height > 0) {
            org.soutalab.facet.vulkan.CaptureUploadContext.current().recordExtentForName(texture, 0, internalFormat, width, height);
        }
    }

    /** Raw {@code GL40.glPatchParameteri}: recorded in the GLSM patch seat (e192). */
    public static void glPatchParameteri(int pname, int value) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glPatchParameteri(pname, value);
    }

    /** Raw {@code GL40.glPatchParameterfv} (pointer form): default tessellation levels (e192). */
    public static void glPatchParameterfvPtr(int pname, long values) {
        if (values == 0L) return;
        final int count = pname == 0x8E75 ? 2 : 4;
        final float[] read = new float[count];
        for (int i = 0; i < count; i++) {
            read[i] = org.lwjgl.system.MemoryUtil.memGetFloat(values + 4L * i);
        }
        org.soutalab.facet.glcompat.GLSMRasterizer.glPatchParameterfv(pname, read);
    }

    /** Raw {@code GL11.glFrustum}: a mod building its own projection reached no mirror at all (e189). */
    public static void glFrustum(double left, double right, double bottom, double top, double near, double far) {
        var backend = rawMatrix(MATRIX_FRUSTUM);
        if (backend != null) backend.frustum(left, right, bottom, top, near, far);
    }

    /** Raw {@code nglTexGeniv} (pointer form). */
    private static final int GL_TEXTURE_GEN_MODE = 0x2500;

    public static void glTexGenivPtr(int coord, int pname, long params) {
        if (params == 0L) {
            org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexGen(coord, pname,
                    java.nio.IntBuffer.allocate(0));
            return;
        }
        int count = pname == GL_TEXTURE_GEN_MODE ? 1 : 4;
        int[] values = new int[count];
        for (int i = 0; i < count; i++) {
            values[i] = org.lwjgl.system.MemoryUtil.memGetInt(params + (long) i * 4L);
        }
        org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexGen(coord, pname, java.nio.IntBuffer.wrap(values));
    }

    /** Raw {@code nglTexGenfv} (pointer form). */
    public static void glTexGenfvPtr(int coord, int pname, long params) {
        if (params == 0L) {
            org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexGen(coord, pname,
                    java.nio.FloatBuffer.allocate(0));
            return;
        }
        int count = pname == GL_TEXTURE_GEN_MODE ? 1 : 4;
        float[] values = new float[count];
        for (int i = 0; i < count; i++) {
            values[i] = org.lwjgl.system.MemoryUtil.memGetFloat(params + (long) i * 4L);
        }
        org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexGen(coord, pname, java.nio.FloatBuffer.wrap(values));
    }

    /** Raw {@code nglTexGendv} (pointer form). */
    public static void glTexGendvPtr(int coord, int pname, long params) {
        if (params == 0L) {
            org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexGen(coord, pname,
                    java.nio.DoubleBuffer.allocate(0));
            return;
        }
        int count = pname == GL_TEXTURE_GEN_MODE ? 1 : 4;
        double[] values = new double[count];
        for (int i = 0; i < count; i++) {
            values[i] = org.lwjgl.system.MemoryUtil.memGetDouble(params + (long) i * 8L);
        }
        org.soutalab.facet.glcompat.GLSMTexEnvGen.glTexGen(coord, pname, java.nio.DoubleBuffer.wrap(values));
    }

    /** A raw {@code GL43.glInvalidateBufferData}: advisory invalidation, explicit no-op seat. */
    public static void glInvalidateBufferData(int buffer) {
        org.soutalab.facet.glcompat.GLSMDraws.glInvalidateBufferData(buffer);
    }

    /** A raw {@code GL43.glInvalidateBufferSubData}: advisory invalidation, explicit no-op seat. */
    public static void glInvalidateBufferSubData(int buffer, long offset, long length) {
        org.soutalab.facet.glcompat.GLSMDraws.glInvalidateBufferSubData(buffer, offset, length);
    }

    /** A raw {@code GL43.glInvalidateTexImage}: advisory invalidation, explicit no-op seat. */
    public static void glInvalidateTexImage(int texture, int level) {
        org.soutalab.facet.glcompat.GLSMDraws.glInvalidateTexImage(texture, level);
    }

    /** A raw {@code GL43.glInvalidateFramebuffer} (pointer form): advisory, explicit no-op seat. */
    public static void glInvalidateFramebufferPtr(int target, int numAttachments, long attachments) {
        org.soutalab.facet.glcompat.GLSMDraws.glInvalidateFramebuffer(target, numAttachments, attachments);
    }

    public static void glTexBuffer(int target, int internalFormat, int buffer) {
        recordBufferTextureExtent(target, 0, internalFormat, buffer, 0L, -1L);
    }

    public static void glTexBufferRange(int target, int internalFormat, int buffer, long offset, long size) {
        recordBufferTextureExtent(target, 0, internalFormat, buffer, offset, size);
    }

    public static void glTextureBufferNamed(int texture, int internalFormat, int buffer) {
        recordBufferTextureExtent(0, texture, internalFormat, buffer, 0L, -1L);
    }

    /** Texel size of the sized internal formats legal for buffer textures; 0 for anything else. */
    private static int bufferTextureTexelBytes(int internalFormat) {
        return switch (internalFormat) {
            case 0x8229, 0x8231, 0x8232 -> 1; // R8, R8I, R8UI
            case 0x822A, 0x822D, 0x8233, 0x8234, 0x822B, 0x8237, 0x8238 -> 2; // R16, R16F, R16I, R16UI, RG8, RG8I, RG8UI
            case 0x822E, 0x8235, 0x8236, 0x822C, 0x822F, 0x8239, 0x823A, 0x8058, 0x8D8E, 0x8D7C -> 4;
            // R32F, R32I, R32UI, RG16, RG16F, RG16I, RG16UI, RGBA8, RGBA8I, RGBA8UI
            case 0x8230, 0x823B, 0x823C, 0x805B, 0x881A, 0x8D88, 0x8D76 -> 8;
            // RG32F, RG32I, RG32UI, RGBA16, RGBA16F, RGBA16I, RGBA16UI
            case 0x8815, 0x8D83, 0x8D71 -> 12; // RGB32F, RGB32I, RGB32UI
            case 0x8814, 0x8D82, 0x8D70 -> 16; // RGBA32F, RGBA32I, RGBA32UI
            default -> 0;
        };
    }

    /** A raw {@code GL45.glFlushMappedNamedBufferRange}: publishes a named mapped range's writes. */
    public static void glFlushMappedNamedBufferRange(int buffer, long offset, long length) {
        org.soutalab.facet.glcompat.GLSMBuffers.glFlushMappedNamedBufferRange(buffer, offset, length);
    }

    public static void glDrawPixelsPtr(int width, int height, int format, int type, long pixels) {
        org.soutalab.facet.glcompat.GLSMDraws.glDrawPixels(width, height, format, type, pixels);
    }

    /** Raw DSA vertex-array family: named-object spellings of the bound-VAO seats (e204). */
    public static void glEnableVertexArrayAttrib(int vaobj, int index) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glEnableVertexArrayAttrib(vaobj, index);
    }

    public static void glDisableVertexArrayAttrib(int vaobj, int index) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glDisableVertexArrayAttrib(vaobj, index);
    }

    public static void glVertexArrayElementBuffer(int vaobj, int buffer) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glVertexArrayElementBuffer(vaobj, buffer);
    }

    public static void glVertexArrayVertexBuffer(int vaobj, int bindingindex, int buffer, long offset, int stride) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glVertexArrayVertexBuffer(vaobj, bindingindex, buffer, offset, stride);
    }

    public static void glBindVertexBuffersPtr(int first, int count, long buffers, long offsets, long strides) {
        if (count <= 0 || buffers == 0L || offsets == 0L || strides == 0L) return;
        java.nio.IntBuffer bufferIds = org.lwjgl.system.MemoryUtil.memIntBuffer(buffers, count);
        java.nio.LongBuffer offsetValues = org.lwjgl.system.MemoryUtil.memLongBuffer(offsets, count);
        java.nio.IntBuffer strideValues = org.lwjgl.system.MemoryUtil.memIntBuffer(strides, count);
        for (int i = 0; i < count; i++) {
            org.soutalab.facet.glcompat.GLSMVertexInput.glBindVertexBuffer(first + i,
                    bufferIds.get(i), offsetValues.get(i), strideValues.get(i));
        }
    }

    public static void glVertexArrayAttribIFormat(int vaobj, int attribindex, int size, int type, int relativeoffset) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glVertexArrayAttribIFormat(vaobj, attribindex, size, type,
                relativeoffset);
    }

    public static void glVertexArrayAttribLFormat(int vaobj, int attribindex, int size, int type, int relativeoffset) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glVertexArrayAttribLFormat(vaobj, attribindex, size, type,
                relativeoffset);
    }

    public static void glVertexArrayAttribBinding(int vaobj, int attribindex, int bindingindex) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glVertexArrayAttribBinding(vaobj, attribindex, bindingindex);
    }

    public static void glVertexArrayBindingDivisor(int vaobj, int bindingindex, int divisor) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glVertexArrayBindingDivisor(vaobj, bindingindex, divisor);
    }

    public static void glGetVertexArrayiv(int vaobj, int pname, long params) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glGetVertexArrayiv(vaobj, pname, params);
    }

    public static void glGetVertexArrayIndexediv(int vaobj, int index, int pname, long params) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glGetVertexArrayIndexediv(vaobj, index, pname, params);
    }

    public static void glGetVertexArrayIndexed64iv(int vaobj, int index, int pname, long params) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glGetVertexArrayIndexed64iv(vaobj, index, pname, params);
    }

    /** A raw {@code GL43.glInvalidateSubFramebuffer} (pointer form): advisory, explicit no-op seat. */
    public static void glInvalidateSubFramebufferPtr(int target, int numAttachments, long attachments,
            int x, int y, int width, int height) {
        org.soutalab.facet.glcompat.GLSMDraws.glInvalidateSubFramebuffer(target, numAttachments,
                attachments, x, y, width, height);
    }

    /** A raw {@code GL43.glInvalidateTexSubImage}: advisory invalidation, explicit no-op seat. */
    public static void glInvalidateTexSubImage(int texture, int level, int xoffset, int yoffset,
            int zoffset, int width, int height, int depth) {
        org.soutalab.facet.glcompat.GLSMDraws.glInvalidateTexSubImage(texture, level, xoffset, yoffset,
                zoffset, width, height, depth);
    }

    /** Raw {@code glPrimitiveBoundingBox}: recorded in the GLSM bounding-box seat (e192). */
    public static void glPrimitiveBoundingBox(float minX, float minY, float minZ, float minW,
            float maxX, float maxY, float maxZ, float maxW) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glPrimitiveBoundingBox(minX, minY, minZ, minW,
                maxX, maxY, maxZ, maxW);
    }

    public static void glBitmapPtr(int width, int height, float xorig, float yorig,
            float xmove, float ymove, long bitmap) {
        org.soutalab.facet.glcompat.GLSMDraws.glBitmap(width, height, xorig, yorig, xmove, ymove, bitmap);
    }

    public static void glTextureBufferRangeNamed(int texture, int internalFormat, int buffer, long offset,
            long size) {
        recordBufferTextureExtent(0, texture, internalFormat, buffer, offset, size);
    }

    public static void glVertexArrayAttribFormat(int vaobj, int attribindex, int size, int type, boolean normalized,
            int relativeoffset) {
        org.soutalab.facet.glcompat.GLSMVertexInput.glVertexArrayAttribFormat(vaobj, attribindex, size, type,
                normalized, relativeoffset);
    }

    public static void glVertexArrayVertexBuffersPtr(int vaobj, int first, int count, long buffers, long offsets,
            long strides) {
        if (count <= 0 || buffers == 0L || offsets == 0L || strides == 0L) return;
        java.nio.IntBuffer bufferIds = org.lwjgl.system.MemoryUtil.memIntBuffer(buffers, count);
        java.nio.LongBuffer offsetValues = org.lwjgl.system.MemoryUtil.memLongBuffer(offsets, count);
        java.nio.IntBuffer strideValues = org.lwjgl.system.MemoryUtil.memIntBuffer(strides, count);
        for (int i = 0; i < count; i++) {
            org.soutalab.facet.glcompat.GLSMVertexInput.glVertexArrayVertexBuffer(vaobj, first + i,
                    bufferIds.get(i), offsetValues.get(i), strideValues.get(i));
        }
    }

    /**
     * The rest of the program lifecycle (e170 census): create/attach/link/deleteProgram were
     * routed, but deleteShader, detach, validate, programParameteri and the attrib/frag-data
     * location bindings fell into the counted fallback, so a mod program's attribute and
     * output assignments silently vanished before link. Seats and capture cases already exist
     * (GLSMPrograms / DirectGlCaptureEntry); only this raw route was missing.
     */
    public static void glDeleteShader(int shader) {
        // Ledger retirement, as in glDeleteProgram above and the capture delete seat.
        org.soutalab.facet.vulkan.GlsmNameLedger.current().removeName(shader);
        org.soutalab.facet.glcompat.GLSMPrograms.glDeleteShader(shader);
    }

    public static void glDetachShader(int program, int shader) {
        org.soutalab.facet.glcompat.GLSMPrograms.glDetachShader(program, shader);
    }

    public static void glBindAttribLocationPtr(int program, int index, long name) {
        if (name != 0L) {
            org.soutalab.facet.glcompat.GLSMPrograms.glBindAttribLocation(program, index,
                    org.lwjgl.system.MemoryUtil.memUTF8(name));
        }
    }

    public static void glBindFragDataLocationPtr(int program, int colorNumber, long name) {
        if (name != 0L) {
            org.soutalab.facet.glcompat.GLSMPrograms.glBindFragDataLocation(program, colorNumber,
                    org.lwjgl.system.MemoryUtil.memUTF8(name));
        }
    }

    private static int texUploadBytes(int format, int type, int width, int height) {
        int comps;
        switch (format) {
            case 0x1903: case 0x1906: case 0x1909: case 0x1902: case 0x8D94: comps = 1; break;
            case 0x190A: case 0x8227: case 0x84F9: comps = 2; break;
            case 0x1907: comps = 3; break;
            default: comps = 4; break;
        }
        int typeSize;
        switch (type) {
            case 0x1403: case 0x1402: case 0x140B: typeSize = 2; break;
            case 0x1405: case 0x1404: case 0x1406: typeSize = 4; break;
            case 0x1407: typeSize = 8; break;
            default: typeSize = 1; break;
        }
        int row = Math.max(width,
                org.soutalab.facet.vulkan.PixelUnpackState.current().unpackRowLength());
        long size = (long) comps * typeSize * ((long) row * Math.max(0, height - 1) + width);
        return (int) Math.max(1L, Math.min(size, Integer.MAX_VALUE - 8));
    }

    public static void glWaitSync(long sync, int flags, long timeout) {
        org.soutalab.facet.glcompat.GLSMBuffers.glWaitSync(sync, flags, timeout);
    }

    public static void glFlushMappedBufferRange(int target, long offset, long length) {
        org.soutalab.facet.glcompat.GLSMBuffers.glFlushMappedBufferRange(target, offset, length);
    }

    public static void glBindSamplers(int first, int count, long samplers) {
        if (count <= 0) return;
        org.soutalab.facet.glcompat.GLSMTextures.glBindSamplers(first, count,
                samplers == 0L ? null : org.lwjgl.system.MemoryUtil.memIntBuffer(samplers, count));
    }

    public static void glBindTextures(int first, int count, long textures) {
        if (count <= 0) return;
        org.soutalab.facet.glcompat.GLSMTextures.glBindTextures(first, count,
                textures == 0L ? null : org.lwjgl.system.MemoryUtil.memIntBuffer(textures, count));
    }

    public static void glBindImageTextures(int first, int count, long textures) {
        if (count <= 0) return;
        org.soutalab.facet.glcompat.GLSMTextures.glBindImageTextures(first, count,
                textures == 0L ? null : org.lwjgl.system.MemoryUtil.memIntBuffer(textures, count));
    }

    public static void glCopyTexSubImage1D(int target, int level, int xoffset, int x, int y, int width) {
        org.soutalab.facet.glcompat.GLSMTextures.glCopyTexSubImage1D(target, level, xoffset, x, y, width);
    }

    public static void glCompressedTexSubImage2DPtr(int target, int level, int xoffset, int yoffset,
            int width, int height, int format, int imageSize, long data) {
        org.soutalab.facet.glcompat.GLStateManager.glCompressedTexSubImage2D(
                target, level, xoffset, yoffset, width, height, format,
                compressedPixels(data, imageSize));
    }

    public static void glCopyTexImage1D(int target, int level, int internalFormat, int x, int y, int width,
            int border) {
        org.soutalab.facet.glcompat.GLSMTextures.glCopyTexImage1D(target, level, internalFormat, x, y, width,
                border);
    }

    public static void glDrawRangeElementsBaseVertex(int mode, int start, int end, int count, int type,
            long indices, int baseVertex) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.drawRangeElementsBaseVertexRoute(mode, start,
                end, count, type, indices, baseVertex);
    }

    public static void glMultiDrawElementsBaseVertex(int mode, long counts, int type, long indices,
            int drawcount, long baseVertex) {
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.multiDrawElementsBaseVertexRoute(mode, counts,
                type, indices, drawcount, baseVertex);
    }

    /** A raw {@code glTexImage1D}: defines a 1D level and uploads its pixels. */
    public static void glTexImage1DPtr(int target, int level, int internal, int width, int border,
            int format, int type, long pixels) {
        org.soutalab.facet.glcompat.GLSMTextures.glTexImage1D(target, level, internal, width, border,
                format, type, texUploadPixels(pixels, texUploadBytes(format, type, width, 1)));
    }

    /** A raw {@code glTexImage3D}: defines a volume level and uploads its slices. */
    public static void glTexImage3DPtr(int target, int level, int internal, int width, int height,
            int depth, int border, int format, int type, long pixels) {
        long size = (long) texUploadBytes(format, type, width, height) * Math.max(1, depth);
        org.soutalab.facet.glcompat.GLSMTextures.glTexImage3D(target, level, internal, width, height,
                depth, border, format, type,
                texUploadPixels(pixels, (int) Math.min(size, Integer.MAX_VALUE - 8)));
    }

    /** A raw {@code glTexSubImage1D}: patches a span of a 1D level. */
    public static void glTexSubImage1DPtr(int target, int level, int xoffset, int width,
            int format, int type, long pixels) {
        org.soutalab.facet.glcompat.GLSMTextures.glTexSubImage1D(target, level, xoffset, width,
                format, type, texUploadPixels(pixels, texUploadBytes(format, type, width, 1)));
    }

    /** A raw {@code glTexSubImage3D}: patches a sub-volume of a level. */
    public static void glTexSubImage3DPtr(int target, int level, int xoffset, int yoffset, int zoffset,
            int width, int height, int depth, int format, int type, long pixels) {
        long size = (long) texUploadBytes(format, type, width, height) * Math.max(0, depth);
        org.soutalab.facet.glcompat.GLSMTextures.glTexSubImage3D(target, level, xoffset, yoffset,
                zoffset, width, height, depth, format, type,
                texUploadPixels(pixels, (int) Math.min(size, Integer.MAX_VALUE - 8)));
    }
    private static void recordBufferTextureExtent(int target, int texture, int internalFormat, int buffer,
            long offset, long size) {
        int texelBytes = bufferTextureTexelBytes(internalFormat);
        if (texelBytes <= 0 || buffer <= 0 || offset < 0) {
            return;
        }
        long bytes = size >= 0 ? size
                : (long) org.soutalab.facet.vulkan.BufferStorageRecord.current().logicalSizeOf(buffer, 0) - offset;
        if (bytes <= 0) {
            return;
        }
        int width = (int) Math.min(Integer.MAX_VALUE, bytes / texelBytes);
        if (width <= 0) {
            return;
        }
        if (texture > 0) {
            org.soutalab.facet.vulkan.CaptureUploadContext.current()
                    .recordExtentForName(texture, 0, internalFormat, width, 1);
        } else if (target != 0) {
            org.soutalab.facet.vulkan.CaptureUploadContext.current()
                    .recordExtent(target, 0, internalFormat, width, 1);
        }
    }

    /**
     * The compressed payload as the seat's ByteBuffer: a client pointer, or an offset into
     * the bound pixel-unpack buffer - the same resolution the capture entry's uploadPixels
     * performs for its own surface. (Restored: definition dropped in train6 union, call
     * sites in glCompressedTexSubImage2D/3DPtr remained - train10-cleanup-1211.)
     */
    private static java.nio.ByteBuffer compressedPixels(long address, int size) {
        if (size <= 0) {
            return null;
        }
        int unpack = org.soutalab.facet.vulkan.PixelUnpackState.current().pixelUnpackBuffer();
        if (unpack > 0) {
            java.nio.ByteBuffer storage =
                    org.soutalab.facet.vulkan.PixelUnpackState.current().storage(unpack);
            if (storage == null || address < 0L || address + size > storage.capacity()) {
                return null;
            }
            java.nio.ByteBuffer view = storage.duplicate();
            view.position((int) address);
            view.limit((int) address + size);
            return view.slice();
        }
        return address == 0L ? null : org.lwjgl.system.MemoryUtil.memByteBuffer(address, size);
    }

    /** The upload payload as the seat's ByteBuffer; null when the span cannot be resolved. */
    private static java.nio.ByteBuffer texUploadPixels(long address, int size) {
        if (size <= 0) {
            return null;
        }
        int unpack = org.soutalab.facet.vulkan.PixelUnpackState.current().pixelUnpackBuffer();
        if (unpack > 0) {
            java.nio.ByteBuffer storage =
                    org.soutalab.facet.vulkan.PixelUnpackState.current().storage(unpack);
            if (storage == null || address < 0L || address + size > storage.capacity()) {
                return null;
            }
            java.nio.ByteBuffer view = storage.duplicate();
            view.position((int) address);
            view.limit((int) address + size);
            return view.slice();
        }
        return address == 0L ? null : org.lwjgl.system.MemoryUtil.memByteBuffer(address, size);
    }
}
