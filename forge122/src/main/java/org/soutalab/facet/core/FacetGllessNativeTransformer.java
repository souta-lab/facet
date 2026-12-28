package org.soutalab.facet.core;

import net.minecraft.launchwrapper.IClassTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.soutalab.facet.forge.mixin.FacetMixinPlugin;

/**
 * Replaces LWJGL3's native GL methods with Java bodies, so a mod that calls them cannot abort the JVM.
 * <p>
 * The GL-less window has no OpenGL context, and LWJGL3's generated GL classes are {@code public static native}
 * methods that dispatch through a per-thread function-address table. Without a context LWJGL either throws a
 * catchable {@code IllegalStateException} (when no capabilities are set at all) or, when a capability set exists but
 * a given address is still zero, aborts the whole JVM with
 * <pre>
 * FATAL ERROR in native method: No context is current or a function that is not available in the current context
 * was called. The JVM will abort execution.
 * </pre>
 * Measured on 2026-10-15: legs {@code gv-e2e-268-fix128g..j} aborted this way in Thaumcraft's
 * {@code ClientProxy.preInit} ({@code ARBShaderObjects.glCreateShaderObjectARB}), in Flare's
 * {@code GpuInfo.queryGpuModel} ({@code GL11C.nglGetString}) and in {@code GL11C.nglGenTextures}. Installing a
 * {@code GLCapabilities} built from the stub fixed the first and made the second worse - it turns the catchable
 * exception into an abort - so the surface itself is replaced here instead of being made reachable.
 * <p>
 * The replacement keeps the methods' signatures and their meaning where a caller can act on it: {@code glGetString}
 * returns this project's identity string, and tracked state queries read the renderer's semantic state, with the
 * component count required by the query. Unsupported operations still return the type's zero value. Bodies are
 * straight-line and frame-free; maximum stack sizes are computed without replacing untouched methods' frames.
 */
public class FacetGllessNativeTransformer implements IClassTransformer {
    private static final String PACKAGE = "org.lwjgl.opengl.";
    /** The LWJGL2-compatible Display is Java and must not be touched; only native methods are rewritten anyway. */
    private static final String DONT_TOUCH = "org.lwjgl.opengl.Display";
    private static final int ASM_API = 9 << 16;
    private static final String GET_ERROR_DESC = "()I";
    private static final String IDENTITY = "Facet (GL-less Vulkan)";
    /** State setters the stub answers with SEM_NOOP; see the direct-return branch for why the name is enough. */
    // GAP-INT-2 exclusion (stage-3 routes): the state-bearing subset named by
    // the monolith's void-noop route table (15 names: the stencil family,
    // glClearStencil, glDepthMask, glDepthFunc, glBlendColor, glPolygonMode,
    // glSampleCoverage, glBindSampler, glBindBufferBase, glBindBufferRange) is NOT listed
    // here any more. A direct call to one of them must not be dropped as a no-op before it
    // can reach the state record its route names; names with an unconditional route above
    // (glDepthFunc, glDepthMask) are answered there, the rest now fall through to the
    // counted fallback instead of vanishing, until the merge phase delivers them to the
    // owners GlsmVoidNoopRoutes names. The pure no-op remainder stays listed by design.
    private static final java.util.Set<String> VOID_NOOPS = new java.util.HashSet<>(java.util.Arrays.asList(
            // The routes are consulted before this set, so a name that has one must not be listed here: it would look
            // like the answer came from the set and would shadow the route outright if the two were ever evaluated in
            // the other order. glLightfv/glLightModelfv and the whole unconditional colour family are routed above,
            // and are therefore absent.
            // The lighting scalar setters and glShadeModel are routed to their GLSM seats in
            // DEFAULT_RETURN_ROUTES (e99), and the pointer-form vector setters
            // (glLightiv/glLightModeliv/glMaterialfv/glMaterialiv) are routed to their
            // GLSMLighting buffer seats (e105/q-1201); all are therefore absent from this set.
            // so an entry here never answers them (the listing is kept for the names that have no route).
            "glTexCoord2f", "glTexCoord2d", "glVertex3f",
            // The uniform setters, the shader source, compilation, attachment and link are routed to the converter's
            // program machine (GLSMPrograms over DirectGlRuntime) and are therefore absent. Compilation joined them
            // last: it stayed listed here on the old premise that a mod's GL program is a stub whose uniforms
            // nothing reads, and a shader whose compile was counted away kept its record's compiled flag down, so
            // the status query honestly answered 0 for a program the machine could have run.
            "glVertex2i", // glLineStipple is routed to GLSMRasterizer in DEFAULT_RETURN_ROUTES (e103).
            // Spellings whose only route belongs to the legacy capture, which runs above this set. The route is
            // consulted first, so the listing cannot shadow it. The unconditional routes are
            // the different case the note at the top of this set names: those names must not be listed at all.
            //
            // The vertex/rect/texcoord spellings that are routed above and are still here are exactly these
            // legacy-capture ones: glVertex2i, glTexCoord2f/2d/3f/4f and the multi-texture 2d/3f/4f forms. Every
            // colour spelling is absent because the raw colour routes answer all 32 natives (glColor3/4 x
            // b/s/i/f/d/ub/us/ui and their 16 buffer forms) unconditionally, so the colour mirror and the font's
            // current colour no longer depend on which spelling a mod happened to call.
            // glIndex*/glFogCoord* are routed to GLSMCurrentAttribs in DEFAULT_RETURN_ROUTES (e106).
            "glTexCoord3f", "glTexCoord4f", "glMultiTexCoord2d", "glMultiTexCoord3f",
            "glMultiTexCoord4f" // glRasterPos* is routed to the GLSMDraws guard (e106).
            // glDepthRange/glDepthRangef (e113), glHint/glLogicOp/glReadBuffer/glDrawBuffer/
            // glPrimitiveRestartIndex (q-1187), glSampleMaski (q-1182) and glClampColor/
            // glProvokingVertex (q-1185) are all routed to their GLSM seats in
            // DEFAULT_RETURN_ROUTES and therefore absent here; the no-op set is consulted
            // first, so listing a routed name would shadow its route. glColorMaski, the
            // indexed blend setters and glClearBufferfv/iv/fi are likewise routed below.
            ));
    @Override
    public byte[] transform(String name, String transformedName, byte[] basicClass) {
        if (basicClass == null) {
            return null;
        }
        String target = transformedName != null ? transformedName : name;
        if (!target.startsWith(PACKAGE) || DONT_TOUCH.equals(target)) {
            return basicClass;
        }
        try {
            ClassReader reader = new ClassReader(basicClass);
            // Query helpers consume an int plus a pointer (three stack slots), and some existing helpers
            // consume more. Preserve existing frames, but calculate each replacement's actual stack bound.
            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            int[] rewritten = new int[1];
            // One count per native the transformer replaced, for the surface report's denominator.

            reader.accept(new ClassVisitor(ASM_API, writer) {
                @Override
                public MethodVisitor visitMethod(int access, String methodName, String descriptor, String signature,
                                                 String[] exceptions) {
                    if ((access & Opcodes.ACC_NATIVE) == 0) {
                        return super.visitMethod(access, methodName, descriptor, signature, exceptions);
                    }
                    rewritten[0]++;
                    REWRITTEN_TOTAL.incrementAndGet();
                    MethodVisitor method = super.visitMethod(access & ~Opcodes.ACC_NATIVE, methodName, descriptor,
                            signature, exceptions);
                    method.visitCode();
                    if (REWRITE_CENSUS) {
                        // Opt-in (facet.glless.census=true): a per-call census of the natives this transformer
                        // rewrites, so the calls that are dropped can be named instead of inferred. The stub's own
                        // no-op census cannot answer it - measured on leg gv-cohort-cloud1, whose log has no
                        // FACET_NOOP_CENSUS line at all, because under GL-less these calls never reach the stub.
                        // Off by default: one map increment per GL call is not free in a renderer's steady state.
                        method.visitLdcInsn(methodName);
                        method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                                "noteRewritten", "(Ljava/lang/String;)V", false);
                    }
                    if (CALLER_CENSUS) {
                        // Opt-in (facet.glless.callerCensus=true): the caller-attributed form of the census
                        // above. The name census says which natives a run calls; in a large pack the operative
                        // question is whose they are - which mod, and for a tile-entity renderer usually which
                        // entity, because the renderer class is named for the tile it draws. The rewritten body
                        // executes inside the caller's own stack, so the issuing class is still on it here. No
                        // stub-side counter can offer this: the trampoline's stack starts at the libffi closure,
                        // the Java caller already unwound through the native hop. Off by default: resolving the
                        // caller costs a short stack walk per call, which a renderer's steady state must not pay.
                        method.visitLdcInsn(methodName + descriptor);
                        method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                                "noteCaller", "(Ljava/lang/String;)V", false);
                    }
                    emitDefaultReturn(method, methodName, descriptor);
                    method.visitMaxs(2, argumentSlots(access, descriptor));
                    method.visitEnd();
                    return null;
                }
            }, 0);
            if (rewritten[0] == 0) {
                return basicClass;
            }
            FacetMixinPlugin.LOGGER.info(
                    "FACET_GLSTUB replaced {} native GL method(s) in {}", rewritten[0], target);
            return writer.toByteArray();
        } catch (Throwable error) {
            FacetMixinPlugin.LOGGER.error(
                    "GL-less native replacement failed for {}; its native methods keep LWJGL's behaviour", target, error);
            return basicClass;
        }
    }

    /**
     * The FacetGllessHint kind-constant field a glIs* query routes with, or null
     * when the query has no ledger kind and keeps the flat glIsObject route. The
     * field values are the name ledger's kind ordinals; the classification itself
     * (which names are kinds at all) is pinned against the ledger's own table by
     * contract test, so this string table cannot drift from it silently.
     */
    private static String isQueryKindField(String name) {
        String base = name;
        if (base.endsWith("ARB") || base.endsWith("EXT") || base.endsWith("OES")) {
            base = base.substring(0, base.length() - 3);
        }
        switch (base) {
            case "glIsTexture":
                return "KIND_TEXTURE";
            case "glIsBuffer":
                return "KIND_BUFFER";
            case "glIsFramebuffer":
                return "KIND_FRAMEBUFFER";
            case "glIsRenderbuffer":
                return "KIND_RENDERBUFFER";
            case "glIsVertexArray":
                return "KIND_VERTEX_ARRAY";
            case "glIsShader":
                return "KIND_SHADER";
            case "glIsProgram":
                return "KIND_PROGRAM";
            case "glIsQuery":
                return "KIND_QUERY";
            case "glIsSampler":
                return "KIND_SAMPLER";
            case "glIsProgramPipeline":
                return "KIND_PROGRAM_PIPELINE";
            case "glIsTransformFeedback":
                return "KIND_TRANSFORM_FEEDBACK";
            default:
                return null;
        }
    }

    /**
     * The FacetGllessHint kind-constant field an array generator routes with, or
     * null when the generator has no ledger kind and keeps the plain name route.
     * The table mirrors the name ledger's own generate table
     * ({@code kindForGenerateName}) name for name, and the correspondence is pinned
     * by contract test, as the query table's is. The scalar generators are absent
     * on purpose: {@code glGenLists} names live in the GLSM allocator's space and
     * never enter the ledger, {@code glCreateShader} / {@code glCreateProgram} are
     * routed, not generated (see facet$routeModProgram - the hint registers
     * those two itself), and {@code glCreateShaderProgramv}'s capture seat draws
     * from the program machine's own id space rather than the shared window, so
     * the generic route's stub-space name must not be dressed as a program in the
     * ledger either.
     */
    private static String generateKindField(String name) {
        String base = name.startsWith("ngl") ? name.substring(1) : name;
        if (base.endsWith("ARB") || base.endsWith("EXT") || base.endsWith("OES")) {
            base = base.substring(0, base.length() - 3);
        }
        switch (base) {
            case "glGenTextures":
            case "glCreateTextures":
                return "KIND_TEXTURE";
            case "glGenBuffers":
            case "glCreateBuffers":
                return "KIND_BUFFER";
            case "glGenFramebuffers":
            case "glCreateFramebuffers":
                return "KIND_FRAMEBUFFER";
            case "glGenRenderbuffers":
            case "glCreateRenderbuffers":
                return "KIND_RENDERBUFFER";
            case "glGenVertexArrays":
            case "glCreateVertexArrays":
                return "KIND_VERTEX_ARRAY";
            case "glGenQueries":
            case "glCreateQueries":
                return "KIND_QUERY";
            case "glGenSamplers":
            case "glCreateSamplers":
                return "KIND_SAMPLER";
            case "glGenProgramPipelines":
            case "glCreateProgramPipelines":
                return "KIND_PROGRAM_PIPELINE";
            case "glGenTransformFeedbacks":
            case "glCreateTransformFeedbacks":
                return "KIND_TRANSFORM_FEEDBACK";
            default:
                return null;
        }
    }

    /**
     * The raw GL11 matrix natives, forwarded to FacetGllessHint's mirror routes (which skip calls made inside a vanilla
     * GlStateManager method). Floats are widened to the double routes so each operation has one entry point.
     * glMultMatrix/glLoadMatrix are routed to FacetGllessHint, which only applies them under GL_ZERO_TO_ONE on
     * GL_PROJECTION outside Project.gluPerspective and GlStateManager.multMatrix (R-287).
     */
    private static boolean emitRawMatrixRoute(MethodVisitor method, String name, String descriptor) {
        String hint = "org/soutalab/facet/core/FacetGllessHint";
        switch (name + descriptor) {
            case "glPushMatrix()V":
            case "glPopMatrix()V":
            case "glLoadIdentity()V":
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, name, "()V", false);
                break;
            case "glMatrixMode(I)V":
                method.visitVarInsn(Opcodes.ILOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, name, "(I)V", false);
                break;
            case "glOrtho(DDDDDD)V":
                for (int slot = 0; slot < 12; slot += 2) method.visitVarInsn(Opcodes.DLOAD, slot);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glOrtho", "(DDDDDD)V", false);
                break;
            case "glTranslated(DDD)V":
            case "glScaled(DDD)V":
                for (int slot = 0; slot < 6; slot += 2) method.visitVarInsn(Opcodes.DLOAD, slot);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, name, "(DDD)V", false);
                break;
            case "glTranslatef(FFF)V":
            case "glScalef(FFF)V":
                for (int slot = 0; slot < 3; slot++) {
                    method.visitVarInsn(Opcodes.FLOAD, slot);
                    method.visitInsn(Opcodes.F2D);
                }
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint,
                        name.startsWith("glTranslate") ? "glTranslated" : "glScaled", "(DDD)V", false);
                break;
            case "glRotated(DDDD)V":
                for (int slot = 0; slot < 8; slot += 2) method.visitVarInsn(Opcodes.DLOAD, slot);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glRotated", "(DDDD)V", false);
                break;
            case "glRotatef(FFFF)V":
                for (int slot = 0; slot < 4; slot++) {
                    method.visitVarInsn(Opcodes.FLOAD, slot);
                    method.visitInsn(Opcodes.F2D);
                }
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glRotated", "(DDDD)V", false);
                break;
            case "glMultMatrixf(J)V":
            case "glMultMatrixd(J)V":
            case "glLoadMatrixf(J)V":
            case "glLoadMatrixd(J)V":
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, name, "(J)V", false);
                break;
            default:
                return false;
        }
        method.visitInsn(Opcodes.RETURN);
        return true;
    }

    /**
     * The raw GL11 colour and depth-mask natives, forwarded to FacetGllessHint, which feeds the same mirror
     * GlStateManager's hooks do. Every form is widened to one entry point: floats as given, a missing alpha as 1,
     * doubles narrowed, unsigned bytes through glColor4ub.
     * <p>
     * <b>All 32 colour natives</b> in the GL surface answer here - glColor3/4 x b/s/i/f/d/ub/us/ui and the 16
     * {@code ngl*Color*v} buffer forms - because the colour is state the immediate pipelines read for every layout
     * that carries no per-vertex colour: a spelling answered with a zero left the previous colour in force, which is
     * a wrong picture rather than a missing one. The integer widths share one rule (unsigned at their own width) in
     * {@link #emitLegacyIntRoute} and in the hint's scalar entry points.
     */
    private static boolean emitRawColourRoute(MethodVisitor method, String name, String descriptor) {
        String hint = "org/soutalab/facet/core/FacetGllessHint";
        switch (name + descriptor) {
            case "glColor4f(FFFF)V":
                for (int slot = 0; slot < 4; slot++) method.visitVarInsn(Opcodes.FLOAD, slot);
                break;
            case "glColor3f(FFF)V":
                for (int slot = 0; slot < 3; slot++) method.visitVarInsn(Opcodes.FLOAD, slot);
                method.visitInsn(Opcodes.FCONST_1);
                break;
            case "glColor4d(DDDD)V":
                for (int slot = 0; slot < 8; slot += 2) {
                    method.visitVarInsn(Opcodes.DLOAD, slot);
                    method.visitInsn(Opcodes.D2F);
                }
                break;
            case "glColor3d(DDD)V":
                for (int slot = 0; slot < 6; slot += 2) {
                    method.visitVarInsn(Opcodes.DLOAD, slot);
                    method.visitInsn(Opcodes.D2F);
                }
                method.visitInsn(Opcodes.FCONST_1);
                break;
            case "glColor4ub(BBBB)V":
                for (int slot = 0; slot < 4; slot++) method.visitVarInsn(Opcodes.ILOAD, slot);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4ub", "(BBBB)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "glColor4b(BBBB)V":
                // The signed spellings had no route at all: a mod that sets its colour through glColor4b/3b kept the
                // previous colour in the mirror. The bytes widen through the same entry point glColor4ub uses.
                for (int slot = 0; slot < 4; slot++) method.visitVarInsn(Opcodes.ILOAD, slot);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4b", "(BBBB)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "nglColor3fv(J)V":
                // LWJGL's FloatBuffer/ByteBuffer overloads land here; the array spellings had no route, so a mod that
                // set its colour through glColor4fv kept the previous one.
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor3fv", "(J)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "nglColor4fv(J)V":
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4fv", "(J)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "nglColor3bv(J)V":
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor3bv", "(J)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "nglColor4bv(J)V":
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4bv", "(J)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "nglColor3ubv(J)V":
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor3ubv", "(J)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "nglColor4ubv(J)V":
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4ubv", "(J)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "glColor3b(BBB)V":
                for (int slot = 0; slot < 3; slot++) method.visitVarInsn(Opcodes.ILOAD, slot);
                method.visitInsn(Opcodes.ICONST_M1);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4b", "(BBBB)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "glColor3ub(BBB)V":
                for (int slot = 0; slot < 3; slot++) method.visitVarInsn(Opcodes.ILOAD, slot);
                method.visitInsn(Opcodes.ICONST_M1);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4ub", "(BBBB)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            // The short and int widths, scalar and buffer: every one of them was answered by the generic no-op, so a
            // mod that set its colour through glColor4ui/4i/4us/4s drew with whatever colour had been set before - the
            // same wrong-picture class the byte and float spellings were pulled out of. The colour mirror is default
            // path state (the immediate pipelines read it for the layouts that carry no per-vertex colour), so these
            // are not behind the legacy switch.
            case "glColor4s(SSSS)V":
                emitLegacyIntRoute(method, "glColor4s", "(IIII)V");
                return true;
            case "glColor4us(SSSS)V":
                emitLegacyIntRoute(method, "glColor4us", "(IIII)V");
                return true;
            case "glColor4i(IIII)V":
                emitLegacyIntRoute(method, "glColor4i", "(IIII)V");
                return true;
            case "glColor4ui(IIII)V":
                emitLegacyIntRoute(method, "glColor4ui", "(IIII)V");
                return true;
            // A 3-component spelling leaves alpha at GL's 1.0, and ICONST_M1 is the bit pattern of the maximum at every
            // integer width (65535 as a short, 0xFFFFFFFF as an int); the hint reads integers as unsigned, so one
            // widened call per width is enough. Each pair is spelled out rather than chosen by a variable so the
            // emitted-call check can verify it against the hint's declarations.
            case "glColor3s(SSS)V":
                for (int slot = 0; slot < 3; slot++) method.visitVarInsn(Opcodes.ILOAD, slot);
                method.visitInsn(Opcodes.ICONST_M1);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4s", "(IIII)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "glColor3us(SSS)V":
                for (int slot = 0; slot < 3; slot++) method.visitVarInsn(Opcodes.ILOAD, slot);
                method.visitInsn(Opcodes.ICONST_M1);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4us", "(IIII)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "glColor3i(III)V":
                for (int slot = 0; slot < 3; slot++) method.visitVarInsn(Opcodes.ILOAD, slot);
                method.visitInsn(Opcodes.ICONST_M1);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4i", "(IIII)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "glColor3ui(III)V":
                for (int slot = 0; slot < 3; slot++) method.visitVarInsn(Opcodes.ILOAD, slot);
                method.visitInsn(Opcodes.ICONST_M1);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4ui", "(IIII)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "nglColor3sv(J)V":
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor3sv", "(J)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "nglColor4sv(J)V":
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4sv", "(J)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "nglColor3usv(J)V":
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor3usv", "(J)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "nglColor4usv(J)V":
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4usv", "(J)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "nglColor3iv(J)V":
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor3iv", "(J)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "nglColor4iv(J)V":
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4iv", "(J)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "nglColor3uiv(J)V":
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor3uiv", "(J)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "nglColor4uiv(J)V":
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4uiv", "(J)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "nglColor3dv(J)V":
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor3dv", "(J)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "nglColor4dv(J)V":
                method.visitVarInsn(Opcodes.LLOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4dv", "(J)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            case "glDepthMask(Z)V":
                method.visitVarInsn(Opcodes.ILOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glDepthMask", "(Z)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            default:
                return false;
        }
        method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glColor4f", "(FFFF)V", false);
        method.visitInsn(Opcodes.RETURN);
        return true;
    }

    /**
     * Emits one legacy route whose native takes only integers: the int locals pass through unchanged and the hint
     * narrows them to the float layout the capture stores, which is the rounding GL itself performs.
     * <p>
     * One emitter serves the integer and the short spellings because the JVM describes both with int locals: the
     * {@code (SS)V} form's shorts were sign-extended into its locals before the body ran, so the same {@code ILOAD}s
     * read the same numbers. The load count comes from the descriptor rather than from a second argument, so a spelling
     * cannot push a different number of values than the method it calls takes - and the descriptor stays a literal at
     * the call site, which is what {@code scripts/cpu-contract/glless_hint_descriptor_check.py} reads to prove the
     * method exists. A descriptor that is not all ints is a mistake in this emitter's own call site and fails the
     * transform loudly rather than at the first mod that draws.
     */
    private static void emitLegacyIntRoute(MethodVisitor method, String hintName, String descriptor) {
        int arguments = 0;
        for (int at = descriptor.indexOf('(') + 1; at < descriptor.length() && descriptor.charAt(at) != ')'; at++) {
            if (descriptor.charAt(at) != 'I') {
                throw new IllegalArgumentException("an integer legacy route takes only ints: " + descriptor);
            }
            arguments++;
        }
        for (int slot = 0; slot < arguments; slot++) {
            method.visitVarInsn(Opcodes.ILOAD, slot);
        }
        method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                hintName, descriptor, false);
        method.visitInsn(Opcodes.RETURN);
    }

    /**
     * The rest of the texcoord family: {@code glTexCoord1/3/4} and {@code glMultiTexCoord1/3/4} in every scalar width,
     * plus all of their buffer forms ({@code nglTexCoord*v}, {@code nglMultiTexCoord*v}).
     * <p>
     * The immediate layouts carry one current (s, t) pair, and GL's other component counts are writes to that same
     * pair: one component leaves t at zero, and the third and fourth components have no consumer here. A spelling left
     * on the generic no-op keeps the previous UV, which is the wrong-atlas-region class the two-component routes were
     * added for. The vector forms matter as much as the scalar ones because LWJGL's {@code FloatBuffer}/{@code
     * DoubleBuffer} overloads are Java wrappers around these natives, so a mod that sets its coordinates from an array
     * calls exactly these names.
     * <p>
     * The name and the descriptor are both decoded here and the descriptor is required to match the spelling: the
     * transformer is one large name switch, and a route that matches a name whose JVM signature it did not expect would
     * emit arbitrary bytecode. The component count only decides how many locals are read before the hint's single
     * two-component entry point, and the buffer forms pass their type and count to one reader, so the hint surface stays
     * small and the {@code glless_hint_descriptor_check.py} literal pairs stay checkable.
     */
    /**
     * {@code nglVertex2fv/3fv/4fv} and the dv/iv/sv spellings (plus the unprefixed names): one vertex
     * read from a pointer, decoded exactly as the texcoord buffer forms are - name and descriptor
     * must agree, and the type/count pair is all the hint needs.
     */
    private static boolean emitLegacyVertexVectorRoute(MethodVisitor method, String name, String descriptor) {
        String rest;
        if (name.startsWith("nglVertex")) {
            rest = name.substring("nglVertex".length());
        } else if (name.startsWith("glVertex")) {
            rest = name.substring("glVertex".length());
        } else {
            return false;
        }
        if (rest.length() != 3 || rest.charAt(2) != 'v' || !"(J)V".equals(descriptor)) {
            return false;
        }
        int count = rest.charAt(0) - '0';
        if (count < 2 || count > 4) {
            return false;
        }
        int code;
        switch (rest.charAt(1)) {
            case 'f': code = 1; break;
            case 'd': code = 2; break;
            case 'i': code = 3; break;
            case 's': code = 4; break;
            default: return false;
        }
        method.visitInsn(Opcodes.ICONST_0 + code);
        method.visitInsn(Opcodes.ICONST_0 + count);
        method.visitVarInsn(Opcodes.LLOAD, 0);
        method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                "glLegacyVertexV", "(IIJ)V", false);
        method.visitInsn(Opcodes.RETURN);
        return true;
    }

    private static boolean emitLegacyTexCoordRoute(MethodVisitor method, String name, String descriptor) {
        boolean multi;
        String rest;
        if (name.startsWith("glMultiTexCoord")) {
            multi = true;
            rest = name.substring("glMultiTexCoord".length());
        } else if (name.startsWith("nglMultiTexCoord")) {
            multi = true;
            rest = name.substring("nglMultiTexCoord".length());
        } else if (name.startsWith("glTexCoord")) {
            multi = false;
            rest = name.substring("glTexCoord".length());
        } else if (name.startsWith("nglTexCoord")) {
            multi = false;
            rest = name.substring("nglTexCoord".length());
        } else {
            return false;
        }
        if (rest.length() < 2) {
            return false;
        }
        char countChar = rest.charAt(0);
        if (countChar < '1' || countChar > '4') {
            return false;
        }
        int count = countChar - '0';
        String form = rest.substring(1);
        boolean vector;
        char type;
        switch (form) {
            case "f": vector = false; type = 'F'; break;
            case "d": vector = false; type = 'D'; break;
            case "i": vector = false; type = 'I'; break;
            case "s": vector = false; type = 'S'; break;
            case "fv": vector = true; type = 'F'; break;
            case "dv": vector = true; type = 'D'; break;
            case "iv": vector = true; type = 'I'; break;
            case "sv": vector = true; type = 'S'; break;
            default: return false;
        }
        if (vector) {
            String expected = multi ? "(IJ)V" : "(J)V";
            if (!expected.equals(descriptor)) {
                return false;
            }
            if (multi) {
                method.visitVarInsn(Opcodes.ILOAD, 0);
            }
            int code = type == 'F' ? 1 : type == 'D' ? 2 : type == 'I' ? 3 : 4;
            method.visitInsn(Opcodes.ICONST_0 + code);
            method.visitInsn(Opcodes.ICONST_0 + count);
            method.visitVarInsn(Opcodes.LLOAD, multi ? 1 : 0);
            if (multi) {
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glLegacyMultiTexCoordV", "(IIIJ)V", false);
            } else {
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glLegacyTexCoordV", "(IIJ)V", false);
            }
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        StringBuilder expected = new StringBuilder("(");
        if (multi) {
            expected.append('I');
        }
        for (int component = 0; component < count; component++) {
            expected.append(type);
        }
        if (!expected.append(")V").toString().equals(descriptor)) {
            return false;
        }
        int width = type == 'D' ? 2 : 1;
        int first = multi ? 1 : 0;
        int load = type == 'F' ? Opcodes.FLOAD : type == 'D' ? Opcodes.DLOAD : Opcodes.ILOAD;
        if (multi) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
        }
        method.visitVarInsn(load, first);
        if (count == 1) {
            if (type == 'F') {
                method.visitInsn(Opcodes.FCONST_0);
            } else if (type == 'D') {
                method.visitInsn(Opcodes.DCONST_0);
            } else {
                method.visitInsn(Opcodes.ICONST_0);
            }
        } else {
            method.visitVarInsn(load, first + width);
        }
        if (multi) {
            if (type == 'F') {
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glLegacyMultiTexCoordF", "(IFF)V", false);
            } else if (type == 'D') {
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glLegacyMultiTexCoordD", "(IDD)V", false);
            } else {
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glLegacyMultiTexCoordI", "(III)V", false);
            }
        } else if (type == 'F') {
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glLegacyTexCoordF", "(FF)V", false);
        } else if (type == 'D') {
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glLegacyTexCoordD", "(DD)V", false);
        } else {
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glLegacyTexCoordI", "(II)V", false);
        }
        method.visitInsn(Opcodes.RETURN);
        return true;
    }

    /**
     * The legacy {@code glBegin}/{@code glVertex*}/{@code glEnd} routes are installed unconditionally (QUEUE 396
     * removed the A/B switch that could turn them off as one).
     * <p>
     * They were off while the RADV GPUVM fault one tester reported was bisected: both of that session's logs ended
     * right after the legacy loading-bar quad was submitted. The fault was the retire queue discarding a command
     * buffer that was still recording (VUID-vkEndCommandBuffer-00059), fixed in rc.24 - not the legacy vertices, whose
     * draw goes through the same immediate accept path as the Tessellator's. With the routes off, every direct-GL mod's
     * {@code glBegin} surface was silently dropped. Measured on the Supersymmetry title screen: given its images (the
     * pack's {@code resources} carried into the leg), the menu drew the font labels and the bottom lines only; with
     * the routes on, the same instance draws the SUPERSYMMETRY banner, the button frame and the Discord
     * icon, and the leg is PASSED with validation 0.
     */

    /** {@code -Dfacet.glless.census=true} makes every rewritten native count its own calls; see the emitter. */
    private static final boolean REWRITE_CENSUS = DebugProps.bool("facet.glless.census");

    /**
     * {@code -Dfacet.glless.callerCensus=true} makes every rewritten native also record who called it;
     * see the emitter and {@code FacetGllessHint.noteCaller}.
     */
    private static final boolean CALLER_CENSUS = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.glless.callerCensus");

    /** The raw GL raster ABI is forwarded as typed arguments, with no per-call array or libffi trampoline. */
    private static boolean emitNativeRasterAdapter(MethodVisitor method, String name, String descriptor) {
        String entry = name.startsWith("ngl") ? name.substring(1) : name;
        String expected;
        switch (entry) {
            case "glBlendFunc": expected = "(II)V"; break;
            case "glBlendFuncSeparate": expected = "(IIII)V"; break;
            case "glBlendEquation": expected = "(I)V"; break;
            case "glBlendEquationSeparate": expected = "(II)V"; break;
            case "glBlendColor": expected = "(FFFF)V"; break;
            case "glColorMask": expected = "(ZZZZ)V"; break;
            case "glCullFace":
            case "glFrontFace": expected = "(I)V"; break;
            case "glPolygonOffset": expected = "(FF)V"; break;
            case "glScissor": expected = "(IIII)V"; break;
            default: return false;
        }
        if (!expected.equals(descriptor)) return false;
        int slot = 0;
        for (org.objectweb.asm.Type argument : org.objectweb.asm.Type.getArgumentTypes(descriptor)) {
            method.visitVarInsn(argument.getOpcode(Opcodes.ILOAD), slot);
            slot += argument.getSize();
        }
        method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/vulkan/NativeRasterState",
                entry, descriptor, false);
        method.visitInsn(Opcodes.RETURN);
        return true;
    }

    /** One id per native that no route answered, so the surface report can name what the renderer silently zeroes. */
    private static final java.util.Map<String, Integer> UNROUTED_IDS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.List<String> UNROUTED_NAMES =
            java.util.Collections.synchronizedList(new java.util.ArrayList<String>());
    private static final int MAX_UNROUTED_TRACKED = 4096;
    private static int untrackedUnroutedNames;
    private static final java.util.concurrent.atomic.AtomicInteger REWRITTEN_TOTAL =
            new java.util.concurrent.atomic.AtomicInteger();

    static {
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(
                    () -> printSurfaceReport("shutdown"), "facet-gl-surface"));
        } catch (Throwable ignored) {
            // A census that cannot be printed must not take the process down.
        }
    }

    /**
     * Registers one unrouted call for the surface census, so the CPU check can prove the drawing line fires.
     * <p>
     * The line reads {@code none} on a run whose unrouted calls are all state, and that is also exactly what a census
     * that cannot fire looks like - the two are indistinguishable from the leg alone. The check therefore registers a
     * drawing key and reads the line back; without that, {@code none} in a leg would not be evidence of anything.
     */
    public static void facet$noteUnroutedForCheck(String key) {
        int id = unroutedId(key);
        if (id >= 0) {
            org.soutalab.facet.core.FacetGllessHint.noteUnrouted(id);
        }
    }

    private static int unroutedId(String key) {        Integer existing = UNROUTED_IDS.get(key);
        if (existing != null) {
            return existing.intValue();
        }
        synchronized (UNROUTED_NAMES) {
            if (UNROUTED_NAMES.size() >= MAX_UNROUTED_TRACKED) {
                untrackedUnroutedNames++;
                return -1;
            }
            int id = UNROUTED_NAMES.size();
            UNROUTED_NAMES.add(key);
            UNROUTED_IDS.put(key, Integer.valueOf(id));
            return id;
        }
    }

    /**
     * One id per native the no-op set answers, in a registry of its own: the set's calls are a route decision
     * (a plain return, chosen per name), not an unanswered call, and the surface report keeps the two apart.
     * The mechanism is the unrouted one, deliberately - same bound, same shape - so the two lines compare.
     */
    private static final java.util.Map<String, Integer> SURFACE_NOOP_IDS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.List<String> SURFACE_NOOP_NAMES =
            java.util.Collections.synchronizedList(new java.util.ArrayList<String>());
    private static int untrackedSurfaceNoopNames;

    private static int surfaceNoopId(String key) {
        Integer existing = SURFACE_NOOP_IDS.get(key);
        if (existing != null) {
            return existing.intValue();
        }
        synchronized (SURFACE_NOOP_NAMES) {
            if (SURFACE_NOOP_NAMES.size() >= MAX_UNROUTED_TRACKED) {
                untrackedSurfaceNoopNames++;
                return -1;
            }
            int id = SURFACE_NOOP_NAMES.size();
            SURFACE_NOOP_NAMES.add(key);
            SURFACE_NOOP_IDS.put(key, Integer.valueOf(id));
            return id;
        }
    }

    /**
     * Prints the rewritten-native surface: how many natives the transformer replaced, how many a route answers, and
     * which ones only the zero-writer answers - with call counts, so a silent no-op is named instead of inferred.
     * <p>
     * This is the invariant a draw-refusal census cannot see: a draw that never reaches the stub's decoder is not a
     * refusal, it is a call answered with zero, and the picture loses whatever it was for. The same line prints once
     * after the first {@link FacetGllessHint#SURFACE_REPORT_CALLS} zero-answered calls and again at shutdown.
     */
    public static void printSurfaceReport(String trigger) {
        int[] counts = org.soutalab.facet.core.FacetGllessHint.unroutedCounts();
        java.util.List<Integer> order = new java.util.ArrayList<Integer>();
        int calls = 0;
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] > 0) {
                order.add(Integer.valueOf(i));
                calls += counts[i];
            }
        }
        order.sort((a, b) -> Integer.compare(counts[b.intValue()], counts[a.intValue()]));
        StringBuilder line = new StringBuilder();
        String[] names;
        synchronized (UNROUTED_NAMES) {
            names = UNROUTED_NAMES.toArray(new String[0]);
        }
        // Twenty in the in-run line (bounded like every other diagnostic); the shutdown pass prints more, because the
        // full distinct list is what says which call classes the renderer does not answer at all.
        int limit = "shutdown".equals(trigger) ? 60 : 20;
        for (int i = 0; i < order.size() && i < limit; i++) {
            int id = order.get(i).intValue();
            if (id < names.length) {
                if (i > 0) {
                    line.append(' ');
                }
                line.append(names[id]).append('=').append(counts[id]);
            }
        }
        int unmapped = 0;
        for (int i = 0; i < names.length; i++) {
            if (i < counts.length && counts[i] > 0) {
                unmapped++;
            }
        }
        String report = "[Facet] FACET_GL_SURFACE trigger=" + trigger
                + " rewritten=" + REWRITTEN_TOTAL.get()
                + " trackedUnroutedNames=" + names.length
                + " calledUnroutedNames=" + unmapped
                + " untrackedNames=" + untrackedUnroutedNames
                + " unroutedCalls=" + calls
                + " [" + line + "]";
        System.out.println(report);
        // The drawing-only subset of the same counts, and this is the line that answers the picture's question.
        // The stub's own no-op census cannot: measured on leg r40a-gate, FACET_NOOP_CENSUS read
        // noopEntryPoints=0 noopCalls=0 while this census reported 47,078 unrouted calls in the same run, because the
        // transformer answers every rewritten native before the stub's trampoline is reached - so the trampoline's
        // counter is structurally unreachable in the shipped path, not clean. A drawing entry point here is geometry
        // the run asked for and no image received; "none" is the only answer that says the drawing surface is
        // complete for the calls that arrived.
        StringBuilder drawing = new StringBuilder();
        int drawingNames = 0;
        for (int i = 0; i < order.size(); i++) {
            int id = order.get(i).intValue();
            if (id >= names.length
                    || !org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.isDrawingEntryPointKey(names[id])) {
                continue;
            }
            if (drawingNames > 0) {
                drawing.append(' ');
            }
            drawing.append(names[id]).append('=').append(counts[id]);
            drawingNames++;
        }
        if (drawingNames > 0 || "shutdown".equals(trigger)) {
            String drawingReport = "[Facet] FACET_GL_SURFACE_DRAWING trigger=" + trigger + " "
                    + (drawingNames == 0 ? "none" : drawing.toString());
            System.out.println(drawingReport);
            if ("shutdown".equals(trigger)) {
                try {
                    // Closing this wrapper would close stdout for the entire game and other shutdown hooks.
                    java.io.PrintStream out = new java.io.PrintStream(
                            new java.io.FileOutputStream(java.io.FileDescriptor.out), true);
                    out.println(drawingReport);
                } catch (Throwable ignored) {
                    // Not fatal: the log line above is the primary record.
                }
            }
        }
        // The no-op set's own line: which names the set answered, and how often. Separate from the unrouted
        // line above because the answers differ in kind - these calls were decided per name, not missed -
        // and a reader sizing what the set still costs needs the two apart.
        int[] noopCounts = org.soutalab.facet.core.FacetGllessHint.surfaceNoopCounts();
        java.util.List<Integer> noopOrder = new java.util.ArrayList<Integer>();
        int noopCalls = 0;
        for (int i = 0; i < noopCounts.length; i++) {
            if (noopCounts[i] > 0) {
                noopOrder.add(Integer.valueOf(i));
                noopCalls += noopCounts[i];
            }
        }
        noopOrder.sort((a, b) -> Integer.compare(noopCounts[b.intValue()], noopCounts[a.intValue()]));
        String[] noopNames;
        synchronized (SURFACE_NOOP_NAMES) {
            noopNames = SURFACE_NOOP_NAMES.toArray(new String[0]);
        }
        StringBuilder noopLine = new StringBuilder();
        for (int i = 0; i < noopOrder.size() && i < limit; i++) {
            int id = noopOrder.get(i).intValue();
            if (id < noopNames.length) {
                if (i > 0) {
                    noopLine.append(' ');
                }
                noopLine.append(noopNames[id]).append('=').append(noopCounts[id]);
            }
        }
        System.out.println("[Facet] FACET_GL_SURFACE_NOOP trigger=" + trigger
                + " trackedNoopNames=" + noopNames.length
                + " calledNoopNames=" + noopOrder.size()
                + " untrackedNames=" + untrackedSurfaceNoopNames
                + " noopCalls=" + noopCalls
                + " [" + noopLine + "]");
        // The instanced draws the hint would not forward, aggregated from its per-name counters.
        String instanced = org.soutalab.facet.core.FacetGllessHint.unsupportedInstancedSummary();
        if (!instanced.isEmpty() || "shutdown".equals(trigger)) {
            System.out.println("[Facet] FACET_UNSUPPORTED_INSTANCED trigger=" + trigger + " "
                    + (instanced.isEmpty() ? "none" : instanced));
        }
        // The log is the harness's file; a shutdown print can lose the race with Log4j's own hook, so the same line
        // also goes to the process stdout descriptor when this is the shutdown pass.
        if ("shutdown".equals(trigger)) {
            try {
                // Closing this wrapper would close stdout for the entire game and other shutdown hooks.
                java.io.PrintStream out = new java.io.PrintStream(
                        new java.io.FileOutputStream(java.io.FileDescriptor.out), true);
                out.println(report);
            } catch (Throwable ignored) {
                // Not fatal: the log line above is the primary record.
            }
        }
    }

    private static final java.util.regex.Pattern MOD_UNIFORM_SCALAR =
            java.util.regex.Pattern.compile("glUniform([1-4])([fi])(ARB)?");
    private static final java.util.regex.Pattern MOD_UNIFORM_VECTOR =
            java.util.regex.Pattern.compile("nglUniform([1-4])([fi])v(ARB)?");
    private static final java.util.regex.Pattern MOD_UNIFORM_MATRIX =
            java.util.regex.Pattern.compile("nglUniformMatrix([2-4])fv(ARB)?");
    private static final java.util.regex.Pattern MOD_PROGRAM_UNIFORM_SCALAR =
            java.util.regex.Pattern.compile("glProgramUniform([1-4])([fi])");
    private static final java.util.regex.Pattern MOD_PROGRAM_UNIFORM_VECTOR =
            java.util.regex.Pattern.compile("nglProgramUniform([1-4])([fi])v");
    private static final java.util.regex.Pattern MOD_PROGRAM_UNIFORM_MATRIX =
            java.util.regex.Pattern.compile("nglProgramUniformMatrix([2-4])(?:x([2-4]))?fv");

    /**
     * A mod's own program: its sources, compilation, attachment, link and uniform values reach
     * the converter's program machine (GLSMPrograms over DirectGlRuntime). Until now these were listed no-ops, so a program bound for a draw was an
     * empty id and its batch could only be refused; GTCEu's bloom programs are the measured case. The ARB spellings
     * (glShaderSourceARB, glCompileShaderARB, glAttachObjectARB, glLinkProgramARB, glUniform*ARB) take the same arguments.
     */
    private static boolean facet$routeModProgram(MethodVisitor method, String name, String descriptor) {
        String hint = "org/soutalab/facet/core/FacetGllessHint";
        // glCreateProgram is routed, not generated: a name from the generic generator below is a
        // stub-space id the converter's program store has no record for, so the attach and link
        // calls routed above land on nothing, the status query answers its unknown-id default
        // (linked), and the draw that binds the program falls at the assembler's no-program gate
        // (measured: glprobe (b), 26 drops on one program id, one per frame). The ARB spelling
        // returns a long handle, a different native shape, and stays with the generic generator,
        // as glCreateShader's does.
        if ((name.equals("nglCreateProgram") || name.equals("glCreateProgram")) && "()I".equals(descriptor)) {
            method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glCreateProgram", "()I", false);
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        // glCreateShader is routed, not generated: the hint records the stage with the name, so the registry's
        // link classifies by the caller's argument instead of guessing from the source text. The ARB spelling
        // returns a long handle, a different native shape, and stays with the generic generator.
        if ((name.equals("nglCreateShader") || name.equals("glCreateShader")) && "(I)I".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glCreateShader", "(I)I", false);
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        if ((name.equals("nglShaderSource") || name.equals("nglShaderSourceARB")) && "(IIJJ)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glShaderSource", "(IIJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ((name.equals("glCompileShader") || name.equals("glCompileShaderARB")) && "(I)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glCompileShader", "(I)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ((name.equals("glAttachShader") || name.equals("glAttachObjectARB")) && "(II)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glAttachShader", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ((name.equals("glLinkProgram") || name.equals("glLinkProgramARB")) && "(I)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glLinkProgram", "(I)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (name.equals("glDeleteProgram") && "(I)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glDeleteProgram", "(I)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // Each uniform pattern is anchored on its literal prefix, so a name
        // without that prefix cannot match; guarding on the prefix keeps the
        // six matcher allocations (and regex scans) off every non-uniform
        // native name that reaches this route during class transformation.
        java.util.regex.Matcher scalar = name.startsWith("glUniform")
                ? MOD_UNIFORM_SCALAR.matcher(name) : null;
        if (scalar != null && scalar.matches()) {
            int n = Integer.parseInt(scalar.group(1));
            boolean isFloat = "f".equals(scalar.group(2));
            String expected = "(I" + (isFloat ? "F" : "I").repeat(n) + ")V";
            if (!expected.equals(descriptor)) {
                return false;
            }
            method.visitVarInsn(Opcodes.ILOAD, 0);
            for (int i = 0; i < n; i++) {
                method.visitVarInsn(isFloat ? Opcodes.FLOAD : Opcodes.ILOAD, 1 + i);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glUniform" + n + (isFloat ? "f" : "i"), expected,
                    false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        java.util.regex.Matcher vector = name.startsWith("nglUniform")
                ? MOD_UNIFORM_VECTOR.matcher(name) : null;
        if (vector != null && vector.matches() && "(IIJ)V".equals(descriptor)) {
            int n = Integer.parseInt(vector.group(1));
            boolean isFloat = "f".equals(vector.group(2));
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitIntInsn(Opcodes.BIPUSH, n);
            if (isFloat) {
                method.visitInsn(Opcodes.ICONST_0);
                method.visitInsn(Opcodes.ICONST_0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glUniformFloatv", "(IIJIZI)V", false);
            } else {
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glUniformIntv", "(IIJI)V", false);
            }
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // DSA program-addressed uniforms (e231): the first argument names the
        // program whose block is written, bound or not; unrouted, the whole
        // family fell into the counted fallback.
        java.util.regex.Matcher programScalar = name.startsWith("glProgramUniform")
                ? MOD_PROGRAM_UNIFORM_SCALAR.matcher(name) : null;
        if (programScalar != null && programScalar.matches()) {
            int n = Integer.parseInt(programScalar.group(1));
            boolean isFloat = "f".equals(programScalar.group(2));
            String expected = "(II" + (isFloat ? "F" : "I").repeat(n) + ")V";
            if (!expected.equals(descriptor)) {
                return false;
            }
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            for (int i = 0; i < n; i++) {
                method.visitVarInsn(isFloat ? Opcodes.FLOAD : Opcodes.ILOAD, 2 + i);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, hint,
                    "glProgramUniform" + n + (isFloat ? "f" : "i"), expected, false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        java.util.regex.Matcher programVector = name.startsWith("nglProgramUniform")
                ? MOD_PROGRAM_UNIFORM_VECTOR.matcher(name) : null;
        if (programVector != null && programVector.matches() && "(IIIJ)V".equals(descriptor)) {
            int n = Integer.parseInt(programVector.group(1));
            boolean isFloat = "f".equals(programVector.group(2));
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitIntInsn(Opcodes.BIPUSH, n);
            if (isFloat) {
                method.visitInsn(Opcodes.ICONST_0);
                method.visitInsn(Opcodes.ICONST_0);
                method.visitInsn(Opcodes.ICONST_0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glProgramUniformFloatv",
                        "(IIIJIZII)V", false);
            } else {
                method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glProgramUniformIntv",
                        "(IIIJI)V", false);
            }
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        java.util.regex.Matcher programMatrix = name.startsWith("nglProgramUniformMatrix")
                ? MOD_PROGRAM_UNIFORM_MATRIX.matcher(name) : null;
        if (programMatrix != null && programMatrix.matches() && "(IIIZJ)V".equals(descriptor)) {
            int columns = Integer.parseInt(programMatrix.group(1));
            int rows = programMatrix.group(2) == null ? columns
                    : Integer.parseInt(programMatrix.group(2));
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitInsn(Opcodes.ICONST_0);
            method.visitVarInsn(Opcodes.ILOAD, 3);
            method.visitIntInsn(Opcodes.BIPUSH, columns);
            method.visitIntInsn(Opcodes.BIPUSH, rows);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glProgramUniformFloatv",
                    "(IIIJIZII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        java.util.regex.Matcher matrix = name.startsWith("nglUniformMatrix")
                ? MOD_UNIFORM_MATRIX.matcher(name) : null;
        if (matrix != null && matrix.matches() && "(IIZJ)V".equals(descriptor)) {
            int side = Integer.parseInt(matrix.group(1));
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitIntInsn(Opcodes.BIPUSH, side * side);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitIntInsn(Opcodes.BIPUSH, side);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, hint, "glUniformFloatv", "(IIJIZI)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        return false;
    }

    // Table-driven routes for emitDefaultReturn (#449): pure forwards whose argument loads are fully
    // determined by the descriptor. Each row is {route name, descriptor, FacetGllessHint method}; the hint
    // method carries the same descriptor as the route. Blocks with conversions, extra logic or non-canonical
    // loads stay as explicit code in emitDefaultReturn below.
    private static final String[][] DEFAULT_RETURN_ROUTES = {
            {"nglDepthFunc", "(I)V", "glDepthFunc"},
            {"glDepthFunc", "(I)V", "glDepthFunc"},
            // Sampler/texture-unit setters whose GLSM seats and capture routes already exist; only
            // this raw route was missing, so a mod calling them straight through GL33/GL45 fell
            // into the counted fallback and the seat kept the last mirrored value (e94 census).
            {"glBindSampler", "(II)V", "glBindSampler"},
            {"glSamplerParameteri", "(III)V", "glSamplerParameteri"},
            {"glSamplerParameterf", "(IIF)V", "glSamplerParameterf"},
            // Vector pointer forms of the same seats (e163): capture routes existed since e97,
            // only this raw route was missing.
            {"glSamplerParameteriv", "(IIJ)V", "glSamplerParameterivPtr"},
            {"nglSamplerParameteriv", "(IIJ)V", "glSamplerParameterivPtr"},
            {"glSamplerParameterIiv", "(IIJ)V", "glSamplerParameterivPtr"},
            {"nglSamplerParameterIiv", "(IIJ)V", "glSamplerParameterivPtr"},
            {"glSamplerParameterIuiv", "(IIJ)V", "glSamplerParameterivPtr"},
            {"nglSamplerParameterIuiv", "(IIJ)V", "glSamplerParameterivPtr"},
            {"glSamplerParameterfv", "(IIJ)V", "glSamplerParameterfvPtr"},
            {"nglSamplerParameterfv", "(IIJ)V", "glSamplerParameterfvPtr"},
            {"glGenerateMipmap", "(I)V", "glGenerateMipmap"},
            // ARB/EXT spellings of the same call (e168 census): capture seats already accept
            // these names, but the raw route only knew the core spelling, so a mod calling
            // through ARBFramebufferObject/EXTFramebufferObject fell into the counted fallback.
            {"glGenerateMipmapARB", "(I)V", "glGenerateMipmap"},
            {"glGenerateMipmapEXT", "(I)V", "glGenerateMipmap"},
            {"glBindTextureUnit", "(II)V", "glBindTextureUnit"},
            {"glUniformBlockBinding", "(III)V", "glUniformBlockBinding"},
            // Raw 3D texture remainder (e187 census): seats existed and the 2D spellings
            // are routed, but these 3D natives had no raw route, so a compressed volume
            // upload, a named-volume patch, or a copy into a volume slice was counted
            // away and never arrived.
            {"glCompressedTexImage3D", "(IIIIIIIIJ)V", "glCompressedTexImage3DPtr"},
            {"nglCompressedTexImage3D", "(IIIIIIIIJ)V", "glCompressedTexImage3DPtr"},
            {"glCompressedTexSubImage3D", "(IIIIIIIIIIJ)V", "glCompressedTexSubImage3DPtr"},
            {"nglCompressedTexSubImage3D", "(IIIIIIIIIIJ)V", "glCompressedTexSubImage3DPtr"},
            {"glCompressedTextureSubImage3D", "(IIIIIIIIIIJ)V", "glCompressedTextureSubImage3DPtr"},
            {"nglCompressedTextureSubImage3D", "(IIIIIIIIIIJ)V", "glCompressedTextureSubImage3DPtr"},
            {"glTextureSubImage3D", "(IIIIIIIIIIJ)V", "glTextureSubImage3DPtr"},
            {"nglTextureSubImage3D", "(IIIIIIIIIIJ)V", "glTextureSubImage3DPtr"},
            {"glCopyTexSubImage3D", "(IIIIIIIII)V", "glCopyTexSubImage3D"},
            {"nglCopyTexSubImage3D", "(IIIIIIIII)V", "glCopyTexSubImage3D"},
            // Raw GL43 vertex-binding family and GL42 image-unit binding: seats in
            // GLSMVertexInput/GLSMTextures, raw route absent (e166 census).
            {"glBindVertexBuffer", "(IIJI)V", "glBindVertexBuffer"},
            {"glVertexAttribBinding", "(II)V", "glVertexAttribBinding"},
            {"glVertexAttribFormat", "(IIIZI)V", "glVertexAttribFormat"},
            {"glVertexAttribIFormat", "(IIII)V", "glVertexAttribIFormat"},
            {"glBindImageTexture", "(IIIZIII)V", "glBindImageTexture"},
            // ARB_imaging family (e229 census): no seat and no route existed, so raw
            // color-table/convolution/histogram/minmax calls fell into the counted fallback.
            // Guard seats in GLSMDraws (parameter queries answer 0); buffer and ngl pointer
            // spellings both routed, matching the LWJGL surface.
            {"glColorTable", "(IIIIILjava/nio/ByteBuffer;)V", "glColorTable"},
            {"nColorTable", "(IIIIIJ)V", "glColorTablePtr"},
            {"glColorSubTable", "(IIIIILjava/nio/ByteBuffer;)V", "glColorSubTable"},
            {"nColorSubTable", "(IIIIIJ)V", "glColorSubTablePtr"},
            {"glCopyColorTable", "(IIIII)V", "glCopyColorTable"},
            {"glCopyColorSubTable", "(IIIII)V", "glCopyColorSubTable"},
            {"glGetColorTable", "(IIILjava/nio/ByteBuffer;)V", "glGetColorTable"},
            {"nGetColorTable", "(IIIJ)V", "glGetColorTablePtr"},
            {"glGetColorTableParameteriv", "(IILjava/nio/IntBuffer;)V", "glGetColorTableParameteriv"},
            {"nGetColorTableParameteriv", "(IIJ)V", "glGetColorTableParameterivPtr"},
            {"glGetColorTableParameterfv", "(IILjava/nio/FloatBuffer;)V", "glGetColorTableParameterfv"},
            {"nGetColorTableParameterfv", "(IIJ)V", "glGetColorTableParameterfvPtr"},
            {"glConvolutionFilter1D", "(IIIIILjava/nio/ByteBuffer;)V", "glConvolutionFilter1D"},
            {"nConvolutionFilter1D", "(IIIIIJ)V", "glConvolutionFilter1DPtr"},
            {"glConvolutionFilter2D", "(IIIIIILjava/nio/ByteBuffer;)V", "glConvolutionFilter2D"},
            {"nConvolutionFilter2D", "(IIIIIIJ)V", "glConvolutionFilter2DPtr"},
            {"glConvolutionParameterf", "(IIF)V", "glConvolutionParameterf"},
            {"glConvolutionParameteri", "(III)V", "glConvolutionParameteri"},
            {"glConvolutionParameterfv", "(IILjava/nio/FloatBuffer;)V", "glConvolutionParameterfv"},
            {"nConvolutionParameterfv", "(IIJ)V", "glConvolutionParameterfvPtr"},
            {"glConvolutionParameteriv", "(IILjava/nio/IntBuffer;)V", "glConvolutionParameteriv"},
            {"nConvolutionParameteriv", "(IIJ)V", "glConvolutionParameterivPtr"},
            {"glCopyConvolutionFilter1D", "(IIIII)V", "glCopyConvolutionFilter1D"},
            {"glCopyConvolutionFilter2D", "(IIIIII)V", "glCopyConvolutionFilter2D"},
            {"glGetConvolutionFilter", "(IIILjava/nio/ByteBuffer;)V", "glGetConvolutionFilter"},
            {"nGetConvolutionFilter", "(IIIJ)V", "glGetConvolutionFilterPtr"},
            {"glGetConvolutionParameterfv", "(IILjava/nio/FloatBuffer;)V", "glGetConvolutionParameterfv"},
            {"nGetConvolutionParameterfv", "(IIJ)V", "glGetConvolutionParameterfvPtr"},
            {"glGetConvolutionParameteriv", "(IILjava/nio/IntBuffer;)V", "glGetConvolutionParameteriv"},
            {"nGetConvolutionParameteriv", "(IIJ)V", "glGetConvolutionParameterivPtr"},
            {"glSeparableFilter2D", "(IIIIIILjava/nio/ByteBuffer;Ljava/nio/ByteBuffer;)V", "glSeparableFilter2D"},
            {"nSeparableFilter2D", "(IIIIIIJJ)V", "glSeparableFilter2DPtr"},
            {"glGetSeparableFilter", "(IIILjava/nio/ByteBuffer;Ljava/nio/ByteBuffer;Ljava/nio/ByteBuffer;)V", "glGetSeparableFilter"},
            {"nGetSeparableFilter", "(IIIJJJ)V", "glGetSeparableFilterPtr"},
            {"glHistogram", "(IIIZ)V", "glHistogram"},
            {"glResetHistogram", "(I)V", "glResetHistogram"},
            {"glGetHistogram", "(IZIILjava/nio/ByteBuffer;)V", "glGetHistogram"},
            {"nGetHistogram", "(IZIIJ)V", "glGetHistogramPtr"},
            {"glGetHistogramParameterfv", "(IILjava/nio/FloatBuffer;)V", "glGetHistogramParameterfv"},
            {"nGetHistogramParameterfv", "(IIJ)V", "glGetHistogramParameterfvPtr"},
            {"glGetHistogramParameteriv", "(IILjava/nio/IntBuffer;)V", "glGetHistogramParameteriv"},
            {"nGetHistogramParameteriv", "(IIJ)V", "glGetHistogramParameterivPtr"},
            {"glMinmax", "(IIZ)V", "glMinmax"},
            {"glResetMinmax", "(I)V", "glResetMinmax"},
            {"glGetMinmax", "(IZIILjava/nio/ByteBuffer;)V", "glGetMinmax"},
            {"nGetMinmax", "(IZIIJ)V", "glGetMinmaxPtr"},
            {"glGetMinmaxParameterfv", "(IILjava/nio/FloatBuffer;)V", "glGetMinmaxParameterfv"},
            {"nGetMinmaxParameterfv", "(IIJ)V", "glGetMinmaxParameterfvPtr"},
            {"glGetMinmaxParameteriv", "(IILjava/nio/IntBuffer;)V", "glGetMinmaxParameteriv"},
            {"nGetMinmaxParameteriv", "(IIJ)V", "glGetMinmaxParameterivPtr"},
            // Evaluator + texture-residency family (e194 census): no seat and no route
            // existed, so raw GL11 calls fell into the counted fallback. Evaluators get
            // guard seats (geometry would otherwise vanish silently); prioritisation
            // is advisory and residency is always true, so those seats are exact.
            {"glMap1d", "(IDDIILjava/nio/DoubleBuffer;)V", "glMap1d"},
            {"nglMap1d", "(IDDIIJ)V", "glMap1dPtr"},
            {"glMap1f", "(IFFIILjava/nio/FloatBuffer;)V", "glMap1f"},
            {"nglMap1f", "(IFFIIJ)V", "glMap1fPtr"},
            {"glMap2d", "(IDDIIDDIILjava/nio/DoubleBuffer;)V", "glMap2d"},
            {"nglMap2d", "(IDDIIDDIIJ)V", "glMap2dPtr"},
            {"glMap2f", "(IFFIIFFIILjava/nio/FloatBuffer;)V", "glMap2f"},
            {"nglMap2f", "(IFFIIFFIIJ)V", "glMap2fPtr"},
            {"glMapGrid1d", "(IDD)V", "glMapGrid1d"},
            {"glMapGrid1f", "(IFF)V", "glMapGrid1f"},
            {"glMapGrid2d", "(IDDIDD)V", "glMapGrid2d"},
            {"glMapGrid2f", "(IFFIFF)V", "glMapGrid2f"},
            {"glEvalCoord1d", "(D)V", "glEvalCoord1d"},
            {"glEvalCoord1f", "(F)V", "glEvalCoord1f"},
            {"glEvalCoord1dv", "(Ljava/nio/DoubleBuffer;)V", "glEvalCoord1dv"},
            {"nglEvalCoord1dv", "(J)V", "glEvalCoord1dvPtr"},
            {"glEvalCoord1fv", "(Ljava/nio/FloatBuffer;)V", "glEvalCoord1fv"},
            {"nglEvalCoord1fv", "(J)V", "glEvalCoord1fvPtr"},
            {"glEvalCoord2d", "(DD)V", "glEvalCoord2d"},
            {"glEvalCoord2f", "(FF)V", "glEvalCoord2f"},
            {"glEvalCoord2dv", "(Ljava/nio/DoubleBuffer;)V", "glEvalCoord2dv"},
            {"nglEvalCoord2dv", "(J)V", "glEvalCoord2dvPtr"},
            {"glEvalCoord2fv", "(Ljava/nio/FloatBuffer;)V", "glEvalCoord2fv"},
            {"nglEvalCoord2fv", "(J)V", "glEvalCoord2fvPtr"},
            {"glEvalMesh1", "(III)V", "glEvalMesh1"},
            {"glEvalMesh2", "(IIIII)V", "glEvalMesh2"},
            {"glEvalPoint1", "(I)V", "glEvalPoint1"},
            {"glEvalPoint2", "(II)V", "glEvalPoint2"},
            {"glPrioritizeTextures", "(Ljava/nio/IntBuffer;Ljava/nio/FloatBuffer;)V", "glPrioritizeTextures"},
            {"nglPrioritizeTextures", "(IJJ)V", "glPrioritizeTexturesPtr"},
            {"glAreTexturesResident", "(Ljava/nio/IntBuffer;Ljava/nio/ByteBuffer;)Z", "glAreTexturesResident"},
            {"nglAreTexturesResident", "(IJJ)Z", "glAreTexturesResidentPtr"},
            // Raw KHR_debug / GL43 debug family (e185 census): GLSMDraws seats existed
            // (explicit executor no-ops) but no raw route, so labelling / debug-group /
            // message calls through GL43/KHRDebug/ARBDebugOutput were counted as unmapped.
            {"glObjectLabel", "(IILjava/lang/CharSequence;)V", "glObjectLabel"},
            {"glObjectLabel", "(IILjava/nio/ByteBuffer;)V", "glObjectLabel"},
            {"nglObjectLabel", "(IIIJ)V", "glObjectLabelPtr"},
            {"glPushDebugGroup", "(IILjava/lang/CharSequence;)V", "glPushDebugGroup"},
            {"glPushDebugGroup", "(IILjava/nio/ByteBuffer;)V", "glPushDebugGroup"},
            {"nglPushDebugGroup", "(IIIJ)V", "glPushDebugGroupPtr"},
            {"glPopDebugGroup", "()V", "glPopDebugGroup"},
            {"glDebugMessageInsert", "(IIIILjava/lang/CharSequence;)V", "glDebugMessageInsert"},
            {"glDebugMessageInsert", "(IIIILjava/nio/ByteBuffer;)V", "glDebugMessageInsert"},
            {"nglDebugMessageInsert", "(IIIIIJ)V", "glDebugMessageInsertPtr"},
            {"glDebugMessageInsertARB", "(IIIILjava/lang/CharSequence;)V", "glDebugMessageInsert"},
            {"glDebugMessageInsertARB", "(IIIILjava/nio/ByteBuffer;)V", "glDebugMessageInsert"},
            {"nglDebugMessageInsertARB", "(IIIIIJ)V", "glDebugMessageInsertPtr"},
            {"glDebugMessageControl", "(IIILjava/nio/IntBuffer;Z)V", "glDebugMessageControl"},
            {"glDebugMessageControl", "(IIIIZ)V", "glDebugMessageControl"},
            {"glDebugMessageControl", "(III[IZ)V", "glDebugMessageControl"},
            {"nglDebugMessageControl", "(IIIIJZ)V", "glDebugMessageControlPtr"},
            {"glDebugMessageControlARB", "(IIILjava/nio/IntBuffer;Z)V", "glDebugMessageControl"},
            {"glDebugMessageControlARB", "(IIIIZ)V", "glDebugMessageControl"},
            {"glDebugMessageControlARB", "(III[IZ)V", "glDebugMessageControl"},
            {"nglDebugMessageControlARB", "(IIIIJZ)V", "glDebugMessageControlPtr"},
            // Raw MRT draw-buffer selection and secondary colour: both GLSM seats and capture
            // routes already existed, but these names sat in VOID_NOOPS, so a mod setting them
            // straight through GL20/GL14 silently kept the last mirrored value (e92 census).
            {"nglDrawBuffers", "(IJ)V", "glDrawBuffersPtr"},
            {"glDrawBuffers", "(IJ)V", "glDrawBuffersPtr"},
            {"glSecondaryColor3f", "(FFF)V", "glSecondaryColor3f"},
            {"glSecondaryColor3d", "(DDD)V", "glSecondaryColor3d"},
            {"glSecondaryColor3b", "(BBB)V", "glSecondaryColor3b"},
            {"glSecondaryColor3ub", "(BBB)V", "glSecondaryColor3ub"},
            // The remaining secondary-colour widths and every buffer spelling (e139, q-1215
            // remainder after #996 landed the f/d/b/ub scalar forms): these fell into the counted
            // fallback, so a mod setting the colour-sum input through them kept the last mirrored
            // value. The buffer forms are what LWJGL's Buffer overloads call (ngl*), with the
            // plain gl* pointer spelling routed to the same reader.
            {"glSecondaryColor3s", "(SSS)V", "glSecondaryColor3s"},
            {"glSecondaryColor3us", "(SSS)V", "glSecondaryColor3us"},
            {"glSecondaryColor3i", "(III)V", "glSecondaryColor3i"},
            {"glSecondaryColor3ui", "(III)V", "glSecondaryColor3ui"},
            {"nglSecondaryColor3bv", "(J)V", "glSecondaryColor3bv"},
            {"glSecondaryColor3bv", "(J)V", "glSecondaryColor3bv"},
            {"nglSecondaryColor3sv", "(J)V", "glSecondaryColor3sv"},
            {"glSecondaryColor3sv", "(J)V", "glSecondaryColor3sv"},
            {"nglSecondaryColor3iv", "(J)V", "glSecondaryColor3iv"},
            {"glSecondaryColor3iv", "(J)V", "glSecondaryColor3iv"},
            {"nglSecondaryColor3fv", "(J)V", "glSecondaryColor3fv"},
            {"glSecondaryColor3fv", "(J)V", "glSecondaryColor3fv"},
            {"nglSecondaryColor3dv", "(J)V", "glSecondaryColor3dv"},
            {"glSecondaryColor3dv", "(J)V", "glSecondaryColor3dv"},
            {"nglSecondaryColor3ubv", "(J)V", "glSecondaryColor3ubv"},
            {"glSecondaryColor3ubv", "(J)V", "glSecondaryColor3ubv"},
            {"nglSecondaryColor3usv", "(J)V", "glSecondaryColor3usv"},
            {"glSecondaryColor3usv", "(J)V", "glSecondaryColor3usv"},
            {"nglSecondaryColor3uiv", "(J)V", "glSecondaryColor3uiv"},
            {"glSecondaryColor3uiv", "(J)V", "glSecondaryColor3uiv"},
            // Raw generic vertex attributes (e155 census): seat in GLSMCurrentAttribs, raw route absent.
            {"glVertexAttrib1s", "(IS)V", "glVertexAttrib1s"},
            {"glVertexAttrib1f", "(IF)V", "glVertexAttrib1f"},
            {"glVertexAttrib1d", "(ID)V", "glVertexAttrib1d"},
            {"glVertexAttrib2s", "(ISS)V", "glVertexAttrib2s"},
            {"glVertexAttrib2f", "(IFF)V", "glVertexAttrib2f"},
            {"glVertexAttrib2d", "(IDD)V", "glVertexAttrib2d"},
            {"glVertexAttrib3s", "(ISSS)V", "glVertexAttrib3s"},
            {"glVertexAttrib3f", "(IFFF)V", "glVertexAttrib3f"},
            {"glVertexAttrib3d", "(IDDD)V", "glVertexAttrib3d"},
            {"glVertexAttrib4s", "(ISSSS)V", "glVertexAttrib4s"},
            {"glVertexAttrib4f", "(IFFFF)V", "glVertexAttrib4f"},
            {"glVertexAttrib4d", "(IDDDD)V", "glVertexAttrib4d"},
            {"glVertexAttrib4Nub", "(IBBBB)V", "glVertexAttrib4Nub"},
            // Raw state setters whose GLSM seats and capture routes already exist; only this raw
            // route was missing, so a mod setting them straight through GL11/GL31 kept whichever
            // value the last mirrored call left (q-1187 census).
            {"glDrawBuffer", "(I)V", "glDrawBuffer"},
            {"glNamedFramebufferDrawBuffer", "(II)V", "glNamedFramebufferDrawBuffer"},
            {"nglNamedFramebufferDrawBuffer", "(II)V", "glNamedFramebufferDrawBuffer"},
            {"glReadBuffer", "(I)V", "glReadBuffer"},
            {"glLogicOp", "(I)V", "glLogicOp"},
            {"glHint", "(II)V", "glHint"},
            {"glPrimitiveRestartIndex", "(I)V", "glPrimitiveRestartIndex"},
            // Raw lighting scalar setters + shade model (e99): GLSM seats and capture routes
            // exist; only this raw route was missing, so a mod setting them straight through
            // GL11 kept whichever value the last mirrored call left.
            {"glLightf", "(IIF)V", "glLightf"},
            {"glLighti", "(III)V", "glLighti"},
            {"glLightModelf", "(IF)V", "glLightModelf"},
            {"glLightModeli", "(II)V", "glLightModeli"},
            {"glColorMaterial", "(II)V", "glColorMaterial"},
            {"glMaterialf", "(IIF)V", "glMaterialf"},
            {"glMateriali", "(III)V", "glMateriali"},
            {"glShadeModel", "(I)V", "glShadeModel"},
            {"glLineStipple", "(IS)V", "glLineStipple"},
            // Framebuffer default parameters: the GLSM ledger seat exists (e104), but the
            // raw names had no route, so a mod setting a no-attachments FBO's default shape
            // straight through GL43/GL45 silently kept zeros and an incomplete status.
            {"nglFramebufferParameteri", "(III)V", "glFramebufferParameteri"},
            {"glFramebufferParameteri", "(III)V", "glFramebufferParameteri"},
            {"nglNamedFramebufferParameteri", "(III)V", "glNamedFramebufferParameteri"},
            {"glNamedFramebufferParameteri", "(III)V", "glNamedFramebufferParameteri"},
            // Raw generic vertex attributes, vector and integer spellings (e222, q-1226;
            // scalar float spellings are #1019): seat in GLSMCurrentAttribs, raw route absent.
            {"nglVertexAttrib1sv", "(IJ)V", "glVertexAttrib1sv"},
            {"glVertexAttrib1sv", "(IJ)V", "glVertexAttrib1sv"},
            {"nglVertexAttrib1fv", "(IJ)V", "glVertexAttrib1fv"},
            {"glVertexAttrib1fv", "(IJ)V", "glVertexAttrib1fv"},
            {"nglVertexAttrib1dv", "(IJ)V", "glVertexAttrib1dv"},
            {"glVertexAttrib1dv", "(IJ)V", "glVertexAttrib1dv"},
            {"nglVertexAttrib2sv", "(IJ)V", "glVertexAttrib2sv"},
            {"glVertexAttrib2sv", "(IJ)V", "glVertexAttrib2sv"},
            {"nglVertexAttrib2fv", "(IJ)V", "glVertexAttrib2fv"},
            {"glVertexAttrib2fv", "(IJ)V", "glVertexAttrib2fv"},
            {"nglVertexAttrib2dv", "(IJ)V", "glVertexAttrib2dv"},
            {"glVertexAttrib2dv", "(IJ)V", "glVertexAttrib2dv"},
            {"nglVertexAttrib3sv", "(IJ)V", "glVertexAttrib3sv"},
            {"glVertexAttrib3sv", "(IJ)V", "glVertexAttrib3sv"},
            {"nglVertexAttrib3fv", "(IJ)V", "glVertexAttrib3fv"},
            {"glVertexAttrib3fv", "(IJ)V", "glVertexAttrib3fv"},
            {"nglVertexAttrib3dv", "(IJ)V", "glVertexAttrib3dv"},
            {"glVertexAttrib3dv", "(IJ)V", "glVertexAttrib3dv"},
            {"nglVertexAttrib4sv", "(IJ)V", "glVertexAttrib4sv"},
            {"glVertexAttrib4sv", "(IJ)V", "glVertexAttrib4sv"},
            {"nglVertexAttrib4fv", "(IJ)V", "glVertexAttrib4fv"},
            {"glVertexAttrib4fv", "(IJ)V", "glVertexAttrib4fv"},
            {"nglVertexAttrib4dv", "(IJ)V", "glVertexAttrib4dv"},
            {"glVertexAttrib4dv", "(IJ)V", "glVertexAttrib4dv"},
            {"nglVertexAttrib4bv", "(IJ)V", "glVertexAttrib4bv"},
            {"glVertexAttrib4bv", "(IJ)V", "glVertexAttrib4bv"},
            {"nglVertexAttrib4iv", "(IJ)V", "glVertexAttrib4iv"},
            {"glVertexAttrib4iv", "(IJ)V", "glVertexAttrib4iv"},
            {"nglVertexAttrib4ubv", "(IJ)V", "glVertexAttrib4ubv"},
            {"glVertexAttrib4ubv", "(IJ)V", "glVertexAttrib4ubv"},
            {"nglVertexAttrib4usv", "(IJ)V", "glVertexAttrib4usv"},
            {"glVertexAttrib4usv", "(IJ)V", "glVertexAttrib4usv"},
            {"nglVertexAttrib4uiv", "(IJ)V", "glVertexAttrib4uiv"},
            {"glVertexAttrib4uiv", "(IJ)V", "glVertexAttrib4uiv"},
            {"nglVertexAttrib4Nbv", "(IJ)V", "glVertexAttrib4Nbv"},
            {"glVertexAttrib4Nbv", "(IJ)V", "glVertexAttrib4Nbv"},
            {"nglVertexAttrib4Nsv", "(IJ)V", "glVertexAttrib4Nsv"},
            {"glVertexAttrib4Nsv", "(IJ)V", "glVertexAttrib4Nsv"},
            {"nglVertexAttrib4Niv", "(IJ)V", "glVertexAttrib4Niv"},
            {"glVertexAttrib4Niv", "(IJ)V", "glVertexAttrib4Niv"},
            {"nglVertexAttrib4Nubv", "(IJ)V", "glVertexAttrib4Nubv"},
            {"glVertexAttrib4Nubv", "(IJ)V", "glVertexAttrib4Nubv"},
            {"nglVertexAttrib4Nusv", "(IJ)V", "glVertexAttrib4Nusv"},
            {"glVertexAttrib4Nusv", "(IJ)V", "glVertexAttrib4Nusv"},
            {"nglVertexAttrib4Nuiv", "(IJ)V", "glVertexAttrib4Nuiv"},
            {"glVertexAttrib4Nuiv", "(IJ)V", "glVertexAttrib4Nuiv"},
            {"nglVertexAttribI1iv", "(IJ)V", "glVertexAttribI1iv"},
            {"glVertexAttribI1iv", "(IJ)V", "glVertexAttribI1iv"},
            {"nglVertexAttribI2iv", "(IJ)V", "glVertexAttribI2iv"},
            {"glVertexAttribI2iv", "(IJ)V", "glVertexAttribI2iv"},
            {"nglVertexAttribI3iv", "(IJ)V", "glVertexAttribI3iv"},
            {"glVertexAttribI3iv", "(IJ)V", "glVertexAttribI3iv"},
            {"nglVertexAttribI4iv", "(IJ)V", "glVertexAttribI4iv"},
            {"glVertexAttribI4iv", "(IJ)V", "glVertexAttribI4iv"},
            {"nglVertexAttribI1uiv", "(IJ)V", "glVertexAttribI1uiv"},
            {"glVertexAttribI1uiv", "(IJ)V", "glVertexAttribI1uiv"},
            {"nglVertexAttribI2uiv", "(IJ)V", "glVertexAttribI2uiv"},
            {"glVertexAttribI2uiv", "(IJ)V", "glVertexAttribI2uiv"},
            {"nglVertexAttribI3uiv", "(IJ)V", "glVertexAttribI3uiv"},
            {"glVertexAttribI3uiv", "(IJ)V", "glVertexAttribI3uiv"},
            {"nglVertexAttribI4uiv", "(IJ)V", "glVertexAttribI4uiv"},
            {"glVertexAttribI4uiv", "(IJ)V", "glVertexAttribI4uiv"},
            {"glVertexAttribI1i", "(II)V", "glVertexAttribI1i"},
            {"glVertexAttribI2i", "(III)V", "glVertexAttribI2i"},
            {"glVertexAttribI3i", "(IIII)V", "glVertexAttribI3i"},
            {"glVertexAttribI4i", "(IIIII)V", "glVertexAttribI4i"},
            {"glVertexAttribI1ui", "(II)V", "glVertexAttribI1ui"},
            {"glVertexAttribI2ui", "(III)V", "glVertexAttribI2ui"},
            {"glVertexAttribI3ui", "(IIII)V", "glVertexAttribI3ui"},
            {"glVertexAttribI4ui", "(IIIII)V", "glVertexAttribI4ui"},
            // The light map's coordinate pair reaches the renderer through LightmapCoordsMixin
            // (OpenGlHelper.setLightmapTextureCoords), not through this call, so the default answer is a bare return:
            // it was still crossing a native trampoline to do nothing - measured at 3.3e6 calls in one session, the
            // hottest entry point in the log.
            //
            // With the legacy capture armed this is not a no-op any more: unit 0 IS the coordinate the capture's
            // layouts carry, and a mod drawing legacy geometry with the multi-texture spelling was keeping the previous
            // UV - the same wrong-atlas-region defect glTexCoord2i had. The unit decides, inside the capture: unit 0
            // is applied, any other unit is counted, because writing a lightmap coordinate into the albedo pair is a
            // wrong picture rather than a missing one.
            {"glMultiTexCoord2f", "(IFF)V", "glLegacyMultiTexCoord2f"},
            // Legacy immediate mode. The census measured these as the largest unmapped class in a menu run (82% of the
            // zero-answered calls), and unlike the state classes each call is a draw the picture lost.
            {"glBegin", "(I)V", "glLegacyBegin"},
            {"glEnd", "()V", "glLegacyEnd"},
            {"glVertex3f", "(FFF)V", "glLegacyVertex3f"},
            // The other vertex spellings GL has, and mods use: a legacy renderer that only understood
            // glVertex3f lost the vertices of any mod that rounded its positions through glVertex3d or wrote flat
            // geometry with glVertex2f. Each one appends through the same capture; the double forms narrow to the float
            // layout and the four-component forms divide by w, which is the whole of GL's vertex semantics here.
            {"glVertex2f", "(FF)V", "glLegacyVertex2f"},
            {"glVertex2d", "(DD)V", "glLegacyVertex2d"},
            {"glVertex3d", "(DDD)V", "glLegacyVertex3d"},
            {"glVertex4f", "(FFFF)V", "glLegacyVertex4f"},
            {"glTexCoord2f", "(FF)V", "glLegacyTexCoord2f"},
            {"glTexCoord2d", "(DD)V", "glLegacyTexCoord2d"},
            // glRect* is the one legacy primitive that is not a vertex spelling: GL defines it as a whole quad, so each
            // call is a draw. It was in VOID_NOOPS, which means a mod drawing its boxes this way lost the rectangle itself.
            // The capture expands it with GL's own four (texcoord, vertex) pairs, in the layout the run is opened for.
            {"glRectf", "(FFFF)V", "glLegacyRectf"},
            // glIsEnabled is a native returning a boolean: unhandled, it answered false for every capability.
            {"glIsEnabled", "(I)Z", "glIsEnabled"},
            // These typed natives otherwise return without ever reaching the existing pending-clear producer.
            {"glClear", "(I)V", "glClear"},
            {"glClearColor", "(FFFF)V", "glClearColor"},
            {"glClearDepth", "(D)V", "glClearDepth"},
            {"glClearStencil", "(I)V", "glClearStencil"},
            {"glStencilFunc", "(III)V", "glStencilFunc"},
            {"glStencilFuncSeparate", "(IIII)V", "glStencilFuncSeparate"},
            {"glStencilOp", "(III)V", "glStencilOp"},
            {"glStencilOpSeparate", "(IIII)V", "glStencilOpSeparate"},
            {"glStencilMask", "(I)V", "glStencilMask"},
            {"glStencilMaskSeparate", "(II)V", "glStencilMaskSeparate"},
            {"glViewport", "(IIII)V", "glViewport"},
            {"glDepthRange", "(DD)V", "glDepthRange"},
            {"glDepthRangef", "(FF)V", "glDepthRangef"},
            // The texture-env family, both directions. RenderLivingBase.setBrightness writes the hurt overlay through
            // GlStateManager.glTexEnv*, lwjglx delegates those to these natives, and the generic rewrite below would drop
            // them - measured on legs plain-hurt3/plain-hurt4: a hurt zombie rendered untinted while the stub recorded
            // zero COMBINE writes. Routed to the stub's per-unit state instead.
            {"glTexEnvi", "(III)V", "glTexEnvi"},
            {"glTexEnvf", "(IIF)V", "glTexEnvf"},
            {"nglTexEnviv", "(IIJ)V", "glTexEnvPtrI"},
            {"nglTexEnvfv", "(IIJ)V", "glTexEnvPtr"},
            {"nglGetTexEnviv", "(IIJ)V", "glGetTexEnvInt"},
            {"nglGetTexEnvfv", "(IIJ)V", "glGetTexEnvFloats"},
            // Selection/feedback family: every GLSMDraws seat already existed, but these raw
            // names had no route, so a mod calling them straight through GL11 fell into the
            // counted fallback - glRenderMode in particular returns the hit/feedback count,
            // so dropping it silently breaks the caller's mode switch (e169 census).
            {"glRenderMode", "(I)I", "glRenderMode"},
            {"glPassThrough", "(F)V", "glPassThrough"},
            {"glSelectBuffer", "(IJ)V", "glSelectBuffer"},
            {"nglSelectBuffer", "(IJ)V", "glSelectBuffer"},
            {"glFeedbackBuffer", "(IIJ)V", "glFeedbackBuffer"},
            {"nglFeedbackBuffer", "(IIJ)V", "glFeedbackBuffer"},
            {"glInitNames", "()V", "glInitNames"},
            {"glPushName", "(I)V", "glPushName"},
            {"glPopName", "()V", "glPopName"},
            {"glLoadName", "(I)V", "glLoadName"},
            // Query lifecycle and the flush/finish sync points: the GLSM seats already existed
            // and glGetQueryObject* was routed, but begin/end/counter had no raw route, so a mod
            // calling them straight through GL15/GL33 fell into the counted fallback - the query
            // never started, leaving the routed result query answering for an object nothing
            // ever wrote. glDeleteQueries already rides the generic array-delete route (e167 census).
            {"glBeginQuery", "(II)V", "glBeginQuery"},
            {"glBeginQueryARB", "(II)V", "glBeginQuery"},
            {"glEndQuery", "(I)V", "glEndQuery"},
            {"glEndQueryARB", "(I)V", "glEndQuery"},
            {"glQueryCounter", "(II)V", "glQueryCounter"},
            {"glFlush", "()V", "glFlush"},
            {"glFinish", "()V", "glFinish"},
            // The tex-gen / clip-plane query remainder (e190 census): the GLSMTexEnvGen and
            // GLSMRasterizer seats existed but no raw route reached them, so a mod reading its
            // own tex-gen mode/planes or clip plane straight through GL11 fell into the counted
            // fallback and read whatever its buffer already held. Fixed-width writes (mode is one
            // value, planes are four), so the pointer forms are safe to answer from the seats.
            {"glGetTexGeniv", "(IIJ)V", "glGetTexGenInt"},
            {"nglGetTexGeniv", "(IIJ)V", "glGetTexGenInt"},
            {"glGetTexGenfv", "(IIJ)V", "glGetTexGenFloats"},
            {"nglGetTexGenfv", "(IIJ)V", "glGetTexGenFloats"},
            {"glGetTexGendv", "(IIJ)V", "glGetTexGenDoubles"},
            {"nglGetTexGendv", "(IIJ)V", "glGetTexGenDoubles"},
            {"glGetClipPlane", "(IJ)V", "glGetClipPlanePtr"},
            {"nglGetClipPlane", "(IJ)V", "glGetClipPlanePtr"},
            // Pixel/accumulation remainder and compiled-vertex-array lock: no seat and no route
            // existed, so raw GL11 calls fell into the counted fallback and vanished silently,
            // unlike glAccum/glPixelTransfer whose guard seats at least warn once (e173 census).
            {"glClearAccum", "(FFFF)V", "glClearAccum"},
            {"glPixelZoom", "(FF)V", "glPixelZoom"},
            {"glPixelMapfv", "(IIJ)V", "glPixelMapfv"},
            {"nglPixelMapfv", "(IIJ)V", "glPixelMapfv"},
            {"glPixelMapuiv", "(IIJ)V", "glPixelMapuiv"},
            {"nglPixelMapuiv", "(IIJ)V", "glPixelMapuiv"},
            {"glPixelMapusv", "(IIJ)V", "glPixelMapusv"},
            {"nglPixelMapusv", "(IIJ)V", "glPixelMapusv"},
            {"glCopyPixels", "(IIIII)V", "glCopyPixels"},
            {"glDrawPixels", "(IIIIJ)V", "glDrawPixels"},
            {"nglDrawPixels", "(IIIIJ)V", "glDrawPixels"},
            {"glBitmap", "(IIFFFFJ)V", "glBitmap"},
            {"nglBitmap", "(IIFFFFJ)V", "glBitmap"},
            {"glLockArraysEXT", "(II)V", "glLockArraysEXT"},
            {"glUnlockArraysEXT", "()V", "glUnlockArraysEXT"},
            // Indexed array/vector spellings (q-1209): scalar indexed seats landed with
            // q-1182, but the v/Arrayv forms had no route and vanished into the fallback.
            {"glViewportIndexedv", "(ILjava/nio/FloatBuffer;)V", "glViewportIndexedv"},
            {"nglViewportIndexedv", "(IJ)V", "glViewportIndexedvPtr"},
            {"glViewportArrayv", "(ILjava/nio/FloatBuffer;)V", "glViewportArrayv"},
            {"nglViewportArrayv", "(IIJ)V", "glViewportArrayvPtr"},
            {"glScissorIndexedv", "(ILjava/nio/IntBuffer;)V", "glScissorIndexedv"},
            {"nglScissorIndexedv", "(IJ)V", "glScissorIndexedvPtr"},
            {"glScissorArrayv", "(ILjava/nio/IntBuffer;)V", "glScissorArrayv"},
            {"nglScissorArrayv", "(IIJ)V", "glScissorArrayvPtr"},
            {"glDepthRangeArrayv", "(ILjava/nio/DoubleBuffer;)V", "glDepthRangeArrayv"},
            {"nglDepthRangeArrayv", "(IIJ)V", "glDepthRangeArrayvPtr"},
            {"glIsList", "(I)Z", "glIsList"},
            {"nglIsList", "(I)Z", "glIsList"},
            // Current-attribute setters with no vertex-format consumer: routed to their GLSM seats so
            // GL_CURRENT_INDEX / GL_CURRENT_FOG_COORDINATE answer what the mod set (e106). glRasterPos*
            // goes to the same guard refusal the mirrored path gives instead of vanishing.
            {"glIndexd", "(D)V", "glIndexd"},
            {"glIndexf", "(F)V", "glIndexf"},
            {"glIndexi", "(I)V", "glIndexi"},
            {"glIndexs", "(S)V", "glIndexs"},
            {"glIndexub", "(B)V", "glIndexub"},
            {"glFogCoordf", "(F)V", "glFogCoordf"},
            {"glFogCoordd", "(D)V", "glFogCoordd"},
            {"nglFogCoordfv", "(J)V", "glFogCoordfv"},
            {"nglFogCoorddv", "(J)V", "glFogCoorddv"},
            {"nglIndexfv", "(J)V", "glIndexfv"},
            {"nglIndexdv", "(J)V", "glIndexdv"},
            {"nglIndexiv", "(J)V", "glIndexiv"},
            {"nglIndexsv", "(J)V", "glIndexsv"},
            {"nglIndexubv", "(J)V", "glIndexubv"},
            {"glRasterPos2f", "(FF)V", "glRasterPos2f"},
            {"glRasterPos2d", "(DD)V", "glRasterPos2d"},
            {"glRasterPos2i", "(II)V", "glRasterPos2i"},
            {"glRasterPos3f", "(FFF)V", "glRasterPos3f"},
            {"glRasterPos3d", "(DDD)V", "glRasterPos3d"},
            {"glRasterPos3i", "(III)V", "glRasterPos3i"},
            {"glRasterPos4f", "(FFFF)V", "glRasterPos4f"},
            {"glRasterPos4d", "(DDDD)V", "glRasterPos4d"},
            {"glRasterPos4i", "(IIII)V", "glRasterPos4i"},
            // glWindowPos* scalar+buffer forms, conditional rendering and the shader-compiler
            // release hint (e228 census): no seat and no route, so raw calls vanished into the
            // counted fallback. Routed to the GLSMDraws guard/no-op seats.
            {"glWindowPos2d", "(DD)V", "glWindowPos2d"},
            {"glWindowPos2f", "(FF)V", "glWindowPos2f"},
            {"glWindowPos2i", "(II)V", "glWindowPos2i"},
            {"glWindowPos2s", "(SS)V", "glWindowPos2s"},
            {"glWindowPos3d", "(DDD)V", "glWindowPos3d"},
            {"glWindowPos3f", "(FFF)V", "glWindowPos3f"},
            {"glWindowPos3i", "(III)V", "glWindowPos3i"},
            {"glWindowPos3s", "(SSS)V", "glWindowPos3s"},
            {"nglWindowPos2dv", "(J)V", "glWindowPos2dv"},
            {"nglWindowPos2fv", "(J)V", "glWindowPos2fv"},
            {"nglWindowPos2iv", "(J)V", "glWindowPos2iv"},
            {"nglWindowPos2sv", "(J)V", "glWindowPos2sv"},
            {"nglWindowPos3dv", "(J)V", "glWindowPos3dv"},
            {"nglWindowPos3fv", "(J)V", "glWindowPos3fv"},
            {"nglWindowPos3iv", "(J)V", "glWindowPos3iv"},
            {"nglWindowPos3sv", "(J)V", "glWindowPos3sv"},
            {"glBeginConditionalRender", "(II)V", "glBeginConditionalRender"},
            {"glEndConditionalRender", "()V", "glEndConditionalRender"},
            {"glReleaseShaderCompiler", "()V", "glReleaseShaderCompiler"},
            // Texture-view/multisample/APPLE-range/LPointer remainder (e232 census): no seat
            // and no route, so raw calls vanished into the counted fallback. Routed to the
            // GLSMDraws guard seats and the written-answer getter seats in the hint.
            {"glTextureView", "(IIIIIIII)V", "glTextureView"},
            {"glTexImage2DMultisample", "(IIIIIZ)V", "glTexImage2DMultisample"},
            {"nglGetTexLevelParameterfv", "(IIIJ)V", "glGetTexLevelParameterfv"},
            {"nglGetTextureLevelParameterfv", "(IIIJ)V", "glGetTextureLevelParameterfv"},
            {"nglVertexArrayRangeAPPLE", "(IJ)V", "glVertexArrayRangeAPPLE"},
            {"nglVertexArrayRangeEXT", "(IJ)V", "glVertexArrayRangeEXT"},
            {"nglFlushVertexArrayRangeAPPLE", "(IJ)V", "glFlushVertexArrayRangeAPPLE"},
            {"nglFlushVertexArrayRangeEXT", "(IJ)V", "glFlushVertexArrayRangeEXT"},
            {"glClientStorageAPPLE", "(I)V", "glClientStorageAPPLE"},
            {"glDrawElementArrayAPPLE", "(III)V", "glDrawElementArrayAPPLE"},
            {"glDrawRangeElementArrayAPPLE", "(IIIII)V", "glDrawRangeElementArrayAPPLE"},
            {"nglMultiDrawElementArrayAPPLE", "(IJJI)V", "glMultiDrawElementArrayAPPLE"},
            {"nglMultiDrawRangeElementArrayAPPLE", "(IIJJJI)V", "glMultiDrawRangeElementArrayAPPLE"},
            {"nglVertexAttribLPointer", "(IIIZIJ)V", "glVertexAttribLPointer"},
            {"nglGetVertexAttribLdv", "(IIJ)V", "glGetVertexAttribLdv"},
            // Transform-feedback / program-pipeline verbs (e205 census): gen/create/delete/is
            // had generic routes, but the verbs themselves had no seat and no route, so a raw
            // call vanished into the counted fallback. Routed to the GLSMDraws guard seats
            // (bind calls record the bound name); capture/pipeline execution is refused by name.
            {"glBindTransformFeedback", "(II)V", "glBindTransformFeedback"},
            {"glBeginTransformFeedback", "(I)V", "glBeginTransformFeedback"},
            {"glEndTransformFeedback", "()V", "glEndTransformFeedback"},
            {"glPauseTransformFeedback", "()V", "glPauseTransformFeedback"},
            {"glResumeTransformFeedback", "()V", "glResumeTransformFeedback"},
            {"glDrawTransformFeedback", "(II)V", "glDrawTransformFeedback"},
            {"glDrawTransformFeedbackStream", "(III)V", "glDrawTransformFeedbackStream"},
            {"glDrawTransformFeedbackInstanced", "(III)V", "glDrawTransformFeedbackInstanced"},
            {"glDrawTransformFeedbackStreamInstanced", "(IIII)V", "glDrawTransformFeedbackStreamInstanced"},
            {"glBindProgramPipeline", "(I)V", "glBindProgramPipeline"},
            {"glUseProgramStages", "(III)V", "glUseProgramStages"},
            {"glActiveShaderProgram", "(II)V", "glActiveShaderProgram"},
            {"glValidateProgramPipeline", "(I)V", "glValidateProgramPipeline"},
            // glArrayElement emits one vertex from the enabled client arrays into the open
            // immediate block (e200); unrouted it was a counted fallback and the vertex vanished.
            {"glArrayElement", "(I)V", "glArrayElement"},
            // ARB/NV bindless-texture handles (e254 census): not advertised and no GL
            // handle is ever minted, but the raw spellings had no route, so calls vanished
            // into the counted fallback. Routed to the GLSMTextures seats, which answer
            // 0/false honestly and refuse resident/uniform writes by name.
            {"glGetTextureHandleARB", "(I)J", "glGetTextureHandleARB"},
            {"glGetTextureHandleNV", "(I)J", "glGetTextureHandleNV"},
            {"glGetTextureSamplerHandleARB", "(II)J", "glGetTextureSamplerHandleARB"},
            {"glGetTextureSamplerHandleNV", "(II)J", "glGetTextureSamplerHandleNV"},
            {"glGetImageHandleARB", "(IIZII)J", "glGetImageHandleARB"},
            {"glGetImageHandleNV", "(IIZII)J", "glGetImageHandleNV"},
            {"glMakeTextureHandleResidentARB", "(J)V", "glMakeTextureHandleResidentARB"},
            {"glMakeTextureHandleResidentNV", "(J)V", "glMakeTextureHandleResidentNV"},
            {"glMakeTextureHandleNonResidentARB", "(J)V", "glMakeTextureHandleNonResidentARB"},
            {"glMakeTextureHandleNonResidentNV", "(J)V", "glMakeTextureHandleNonResidentNV"},
            {"glMakeImageHandleResidentARB", "(JI)V", "glMakeImageHandleResidentARB"},
            {"glMakeImageHandleResidentNV", "(JI)V", "glMakeImageHandleResidentNV"},
            {"glMakeImageHandleNonResidentARB", "(J)V", "glMakeImageHandleNonResidentARB"},
            {"glMakeImageHandleNonResidentNV", "(J)V", "glMakeImageHandleNonResidentNV"},
            {"glIsTextureHandleResidentARB", "(J)Z", "glIsTextureHandleResidentARB"},
            {"glIsTextureHandleResidentNV", "(J)Z", "glIsTextureHandleResidentNV"},
            {"glIsImageHandleResidentARB", "(J)Z", "glIsImageHandleResidentARB"},
            {"glIsImageHandleResidentNV", "(J)Z", "glIsImageHandleResidentNV"},
            {"glUniformHandleui64ARB", "(IJ)V", "glUniformHandleui64ARB"},
            {"glUniformHandleui64NV", "(IJ)V", "glUniformHandleui64NV"},
            {"glProgramUniformHandleui64ARB", "(IIJ)V", "glProgramUniformHandleui64ARB"},
            {"glProgramUniformHandleui64NV", "(IIJ)V", "glProgramUniformHandleui64NV"},
            {"nglUniformHandleui64vARB", "(IIJ)V", "nglUniformHandleui64vARB"},
            {"nglUniformHandleui64vNV", "(IIJ)V", "nglUniformHandleui64vNV"},
            {"nglProgramUniformHandleui64vARB", "(IIIJ)V", "nglProgramUniformHandleui64vARB"},
            {"nglProgramUniformHandleui64vNV", "(IIIJ)V", "nglProgramUniformHandleui64vNV"},
            // Transform-feedback varying declaration (q-1267): routed to the guard seat;
            // capture is unavailable, so the declaration is refused by name.
            {"glTransformFeedbackVaryings", "(I[Ljava/lang/CharSequence;I)V", "glTransformFeedbackVaryings"},
            {"nglTransformFeedbackVaryings", "(IIJI)V", "glTransformFeedbackVaryingsNative"},
            // Program-setup remainder (e230): location binding forwards to the existing
            // GLSMPrograms seats; indexed output/SSBO/subroutine/non-square-matrix verbs
            // forward to guard seats; introspection queries write empty answers. All
            // were counted fallbacks, so the calls vanished while reading as success.
            {"glBindAttribLocation", "(IILjava/lang/CharSequence;)V", "glBindAttribLocation"},
            {"nglBindAttribLocation", "(IIJ)V", "glBindAttribLocationNative"},
            {"glBindFragDataLocation", "(IILjava/lang/CharSequence;)V", "glBindFragDataLocation"},
            {"nglBindFragDataLocation", "(IIJ)V", "glBindFragDataLocationNative"},
            {"glBindFragDataLocationIndexed", "(IIILjava/lang/CharSequence;)V", "glBindFragDataLocationIndexed"},
            {"nglBindFragDataLocationIndexed", "(IIIJ)V", "glBindFragDataLocationIndexedNative"},
            {"glShaderStorageBlockBinding", "(III)V", "glShaderStorageBlockBinding"},
            {"glUniformSubroutinesiv", "(ILjava/nio/IntBuffer;)V", "glUniformSubroutinesiv"},
            {"nglUniformSubroutinesiv", "(IIJ)V", "glUniformSubroutinesivNative"},
            {"glUniformMatrix2x3fv", "(IZLjava/nio/FloatBuffer;)V", "glUniformMatrix2x3fv"},
            {"nglUniformMatrix2x3fv", "(IIZJ)V", "glUniformMatrix2x3fvNative"},
            {"glUniformMatrix2x4fv", "(IZLjava/nio/FloatBuffer;)V", "glUniformMatrix2x4fv"},
            {"nglUniformMatrix2x4fv", "(IIZJ)V", "glUniformMatrix2x4fvNative"},
            {"glUniformMatrix3x2fv", "(IZLjava/nio/FloatBuffer;)V", "glUniformMatrix3x2fv"},
            {"nglUniformMatrix3x2fv", "(IIZJ)V", "glUniformMatrix3x2fvNative"},
            {"glUniformMatrix3x4fv", "(IZLjava/nio/FloatBuffer;)V", "glUniformMatrix3x4fv"},
            {"nglUniformMatrix3x4fv", "(IIZJ)V", "glUniformMatrix3x4fvNative"},
            {"glUniformMatrix4x2fv", "(IZLjava/nio/FloatBuffer;)V", "glUniformMatrix4x2fv"},
            {"nglUniformMatrix4x2fv", "(IIZJ)V", "glUniformMatrix4x2fvNative"},
            {"glUniformMatrix4x3fv", "(IZLjava/nio/FloatBuffer;)V", "glUniformMatrix4x3fv"},
            {"nglUniformMatrix4x3fv", "(IIZJ)V", "glUniformMatrix4x3fvNative"},
            {"glGetUniformIndices", "(I[Ljava/lang/CharSequence;Ljava/nio/IntBuffer;)V", "glGetUniformIndices"},
            {"nglGetUniformIndices", "(IIJJ)V", "glGetUniformIndicesNative"},
            {"glGetActiveAtomicCounterBufferiv", "(IIILjava/nio/IntBuffer;)V", "glGetActiveAtomicCounterBufferiv"},
            {"nglGetActiveAtomicCounterBufferiv", "(IIIJ)V", "glGetActiveAtomicCounterBufferivNative"},
            {"glGetActiveSubroutineUniformiv", "(IIIILjava/nio/IntBuffer;)V", "glGetActiveSubroutineUniformiv"},
            {"nglGetActiveSubroutineUniformiv", "(IIIIJ)V", "glGetActiveSubroutineUniformivNative"},
            {"glGetProgramStageiv", "(IIILjava/nio/IntBuffer;)V", "glGetProgramStageiv"},
            {"nglGetProgramStageiv", "(IIIJ)V", "glGetProgramStageivNative"},
            {"glGetActiveSubroutineUniformName", "(IIIILjava/nio/IntBuffer;Ljava/nio/ByteBuffer;)V", "glGetActiveSubroutineUniformName"},
            {"nglGetActiveSubroutineUniformName", "(IIIIJJ)V", "glGetActiveSubroutineUniformNameNative"},
            {"glGetActiveSubroutineName", "(IIIILjava/nio/IntBuffer;Ljava/nio/ByteBuffer;)V", "glGetActiveSubroutineName"},
            {"nglGetActiveSubroutineName", "(IIIIJJ)V", "glGetActiveSubroutineNameNative"},
            // train3 (e125/e131/e132/e162) raw routes re-integrated onto current main (train11):
            {"glPolygonMode", "(II)V", "glPolygonMode"},
            {"glPointParameterf", "(IF)V", "glPointParameterf"},
            {"glPointParameteri", "(II)V", "glPointParameteri"},
            {"glPointParameterfv", "(ILjava/nio/FloatBuffer;)V", "glPointParameterfv"},
            {"glPointParameteriv", "(ILjava/nio/IntBuffer;)V", "glPointParameteriv"},
            {"glClipPlane", "(ILjava/nio/DoubleBuffer;)V", "glClipPlane"},
            {"glTexGenf", "(IIF)V", "glTexGenf"},
            {"glTexGeni", "(III)V", "glTexGeni"},
            {"glTexGend", "(IID)V", "glTexGend"},
            {"glTexGenfv", "(IILjava/nio/FloatBuffer;)V", "glTexGenfv"},
            {"glTexGeniv", "(IILjava/nio/IntBuffer;)V", "glTexGeniv"},
            {"glTexGendv", "(IILjava/nio/DoubleBuffer;)V", "glTexGendv"},
            {"nglTexGenfv", "(IIJ)V", "glTexGenPtrF"},
            {"nglTexGeniv", "(IIJ)V", "glTexGenPtrI"},
            {"nglTexGendv", "(IIJ)V", "glTexGenPtrD"},
            {"glPolygonOffsetClamp", "(FFF)V", "glPolygonOffsetClamp"},
            {"glPolygonStipple", "(Ljava/nio/ByteBuffer;)V", "glPolygonStipple"},
            {"nglPolygonStipple", "(J)V", "glPolygonStipplePtr"},
            {"glClientActiveTexture", "(I)V", "glClientActiveTexture"},
            {"glClientActiveTextureARB", "(I)V", "glClientActiveTexture"},
            {"glInterleavedArrays", "(IIJ)V", "glInterleavedArrays"},
            {"nglInterleavedArrays", "(IIJ)V", "glInterleavedArrays"},
            {"glPixelTransferf", "(IF)V", "glPixelTransferf"},
            {"glPixelTransferi", "(II)V", "glPixelTransferi"},
            {"glAccum", "(IF)V", "glAccum"},
            {"nglTexImage1D", "(IIIIIIIJ)V", "glTexImage1DPtr"},
            {"glTexImage3D", "(IIIIIIIIIJ)V", "glTexImage3DPtr"},
            {"nglTexImage3D", "(IIIIIIIIIJ)V", "glTexImage3DPtr"},
            {"glTexSubImage1D", "(IIIIIIJ)V", "glTexSubImage1DPtr"},
            {"nglTexSubImage1D", "(IIIIIIJ)V", "glTexSubImage1DPtr"},
            {"glTexSubImage3D", "(IIIIIIIIIIJ)V", "glTexSubImage3DPtr"},
            {"nglTexSubImage3D", "(IIIIIIIIIIJ)V", "glTexSubImage3DPtr"},
            {"glBlitFramebuffer", "(IIIIIIIIII)V", "glBlitFramebuffer"},
            {"glWaitSync", "(JIJ)V", "glWaitSync"},
            {"nglWaitSync", "(JIJ)V", "glWaitSync"},
            {"glFlushMappedBufferRange", "(IJJ)V", "glFlushMappedBufferRange"},
            {"glCompressedTexSubImage2D", "(IIIIIIIIJ)V", "glCompressedTexSubImage2DPtr"},
            {"nglCompressedTexSubImage2D", "(IIIIIIIIJ)V", "glCompressedTexSubImage2DPtr"},
            {"glBindSamplers", "(IIJ)V", "glBindSamplers"},
            {"nglBindSamplers", "(IIJ)V", "glBindSamplers"},
            {"glBindTextures", "(IIJ)V", "glBindTextures"},
            {"nglBindTextures", "(IIJ)V", "glBindTextures"},
            {"glBindImageTextures", "(IIJ)V", "glBindImageTextures"},
            {"nglBindImageTextures", "(IIJ)V", "glBindImageTextures"},
            {"glCopyTexImage1D", "(IIIIIII)V", "glCopyTexImage1D"},
            {"nglCopyTexImage1D", "(IIIIIII)V", "glCopyTexImage1D"},
            {"glCopyTexSubImage1D", "(IIIIII)V", "glCopyTexSubImage1D"},
            {"nglCopyTexSubImage1D", "(IIIIII)V", "glCopyTexSubImage1D"},
            {"glDrawRangeElementsBaseVertex", "(IIIILjava/nio/ByteBuffer;I)V", "glDrawRangeElementsBaseVertex"},
            {"nglDrawRangeElementsBaseVertex", "(IIIIIJI)V", "glDrawRangeElementsBaseVertex"},
            {"glMultiDrawElementsBaseVertex", "(ILjava/nio/IntBuffer;ILorg/lwjgl/PointerBuffer;Ljava/nio/IntBuffer;)V", "glMultiDrawElementsBaseVertex"},
            {"nglMultiDrawElementsBaseVertex", "(IJIJIJ)V", "glMultiDrawElementsBaseVertex"},
            {"glDeleteShader", "(I)V", "glDeleteShader"},
            {"glDetachShader", "(II)V", "glDetachShader"},
            {"nglBindAttribLocation", "(IIJ)V", "glBindAttribLocationPtr"},
            {"glBindAttribLocationARB", "(IILjava/lang/CharSequence;)V", "glBindAttribLocation"},
            {"nglBindAttribLocationARB", "(IIJ)V", "glBindAttribLocationPtr"},
            {"nglBindFragDataLocation", "(IIJ)V", "glBindFragDataLocationPtr"},
            {"glFlushMappedNamedBufferRange", "(IJJ)V", "glFlushMappedNamedBufferRange"},
            {"nglFlushMappedNamedBufferRange", "(IJJ)V", "glFlushMappedNamedBufferRange"},
            {"glEnableVertexArrayAttrib", "(II)V", "glEnableVertexArrayAttrib"},
            {"nglEnableVertexArrayAttrib", "(II)V", "glEnableVertexArrayAttrib"},
            {"glDisableVertexArrayAttrib", "(II)V", "glDisableVertexArrayAttrib"},
            {"nglDisableVertexArrayAttrib", "(II)V", "glDisableVertexArrayAttrib"},
            {"glVertexArrayElementBuffer", "(II)V", "glVertexArrayElementBuffer"},
            {"nglVertexArrayElementBuffer", "(II)V", "glVertexArrayElementBuffer"},
            {"glVertexArrayVertexBuffer", "(IIIJI)V", "glVertexArrayVertexBuffer"},
            {"nglVertexArrayVertexBuffer", "(IIIJI)V", "glVertexArrayVertexBuffer"},
            {"nglVertexArrayVertexBuffers", "(IIIJJJ)V", "glVertexArrayVertexBuffersPtr"},
            {"nglBindVertexBuffers", "(IIJJJ)V", "glBindVertexBuffersPtr"},
            {"glVertexArrayAttribFormat", "(IIIIZI)V", "glVertexArrayAttribFormat"},
            {"nglVertexArrayAttribFormat", "(IIIIZI)V", "glVertexArrayAttribFormat"},
            {"glVertexArrayAttribIFormat", "(IIIII)V", "glVertexArrayAttribIFormat"},
            {"nglVertexArrayAttribIFormat", "(IIIII)V", "glVertexArrayAttribIFormat"},
            {"glVertexArrayAttribLFormat", "(IIIII)V", "glVertexArrayAttribLFormat"},
            {"nglVertexArrayAttribLFormat", "(IIIII)V", "glVertexArrayAttribLFormat"},
            {"glVertexArrayAttribBinding", "(III)V", "glVertexArrayAttribBinding"},
            {"nglVertexArrayAttribBinding", "(III)V", "glVertexArrayAttribBinding"},
            {"glVertexArrayBindingDivisor", "(III)V", "glVertexArrayBindingDivisor"},
            {"nglVertexArrayBindingDivisor", "(III)V", "glVertexArrayBindingDivisor"},
            {"nglGetVertexArrayiv", "(IIJ)V", "glGetVertexArrayiv"},
            {"nglGetVertexArrayIndexediv", "(IIIJ)V", "glGetVertexArrayIndexediv"},
            {"nglGetVertexArrayIndexed64iv", "(IIIJ)V", "glGetVertexArrayIndexed64iv"},
            {"glBitmap", "(IIFFFFLjava/nio/ByteBuffer;)V", "glBitmap"},
            {"nglBitmap", "(IIFFFFJ)V", "glBitmapPtr"},
            {"glDrawPixels", "(IIIILjava/nio/ByteBuffer;)V", "glDrawPixels"},
            {"glDrawPixels", "(IIIILjava/nio/IntBuffer;)V", "glDrawPixels"},
            {"glDrawPixels", "(IIIILjava/nio/FloatBuffer;)V", "glDrawPixels"},
            {"glDrawPixels", "(IIIILjava/nio/ShortBuffer;)V", "glDrawPixels"},
            {"nglDrawPixels", "(IIIIJ)V", "glDrawPixelsPtr"},
            {"glInvalidateBufferData", "(I)V", "glInvalidateBufferData"},
            {"glInvalidateBufferSubData", "(IJJ)V", "glInvalidateBufferSubData"},
            {"glInvalidateTexImage", "(II)V", "glInvalidateTexImage"},
            {"glInvalidateTexSubImage", "(IIIIIIII)V", "glInvalidateTexSubImage"},
            {"glInvalidateFramebuffer", "(IIJ)V", "glInvalidateFramebufferPtr"},
            {"nglInvalidateFramebuffer", "(IIJ)V", "glInvalidateFramebufferPtr"},
            {"glInvalidateSubFramebuffer", "(IIJIIII)V", "glInvalidateSubFramebufferPtr"},
            {"nglInvalidateSubFramebuffer", "(IIJIIII)V", "glInvalidateSubFramebufferPtr"},
            {"glPatchParameteri", "(II)V", "glPatchParameteri"},
            {"glPatchParameterfv", "(IJ)V", "glPatchParameterfvPtr"},
            {"nglPatchParameterfv", "(IJ)V", "glPatchParameterfvPtr"},
            {"glMinSampleShading", "(F)V", "glMinSampleShading"},
            {"glPrimitiveBoundingBox", "(FFFFFFFF)V", "glPrimitiveBoundingBox"},
            {"glPrimitiveBoundingBoxARB", "(FFFFFFFF)V", "glPrimitiveBoundingBox"},
            {"glPrimitiveBoundingBoxEXT", "(FFFFFFFF)V", "glPrimitiveBoundingBox"},
            {"glFrustum", "(DDDDDD)V", "glFrustum"},
            {"glTexGeniv", "(IIJ)V", "glTexGenivPtr"},
            {"nglTexGeniv", "(IIJ)V", "glTexGenivPtr"},
            {"glTexGenfv", "(IIJ)V", "glTexGenfvPtr"},
            {"nglTexGenfv", "(IIJ)V", "glTexGenfvPtr"},
            {"glTexGendv", "(IIJ)V", "glTexGendvPtr"},
            {"nglTexGendv", "(IIJ)V", "glTexGendvPtr"},
            {"glUniform1ui", "(II)V", "glUniform1ui"},
            {"glUniform2ui", "(III)V", "glUniform2ui"},
            {"glUniform3ui", "(IIII)V", "glUniform3ui"},
            {"glUniform4ui", "(IIIII)V", "glUniform4ui"},
            {"glUniform1d", "(ID)V", "glUniform1d"},
            {"glNormal3b", "(BBB)V", "glNormal3b"},
            {"glNormal3s", "(SSS)V", "glNormal3s"},
            {"glNormal3d", "(DDD)V", "glNormal3d"},
            {"glNormal3i", "(III)V", "glNormal3i"},
            {"glNormal3f", "(FFF)V", "glNormal3f"},
            {"nglNormal3fv", "(J)V", "glNormal3fv"},
            {"glEdgeFlag", "(Z)V", "glEdgeFlag"},
            {"nglEdgeFlagv", "(J)V", "glEdgeFlagv"},
            {"glNamedFramebufferTextureLayer", "(IIIII)V", "glNamedFramebufferTextureLayer"},
            {"nglNamedFramebufferTextureLayer", "(IIIII)V", "glNamedFramebufferTextureLayer"},
            {"glNamedFramebufferTextureEXT", "(IIII)V", "glNamedFramebufferTextureEXT"},
            {"nglNamedFramebufferTextureEXT", "(IIII)V", "glNamedFramebufferTextureEXT"},
            {"glNamedFramebufferTexture1DEXT", "(IIIII)V", "glNamedFramebufferTexture1DEXT"},
            {"nglNamedFramebufferTexture1DEXT", "(IIIII)V", "glNamedFramebufferTexture1DEXT"},
            {"glNamedFramebufferTexture2DEXT", "(IIIII)V", "glNamedFramebufferTexture2DEXT"},
            {"nglNamedFramebufferTexture2DEXT", "(IIIII)V", "glNamedFramebufferTexture2DEXT"},
            {"glNamedFramebufferTexture3DEXT", "(IIIIII)V", "glNamedFramebufferTexture3DEXT"},
            {"nglNamedFramebufferTexture3DEXT", "(IIIIII)V", "glNamedFramebufferTexture3DEXT"},
            {"glNamedFramebufferTextureFaceEXT", "(IIIII)V", "glNamedFramebufferTextureFaceEXT"},
            {"nglNamedFramebufferTextureFaceEXT", "(IIIII)V", "glNamedFramebufferTextureFaceEXT"},
            {"glNamedFramebufferRenderbuffer", "(IIII)V", "glNamedFramebufferRenderbuffer"},
            {"nglNamedFramebufferRenderbuffer", "(IIII)V", "glNamedFramebufferRenderbuffer"},
            {"glNamedRenderbufferStorage", "(IIII)V", "glNamedRenderbufferStorage"},
            {"nglNamedRenderbufferStorage", "(IIII)V", "glNamedRenderbufferStorage"},
            {"glGenerateTextureMipmap", "(I)V", "glGenerateTextureMipmap"},
            {"nglGenerateTextureMipmap", "(I)V", "glGenerateTextureMipmap"},
            {"glCopyTextureSubImage3D", "(IIIIIIIII)V", "glCopyTextureSubImage3D"},
            {"nglCopyTextureSubImage3D", "(IIIIIIIII)V", "glCopyTextureSubImage3D"},
            {"glBindVertexArrayAPPLE", "(I)V", "glBindVertexArrayAPPLE"},
            {"glBindMultiTextureEXT", "(III)V", "glBindMultiTextureEXT"},
            {"glValidateProgram", "(I)V", "glValidateProgram"},
            {"glValidateProgramARB", "(I)V", "glValidateProgram"},
            {"glProgramParameteri", "(III)V", "glProgramParameteri"},
            {"glProgramParameteriARB", "(III)V", "glProgramParameteri"},
    };


    /** Emits the table-driven pure forward for {@code name + descriptor}, if one is registered. */
    private static boolean emitTableRoute(MethodVisitor method, String name, String descriptor) {
        for (String[] route : DEFAULT_RETURN_ROUTES) {
            if (route[0].equals(name) && route[1].equals(descriptor)) {
                emitHintForward(method, descriptor, route[2]);
                return true;
            }
        }
        return false;
    }

    /**
     * Loads every argument of {@code descriptor} in order (slots are descriptor-determined for these static
     * natives), calls the same-descriptor FacetGllessHint method and returns its result.
     */
    private static void emitHintForward(MethodVisitor method, String descriptor, String hintName) {
        int slot = 0;
        int index = 1;
        while (descriptor.charAt(index) != ')') {
            char type = descriptor.charAt(index);
            switch (type) {
                case 'Z':
                case 'B':
                case 'C':
                case 'S':
                case 'I':
                    method.visitVarInsn(Opcodes.ILOAD, slot);
                    slot += 1;
                    index += 1;
                    break;
                case 'F':
                    method.visitVarInsn(Opcodes.FLOAD, slot);
                    slot += 1;
                    index += 1;
                    break;
                case 'J':
                    method.visitVarInsn(Opcodes.LLOAD, slot);
                    slot += 2;
                    index += 1;
                    break;
                case 'D':
                    method.visitVarInsn(Opcodes.DLOAD, slot);
                    slot += 2;
                    index += 1;
                    break;
                case 'L':
                    method.visitVarInsn(Opcodes.ALOAD, slot);
                    slot += 1;
                    index = descriptor.indexOf(';', index) + 1;
                    break;
                case '[':
                    method.visitVarInsn(Opcodes.ALOAD, slot);
                    slot += 1;
                    while (descriptor.charAt(index) == '[') {
                        index++;
                    }
                    if (descriptor.charAt(index) == 'L') {
                        index = descriptor.indexOf(';', index) + 1;
                    } else {
                        index++;
                    }
                    break;
                default:
                    throw new IllegalArgumentException("bad descriptor " + descriptor);
            }
        }
        method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                hintName, descriptor, false);
        String returnType = descriptor.substring(descriptor.indexOf(')') + 1);
        switch (returnType) {
            case "V":
                method.visitInsn(Opcodes.RETURN);
                break;
            case "Z":
            case "B":
            case "C":
            case "S":
            case "I":
                method.visitInsn(Opcodes.IRETURN);
                break;
            case "J":
                method.visitInsn(Opcodes.LRETURN);
                break;
            case "F":
                method.visitInsn(Opcodes.FRETURN);
                break;
            case "D":
                method.visitInsn(Opcodes.DRETURN);
                break;
            default:
                method.visitInsn(Opcodes.ARETURN);
                break;
        }
    }

    private static void emitDefaultReturn(MethodVisitor method, String name, String descriptor) {
        if (emitLegacyImmediateAndTableRoutes(method, name, descriptor)) {
            return;
        }
        String returnType = descriptor.substring(descriptor.indexOf(')') + 1);
        if (emitStringSyncAndQueryRoutes(method, name, descriptor, returnType)) {
            return;
        }
        if (emitGenAndBufferMappingRoutes(method, name, descriptor, returnType)) {
            return;
        }
        if ("V".equals(returnType) && emitVoidNativeRoutes(method, name, descriptor)) {
            return;
        }
        // This native fell through every route: count it by name so the surface report says which calls the renderer
        // answers with a zero instead of applying. Emitted before the switch so every return type is covered - the
        // first version sat in the int branch only and the void natives, which are the majority, were never counted.
        int unrouted = unroutedId(name + descriptor);
        if (unrouted >= 0) {
            method.visitLdcInsn(Integer.valueOf(unrouted));
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "noteUnrouted", "(I)V", false);
        }
        switch (returnType) {
            case "V":
                method.visitInsn(Opcodes.RETURN);
                break;
            case "Z":
            case "B":
            case "C":
            case "S":
            case "I":
                method.visitInsn(Opcodes.ICONST_0);
                method.visitInsn(Opcodes.IRETURN);
                break;
            case "J":
                method.visitInsn(Opcodes.LCONST_0);
                method.visitInsn(Opcodes.LRETURN);
                break;
            case "F":
                method.visitInsn(Opcodes.FCONST_0);
                method.visitInsn(Opcodes.FRETURN);
                break;
            case "D":
                method.visitInsn(Opcodes.DCONST_0);
                method.visitInsn(Opcodes.DRETURN);
                break;
            default:
                method.visitInsn(Opcodes.ACONST_NULL);
                method.visitInsn(Opcodes.ARETURN);
                break;
        }
    }

    private static boolean emitLegacyImmediateAndTableRoutes(MethodVisitor method, String name, String descriptor) {
        if (emitNativeRasterAdapter(method, name, descriptor)) return true;
        if (emitRawColourRoute(method, name, descriptor)) return true;
        if (("nglAlphaFunc".equals(name) || "glAlphaFunc".equals(name)) && "(IF)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.FLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glAlphaFunc", "(IF)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // Small but real unmapped classes the surface census named: a sync id the stub owns (its removal is the whole
        // operation) and a raw depth comparison every immediate pipeline carries.
        if (("nglDeleteSync".equals(name) || "glDeleteSync".equals(name)) && "(J)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.LLOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDeleteSync", "(J)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("nglUseProgram".equals(name) || "glUseProgram".equals(name)
                || name.endsWith("glUseProgramObjectARB")) && "(I)V".equals(descriptor)) {
            // The program a mod's shader draw is decoded under. The stub has tracked it since its table was written,
            // but this native had no route, so the bare-return fallback below answered it and the tracked program
            // stayed 0 for the whole session. That made the backend's "a custom shader program is bound" refusal
            // unreachable: GTCEu's bloom composite (a full-screen POSITION_TEX quad drawn with its own ShaderProgram)
            // was accepted by the immediate path and drawn with the world projection instead of being refused and
            // counted. Measured on the GTCEu scene: FACET_SHADER_PROGRAM_REFUSED and FACET_PROGRAM_DRAW both
            // printed zero lines while the composite demonstrably ran.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glUseProgram", "(I)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (facet$routeModProgram(method, name, descriptor)) {
            return true;
        }
        if (emitTableRoute(method, name, descriptor)) return true;
        if ("glVertex4d".equals(name) && "(DDDD)V".equals(descriptor)) {
            for (int slot = 0; slot < 8; slot += 2) method.visitVarInsn(Opcodes.DLOAD, slot);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glLegacyVertex4d", "(DDDD)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // The integer and short spellings. They were no-ops - listed in VOID_NOOPS below and counted as unmapped -
        // so a mod that drew a legacy surface with glVertex3i/glTexCoord2i lost the geometry outright, and one that
        // used glTexCoord2i kept the previous glyph's UV and sampled the wrong part of its own atlas. GL rounds these
        // components to float, which is what the capture's layout carries; the hint does the narrowing once, so the
        // bytecode here is a straight pass-through of the int locals. A {@code (SS)V} descriptor's locals are already
        // sign-extended ints, which is why one emitter serves both widths.
        if ("glVertex2i".equals(name) && "(II)V".equals(descriptor)) {
            emitLegacyIntRoute(method, "glLegacyVertex2i", "(II)V");
            return true;
        }
        if ("glVertex3i".equals(name) && "(III)V".equals(descriptor)) {
            emitLegacyIntRoute(method, "glLegacyVertex3i", "(III)V");
            return true;
        }
        if ("glVertex4i".equals(name) && "(IIII)V".equals(descriptor)) {
            emitLegacyIntRoute(method, "glLegacyVertex4i", "(IIII)V");
            return true;
        }
        if ("glVertex2s".equals(name) && "(SS)V".equals(descriptor)) {
            emitLegacyIntRoute(method, "glLegacyVertex2s", "(II)V");
            return true;
        }
        if ("glVertex3s".equals(name) && "(SSS)V".equals(descriptor)) {
            emitLegacyIntRoute(method, "glLegacyVertex3s", "(III)V");
            return true;
        }
        if ("glVertex4s".equals(name) && "(SSSS)V".equals(descriptor)) {
            emitLegacyIntRoute(method, "glLegacyVertex4s", "(IIII)V");
            return true;
        }
        // The vertex buffer forms, the counterpart of the texcoord buffer forms routed below: LWJGL's
        // FloatBuffer/DoubleBuffer overloads are Java wrappers around these natives, so a mod that
        // submits its legacy vertices from an array calls exactly these names, and an unrouted one
        // loses the vertex itself rather than only its current state.
        if (emitLegacyVertexVectorRoute(method, name, descriptor)) {
            return true;
        }
        if ("glTexCoord2i".equals(name) && "(II)V".equals(descriptor)) {
            emitLegacyIntRoute(method, "glLegacyTexCoord2i", "(II)V");
            return true;
        }
        if ("glTexCoord2s".equals(name) && "(SS)V".equals(descriptor)) {
            emitLegacyIntRoute(method, "glLegacyTexCoord2s", "(II)V");
            return true;
        }
        if ("glRectd".equals(name) && "(DDDD)V".equals(descriptor)) {
            for (int slot = 0; slot < 8; slot += 2) method.visitVarInsn(Opcodes.DLOAD, slot);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glLegacyRectd", "(DDDD)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("glRecti".equals(name) && "(IIII)V".equals(descriptor)) {
            emitLegacyIntRoute(method, "glLegacyRecti", "(IIII)V");
            return true;
        }
        if ("glRects".equals(name) && "(SSSS)V".equals(descriptor)) {
            emitLegacyIntRoute(method, "glLegacyRects", "(IIII)V");
            return true;
        }
        // The other component counts and widths of the same current texture coordinate, and their buffer forms. Their
        // default answer must stay a no-op (the coordinate is not state the native path reads until a vertex takes it),
        // so the emitter is what answers them under the legacy capture; a name that is in VOID_NOOPS below is reached
        // only when this emitter declines it, exactly as the two-component spellings already are.
        if (emitLegacyTexCoordRoute(method, name, descriptor)) {
            return true;
        }
        // The stub's table answers these state setters with SEM_NOOP ("record only - state the Vulkan side owns or
        // nobody reads"). Each of them still crossed a native trampoline to be counted and dropped; a void no-op is the
        // same answer without the crossing, and every overload of a no-op is a no-op, so the name is enough. The
        // names here are the ones the measured session called most: glLightfv 2.8e5, glShadeModel 2.0e4, the stencil
        // setters 1.6e4 each, glNormal3f 8e3, glTexCoord2f 9e3, glVertex3f 5.9e4. The fog setters are deliberately not
        // here: they have real handlers that record the fog state for the terrain path.
        if (VOID_NOOPS.contains(name) && descriptor.endsWith(")V")) {
            // Counted per name before the return: this branch used to answer with a bare RETURN and no
            // counter anywhere, so the set's whole cost - the state setters a mod issued that the renderer
            // never reads - was visible only by inferring it from a picture. The opt-in rewrite/callers
            // censuses were the only record, and both default off.
            int surfaceNoop = surfaceNoopId(name + descriptor);
            if (surfaceNoop >= 0) {
                method.visitLdcInsn(Integer.valueOf(surfaceNoop));
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "noteSurfaceNoop", "(I)V", false);
            }
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        return false;
    }

    private static boolean emitStringSyncAndQueryRoutes(MethodVisitor method, String name, String descriptor,
            String returnType) {
        // Both the public wrapper's native and the "ngl" form take the name differently ((int) versus a pointer to
        // the encoded name), and LWJGL3 generates the pointer form - so match on the name and the return type rather
        // than on one descriptor. Returning this project's identity keeps a caller like Flare's GpuInfo working
        // instead of handing it a null.
        if (returnType.equals("Ljava/lang/String;") && (name.endsWith("glGetString"))) {
            method.visitLdcInsn(IDENTITY);
            method.visitInsn(Opcodes.ARETURN);
            return true;
        }
        // LWJGL3's own form is nglGetString(int) returning a pointer to NUL-terminated bytes; glGetString then
        // decodes it. Handing back a pointer to this project's identity keeps that path working - returning 0 would
        // leave a caller decoding a null pointer.
        if (returnType.equals("J") && name.endsWith("glGetString") && descriptor.startsWith("(I)")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glStringPointer", "(I)J", false);
            method.visitInsn(Opcodes.LRETURN);
            return true;
        }
        if (returnType.equals("Ljava/lang/String;") && name.endsWith("glGetStringi")) {
            method.visitInsn(Opcodes.ACONST_NULL);
            method.visitInsn(Opcodes.ARETURN);
            return true;
        }
        if (GET_ERROR_DESC.equals(descriptor) && "glGetError".equals(name)) {
            method.visitInsn(Opcodes.ICONST_0);
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        // The fence pair: a GL fence object cannot exist without a GL context, and the generic fallback answers the
        // type's zero, which RenderAheadManager.endFrame reads as failure and throws on (measured on leg
        // gv-cohort-fix129, the first run that reached the world). See FacetGllessHint.glFenceSyncId for why the
        // bound the fence provided is still enforced, by the renderer's own frame-slot fences.
        if (returnType.equals("J") && name.endsWith("glFenceSync") && descriptor.startsWith("(II)")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glFenceSyncId", "(II)J", false);
            method.visitInsn(Opcodes.LRETURN);
            return true;
        }
        if (returnType.equals("I") && "(II)I".equals(descriptor)
                && (name.endsWith("glGetTexParameteri") || name.endsWith("glGetTextureParameteri"))) {
            boolean named = name.endsWith("glGetTextureParameteri");
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitInsn(named ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetTextureParameterInt", "(IIZ)I", false);
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        if (returnType.equals("I") && "(II)I".equals(descriptor) && name.endsWith("glCheckNamedFramebufferStatus")) {
            method.visitLdcInsn(Integer.valueOf(0x8CD5)); // GL_FRAMEBUFFER_COMPLETE
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        if (returnType.equals("I") && name.endsWith("glClientWaitSync") && descriptor.startsWith("(JIJ)")) {
            method.visitVarInsn(Opcodes.LLOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glClientWaitSyncStatus", "(JIJ)I", false);
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        // Functions whose return value a caller checks, and where the type's zero is not a usable answer.
        // Measured 2026-10-15 (legs gv-cohort-fix128s / gv-e2e-268-fix128s): returning zero for
        // glCheckFramebufferStatus made vanilla throw "glCheckFramebufferStatus returned unknown status:0" during
        // startup, in both legs - the same shape headlessmc's README warns about for Buffer-returning methods, where
        // a default value is not a valid one. These are the two families known to be checked here: the framebuffer
        // status, which has to say COMPLETE for the game to use its framebuffer, and the location lookups, where -1
        // is the documented "not found" and 0 would name a real location.
        // GL_INVALID_INDEX / -1 is the documented "not found" for these lookups; the type's zero names a real object
        // or location, which a caller would then use.
        if (returnType.equals("I")
                && (name.endsWith("glGetUniformBlockIndex") || name.endsWith("glGetProgramResourceIndex")
                        || name.endsWith("glGetProgramResourceLocation") || name.endsWith("glGetFragDataLocation")
                        || name.endsWith("glGetProgramResourceLocationIndex")
                        || name.endsWith("glGetSubroutineUniformLocation") || name.endsWith("glGetSubroutineIndex"))) {
            method.visitLdcInsn(Integer.valueOf(-1));
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        if (returnType.equals("I") && "(I)I".equals(descriptor)
                && (name.endsWith("glCheckFramebufferStatusEXT") || name.endsWith("glCheckFramebufferStatusARB"))) {
            // Same answer as the core spelling above: GL_FRAMEBUFFER_COMPLETE, the only status that lets the
            // caller use the framebuffer.
            method.visitLdcInsn(Integer.valueOf(0x8CD5));
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        if (returnType.equals("I") && name.endsWith("glCheckFramebufferStatus")) {
            method.visitLdcInsn(Integer.valueOf(0x8CD5)); // GL_FRAMEBUFFER_COMPLETE
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        // Uniform locations are the exception: vanilla's ShaderManager drops every uniform and sampler whose location
        // is -1, and the native post chain (ShaderGroupMixin) reads exactly those ShaderUniform objects, so -1 left
        // every post shader without its uniforms ("Uniform 'BlurDir' does not exist", entity_outline.json; leg
        // postshader-creeper-amd-1). The program argument is forwarded with the name: for a program the store has
        // linked, the hint answers the canonical location, so two names whose GL-less hashes collide still receive
        // distinct locations; only an unknown program or an absent name falls back to a stable non-negative value
        // derived from the name (R-169).
        if ("(IJ)I".equals(descriptor) && (name.endsWith("nglGetUniformLocation")
                || name.endsWith("nglGetUniformLocationARB"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glUniformLocation", "(IJ)I", false);
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        if (returnType.equals("I") && (name.endsWith("glGetUniformLocation") || name.endsWith("glGetAttribLocation")
                || name.endsWith("glGetSubroutineUniformLocation") || name.endsWith("glGetSubroutineIndex")
                || name.endsWith("glGetFragDataLocation") || name.endsWith("glGetFragDataIndex"))) {
            method.visitInsn(Opcodes.ICONST_M1);
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        // The integer queries write into the caller's buffer, so they cannot be answered by a return value at all:
        // the body has to forward both arguments to a helper. glGetIntegerv(int, IntBuffer) is Java in LWJGL3 and
        // reaches this native with the buffer's address, and Minecraft reads the result in eleven places.
        if (returnType.equals("V") && name.endsWith("nglGetIntegerv") && descriptor.startsWith("(IJ)")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetIntegerv", "(IJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // The info-log natives: the object is forwarded with the call, so a program whose recorded link failed
        // answers with that failure as its log; anything else answers the empty log. Left unrouted, the
        // caller's buffer was never written and LWJGL built a String out of uninitialised memory.
        if (returnType.equals("V") && "(IIJJ)V".equals(descriptor)
                && ("nglGetShaderInfoLog".equals(name) || "nglGetProgramInfoLog".equals(name))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "nglGetProgramInfoLog".equals(name) ? "glGetProgramInfoLog" : "glGetShaderInfoLog",
                    "(IIJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // The buffer-object queries: LWJGL's own natives bypassed the dispatch path, so glGetBufferParameteri answered
        // zero and anything sizing a mapped buffer from it read an empty range.
        if (returnType.equals("V") && "(IIJ)V".equals(descriptor)
                && ("nglGetBufferParameteriv".equals(name) || "nglGetBufferParameteri64v".equals(name))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "nglGetBufferParameteri64v".equals(name) ? "glGetBufferParameteri64v"
                            : "glGetBufferParameteriv", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // The tex-parameter queries: the stub records wrap/filter state and answers the dispatch path, but LWJGL3's
        // own natives bypassed it, so a mod that saved and restored a filter read zero.
        //
        // The test must include the return type: it compared the descriptor against the string "(IIJ)" until
        // 2026-11-02, and a real descriptor always carries one ("(IIJ)V"). The route was therefore dead and the call
        // fell through to the zero-writer below - one zero int in the caller's buffer. The boolean route below had the
        // same defect. The display-list leg r31a-queryroutes measured both: glGetTexParameteriv(GL_TEXTURE_2D,
        // GL_TEXTURE_MIN_FILTER) answered 0 where the scene had set GL_LINEAR, and glGetBooleanv(GL_COLOR_WRITEMASK)
        // answered 0000 while glGetFloatv answered 1111 in the same frame (#388 was fixed in the stub, but a native
        // caller never reached the stub).
        if (returnType.equals("V") && descriptor.startsWith("(IIJ)")) {
            String query = name.endsWith("nglGetTexParameteriv") ? "glGetTexParameteriv"
                    : name.endsWith("nglGetTexParameterfv") ? "glGetTexParameterfv"
                    : name.endsWith("nglGetTexParameterIiv") ? "glGetTexParameterIiv"
                    : name.endsWith("nglGetTexParameterIuiv") ? "glGetTexParameterIuiv" : null;
            if (query != null) {
                method.visitVarInsn(Opcodes.ILOAD, 0);
                method.visitVarInsn(Opcodes.ILOAD, 1);
                method.visitVarInsn(Opcodes.LLOAD, 2);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        query, "(IIJ)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            }
        }
        // The boolean query family: nglGetIntegerv/nglGetFloatv were routed, nglGetBooleanv was not, so every
        // glGetBoolean/glGetBooleanv answered zero - the model state probe measured glGetBoolean(depth mask)=false
        // against a mirror that had writes enabled. The descriptor test below carried the same missing return type as
        // the tex-parameter route above, so the route stayed dead after it was written: see that comment.
        if (returnType.equals("V") && "nglGetBooleanv".equals(name) && descriptor.startsWith("(IJ)")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetBooleanv", "(IJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("glClearDepthf".equals(name) && "(F)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.FLOAD, 0);
            method.visitInsn(Opcodes.F2D);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glClearDepth", "(D)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // Matrix queries are arrays, not scalar zero-returning functions. ActiveRenderInfo reads both
        // matrices before unprojecting the camera; ClippingHelper reads them before terrain visibility.
        // Dispatch to the existing state mirror for all 16 components in the caller's numeric type.
        if ("(IJ)V".equals(descriptor)
                && ("nglGetFloatv".equals(name) || "nglGetDoublev".equals(name))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "nglGetDoublev".equals(name) ? "glGetDoublev" : "glGetFloatv", "(IJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // Shader and program status queries: the caller reads the buffer (iv forms) or the return value (i forms), and
        // vanilla decides from them whether a shader is usable. Same family as glGetIntegerv, same reason. LWJGL 3's
        // natives carry the object first - nglGetShaderiv(int shader, int pname, long params), (IIJ)V - and the object
        // is forwarded with the call: the answer is the stub's shared one, which reports a recorded link's truth for
        // the program named. Matching "(IJ)" here, as this did before, never matched a real native:
        // the generic fallback wrote 0 for GL_COMPILE_STATUS and every vanilla post shader failed to load
        // ("Invalid shaders/program/sobel.vsh: Couldn't compile vertex program", leg split4-creeper-amd-1).
        // That failure stays impossible: the shared answer's COMPILE_STATUS is true unconditionally, because
        // compilation here happens at link, per program - only LINK_STATUS and VALIDATE_STATUS carry a record.
        if ("(IIJ)V".equals(descriptor) && (name.endsWith("nglGetShaderiv") || name.endsWith("nglGetProgramiv")
                || name.endsWith("nglGetObjectParameterivARB"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetShaderProgramiv", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(II)I".equals(descriptor) && (name.endsWith("nglGetShaderi") || name.endsWith("nglGetProgrami"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetShaderProgrami", "(II)I", false);
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        // The array forms of the generators: nglGenTextures(int n, long out) and friends write their names into the
        // caller's buffer, and the count is in the signature, so the whole buffer can be filled safely.
        // A classified generator routes to the kind-aware hint entry carrying its kind
        // constant - the rewrite is the one place the original function name survives -
        // so the names it hands out enter the name ledger with their kind and this
        // surface's glIs* answers stop answering false for them (seam census C-2). An
        // unclassified generator keeps the plain entry.
        if (returnType.equals("V") && descriptor.startsWith("(IJ)")
                && (name.startsWith("nglGen") || name.startsWith("glGen")
                        || name.startsWith("nglCreate") || name.startsWith("glCreate"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            String kindField = generateKindField(name);
            if (kindField != null) {
                method.visitFieldInsn(Opcodes.GETSTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        kindField, "I");
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glGenNames", "(IJI)V", false);
            } else {
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glGenNames", "(IJ)V", false);
            }
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // glGetTexLevelParameteriv carries the property being asked for, and Forge's cloud renderer divides by two of
        // its answers (GL_TEXTURE_WIDTH/HEIGHT, filled at CloudRenderer.java 479-480 and used as a modulus at 326).
        // The generic zero-writer below answers zero, which is not a usable divisor, so this one query gets a real
        // answer. See FacetGllessHint.glGetTexLevelParameteriv for why 256 is the value Forge asks about.
        // The int-returning twin: LWJGL's glGetTexLevelParameteri has its own native and returns the value rather
        // than writing a buffer, so the rule below never covered it and textureSize() read zero for every texture.
        // See FacetGllessHint.glGetTexLevelParameteri for the measurement.
        if (returnType.equals("I") && name.endsWith("nglGetTexLevelParameteri") && descriptor.startsWith("(III)")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetTexLevelParameteri", "(III)I", false);
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        if (returnType.equals("V") && name.endsWith("nglGetTexLevelParameteriv") && descriptor.startsWith("(IIIJ)")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetTexLevelParameteriv", "(IIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // The remaining single-value get functions: the caller reads its own buffer, so a no-op would leave
        // uninitialised memory there. Only the ones whose element count is exactly one are handled, because the
        // signature does not say how many bytes the caller allocated and writing more would corrupt the heap.
        if (returnType.equals("V") && descriptor.endsWith("J)V")) {
            int size = FacetGllessHint.glGetZeroSize(name);
            if (size > 0) {
                // The pointer is the last argument. Every one of these natives is static, so the slot is the sum of
                // the preceding arguments' slots with no `this` to account for.
                int slot = lastArgumentSlot(descriptor);
                method.visitVarInsn(Opcodes.LLOAD, slot);
                method.visitLdcInsn(Integer.valueOf(size));
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glGetZero", "(JI)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            }
        }
        // The id-returning generators: glGenLists, glGenTextures, glCreateShader and the rest. 0 means "no object" to
        // every caller, and vanilla itself throws when it sees one (GLAllocation.generateDisplayLists, measured on the
        // 268-mod pack), so these get a fresh non-zero name instead of the type's zero.
        // The array forms (nglGenTextures(int, long)) return void and are handled by the zero-writer below; only the
        // single-id forms reach this, nglGenLists(int) among them.
        // Both spellings: LWJGL3's GL11 keeps some legacy natives under their bare name, and glGenLists is one of them
        // (public static native int glGenLists(int) in GL11, absent from GL11C) - the first version of this only
        // matched the ngl* form, and an offline check of the transformed class showed it still returning iconst_0.
        return false;
    }

    private static boolean emitGenAndBufferMappingRoutes(MethodVisitor method, String name, String descriptor,
            String returnType) {
        if (returnType.equals("I") && (name.startsWith("nglGen") || name.startsWith("glGen")
                || name.startsWith("nglCreate") || name.startsWith("glCreate"))) {
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGenName", "()I", false);
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
            if ("(IIJ)V".equals(descriptor) && name.endsWith("glGetNamedRenderbufferParameteriv")) {
                method.visitVarInsn(Opcodes.LLOAD, 2);
                method.visitInsn(Opcodes.ICONST_1);
                method.visitInsn(Opcodes.ICONST_0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glZeroOut", "(JIZ)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            }
            if ("(IIJ)V".equals(descriptor) && (name.endsWith("glGetNamedFramebufferParameteriv")
                    || name.endsWith("glGetFramebufferParameteriv"))) {
                // Answered from the default-parameter ledger (e104), not zeroed: the named
                // form used to get a hard zero here even after glNamedFramebufferParameteri.
                method.visitVarInsn(Opcodes.ILOAD, 0);
                method.visitVarInsn(Opcodes.ILOAD, 1);
                method.visitVarInsn(Opcodes.LLOAD, 2);
                method.visitInsn(name.contains("Named") ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glGetFramebufferParameter", "(IIJZ)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            }
            if ("(IIJ)V".equals(descriptor)
                    && (name.endsWith("glGetNamedBufferParameteriv") || name.endsWith("glGetNamedBufferParameteri64v"))) {
                boolean wide = name.endsWith("i64v");
                method.visitVarInsn(Opcodes.ILOAD, 0);
                method.visitVarInsn(Opcodes.ILOAD, 1);
                method.visitVarInsn(Opcodes.LLOAD, 2);
                method.visitInsn(wide ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glGetNamedBufferParameter", "(IIJZ)V", false);
                method.visitInsn(Opcodes.RETURN);
                return true;
            }
        if ("(IIIIJ)V".equals(descriptor)
                && (name.endsWith("glClearBufferData") || name.endsWith("glClearNamedBufferData"))) {
            boolean named = name.contains("Named");
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitInsn(named ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
            method.visitInsn(Opcodes.LCONST_0);
            method.visitInsn(Opcodes.LCONST_0);
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glClearBuffer", "(IZJJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJJIIJ)V".equals(descriptor)
                && (name.endsWith("glClearBufferSubData") || name.endsWith("glClearNamedBufferSubData"))) {
            boolean named = name.contains("Named");
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitInsn(named ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
            method.visitVarInsn(Opcodes.LLOAD, 2);  // offset
            method.visitVarInsn(Opcodes.LLOAD, 4);  // size
            method.visitVarInsn(Opcodes.LLOAD, 8);  // data
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glClearBuffer", "(IZJJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(II)J".equals(descriptor) && name.endsWith("glMapNamedBuffer")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitInsn(Opcodes.ICONST_0);
            method.visitInsn(Opcodes.LCONST_0);
            method.visitInsn(Opcodes.LCONST_0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glMapNamedBuffer", "(IZJJI)J", false);
            method.visitInsn(Opcodes.LRETURN);
            return true;
        }
        if ("(IJJI)J".equals(descriptor) && name.endsWith("glMapNamedBufferRange")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitInsn(Opcodes.ICONST_1);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.ILOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glMapNamedBuffer", "(IZJJI)J", false);
            method.visitInsn(Opcodes.LRETURN);
            return true;
        }
        if ("(I)Z".equals(descriptor) && name.endsWith("glUnmapNamedBuffer")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glUnmapNamedBuffer", "(I)Z", false);
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        if ("(II)J".equals(descriptor) && (name.endsWith("nglMapBuffer") || name.endsWith("nglMapBufferARB"))) {
            // target, access -> address. The default zero became a null ByteBuffer in LWJGL's wrapper, which is
            // where Xaero's Minimap crashed (its PBO tile upload); the stub's buffer storage answers instead.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitInsn(Opcodes.ICONST_0);
            method.visitInsn(Opcodes.LCONST_0);
            method.visitInsn(Opcodes.LCONST_0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glMapBuffer", "(IZJJI)J", false);
            method.visitInsn(Opcodes.LRETURN);
            return true;
        }
        if ("(IJJI)J".equals(descriptor) && name.endsWith("nglMapBufferRange")) {
            // target, offset, length, access -> address, range-checked by the stub.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitInsn(Opcodes.ICONST_1);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.ILOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glMapBuffer", "(IZJJI)J", false);
            method.visitInsn(Opcodes.LRETURN);
            return true;
        }
        if ("(I)Z".equals(descriptor) && (name.endsWith("glUnmapBuffer") || name.endsWith("glUnmapBufferARB"))) {
            // GL returns false only when the store was corrupted; the default false told callers it was.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glUnmapBuffer", "(I)Z", false);
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        // Display lists. glNewList(list, mode), glEndList() and glCallList(list) all return void, so without this
        // they land in the zero-writer below and do nothing at all - which is why the model capture read list=0 from
        // GL_LIST_INDEX and refused every quad with `reason=unknown-list`, and why captured stayed at 0. A model
        // compiles its display list exactly once (ModelRenderer.render only calls compileDisplayList while compiled
        // is false, and the quads only run inside it), so that one refusal costs the model its only chance.
        // The hint tracks the open list and answers GL_LIST_INDEX from it; these three calls are what set and use it.
        // Both spellings again: GL11 keeps some legacy natives under their bare name, as glGenLists does.
        // Both spellings reach the raw matrix routes: GL11 keeps some legacy natives under the bare name while the
        // generated surfaces also expose the pointer ("ngl") form, and the route table used to match the bare name
        // only. Measured: cam72cam's glMatrixMode(GL_PROJECTION) went through an ngl spelling, the route missed it, the
        // matrix mode stayed MODELVIEW and its projection multiply landed on the model-view stack.
        String matrixEntry = name.startsWith("ngl") ? name.substring(1) : name;
        if (emitRawMatrixRoute(method, matrixEntry, descriptor)) {
            return true;
        }
        // Object-existence queries. LWJGL's glIsTexture and friends are natives returning a boolean; unhandled they
        // answered false for every name this stub had handed out, and a mod that checked its own object read it as
        // dead. glIsEnabled has its own route above and is excluded here. The rewrite still knows the
        // original query name - the one place it survives - so a classified query routes to the
        // kind-aware hint entry with its kind constant; an unclassified glIs* keeps the flat route.
        if (returnType.equals("Z") && "(I)Z".equals(descriptor) && name.startsWith("glIs")
                && !"glIsEnabled".equals(name) && !"glIsEnabledi".equals(name)) {
            String kindField = isQueryKindField(name);
            if (kindField != null) {
                method.visitFieldInsn(Opcodes.GETSTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        kindField, "I");
                method.visitVarInsn(Opcodes.ILOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glIsObjectOfKind", "(II)Z", false);
            } else {
                method.visitVarInsn(Opcodes.ILOAD, 0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glIsObject", "(I)Z", false);
            }
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        if (returnType.equals("Z") && "(J)Z".equals(descriptor) && name.startsWith("glIs")) {
            method.visitVarInsn(Opcodes.LLOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glIsSync", "(J)Z", false);
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        return false;
    }

    private static boolean emitVoidNativeRoutes(MethodVisitor method, String name, String descriptor) {
        return emitVoidProgramAndBlendRoutes(method, name, descriptor)
                || emitVoidComputeAndDrawRoutes(method, name, descriptor)
                || emitVoidRasterAndClearRoutes(method, name, descriptor)
                || emitVoidIndexedQueryAndTextureRoutes(method, name, descriptor)
                || emitVoidDisplayListAndVertexArrayRoutes(method, name, descriptor)
                || emitVoidClientStateAndFramebufferRoutes(method, name, descriptor);
    }

    private static boolean emitVoidProgramAndBlendRoutes(MethodVisitor method, String name, String descriptor) {
        if ("(IIIJ)V".equals(descriptor)
                && (name.endsWith("glGetActiveUniformBlockiv") || name.endsWith("glGetProgramInterfaceiv"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetActiveUniformInt", "(IIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIJJ)V".equals(descriptor)
                && (name.endsWith("glGetActiveUniformBlockName") || name.endsWith("glGetActiveUniformName"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.LLOAD, 5);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetActiveUniformName", "(IIJJI)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIIJ)V".equals(descriptor)
                && (name.endsWith("glGetInternalformativ") || name.endsWith("glGetInternalformati64v"))) {
            boolean wide = name.endsWith("glGetInternalformati64v");
            method.visitVarInsn(Opcodes.ILOAD, 3);
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitInsn(wide ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetInternalFormat", "(IJZ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIIJJ)V".equals(descriptor) && name.endsWith("glGetProgramResourceName")) {
            for (int slot = 0; slot < 4; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitVarInsn(Opcodes.LLOAD, 6);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetProgramResourceName", "(IIIIJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIIJIJJ)V".equals(descriptor) && name.endsWith("glGetProgramResourceiv")) {
            method.visitVarInsn(Opcodes.ILOAD, 6);
            method.visitVarInsn(Opcodes.LLOAD, 7);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetProgramResourceLength", "(IJ)V", false);
            // The property values are written too: the caller sized its array by propCount, so zeroing exactly that
            // many is inside its allocation and leaves a deterministic "not supported" rather than stale values.
            method.visitVarInsn(Opcodes.LLOAD, 9);
            method.visitVarInsn(Opcodes.ILOAD, 3);
            method.visitInsn(Opcodes.ICONST_0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glZeroOut", "(JIZ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJIJ)V".equals(descriptor) && name.endsWith("glGetActiveUniformsiv")) {
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetActiveUniforms", "(IJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJJJ)V".equals(descriptor) && name.endsWith("glGetProgramBinary")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitVarInsn(Opcodes.LLOAD, 6);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetProgramBinary", "(IIJJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJJ)V".equals(descriptor) && name.endsWith("glGetShaderPrecisionFormat")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetShaderPrecisionFormat", "(IIJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJJ)V".equals(descriptor) && name.endsWith("glGetInfoLogARB")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetInfoLogARB", "(IIJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJJ)V".equals(descriptor) && name.endsWith("glGetShaderSource")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetShaderSource", "(IIJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJJ)V".equals(descriptor) && name.endsWith("glGetAttachedShaders")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetAttachedShaders", "(IIJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIJJJJ)V".equals(descriptor)
                && (name.endsWith("glGetActiveUniform") || name.endsWith("glGetActiveAttrib")
                        || name.endsWith("glGetActiveUniformARB") || name.endsWith("glGetActiveAttribARB"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.LLOAD, 5);
            method.visitVarInsn(Opcodes.LLOAD, 7);
            method.visitVarInsn(Opcodes.LLOAD, 9);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetActiveObject", "(IIIJJJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // Transform-feedback / program-pipeline getters (q-1267): no capture and no
        // separable-program execution exist, so the written answers are the empty
        // ones (no active varying, not active/paused, no active program, empty
        // log) rather than untouched caller buffers.
        if ("(IIIJJJJ)V".equals(descriptor) && name.endsWith("glGetTransformFeedbackVarying")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.LLOAD, 5);
            method.visitVarInsn(Opcodes.LLOAD, 7);
            method.visitVarInsn(Opcodes.LLOAD, 9);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetActiveObject", "(IIIJJJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor)
                && (name.endsWith("glGetTransformFeedbackiv")
                        || name.endsWith("glGetProgramPipelineiv"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetTransformFeedbackPipelineiv", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJJ)V".equals(descriptor) && name.endsWith("glGetProgramPipelineInfoLog")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetProgramPipelineInfoLog", "(IIJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(II)V".equals(descriptor)
                && ((name.endsWith("glBlendEquationi") && !name.endsWith("glBlendEquationSeparatei"))
                        || name.endsWith("glBlendEquationIndexedEXT"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBlendEquationIndexed", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(III)V".equals(descriptor)
                && ((name.endsWith("glBlendFunci") && !name.endsWith("glBlendFuncSeparatei"))
                        || name.endsWith("glBlendFuncIndexedEXT"))) {
            for (int slot = 0; slot < 3; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBlendFuncIndexed", "(III)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(III)V".equals(descriptor)
                && (name.endsWith("glBlendEquationSeparatei") || name.endsWith("glBlendEquationSeparateIndexedEXT"))) {
            for (int slot = 0; slot < 3; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBlendEquationSeparateIndexed", "(III)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIII)V".equals(descriptor)
                && (name.endsWith("glBlendFuncSeparatei") || name.endsWith("glBlendFuncSeparateIndexedEXT"))) {
            for (int slot = 0; slot < 5; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBlendFuncSeparateIndexed", "(IIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IZZZZ)V".equals(descriptor)
                && (name.endsWith("glColorMaski") || name.endsWith("glColorMaskIndexedEXT"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            for (int slot = 1; slot < 5; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glColorMaskIndexed", "(IZZZZ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // The execution families the fp2 acceptance leg (rerun 10, main ea0fc2e3c) measured as
        // absorbed by the counted fallback while their converter seats already existed: the
        // surface census counted glBindBufferBase 300,112 / nglMultiDrawElementsIndirect
        // 200,260 / glClipControl 57,140 / glMemoryBarrier 50,065 / glDispatchCompute 50,065
        // calls, and the backend's lane3Dispatches stayed 0 in all 142 windows because no
        // route here carried them to the hint. The function-table surface routes the same
        // names already (DirectGlCaptureEntry's direct routes and name switch); this block
        // gives the LWJGL-native surface the same destinations through the hint doors.
        return false;
    }

    private static boolean emitVoidComputeAndDrawRoutes(MethodVisitor method, String name, String descriptor) {
        if (("(III)V".equals(descriptor) && ("glDispatchCompute".equals(name)
                || "nglDispatchCompute".equals(name)))) {
            for (int slot = 0; slot < 3; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDispatchCompute", "(III)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(J)V".equals(descriptor) && ("glDispatchComputeIndirect".equals(name)
                || "nglDispatchComputeIndirect".equals(name))) {
            method.visitVarInsn(Opcodes.LLOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDispatchComputeIndirect", "(J)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(I)V".equals(descriptor) && (name.endsWith("glMemoryBarrier")
                || name.endsWith("glMemoryBarrierEXT"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glMemoryBarrier", "(I)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(I)V".equals(descriptor) && name.endsWith("glMemoryBarrierByRegion")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glMemoryBarrierByRegion", "(I)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("()V".equals(descriptor) && (name.endsWith("glTextureBarrier")
                || name.endsWith("glTextureBarrierNV"))) {
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTextureBarrier", "()V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(III)V".equals(descriptor) && (name.endsWith("glBindBufferBase")
                || name.endsWith("glBindBufferBaseEXT") || name.endsWith("glBindBufferBaseNV"))) {
            for (int slot = 0; slot < 3; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBindBufferBase", "(III)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIJJ)V".equals(descriptor) && (name.endsWith("glBindBufferRange")
                || name.endsWith("glBindBufferRangeEXT") || name.endsWith("glBindBufferRangeNV"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.LLOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBindBufferRange", "(IIIJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIJ)V".equals(descriptor) && name.endsWith("glBindBuffersBase")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBindBuffersBase", "(IIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIJJJ)V".equals(descriptor) && name.endsWith("glBindBuffersRange")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.LLOAD, 5);
            method.visitVarInsn(Opcodes.LLOAD, 7);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBindBuffersRange", "(IIIJJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IJJII)V".equals(descriptor) && (name.endsWith("glMultiDrawArraysIndirectCount")
                || name.endsWith("glMultiDrawArraysIndirectCountARB"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.ILOAD, 5);
            method.visitVarInsn(Opcodes.ILOAD, 6);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glMultiDrawArraysIndirectCount", "(IJJII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJJII)V".equals(descriptor) && (name.endsWith("glMultiDrawElementsIndirectCount")
                || name.endsWith("glMultiDrawElementsIndirectCountARB"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitVarInsn(Opcodes.ILOAD, 6);
            method.visitVarInsn(Opcodes.ILOAD, 7);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glMultiDrawElementsIndirectCount", "(IIJJII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IJII)V".equals(descriptor) && name.endsWith("glMultiDrawArraysIndirect")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 3);
            method.visitVarInsn(Opcodes.ILOAD, 4);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glMultiDrawArraysIndirect", "(IJII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJII)V".equals(descriptor) && name.endsWith("glMultiDrawElementsIndirect")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitVarInsn(Opcodes.ILOAD, 4);
            method.visitVarInsn(Opcodes.ILOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glMultiDrawElementsIndirect", "(IIJII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IJ)V".equals(descriptor) && name.endsWith("glDrawArraysIndirect")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDrawArraysIndirect", "(IJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor) && name.endsWith("glDrawElementsIndirect")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDrawElementsIndirect", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(II)V".equals(descriptor) && ("glClipControl".equals(name)
                || "nglClipControl".equals(name))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glClipControl", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IJJI)V".equals(descriptor) && name.endsWith("glMultiDrawArrays")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.ILOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glMultiDrawArrays", "(IJJI)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IJIJI)V".equals(descriptor) && name.endsWith("glMultiDrawElements")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 3);
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitVarInsn(Opcodes.ILOAD, 6);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glMultiDrawElements", "(IJIJI)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIII)V".equals(descriptor) && name.endsWith("glDrawArraysInstancedBaseInstance")) {
            for (int slot = 0; slot < 5; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDrawArraysInstancedBaseInstance", "(IIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIJII)V".equals(descriptor) && name.endsWith("glDrawElementsInstancedBaseInstance")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.ILOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDrawElementsInstanced", "(IIIJI)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIJII)V".equals(descriptor) && name.endsWith("glDrawElementsInstancedBaseVertex")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.ILOAD, 5);
            method.visitVarInsn(Opcodes.ILOAD, 6);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDrawElementsInstancedBaseVertex", "(IIIJII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIJIII)V".equals(descriptor) && name.endsWith("glDrawElementsInstancedBaseVertexBaseInstance")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.ILOAD, 5);
            method.visitVarInsn(Opcodes.ILOAD, 6);
            method.visitVarInsn(Opcodes.ILOAD, 7);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDrawElementsInstancedBaseVertexBaseInstance", "(IIIJIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIII)V".equals(descriptor) && name.endsWith("glDrawArraysInstanced")) {
            for (int slot = 0; slot < 4; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDrawArraysInstanced", "(IIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIJI)V".equals(descriptor) && name.endsWith("glDrawElementsInstanced")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.ILOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDrawElementsInstanced", "(IIIJI)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIJI)V".equals(descriptor) && name.endsWith("glDrawElementsBaseVertex")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.ILOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDrawElementsBaseVertex", "(IIIJI)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIJ)V".equals(descriptor) && name.endsWith("glDrawElements")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDrawElements", "(IIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIIIJ)V".equals(descriptor) && name.endsWith("glDrawRangeElements")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 3);
            method.visitVarInsn(Opcodes.ILOAD, 4);
            method.visitVarInsn(Opcodes.LLOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDrawElements", "(IIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIIJ)V".equals(descriptor) && name.endsWith("glVertexAttribIPointer")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.ILOAD, 3);
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glVertexAttribIPointer", "(IIIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIZIJ)V".equals(descriptor) && name.endsWith("glVertexAttribPointer")) {
            for (int slot = 0; slot < 4; slot++) {
                method.visitVarInsn(slot == 3 ? Opcodes.ILOAD : Opcodes.ILOAD, slot);
            }
            method.visitVarInsn(Opcodes.ILOAD, 4);
            method.visitVarInsn(Opcodes.LLOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glVertexAttribPointer", "(IIIZIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(II)V".equals(descriptor) && name.endsWith("glVertexAttribDivisor")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glVertexAttribDivisor", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(I)V".equals(descriptor)
                && (name.endsWith("glEnableVertexAttribArray") || name.endsWith("glDisableVertexAttribArray")
                        || name.endsWith("glEnableVertexAttribArrayARB")
                        || name.endsWith("glDisableVertexAttribArrayARB"))) {
            boolean enabled = name.contains("Enable");
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitInsn(enabled ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glEnableVertexAttribArray", "(IZ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(I)V".equals(descriptor) && name.endsWith("glPushAttrib")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glPushAttrib", "(I)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("()V".equals(descriptor) && name.endsWith("glPopAttrib")) {
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glPopAttrib", "()V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(I)V".equals(descriptor) && name.endsWith("glPushClientAttrib")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glPushClientAttrib", "(I)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("()V".equals(descriptor) && name.endsWith("glPopClientAttrib")) {
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glPopClientAttrib", "()V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIJJ)V".equals(descriptor) && name.endsWith("glGetObjectLabel")) {
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.LLOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetObjectLabel", "(IJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(JIJJ)V".equals(descriptor) && name.endsWith("glGetObjectPtrLabel")) {
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.LLOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetObjectLabel", "(IJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(II)V".equals(descriptor) && (name.endsWith("glBindRenderbuffer")
                || name.endsWith("glBindRenderbufferARB") || name.endsWith("glBindRenderbufferEXT"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBindRenderbuffer", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIII)V".equals(descriptor) && (name.endsWith("glRenderbufferStorage")
                || name.endsWith("glRenderbufferStorageARB")
                || name.endsWith("glRenderbufferStorageEXT"))) {
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.ILOAD, 3);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glRenderbufferStorage", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIII)V".equals(descriptor) && name.endsWith("glRenderbufferStorageMultisample")) {
            method.visitVarInsn(Opcodes.ILOAD, 3);
            method.visitVarInsn(Opcodes.ILOAD, 4);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glRenderbufferStorage", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        return false;
    }

    private static boolean emitVoidRasterAndClearRoutes(MethodVisitor method, String name, String descriptor) {
        if ("(F)V".equals(descriptor) && name.endsWith("glPointSize")) {
            method.visitVarInsn(Opcodes.FLOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glPointSize", "(F)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(FZ)V".equals(descriptor) && name.endsWith("glSampleCoverage")) {
            method.visitVarInsn(Opcodes.FLOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glSampleCoverage", "(FZ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(I)V".equals(descriptor) && name.endsWith("glProvokingVertex")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glProvokingVertex", "(I)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(II)V".equals(descriptor) && name.endsWith("glClampColor")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glClampColor", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(F)V".equals(descriptor) && name.endsWith("glLineWidth")) {
            method.visitVarInsn(Opcodes.FLOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glLineWidth", "(F)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // Indexed raster state (q-1182): these had no route and no seat, so the
        // calls vanished; index 0 takes the scalar seat at the hint door.
        if ("(IFFFF)V".equals(descriptor) && name.endsWith("glViewportIndexedf")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            for (int slot = 1; slot < 5; slot++) method.visitVarInsn(Opcodes.FLOAD, slot);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glViewportIndexed", "(IFFFF)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIII)V".equals(descriptor) && name.endsWith("glScissorIndexed")) {
            for (int slot = 0; slot < 5; slot++) method.visitVarInsn(Opcodes.ILOAD, slot);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glScissorIndexed", "(IIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IDD)V".equals(descriptor) && name.endsWith("glDepthRangeIndexed")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.DLOAD, 1);
            method.visitVarInsn(Opcodes.DLOAD, 3);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDepthRangeIndexed", "(IDD)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(II)V".equals(descriptor) && name.endsWith("glSampleMaski")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glSampleMaski", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(F)V".equals(descriptor) && name.endsWith("glMinSampleShading")) {
            method.visitVarInsn(Opcodes.FLOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glMinSampleShading", "(F)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(II)V".equals(descriptor)
                && (name.endsWith("glEnablei") || name.endsWith("glDisablei")
                        || name.endsWith("glEnableIndexedEXT") || name.endsWith("glDisableIndexedEXT"))) {
            boolean enabled = name.contains("Enable");
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitInsn(enabled ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glEnableIndexed", "(IIZ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(II)Z".equals(descriptor)
                && (name.endsWith("glIsEnabledi") || name.endsWith("glIsEnabledIndexedEXT"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glIsEnabledIndexed", "(II)Z", false);
            method.visitInsn(Opcodes.IRETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor)
                && (name.endsWith("glGetLightiv") || name.endsWith("glGetMaterialiv"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    name.endsWith("glGetLightiv") ? "glGetLightiv" : "glGetMaterialiv", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor) && name.endsWith("glGetMaterialfv")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetMaterialfv", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor)
                && (name.endsWith("glGetBufferPointerv") || name.endsWith("glGetNamedBufferPointerv"))) {
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitInsn(Opcodes.ICONST_1);
            method.visitInsn(Opcodes.ICONST_1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glZeroOut", "(JIZ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IJ)V".equals(descriptor) && name.endsWith("glGetPointerv")) {
            // The GLSM seat owns the pname validation: a refused pname
            // records GL_INVALID_ENUM and writes nothing, a defined one
            // writes its pointer address. Zeroing unconditionally answered
            // null for a live client pointer and stayed silent on an
            // undefined pname.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetPointerv", "(IJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor)
                && (name.endsWith("glGetRenderbufferParameteriv") || name.endsWith("glGetRenderbufferParameterfv"))) {
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetRenderbufferParameter", "(IJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor)
                && (name.endsWith("glGetSamplerParameteriv") || name.endsWith("glGetSamplerParameterIiv")
                        || name.endsWith("glGetSamplerParameterIuiv") || name.endsWith("glGetSamplerParameterfv"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitInsn(name.endsWith("glGetSamplerParameterfv") ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetSamplerParameter", "(IIJZ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor) && name.endsWith("glGetMultisamplefv")) {
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitInsn(Opcodes.ICONST_2);
            method.visitInsn(Opcodes.ICONST_0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glZeroOut", "(JIZ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor)
                && (name.endsWith("glGetQueryObjectiv") || name.endsWith("glGetQueryObjectuiv")
                        || name.endsWith("glGetQueryObjecti64v") || name.endsWith("glGetQueryObjectui64v"))) {
            boolean wide = name.endsWith("glGetQueryObjecti64v") || name.endsWith("glGetQueryObjectui64v");
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitInsn(wide ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetQueryObject", "(IIJZ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor)
                && (name.endsWith("glGetVertexAttribfv") || name.endsWith("glGetVertexAttribdv"))) {
            boolean asDouble = name.endsWith("glGetVertexAttribdv");
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitInsn(asDouble ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetVertexAttribFloats", "(IIJZ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor)
                && (name.endsWith("glGetVertexAttribIiv") || name.endsWith("glGetVertexAttribIuiv"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetVertexAttribiv", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor) && name.endsWith("glGetVertexAttribPointerv")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetVertexAttribPointer", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor) && name.endsWith("glGetVertexAttribiv")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetVertexAttribiv", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IJ)V".equals(descriptor) && name.endsWith("glGetInteger64v")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetInteger64", "(IJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor) && name.endsWith("glGetInteger64i_v")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetInteger64Indexed", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(JIIJJ)V".equals(descriptor) && name.endsWith("glGetSynciv")) {
            method.visitVarInsn(Opcodes.LLOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.ILOAD, 3);
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitVarInsn(Opcodes.LLOAD, 6);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetSynciv", "(JIIJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIJ)V".equals(descriptor)
                && (name.endsWith("glGetFramebufferAttachmentParameteriv")
                        || name.endsWith("glGetNamedFramebufferAttachmentParameteriv"))) {
            boolean named = name.endsWith("glGetNamedFramebufferAttachmentParameteriv");
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    named ? "glGetNamedFramebufferAttachmentParameteriv"
                            : "glGetFramebufferAttachmentParameteriv", "(IIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor)
                && (name.endsWith("glGetShaderiv") || name.endsWith("glGetProgramiv")
                        || name.endsWith("glGetObjectParameterivARB"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glShaderObjectParameter", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor)
                && (name.endsWith("glClearBufferfv") || name.endsWith("glClearBufferiv")
                        || name.endsWith("glClearBufferuiv"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    name.substring(name.lastIndexOf("glClearBuffer")), "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIFI)V".equals(descriptor)
                && (name.endsWith("glClearBufferfi"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.FLOAD, 2);
            method.visitVarInsn(Opcodes.ILOAD, 3);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glClearBufferfi", "(IIFI)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IJJJ)V".equals(descriptor)
                && (name.endsWith("glGetBufferSubData") || name.endsWith("glGetNamedBufferSubData"))) {
            boolean named = name.endsWith("glGetNamedBufferSubData");
            method.visitVarInsn(Opcodes.ILOAD, 0);
            for (int slot = 1; slot <= 5; slot += 2) {
                method.visitVarInsn(Opcodes.LLOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    named ? "glGetNamedBufferSubData" : "glGetBufferSubData", "(IJJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJJJ)V".equals(descriptor)
                && (name.endsWith("glCopyBufferSubData") || name.endsWith("glCopyNamedBufferSubData"))) {
            boolean named = name.endsWith("glCopyNamedBufferSubData");
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitVarInsn(Opcodes.LLOAD, 6);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    named ? "glCopyNamedBufferSubData" : "glCopyBufferSubData", "(IIJJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // The array delete spellings. glDeleteTextures already has its own route below; the rest had none, so a
        // deleted framebuffer kept its attachment record and a deleted buffer kept its storage under a name the
        // driver was free to reuse.
        if ("(IJ)V".equals(descriptor)
                && (name.startsWith("glDelete") || name.startsWith("nglDelete"))
                && !name.endsWith("glDeleteTextures") && !name.endsWith("glDeleteLists")) {
            method.visitLdcInsn(name);
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDeleteObjects", "(Ljava/lang/String;IJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(I)V".equals(descriptor)
                && (name.startsWith("glDelete") || name.startsWith("nglDelete"))
                && !name.endsWith("glDeleteLists") && !name.endsWith("glDeleteSync")) {
            method.visitLdcInsn(name);
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDeleteObject", "(Ljava/lang/String;I)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // The EXT/ARB framebuffer spelling older mods carry. Without these a mod's offscreen pass was invisible to
        // the renderer: its framebuffer bind never changed the current target and its attachment was never recorded.
        if (("(II)V".equals(descriptor))
                && (name.endsWith("glBindFramebufferEXT") || name.endsWith("glBindFramebufferARB"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBindFramebuffer", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIII)V".equals(descriptor)
                && (name.endsWith("glFramebufferTexture2DEXT") || name.endsWith("glFramebufferTexture2DARB"))) {
            for (int slot = 0; slot < 5; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glFramebufferTexture2D", "(IIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("glNamedFramebufferTexture".equals(name) && "(IIII)V".equals(descriptor)) {
            for (int slot = 0; slot < 4; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glNamedFramebufferTexture", "(IIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glTextureParameteri".equals(name) || "nglTextureParameteri".equals(name)) && "(III)V".equals(descriptor)) {
            for (int slot = 0; slot < 3; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTextureParameteri", "(III)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glTextureParameterf".equals(name) || "nglTextureParameterf".equals(name)) && "(IIF)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.FLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTextureParameterf", "(IIF)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor)
                && (name.endsWith("glTextureParameteriv") || name.endsWith("glTextureParameterfv")
                        || name.endsWith("glTextureParameterIiv") || name.endsWith("glTextureParameterIuiv"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            if (name.endsWith("glTextureParameterIuiv")) {
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glTextureParameterIuivPointer", "(IIJ)V", false);
            } else {
                boolean floats = name.endsWith("glTextureParameterfv");
                method.visitInsn(floats ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glTextureParameterPointer", "(IIJZ)V", false);
            }
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glTexParameterf".equals(name) || "nglTexParameterf".equals(name)) && "(IIF)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.FLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexParameterf", "(IIF)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor)
                && (name.endsWith("glTexParameteriv") || name.endsWith("glTexParameterfv")
                        || name.endsWith("glTexParameterIiv") || name.endsWith("glTexParameterIuiv"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            if (name.endsWith("glTexParameterIuiv")) {
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glTexParameterIuivPointer", "(IIJ)V", false);
            } else {
                boolean floats = name.endsWith("glTexParameterfv");
                method.visitInsn(floats ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glTexParameterPointer", "(IIJZ)V", false);
            }
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor)
                && (name.endsWith("glGetTextureParameteriv") || name.endsWith("glGetTextureParameterfv")
                        || name.endsWith("glGetTextureParameterIiv") || name.endsWith("glGetTextureParameterIuiv"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            if (name.endsWith("glGetTextureParameterIuiv")) {
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glGetTextureParameterIuivNamed", "(IIJ)V", false);
            } else {
                boolean floats = name.endsWith("glGetTextureParameterfv");
                method.visitInsn(floats ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
                method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                        "glGetTextureParameterNamed", "(IIJZ)V", false);
            }
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        return false;
    }

    private static boolean emitVoidIndexedQueryAndTextureRoutes(MethodVisitor method, String name, String descriptor) {
        if ("(IIJ)V".equals(descriptor) && name.endsWith("glGetBooleani_v")) {
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetBooleanIndexed", "(J)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor)
                && (name.endsWith("glGetFloati_v") || name.endsWith("glGetDoublei_v"))) {
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitInsn(Opcodes.ICONST_1);
            method.visitInsn(name.endsWith("glGetDoublei_v") ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glZeroOut", "(JIZ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor)
                && (name.endsWith("glGetProgramUniformfv")
                        || name.endsWith("glGetProgramUniformiv"))) {
            // DSA readback (e231): the named program's own block answers,
            // not a zeroed first slot.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitInsn(name.endsWith("glGetProgramUniformfv")
                    ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetProgramUniformPtr", "(IIJZ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor)
                && (name.endsWith("glGetUniformfv") || name.endsWith("glGetUniformiv")
                        || name.endsWith("glGetUniformuiv"))) {
            // One component, the width of every uniform type's first slot: the caller's array is at least that
            // large, and a scalar uniform (the only case whose size this renderer knows) now reads a value.
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitInsn(Opcodes.ICONST_1);
            method.visitInsn(Opcodes.ICONST_0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glZeroOut", "(JIZ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIJ)V".equals(descriptor) && name.endsWith("glGetIntegeri_v")) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetIntegerIndexed", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIJ)V".equals(descriptor)
                && (name.endsWith("glGetTextureLevelParameteriv")
                        || name.endsWith("glGetTextureLevelParameteri64v"))) {
            boolean wide = name.endsWith("i64v");
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitInsn(wide ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetTexLevelParameterNamed", "(IIIJZ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIIIIIIIIIJ)V".equals(descriptor) && name.endsWith("glGetTextureSubImage")) {
            method.visitVarInsn(Opcodes.ILOAD, 10);
            method.visitInsn(Opcodes.I2L);
            method.visitVarInsn(Opcodes.LLOAD, 11);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetTextureImageZero", "(JJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIIIJ)V".equals(descriptor) && name.endsWith("glGetTextureImage")) {
            method.visitVarInsn(Opcodes.LLOAD, 5);
            method.visitVarInsn(Opcodes.ILOAD, 4);
            method.visitInsn(Opcodes.I2L);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetTextureImageZero", "(JJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIIIIIIJ)V".equals(descriptor) && name.endsWith("glTextureSubImage2D")) {
            for (int slot = 0; slot < 8; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitVarInsn(Opcodes.LLOAD, 8);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexSubImageNamed", "(IIIIIIIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIIIIIIIJ)V".equals(descriptor) && name.endsWith("glTextureSubImage2DEXT")) {
            // The EXT direct-state-access spelling carries one extra slot the core DSA form does not:
            // (texture, target, level, x, y, width, height, format, type, pixels). The named route takes
            // the texture and drops the target - the name, not a binding, decides whose level is patched.
            // endsWith("glTextureSubImage2D") above cannot see this name (it ends in EXT), so without this
            // block the EXT spelling fell to the counted fallback and its patches never reached a mirror.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            for (int slot = 2; slot < 9; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitVarInsn(Opcodes.LLOAD, 9);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexSubImageNamed", "(IIIIIIIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIIIIIIIJ)V".equals(descriptor) && name.endsWith("glTextureImage2DEXT")) {
            // (texture, target, level, internal, width, height, border, format, type, pixels) - the whole
            // image under a name, forwarded in full to the named tex-image route.
            for (int slot = 0; slot < 9; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitVarInsn(Opcodes.LLOAD, 9);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexImageNamed", "(IIIIIIIIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIII)V".equals(descriptor) && name.endsWith("glTextureStorage2D")) {
            for (int slot = 0; slot < 5; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexStorageNamed", "(IIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IIIIII)V".equals(descriptor) && name.endsWith("glTextureStorage3D")) {
            for (int slot = 0; slot < 5; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexStorageNamed", "(IIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glTexStorage2D".equals(name) || "nglTexStorage2D".equals(name)) && "(IIIII)V".equals(descriptor)) {
            for (int slot = 0; slot < 5; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexStorage2D", "(IIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glTexStorage3D".equals(name) || "nglTexStorage3D".equals(name)) && "(IIIIII)V".equals(descriptor)) {
            for (int slot = 0; slot < 6; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexStorage3D", "(IIIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // Buffer textures (e203 census): bound, range and DSA forms. The ngl spellings carry the
        // trailing function-pointer long, which is dropped; ARB/EXT aliases share the core seat.
        if (name.endsWith("glTextureBufferRange")
                && ("(IIIJJ)V".equals(descriptor) || "(IIIJJJ)V".equals(descriptor))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.LLOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTextureBufferRangeNamed", "(IIIJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (name.endsWith("glTexBufferRange")
                && ("(IIIJJ)V".equals(descriptor) || "(IIIJJJ)V".equals(descriptor))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.LLOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexBufferRange", "(IIIJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (name.endsWith("glTextureBuffer")
                && ("(III)V".equals(descriptor) || "(IIIJ)V".equals(descriptor))) {
            for (int slot = 0; slot < 3; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTextureBufferNamed", "(III)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ((name.endsWith("glTexBuffer") || name.endsWith("glTexBufferARB") || name.endsWith("glTexBufferEXT"))
                && ("(III)V".equals(descriptor) || "(IIIJ)V".equals(descriptor))) {
            for (int slot = 0; slot < 3; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexBuffer", "(III)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // Buffer storage and sub-data. Without these the mod's VBO never reached the buffer mirror the draw path
        // reads, so an unindexed draw sampled an empty or stale buffer.
        // Immutable-storage remainder (e188 census): 1D and multisample forms, bound and DSA.
        // The ngl spellings carry the trailing function-pointer long, which is dropped.
        if (name.endsWith("glTextureStorage1D")
                && ("(IIII)V".equals(descriptor) || "(IIIIJ)V".equals(descriptor))) {
            for (int slot = 0; slot < 4; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexStorageNamed1D", "(IIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glTexStorage1D".equals(name) || "nglTexStorage1D".equals(name))
                && ("(IIII)V".equals(descriptor) || "(IIIIJ)V".equals(descriptor))) {
            for (int slot = 0; slot < 4; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexStorage1D", "(IIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (name.endsWith("glTextureStorage2DMultisample")
                && ("(IIIIIZ)V".equals(descriptor) || "(IIIIIZJ)V".equals(descriptor))) {
            for (int slot = 0; slot < 5; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexStorageNamedMultisample", "(IIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (name.endsWith("glTextureStorage3DMultisample")
                && ("(IIIIIIZ)V".equals(descriptor) || "(IIIIIIZJ)V".equals(descriptor))) {
            for (int slot = 0; slot < 5; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexStorageNamedMultisample", "(IIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glTexStorage2DMultisample".equals(name) || "nglTexStorage2DMultisample".equals(name))
                && ("(IIIIIZ)V".equals(descriptor) || "(IIIIIZJ)V".equals(descriptor))) {
            for (int slot = 0; slot < 5; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexStorageMultisample", "(IIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glTexStorage3DMultisample".equals(name) || "nglTexStorage3DMultisample".equals(name))
                && ("(IIIIIIZ)V".equals(descriptor) || "(IIIIIIZJ)V".equals(descriptor))) {
            for (int slot = 0; slot < 5; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexStorageMultisample", "(IIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IJJJ)V".equals(descriptor)
                && (name.endsWith("glBufferSubData") || name.endsWith("glBufferSubDataARB"))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.LLOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBufferSubData", "(IJJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IJJJ)V".equals(descriptor)
                && ("glNamedBufferSubData".equals(name) || "nglNamedBufferSubData".equals(name))) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.LLOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glNamedBufferSubData", "(IJJJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("(IJJI)V".equals(descriptor)
                && ("glBufferStorage".equals(name) || "nglBufferStorage".equals(name)
                        || "glNamedBufferData".equals(name) || "nglNamedBufferData".equals(name)
                        || "glNamedBufferStorage".equals(name) || "nglNamedBufferStorage".equals(name))) {
            boolean named = name.endsWith("NamedBufferData") || name.endsWith("NamedBufferStorage");
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.ILOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    named ? "glNamedBufferData" : "glBufferStorage", "(IJJI)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glBindVertexArray".equals(name) || "nglBindVertexArray".equals(name))
                && "(I)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBindVertexArray", "(I)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // The rest of the display-list surface. These were only in the stub's dispatch table, which a transformed
        // native never reaches: a mod's call was a bare return, so the delete notification and the glCallLists
        // replay written there could not run.
        if (("glListBase".equals(name) || "nglListBase".equals(name)) && "(I)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glListBase", "(I)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        return false;
    }

    private static boolean emitVoidDisplayListAndVertexArrayRoutes(MethodVisitor method, String name,
            String descriptor) {
        if (("glCallLists".equals(name) || "nglCallLists".equals(name)) && "(IIJ)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glCallLists", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glDeleteLists".equals(name) || "nglDeleteLists".equals(name)) && "(II)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDeleteLists", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // Pixel-store state: the upload conversion reads the captured rows with the alignment/skip the caller set.
        // Without this route none of it was ever recorded - the stub's handler sat behind a dispatch path a
        // transformed native never takes.
        if (("glPixelStorei".equals(name) || "nglPixelStorei".equals(name)) && "(II)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glPixelStorei", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glPixelStoref".equals(name) || "nglPixelStoref".equals(name)) && "(IF)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.FLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glPixelStoref", "(IF)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glGetLightfv".equals(name) || "nglGetLightfv".equals(name)) && "(IIJ)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetLightfv", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // Raw light parameters: the same position/diffuse/ambient the GlStateManager mixin mirrors.
        if (("glLightfv".equals(name) || "nglLightfv".equals(name)) && "(IIJ)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glLightfv", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glLightModelfv".equals(name) || "nglLightModelfv".equals(name)) && "(IJ)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glLightModelfv", "(IJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // Raw pointer-form light/material parameters: the int/float buffer seats in GLSMLighting
        // already exist; only these ngl* spellings were dropped as no-ops (e105 census).
        if (("glLightiv".equals(name) || "nglLightiv".equals(name)) && "(IIJ)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glLightiv", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glLightModeliv".equals(name) || "nglLightModeliv".equals(name)) && "(IJ)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glLightModeliv", "(IJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glMaterialfv".equals(name) || "nglMaterialfv".equals(name)) && "(IIJ)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glMaterialfv", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glMaterialiv".equals(name) || "nglMaterialiv".equals(name)) && "(IIJ)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glMaterialiv", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // Raw fog parameters: absolute setters, routed to the same fog record the GlStateManager mixin feeds.
        if (("glFogf".equals(name) || "nglFogf".equals(name)) && "(IF)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.FLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glFogf", "(IF)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glFogi".equals(name) || "nglFogi".equals(name)) && "(II)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glFogi", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glFogfv".equals(name) || "nglFogfv".equals(name)) && "(IJ)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glFogfv", "(IJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if (("glFogiv".equals(name) || "nglFogiv".equals(name)) && "(IJ)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glFogiv", "(IJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("glNewList".equals(name) || "nglNewList".equals(name)) {
            // (II)V - the natives are static, so the arguments are at slots 0 and 1.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glNewList", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("glEndList".equals(name) || "nglEndList".equals(name)) {
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glEndList", "()V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("glCallList".equals(name) || "nglCallList".equals(name)) {
            // (I)V
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glCallList", "(I)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // Texture parameters. Vanilla sets them through GlStateManager
        // (TextureUtil.glTexParameteri(3553, MIN/MAG_FILTER/MAX_LEVEL/WRAP, ...) - the sources' own lines 215-264),
        // so without this case they land in the zero-writer below and the stub records none of them. That is
        // measured in the picture: the registry asks textureParameterRecorded(texture, MIN/MAG_FILTER) and falls
        // back to inferring the filter from the upload's shape, which answers LINEAR for the whole-image upload an
        // item texture is - so a magnified GUI item is blurred, the user report's "item resolution is a little
        // low". Both spellings, as for glGenLists above: LWJGL3 keeps glTexParameteri as a wrapper over
        // nglTexParameteri, and whichever the transformer sees is the one rewritten.
        // Texture copies. The main menu's panorama is built by copying the framebuffer into its own 256x256
        // texture and blurring it (GuiMainMenu.renderSkybox -> rotateAndBlurSkybox -> glCopyTexSubImage2D), and the
        // stub's SEM_COPY_TEX_* case is what serves that copy through the frame target. Without this route the call
        // lands in the zero-writer below and the copy never happens: measured on leg gv-cohort-gui-menu
        // (-Dfacet.validation.menuHoldTicks=200), no FACET_TEX_COPY_SERVED line, textureCopiesServed=0, and the
        // panorama's own 256x256 texture rejected as "no game pixels, nothing announced a write into it".
        if ("glCopyTexSubImage2D".equals(name) || "nglCopyTexSubImage2D".equals(name)) {
            // (IIIIIIII)V - the natives are static, so the eight arguments are at slots 0..7.
            for (int slot = 0; slot < 8; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glCopyTexSubImage2D", "(IIIIIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("glCopyTexImage2D".equals(name) || "nglCopyTexImage2D".equals(name)) {
            for (int slot = 0; slot < 8; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glCopyTexImage2D", "(IIIIIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // Texture-to-texture copies. FoamFix's fast animation path (txFasterAnimation=2) copies the current
        // frame from its own frame-strip texture into the atlas level every tick through
        // ARBCopyImage.glCopyImageSubData; both textures are captured uploads in the stub, so the stub
        // serves the copy from its records. Without this route the call lands in the zero-writer below and
        // the atlas keeps its first frame forever - water, lava and fire freeze with no crash and no log
        // line. The descriptor guard keeps any same-named native of a different shape on the old path.
        if (("glCopyImageSubData".equals(name) || "nglCopyImageSubData".equals(name))
                && "(IIIIIIIIIIIIIII)V".equals(descriptor)) {
            // (IIIIIIIIIIIIIII)V - the natives are static, so the fifteen arguments are at slots 0..14.
            for (int slot = 0; slot < 15; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glCopyImageSubData", "(IIIIIIIIIIIIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // glReadPixels is the readback half of the same framebuffer contract the copies serve: a mod reads the
        // bound read framebuffer's pixels into a client buffer (ScreenShotHelper's screenshots, the validation
        // fixture's format-2 readback). Without the route it lands in the zero-writer below and every caller's
        // buffer stays zeroed - measured as the fixture's all-zero pixel checks in leg fbo-read-amd.
        if (("glReadPixels".equals(name) || "nglReadPixels".equals(name))
                && descriptor.startsWith("(IIIIIIJ)")) {
            // (IIIIIIJ)V - x, y, width, height, format, type, pixels address. The descriptor guard keeps the
            // ByteBuffer wrapper (IIIIIILjava/nio/ByteBuffer)V out: it calls this form, so the address route
            // serves both spellings and a buffer argument never reaches an LLOAD slot.
            for (int slot = 0; slot < 6; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitVarInsn(Opcodes.LLOAD, 6);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glReadPixels", "(IIIIIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("nglGetTexImage".equals(name) && descriptor.equals("(IIIIJ)V")) {
            // The screenshot's read: target, level, format, type, pixels address. Served from the mirror of the
            // bound texture. This is the native LWJGL method, so the buffer form never appears here - the game's
            // own IntBuffer call is inside GL11, which forwards to this native, and this is the native the
            // transformer replaces.
            for (int slot = 0; slot < 4; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitVarInsn(Opcodes.LLOAD, 4);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glGetTexImage", "(IIIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // The client-array/VBO draw family. VertexBuffer.bindBuffer/glVertexPointer/glDrawArrays is how the sky
        // dome, the stars, the horizon plane and Forge's CloudRenderer draw; the stub decodes that shape, and
        // without this route the calls were no-ops (leg gv-cohort-cloud2's census: glDrawArrays=6220,
        // nglVertexPointer=5332, glEnableClientState=7117, glBindBuffer=12474 - and no cloud pixel in the frame).
        if ("glDrawArrays".equals(name) || "nglDrawArrays".equals(name)) {
            // (III)V
            for (int slot = 0; slot < 3; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDrawArrays", "(III)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // The ARB spellings are what the lwjglx-era mods carry; the ARB entry points are their own natives.
        if ("glBindBuffer".equals(name) || "nglBindBuffer".equals(name)
                || name.endsWith("glBindBufferARB")) {
            // (II)V
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBindBuffer", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("glEnable".equals(name) || "nglEnable".equals(name)
                || "glDisable".equals(name) || "nglDisable".equals(name)
                || "glEnableClientState".equals(name) || "nglEnableClientState".equals(name)
                || "glDisableClientState".equals(name) || "nglDisableClientState".equals(name)) {
            // (I)V
            boolean enable = name.startsWith("glEnable") || name.startsWith("nglEnable");
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    enable ? "glEnableClientState" : "glDisableClientState", "(I)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("nglVertexPointer".equals(name) || "glVertexPointer".equals(name)) {
            // (IIIJ)V - the last argument is the pointer or the VBO offset, a 64-bit value.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glVertexPointer", "(IIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("nglTexCoordPointer".equals(name) || "glTexCoordPointer".equals(name)) {
            // (IIIJ)V - size, type, stride, pointer. The stride-48 client-array draw (Immersive Railroading's OBJ
            // binding) sets its texture coordinates through this native, and without the route the stub's split
            // arrays stayed zero and the draw was refused for a layout it could have repacked.
            for (int slot = 0; slot < 3; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexCoordPointer", "(IIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("nglColorPointer".equals(name) || "glColorPointer".equals(name)) {
            // (IIIJ)V - size, type, stride, pointer.
            for (int slot = 0; slot < 3; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glColorPointer", "(IIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("nglNormalPointer".equals(name) || "glNormalPointer".equals(name)) {
            // (IIJ)V - type, stride, pointer.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glNormalPointer", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        return false;
    }

    private static boolean emitVoidClientStateAndFramebufferRoutes(MethodVisitor method, String name,
            String descriptor) {
        if ("nglEdgeFlagPointer".equals(name) || "glEdgeFlagPointer".equals(name)) {
            // (IJ)V - stride, pointer. The edge-flag/secondary-colour/fog-coordinate split arrays had
            // GLSM seats and capture cases but no raw route, so a mod binding them straight through
            // GL11/GL14 left the split-array records at their defaults and the draw read stale arrays.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glEdgeFlagPointer", "(IJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("nglSecondaryColorPointer".equals(name) || "glSecondaryColorPointer".equals(name)) {
            // (IIIJ)V - size, type, stride, pointer.
            for (int slot = 0; slot < 3; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glSecondaryColorPointer", "(IIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("nglFogCoordPointer".equals(name) || "glFogCoordPointer".equals(name)) {
            // (IIJ)V - type, stride, pointer.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glFogCoordPointer", "(IIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("glFramebufferTexture2D".equals(name) || "nglFramebufferTexture2D".equals(name)) {
            // (IIIII)V - target, attachment, textarget, texture, level.
            for (int slot = 0; slot < 5; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glFramebufferTexture2D", "(IIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        // The rest of the framebuffer attachment/blit family (e174 census): only the 2D
        // spelling above was routed, so layered/1D/3D attachments, renderbuffer attachments
        // and blits between a mod's own framebuffers fell into the counted fallback.
        if ("glFramebufferTexture".equals(name) || "nglFramebufferTexture".equals(name)
                || "glFramebufferRenderbuffer".equals(name) || "nglFramebufferRenderbuffer".equals(name)) {
            // (IIII)V - target, attachment, texture/renderbuffertarget, level/renderbuffer.
            for (int slot = 0; slot < 4; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    name.startsWith("ngl") ? name.substring(1) : name, "(IIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("glFramebufferTexture1D".equals(name) || "nglFramebufferTexture1D".equals(name)
                || "glFramebufferTextureLayer".equals(name) || "nglFramebufferTextureLayer".equals(name)
                || "glFramebufferTextureFace".equals(name) || "nglFramebufferTextureFace".equals(name)) {
            // (IIIII)V - target, attachment, textarget/texture, texture/level, level/layer/face.
            for (int slot = 0; slot < 5; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    name.startsWith("ngl") ? name.substring(1) : name, "(IIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("glFramebufferTexture3D".equals(name) || "nglFramebufferTexture3D".equals(name)) {
            // (IIIIII)V - target, attachment, textarget, texture, level, zoffset.
            for (int slot = 0; slot < 6; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glFramebufferTexture3D", "(IIIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("glBlitFramebuffer".equals(name) || "nglBlitFramebuffer".equals(name)) {
            // (IIIIIIIIII)V - src/dst rects, mask, filter.
            for (int slot = 0; slot < 10; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBlitFramebuffer", "(IIIIIIIIII)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("glBindFramebuffer".equals(name) || "nglBindFramebuffer".equals(name)) {
            // (II)V - target, framebuffer.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBindFramebuffer", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("nglTexImage2D".equals(name) || "glTexImage2D".equals(name)) {
            // (IIIIIIIIJ)V - target, level, internal, width, height, border, format, type, pixels.
            for (int slot = 0; slot < 8; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitVarInsn(Opcodes.LLOAD, 8);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexImage2D", "(IIIIIIIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("nglTexSubImage2D".equals(name) || "glTexSubImage2D".equals(name)) {
            // (IIIIIIIIJ)V - target, level, xoffset, yoffset, width, height, format, type, pixels.
            for (int slot = 0; slot < 8; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitVarInsn(Opcodes.LLOAD, 8);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexSubImage2D", "(IIIIIIIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("nglCompressedTexImage2D".equals(name) || "glCompressedTexImage2D".equals(name)) {
            // (IIIIIIIJ)V - target, level, internal, width, height, border, imageSize, data. The capture
            // store's compressedTexImage receiver takes exactly this tuple: it records the level extent
            // and counts the payload unconverted. The sub-image spelling has no such receiver (its
            // slots are offsets, not an extent) and stays on the counted fallback rather than being
            // filed under a wrong extent.
            for (int slot = 0; slot < 7; slot++) {
                method.visitVarInsn(Opcodes.ILOAD, slot);
            }
            method.visitVarInsn(Opcodes.LLOAD, 7);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glCompressedTexImage2D", "(IIIIIIIJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("nglBufferData".equals(name) || "glBufferData".equals(name)
                || name.endsWith("glBufferDataARB")) {
            // (IJJI)V - target, size, data address, usage.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitVarInsn(Opcodes.LLOAD, 3);
            method.visitVarInsn(Opcodes.ILOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBufferData", "(IJJI)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("glTexParameteri".equals(name) || "nglTexParameteri".equals(name)) {
            // (III)V - the natives are static, so the arguments are at slots 0, 1 and 2.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glTexParameteri", "(III)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("glBindTexture".equals(name) || "nglBindTexture".equals(name)) {
            // (II)V - target, name. Dropped entirely before the route existed: a mod's raw GL11.glBindTexture
            // left no record anywhere, so its upload was filed under the game's last binding and the name it
            // meant was refused "no mirror" - the E2E pack's texture=506 case (the renderer's own white
            // texture is created with the same direct call).
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.ILOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glBindTexture", "(II)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("glActiveTexture".equals(name) || "nglActiveTexture".equals(name)
                || name.endsWith("glActiveTextureARB")) {
            // (I)V - the unit enum; the stub records it so the unit-keyed binding map answers the right slot.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glActiveTexture", "(I)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("nglDeleteTextures".equals(name) || "glDeleteTextures".equals(name)) {
            // (IJ)V - count, names pointer; deleting without the route left stale captures a reallocated name
            // would read as its own pixels.
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDeleteTextures", "(IJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        if ("nglDeleteFramebuffers".equals(name) && "(IJ)V".equals(descriptor)) {
            method.visitVarInsn(Opcodes.ILOAD, 0);
            method.visitVarInsn(Opcodes.LLOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, "org/soutalab/facet/core/FacetGllessHint",
                    "glDeleteFramebuffers", "(IJ)V", false);
            method.visitInsn(Opcodes.RETURN);
            return true;
        }
        return false;
    }

    /** {@return the local-variable slot of the last argument of a static method's descriptor} */
    private static int lastArgumentSlot(String descriptor) {
        int slot = 0;
        int index = 1;
        int last = 0;
        while (descriptor.charAt(index) != ')') {
            last = slot;
            char type = descriptor.charAt(index);
            switch (type) {
                case 'J':
                case 'D':
                    slot += 2;
                    index += 1;
                    break;
                case 'L':
                    slot += 1;
                    index = descriptor.indexOf(';', index) + 1;
                    break;
                case '[':
                    slot += 1;
                    while (descriptor.charAt(index) == '[') {
                        index++;
                    }
                    if (descriptor.charAt(index) == 'L') {
                        index = descriptor.indexOf(';', index) + 1;
                    } else {
                        index++;
                    }
                    break;
                default:
                    slot += 1;
                    index += 1;
                    break;
            }
        }
        return last;
    }

    /** The argument slot count, needed because the rewritten method is not static-analysis computed. */
    private static int argumentSlots(int access, String descriptor) {
        int slots = (access & Opcodes.ACC_STATIC) == 0 ? 1 : 0;
        int index = 1;
        while (descriptor.charAt(index) != ')') {
            char type = descriptor.charAt(index);
            switch (type) {
                case 'J':
                case 'D':
                    // Two slots, one character: advancing by two characters walked past the ')' on any descriptor
                    // whose last argument is a long or a double - (D)V, (IJ)V, (IIIJ)V - and threw
                    // StringIndexOutOfBoundsException, which the caller's catch turned into "the original bytes keep
                    // LWJGL's behaviour". Measured on the real GL11C: every such method failed.
                    slots += 2;
                    index += 1;
                    break;
                case 'L':
                    slots += 1;
                    index = descriptor.indexOf(';', index) + 1;
                    break;
                case '[':
                    slots += 1;
                    while (descriptor.charAt(index) == '[') {
                        index++;
                    }
                    if (descriptor.charAt(index) == 'L') {
                        index = descriptor.indexOf(';', index) + 1;
                    } else {
                        index++;
                    }
                    break;
                default:
                    slots += 1;
                    index += 1;
                    break;
            }
        }
        return Math.max(slots, 1);
    }
}
