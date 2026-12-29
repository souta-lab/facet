package org.soutalab.facet.vulkan.shader;


import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jetbrains.annotations.Nullable;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.core.shader.PackDrawData;
import org.soutalab.facet.core.shader.PackExecutionPlan.PackUniformLayout;
import org.soutalab.facet.core.shader.PackImageNames;

/**
 * Lowers a mod's own legacy GLSL program (a vertex and a fragment source handed to {@code glShaderSource}) to Vulkan
 * GLSL 450, and describes the interface the native pass has to supply.
 * <p>
 * Why this exists: under GL-less a mod's {@code glCompileShader}/{@code glLinkProgram} reach the stub, which until now
 * recorded them as no-ops, so a batch drawn under the program could only be refused (goal.md, 2026-11-04). GTCEu's
 * bloom is the measured case: four programs bound from {@code Shaders.renderFullImageInFBO}, each a
 * {@code #version 120} full-screen pass. Unlike vanilla's post chain these programs are not a fixed set that can be
 * ported at build time, so they are translated when the mod links them.
 * <p>
 * What is lowered, and nothing more (a program outside this subset is reported, not guessed at):
 * <ul>
 * <li>{@code attribute} -> {@code layout(location=N) in}, N in declaration order; {@code varying} -> matched
 * {@code out}/{@code in} locations by name across the two stages. A varying the two stages declare with a
 * different type, array length or interpolation qualifier is a refusal: GL would fail the link, and lowering
 * both declarations as written would leave the fragment stage reading undefined values.</li>
 * <li>The modern spelling of the same interface (GLSL 330 / ES 3.00 sources, measured: GLSM's fixed-function
 * generator): a vertex {@code in} is an attribute, a vertex {@code out} / fragment {@code in} pair is a varying
 * matched by name, and a fragment {@code out} is a draw-buffer output. A {@code layout(location = N)} the source
 * already carries is kept - the mod's own vertex setup binds by it - and one stage's number binds the other; a
 * declaration with no number is given the next free location, so no user input/output reaches shaderc without
 * one (SPIR-V refuses it otherwise). Interpolation qualifiers ({@code flat} and peers) are carried through, as are
 * the {@code invariant}, {@code precise} and {@code sample} qualifiers on the same declarations: the qualifier
 * run ahead of the storage word is captured whole and re-emitted, so no qualifier token is left behind in the
 * body as a bare identifier ({@code invariant} is re-emitted on the output side only, the one seat Vulkan
 * GLSL allows it). A run this lowering cannot carry (on an attribute or a uniform, or a combination
 * GLSL does not allow) is a refusal naming the declaration.</li>
 * <li>A named interface block ({@code out VS_OUT { ... } vs_out;}) is flattened onto one varying per member,
 * named for the block ({@code VS_OUT_pos}) - the block name is the identity the two stages share, where the
 * instance names are stage-local (fp2's heightmap writes {@code vs_out} and reads {@code fs_in}). Member
 * accesses are rewritten onto the flattened names, a {@code location} on the block is the members' base
 * location and one on a member is that member's own, and the flattened members ride the same cross-stage
 * checks and location claims as scalar varyings. An instance used as a whole value, an explicit location on
 * an arrayed instance, an array member inside an arrayed instance, and an unsized instance array are
 * refusals, not guesses.</li>
 * <li>Every non-sampler {@code uniform} -> one std140 block, with the byte offset of each member, so the values
 * {@code glUniform*} recorded can be packed. A uniform declared with a constant initializer keeps that value
 * until first written (it is in {@link Result#uniformDefaults}); an initializer that is not a constant this
 * lowering evaluates is a refusal, not a silent drop of the declaration. The block travels as push constants while it fits the selected
 * device's {@code maxPushConstantsSize} ({@link ModPushConstantLimit}), and as a uniform buffer at set 0's
 * binding after the samplers and images when it does not - the limit is a property of the push route, not of
 * the block, so a program above it is lowered, not refused. Samplers -> combined image samplers at set 0,
 * bindings 0..n-1.</li>
 * <li>{@code gl_FragColor}/{@code gl_FragData[0]} -> an output at location 0; {@code gl_FragData[n]} -> an output
 * at location n, up to {@link #MAX_FRAG_OUTPUTS} draw buffers; the legacy texture calls
 * ({@code texture1D}/{@code texture2D}/{@code texture3D}/{@code textureCube}/{@code texture2DRect} and
 * their Proj, Lod, ProjLod and GradARB forms) -> the modern {@code texture} family. The legacy shadow
 * calls ({@code shadow1D}/{@code shadow2D}/{@code shadow2DRect} and their Proj, Lod, ProjLod and
 * GradARB forms) -> the modern comparison fetch wrapped back into the {@code vec4} the legacy call
 * answers with, and a shadow sampler type is carried as declared: whether the texture a binding resolves
 * to has a comparing sampler is a property of that texture, checked by the prepare path, not here.</li>
 * <li>On by default ({@code -Dfacet.vulkan.fractionalPowGuard=false} opts out): a {@code pow} whose
 * exponent is, as written, a positive fractional constant is routed through {@code facet_pow_guard},
 * which never calls {@code pow} on a non-positive base. Measured cause: BSL's light shafts reach
 * {@code pow(vl / 32, 0.25)} at exactly 0 - the value its own falloff clamp produces - and RADV's native
 * execution answers NaN over the anti-sun cone (wedge-16); the verification leg (item 684) measured the
 * cone NaN gone with the guard on and reproduced with it off, which is what flipped the default. With
 * the switch off the lowering is byte-for-byte what it was before the guard existed.</li>
 * <li>The fixed-function inputs mods still read: {@code gl_Vertex}, {@code gl_Color}, {@code gl_MultiTexCoord0},
 * {@code gl_ModelViewProjectionMatrix}, {@code gl_ModelViewMatrix}, {@code gl_ProjectionMatrix},
 * {@code gl_NormalScale}, {@code ftransform()}, and the {@code gl_TexCoord[0]}/{@code gl_FrontColor} varyings. They become ordinary
 * attributes, uniforms and varyings with {@code facet_} names, listed in the result like the mod's own.</li>
 * <li>Declarations inside preprocessor conditionals are extracted from the branch the source's own
 * {@code #define}s select: a declaration in a branch those defines certainly reject is not extracted (its text
 * stays in the body inside its conditional, where shaderc's preprocessor drops it), so the two spellings of one
 * name in exclusive branches - Complementary's {@code shadowtex0}, a plain sampler in the composite stage and a
 * shadow sampler elsewhere - no longer read as one name declared with two types. A condition the source's own
 * defines cannot decide keeps the extract-everything behaviour, collision refusal included.</li>
 * </ul>
 * The user {@code main} is renamed and called from a generated one, which is where the clip depth is remapped to
 * Vulkan's [0, 1]; y is left as GL has it, because the renderer keeps images in GL's row order.
 */
public final class ModGlslTranslator {

    /** A non-sampler uniform's place in the std140 block. */
    public record UniformMember(String name, String type, int arrayLength, int offset, int size) { }

    /** One member of a lowered struct type: its GLSL type, name and array length (0 = not an array). */
    private record StructMember(String type, String name, int arrayLength) { }

    /**
     * A global-scope struct definition extracted from a stage body on the direct route and
     * hoisted into the common header, so the packed loose-uniform block - which is emitted
     * BEFORE the body - can name the type. {@code text} is the definition's normalised
     * spelling, re-emitted verbatim in the header.
     */
    private record StructDef(String name, List<StructMember> members, String text) { }

    /** A struct type's std140 geometry: alignment, padded size, and each member's offset within it. */
    private record StructLayout(int align, int size, int[] memberOffsets) { }

    /**
     * A global struct definition: {@code struct Name { ... }}, an optional declarator run
     * (group 3 - a definition carrying one is outside the lowered shape and refuses), and
     * the closing semicolon. The member body excludes braces: GLSL does not nest a struct
     * definition inside another, so a body with a brace in it is not this shape at all.
     */
    private static final Pattern STRUCT_DEFINITION = Pattern.compile(
            "(?<![\\w.])struct\\s+(\\w+)\\s*\\{([^{}]*)\\}\\s*([^;]*);");
    /**
     * One struct member declaration: optional precision, type, and the declarator list
     * ({@code float a, b[2]} declares two members of the one type; each declarator is read
     * with {@link #DECLARATOR} after {@link #splitDeclarators}).
     */
    private static final Pattern STRUCT_MEMBER = Pattern.compile(
            "^\\s*(?:(?:lowp|mediump|highp)\\s+)?(\\w+)\\s+(.+)$", Pattern.DOTALL);

    /** The most leaf uniforms one struct-typed uniform may expand into in the reported interface. */
    private static final int MAX_STRUCT_LEAF_UNIFORMS = 4096;

    /** A sampler uniform, its Vulkan descriptor binding, and its initial GLSL 430 texture unit. */
    public record SamplerBinding(String name, String type, int binding, int initialUnit) {
        public SamplerBinding(String name, String type, int binding) {
            this(name, type, binding, 0);
        }
    }

    /**
     * A storage image of any graphics stage and the descriptor binding assigned after all
     * combined samplers. {@code format} is the source's own format qualifier (e.g.
     * {@code rgba8}), or null when it declared none: the qualifier is part of the image's
     * type in the compiled module - a storage image written without one does not compile -
     * so the lowering preserves it instead of refusing the declaration (C4-01).
     * {@code memoryQualifiers} is the source's memory-qualifier run ({@code writeonly} and
     * friends), or "": dropping it would silently widen the access the source declared.
     */
    public record ImageBinding(String name, String type, int binding,
                               @Nullable String format, String memoryQualifiers) {
        public ImageBinding(String name, String type, int binding) {
            this(name, type, binding, null, "");
        }
    }

    /** A vertex input and the location it was given. */
    public record Attribute(String name, String type, int location) { }

    /**
     * A uniform or buffer block the source declares as a block (not as loose uniforms). On
     * the guest routes the descriptor set and binding are the lowering's own assignment -
     * private allocation, always in set 0, in first-appearance order - and say nothing
     * about GL state: the GL binding point the source spelled in its layout is carried
     * separately as {@code declaredPoint} (per storage class: uniform points and buffer
     * points are separate index spaces in GL), or -1 when the source spelled none; that
     * point, not the descriptor seat, is what supply resolves the guest's buffers against.
     * On the pack route a spelled pair is a descriptor claim instead - pack sources are
     * written against Vulkan, and the pack's binding plan is built from the spelled
     * numbers (the terrain fetch ABI above all) - so the seat IS the spelled pair and
     * {@code declaredPoint} records the same spelling.
     */
    public record BlockBinding(String name, String storage, int set, int binding, int declaredPoint) { }

    /**
     * The lowered program, or why it could not be lowered. {@code geometry} is
     * the lowered geometry stage, or null when the program declares none.
     */
    public record Result(String vertex, String fragment, List<Attribute> attributes, List<UniformMember> uniforms,
                         int uniformBlockSize, List<SamplerBinding> samplers, List<ImageBinding> images, List<String> varyings,
                         int fragOutputCount, boolean uniformsViaBuffer, Map<String, float[]> uniformDefaults,
                         String failure, String regionOffsetMember, List<String> sharedPerFrameMembers,
                         List<UniformMember> extractedUniforms, List<BlockBinding> blocks,
                         @Nullable String geometry) {
        public boolean ok() {
            return this.failure == null;
        }
    }

    private static final Pattern VERSION = Pattern.compile("^\\s*#\\s*version[^\\n]*\\n?", Pattern.MULTILINE);
    private static final Pattern EXTENSION = Pattern.compile("^\\s*#\\s*extension[^\\n]*\\n?", Pattern.MULTILINE);
    private static final Pattern EXTENSION_DECLARATION = Pattern.compile(
            "^\\s*#\\s*extension\\s+(\\w+)\\s*:\\s*(enable|require|warn|disable)\\b", Pattern.MULTILINE);
    /**
     * The {@code #extension} names a source may carry through this lowering into the
     * {@code #version 450} output. Every other extension line is stripped, as it always
     * has been: desktop extensions whose features are core in 450 (the common pack
     * spelling) must not start failing shaderc, which does not know their names. These
     * three are the ones this codebase already emits for the same compiler elsewhere
     * (control-flow attributes for {@code [[dont_unroll]]}, samplerless texture
     * functions, formatless image load/store), so a source declaring one and using
     * what it enables is honoured instead of losing the declaration in {@link #strip}
     * and failing at shaderc with the body intact.
     */
    private static final java.util.Set<String> PASSTHROUGH_EXTENSIONS = java.util.Set.of(
            "GL_EXT_control_flow_attributes",
            "GL_EXT_samplerless_texture_functions",
            "GL_EXT_shader_image_load_formatted");

    /**
     * One layout qualifier value as written: a GLSL integer constant, so hex
     * ({@code 0x2}), octal ({@code 010} is 8) and the {@code u} suffix are
     * spellings of the same seat a decimal writes. Capturing only
     * {@code \d+} read {@code location = 0x2} as location 0 and
     * {@code binding = 010} as binding 10, silently seating the declaration
     * on a different attribute, output or descriptor than the source named.
     * {@link #layoutQualifierValue} reads the capture in its written radix.
     */
    private static final String LAYOUT_VALUE = "((?:0[xX][0-9a-fA-F]+|[0-9]+)[uU]?)";

    /**
     * A global declaration with a storage qualifier: optional layout, an optional qualifier run (group 2 -
     * {@code invariant}/{@code precise} and the interpolation qualifiers, {@code sample} included), qualifier,
     * optional precision,
     * type, declarators. A {@code location = N} inside the layout is captured (group 1): the modern spelling
     * ({@link #IO_DECLARATION}) already honours it, and dropping it here silently renumbered an explicitly laid
     * out attribute or varying by declaration order instead. The declarator part allows parentheses because a
     * uniform's initializer may be a constructor call ({@code uniform vec4 c = vec4(1.0);}): excluding them made
     * the whole declaration unparseable, so the uniform never reached the interface and its {@code glUniform*}
     * writes were dropped without a word. A storage qualifier cannot open a function definition, so the wider
     * span is safe. A memory-qualifier run between the storage qualifier and the type is captured too (group 4):
     * {@code uniform writeonly image2D x;} is the plain spelling of a write-only storage image, and without the
     * run the parse filed {@code writeonly} as the type and the image as an unknown uniform (C4-01). The run
     * accepts the {@code facet_r_} spellings too: the reserved-word rename runs before this parse and rewrites
     * the qualifier words themselves, and the stored form is normalised back to the source's own spelling.
     * The memory-qualifier run is captured on BOTH sides of the storage qualifier (groups 3 and 5): GLSL
     * leaves qualifier order free, and packs write the image seat both ways - {@code uniform writeonly
     * image2D} and {@code writeonly uniform uimage3D} (Complementary's voxelization images). Accepting only
     * the post-storage seat made the parse start at the {@code uniform} inside the other spelling, extracting
     * the declaration's tail and leaving the renamed qualifier token behind as a bare identifier.
     */
    private static final Pattern DECLARATION = Pattern.compile(
            "(?<![\\w.])(?:layout\\s*\\(([^)]*)\\)\\s*)?"
                    + "((?:(?:invariant|facet_r_precise|flat|smooth|noperspective|centroid|facet_r_sample)\\s+)*)"
                    + "((?:(?:(?:readonly|writeonly|coherent|volatile|restrict)"
                    + "|facet_r_(?:readonly|writeonly|coherent|volatile|restrict))\\s+)*)"
                    + "(attribute|varying|uniform)\\s+(?:(?:lowp|mediump|highp)\\s+)?"
                    + "((?:(?:(?:readonly|writeonly|coherent|volatile|restrict)"
                    + "|facet_r_(?:readonly|writeonly|coherent|volatile|restrict))\\s+)*)(\\w+)\\s+([^;{}]+);");
    private static final Pattern LAYOUT_LOCATION = Pattern.compile("\\blocation\\s*=\\s*" + LAYOUT_VALUE);
    /**
     * One declarator: name, an optional array bracket (group 2 - the size expression as written, empty
     * for the unsized form, null for no bracket) and an optional initializer. The bracket captures any
     * text up to its closing bracket, not just digits: {@code uniform float x[N];}, {@code x[N * 2]} and
     * {@code x[2 + 2]} are ordinary GLSL, and a digits-only capture made the whole declaration
     * unparseable. {@link #sizedArrayLength} evaluates the expression; what it cannot evaluate refuses
     * by name rather than filing the declaration under a guessed length.
     */
    private static final Pattern DECLARATOR = Pattern.compile(
            "^\\s*(\\w+)\\s*(?:\\[([^\\]]*)\\])?\\s*(?:=\\s*(.*))?$", Pattern.DOTALL);
    /**
     * A constant constructor initializer: a type name, an optional array size, and the argument text. The
     * bracket group also matches the unsized form {@code float[](...)} (group 2 is then empty, not null):
     * GLSL lets an array constructor omit the size and take it from the context, and a uniform declaration
     * supplies that context - Twilight Forest's aurora shader writes both of its blur tables that way, and
     * the sized-only pattern made the initializer unrecognisable before evaluation even saw it (item 726).
     */
    private static final Pattern CONSTRUCTOR_INITIALIZER = Pattern.compile(
            "(\\w+)\\s*(?:\\[\\s*(\\d*)\\s*\\])?\\s*\\((.*)\\)", Pattern.DOTALL);
    /**
     * One numeric literal of an initializer (a trailing {@code f} is GLSL's float suffix, a trailing
     * {@code lf}/{@code LF} its double suffix, which only a float form with a dot or an exponent may
     * carry, and a trailing {@code u} its unsigned suffix, which only an integer form - hex or plain
     * digits - may carry).
     */
    private static final Pattern NUMBER_LITERAL = Pattern.compile(
            "[+-]?(?:0[xX][0-9a-fA-F]+[uU]?|\\d+[uU]"
                    + "|(?:(?:\\d+\\.\\d*|\\.\\d+)(?:[eE][+-]?\\d+)?|\\d+[eE][+-]?\\d+)(?:lf|LF|[fF])?"
                    + "|\\d+[fF]?)");
    /**
     * A modern global input/output declaration: an optional {@code layout(... location = N ...)}, an optional
     * qualifier run (group 2, as on {@link #DECLARATION}), {@code in}/{@code out}, optional precision, type,
     * declarators. The declarator part
     * excludes bare parentheses, so a function parameter list ({@code const in float f}) can never match;
     * parentheses inside an array bracket are the size expression's own ({@code out float x[(N + 1) * 2];})
     * and are admitted there.
     */
    private static final Pattern IO_DECLARATION = Pattern.compile(
            "(?<![\\w.])(?:layout\\s*\\([^)]*?location\\s*=\\s*" + LAYOUT_VALUE + "[^)]*?\\)\\s*)?"
                    + "((?:(?:invariant|facet_r_precise|flat|smooth|noperspective|centroid|facet_r_sample)\\s+)*)"
                    + "(in|out)\\s+"
                    + "(?:(?:lowp|mediump|highp)\\s+)?(\\w+)\\s+((?:[^;{}()]|\\[[^\\]]*\\])+);");
    /**
     * A named interface block's head: an optional layout (a {@code location = N} inside it is the block's
     * base location, group 1), an optional qualifier run that applies to every member (group 2),
     * {@code in}/{@code out} (group 3), the block name (group 4) and the opening brace. Uniform and buffer
     * blocks are a different family (see {@code BLOCK_HEAD}) and do not match: their storage word is not in
     * this pattern's vocabulary. The two declaration patterns above cannot see this shape either - a block's
     * span is braces, which both declarator parts exclude by construction - so an unflattened block reached
     * shaderc with no location on any member and SPIR-V refused the program (fp2's heightmap, re-run #7).
     */
    private static final Pattern INTERFACE_BLOCK_HEAD = Pattern.compile(
            "(?<![\\w.])(?:layout\\s*\\((?:[^)]*?location\\s*=\\s*" + LAYOUT_VALUE + ")?[^)]*\\)\\s*)?"
                    + "((?:(?:invariant|facet_r_precise|flat|smooth|noperspective|centroid|facet_r_sample)\\s+)*)"
                    + "(in|out)\\s+(\\w+)\\s*\\{");
    /**
     * What follows an interface block's closing brace: an optional instance name (group 1), an optional
     * array bracket (group 2, its size in group 3 - empty for the unsized form) and the semicolon.
     */
    private static final Pattern INTERFACE_BLOCK_TAIL = Pattern.compile(
            "\\s*(\\w+)?\\s*(\\[([^\\]]*)\\])?\\s*;");
    /**
     * One member of an interface block: an optional layout (its {@code location = N} in group 1), an
     * optional qualifier run (group 2), an optional precision qualifier, the type (group 3) and
     * the declarators (group 4). The declarator part excludes braces, so a nested definition cannot parse
     * as a member.
     */
    private static final Pattern INTERFACE_BLOCK_MEMBER = Pattern.compile(
            "\\s*(?:layout\\s*\\((?:[^)]*?location\\s*=\\s*" + LAYOUT_VALUE + ")?[^)]*\\)\\s*)?"
                    + "((?:(?:invariant|facet_r_precise|flat|smooth|noperspective|centroid|facet_r_sample)\\s+)*)"
                    + "(?:(?:lowp|mediump|highp)\\s+)?"
                    + "(\\w+)\\s+([^;{}]+);");
    private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void)?\\s*\\)");
    private static final Pattern LAID_OUT_IMAGE = Pattern.compile(
            "layout\\s*\\(([^)]*)\\)\\s*"
                    + "(?:(?:(?:readonly|writeonly|coherent|volatile|restrict)"
                    + "|facet_r_(?:readonly|writeonly|coherent|volatile|restrict))\\s+)*"
                    + "uniform\\s+"
                    + "(?:(?:(?:readonly|writeonly|coherent|volatile|restrict)"
                    + "|facet_r_(?:readonly|writeonly|coherent|volatile|restrict))\\s+)*"
                    + "(?:[iu]?image\\w+)\\s+(\\w+)");
    private static final Pattern RESERVED_WORDS_PATTERN = Pattern.compile(
            "\\b(?:texture|sample|sampler|buffer|shared|input|output|filter|image|active|common|partition|patch|"
                    + "resource|subroutine|precise|coherent|restrict|readonly|writeonly|superp)\\b");
    /** The same list for a source of the modern dialect ({@code #version} 300+): there {@code texture} is the
     * built-in function the source is calling, not a name it chose, so it is not renamed. */
    private static final Pattern RESERVED_WORDS_MODERN_PATTERN = Pattern.compile(
            "\\b(?:sample|sampler|buffer|shared|input|output|filter|image|active|common|partition|patch|"
                    + "resource|subroutine|precise|coherent|restrict|readonly|writeonly|superp)\\b");
    private static final Pattern VERSION_NUMBER = Pattern.compile("^\\s*#\\s*version\\s+(\\d+)", Pattern.MULTILINE);
    private static final Pattern FRAG_COLOR_PATTERN = Pattern.compile("\\bgl_FragColor\\b");
    private static final Pattern FRAG_DATA0_PATTERN = Pattern.compile("\\bgl_FragData\\s*\\[\\s*0\\s*\\]");
    // The index is a GLSL integer constant, so it takes the layout-value spellings ({@link #LAYOUT_VALUE}):
    // hex, octal, a u suffix and plain leading zeros. Capturing only \d+ and echoing the capture into the
    // lowered name wrote gl_FragData[01] to an undeclared facet_FragData01 (the declaration is emitted under
    // the parsed index), gl_FragData[00] likewise instead of facet_FragColor, and refused the constant
    // spellings gl_FragData[0x1] / gl_FragData[1u] as a non-constant index.
    private static final Pattern FRAG_DATA_PATTERN =
            Pattern.compile("\\bgl_FragData\\s*\\[\\s*" + LAYOUT_VALUE + "\\s*\\]");
    /** The draw buffers lowered to fragment outputs; Iris's own ceiling, and the mod pipeline's attachment ledger. */
    static final int MAX_FRAG_OUTPUTS = 8;
    private static final Pattern FTRANSFORM_PATTERN = Pattern.compile("\\bftransform\\s*\\(\\s*\\)");
    private static final Pattern TEXCOORD_BAD_PATTERN = Pattern.compile("(?s).*\\bgl_TexCoord\\s*\\[\\s*[1-9].*");
    private static final Pattern TEXCOORD0_PATTERN = Pattern.compile("\\bgl_TexCoord\\s*\\[\\s*0\\s*\\]");
    private static final Pattern GL_LEFTOVER_PATTERN = Pattern.compile(
            "\\bgl_(?!Position\\b|FragColor\\b|FragData\\b|FragCoord\\b|FragDepth\\b|FrontFacing\\b|PointSize\\b|PointCoord\\b|ClipDistance\\b|PrimitiveID\\b|Layer\\b|VertexIndex\\b|InstanceIndex\\b)(\\w+)");
    private static final Pattern GL_VERTEX_ID_PATTERN = Pattern.compile("\\bgl_VertexID\\b");
    private static final Pattern GL_INSTANCE_ID_PATTERN = Pattern.compile("\\bgl_InstanceID\\b");
    private static final Pattern GL_VERTEX_PATTERN = Pattern.compile("\\bgl_Vertex\\b");
    private static final Pattern GL_COLOR_PATTERN = Pattern.compile("\\bgl_Color\\b");
    private static final Pattern GL_MULTI_TEXCOORD0_PATTERN = Pattern.compile("\\bgl_MultiTexCoord0\\b");
    private static final Pattern GL_FRONT_COLOR_PATTERN = Pattern.compile("\\bgl_FrontColor\\b");
    private static final Pattern GL_MVP_PATTERN = Pattern.compile("\\bgl_ModelViewProjectionMatrix\\b");
    private static final Pattern GL_MV_PATTERN = Pattern.compile("\\bgl_ModelViewMatrix\\b");
    private static final Pattern GL_PROJ_PATTERN = Pattern.compile("\\bgl_ProjectionMatrix\\b");
    private static final Pattern GL_NORMAL_SCALE_PATTERN = Pattern.compile("\\bgl_NormalScale\\b");
    /**
     * The standard per-frame matrix names whose supplied form is a canonical {@code gbuffer*}
     * name: the frame packer registers writers under the canonical spellings only (the
     * {@code gbuffer*} set every Iris program declares), so a referenced-but-undeclared bare
     * name is aliased to its canonical counterpart at the declaration-supply seat below -
     * the reference is rewritten and the member, when one is needed, is injected under the
     * canonical name, where the registered writer's value lands. The remaining standard
     * names (textureMatrix, normalMatrix, cameraUp) have no canonical counterpart in the
     * registered set and keep the plain declaration supply.
     */
    private static final Map<String, String> PER_FRAME_NAME_ALIASES = Map.of(
            "modelViewMatrix", "gbufferModelView",
            "modelViewMatrixInverse", "gbufferModelViewInverse",
            "projectionMatrix", "gbufferProjection",
            "projectionMatrixInverse", "gbufferProjectionInverse");
    // The legacy texture calls, GLSL 1.20's table plus ARB_shader_texture_lod's GradARB forms and
    // ARB_texture_rectangle's rectangle forms. Every one is a name-only rewrite: the modern call
    // takes the same sampler, coordinate and bias/lod/derivative arguments at the same widths, so
    // only the name changes (Proj -> textureProj, Lod -> textureLod, ProjLod -> textureProjLod,
    // GradARB -> textureGrad, ProjGradARB -> textureProjGrad, the plain forms -> texture).
    private static final Pattern TEX1D_PROJ_LOD_PATTERN = Pattern.compile("\\btexture1DProjLod\\s*\\(");
    private static final Pattern TEX1D_LOD_PATTERN = Pattern.compile("\\btexture1DLod\\s*\\(");
    private static final Pattern TEX1D_PROJ_GRAD_ARB_PATTERN =
            Pattern.compile("\\btexture1DProjGradARB\\s*\\(");
    private static final Pattern TEX1D_GRAD_ARB_PATTERN = Pattern.compile("\\btexture1DGradARB\\s*\\(");
    private static final Pattern TEX1D_PROJ_PATTERN = Pattern.compile("\\btexture1DProj\\s*\\(");
    private static final Pattern TEX1D_PATTERN = Pattern.compile("\\btexture1D\\s*\\(");
    private static final Pattern TEX2D_PROJ_LOD_PATTERN = Pattern.compile("\\btexture2DProjLod\\s*\\(");
    private static final Pattern TEX2D_PROJ_GRAD_ARB_PATTERN =
            Pattern.compile("\\btexture2DProjGradARB\\s*\\(");
    private static final Pattern TEX2D_PROJ_PATTERN = Pattern.compile("\\btexture2DProj\\s*\\(");
    private static final Pattern TEX2D_LOD_PATTERN = Pattern.compile("\\btexture2DLod\\s*\\(");
    private static final Pattern TEX2D_GRAD_ARB_PATTERN = Pattern.compile("\\btexture2DGradARB\\s*\\(");
    private static final Pattern TEX2D_RECT_PROJ_GRAD_ARB_PATTERN =
            Pattern.compile("\\btexture2DRectProjGradARB\\s*\\(");
    private static final Pattern TEX2D_RECT_GRAD_ARB_PATTERN =
            Pattern.compile("\\btexture2DRectGradARB\\s*\\(");
    private static final Pattern TEX2D_RECT_PROJ_PATTERN = Pattern.compile("\\btexture2DRectProj\\s*\\(");
    private static final Pattern TEX2D_RECT_PATTERN = Pattern.compile("\\btexture2DRect\\s*\\(");
    private static final Pattern TEX2D_PATTERN = Pattern.compile("\\btexture2D\\s*\\(");
    private static final Pattern TEX3D_PROJ_LOD_PATTERN = Pattern.compile("\\btexture3DProjLod\\s*\\(");
    private static final Pattern TEX3D_LOD_PATTERN = Pattern.compile("\\btexture3DLod\\s*\\(");
    private static final Pattern TEX3D_PROJ_GRAD_ARB_PATTERN =
            Pattern.compile("\\btexture3DProjGradARB\\s*\\(");
    private static final Pattern TEX3D_GRAD_ARB_PATTERN = Pattern.compile("\\btexture3DGradARB\\s*\\(");
    private static final Pattern TEX3D_PROJ_PATTERN = Pattern.compile("\\btexture3DProj\\s*\\(");
    private static final Pattern TEX3D_PATTERN = Pattern.compile("\\btexture3D\\s*\\(");
    private static final Pattern TEXCUBE_LOD_PATTERN = Pattern.compile("\\btextureCubeLod\\s*\\(");
    private static final Pattern TEXCUBE_GRAD_ARB_PATTERN = Pattern.compile("\\btextureCubeGradARB\\s*\\(");
    private static final Pattern TEXCUBE_PATTERN = Pattern.compile("\\btextureCube\\s*\\(");
    /**
     * The legacy shadow-sampling calls: GLSL 1.20's table, ARB_texture_rectangle's rectangle forms and
     * ARB_shader_texture_lod's GradARB forms. GLSL 1.20 answers them with a {@code vec4} - the comparison
     * result in the first three components, 1.0 in the fourth - where the modern fetch on a shadow
     * sampler returns the comparison alone, so the lowering wraps the fetch: {@code shadow2D(s, c)} becomes
     * {@code vec4(vec3(texture(s, c)), 1.0)}, and the Proj, Lod, ProjLod, GradARB and ProjGradARB forms wrap
     * {@code textureProj}, {@code textureLod}, {@code textureProjLod}, {@code textureGrad} and
     * {@code textureProjGrad} the same way. The argument text carries over unchanged: the coordinate at the
     * width the modern signature takes (a {@code vec3} whose third component is the reference value - the
     * 1D forms' middle component ignored by both spellings - and a {@code vec4} divided through for Proj),
     * then the optional bias, the lod, or the two derivatives the form takes; the rectangle forms take no
     * bias, rectangle textures having no mipmaps for one to bias. A call whose argument list this lowering
     * cannot parse - it does not close, or its argument count is not the count its form takes - is refused
     * by name, not passed through to die at shader compilation as an unknown function.
     */
    private static final Pattern SHADOW_CALL_PATTERN = Pattern.compile(
            "\\b(shadow1DProjGradARB|shadow2DProjGradARB|shadow2DRectProjGradARB"
                    + "|shadow1DGradARB|shadow2DGradARB|shadow2DRectGradARB"
                    + "|shadow1DProjLod|shadow2DProjLod|shadow1DLod|shadow2DLod"
                    + "|shadow2DRectProj|shadow2DRect|shadow1DProj|shadow2DProj|shadow1D|shadow2D)\\s*\\(");
    /** A modern fetch on a possibly-shadow sampler: the name, then the opening parenthesis. */
    private static final Pattern MODERN_TEXTURE_CALL_PATTERN = Pattern.compile(
            "\\b(textureProjGrad|textureProjLod|textureGrad|textureProj|textureLod|texture)\\s*\\(");
    /** A call to the built-in {@code pow}: the name, then the opening parenthesis of its argument list. */
    private static final Pattern POW_CALL_PATTERN = Pattern.compile("(?<![\\w.])pow\\s*\\(");
    /** A vector constructor heading an exponent written as one call: the type name and the argument text. */
    private static final Pattern EXPONENT_CONSTRUCTOR = Pattern.compile("(vec[234])\\s*\\((.*)\\)",
            Pattern.DOTALL);
    /** A condition number's integer suffix run, dropped before the digits are read. */
    private static final Pattern CONDITION_NUMBER_SUFFIX = Pattern.compile("[uUlL]+$");
    /** The digits a hexadecimal condition number may carry after its {@code 0x}. */
    private static final Pattern CONDITION_HEX_DIGITS = Pattern.compile("[0-9a-fA-F]+");
    /** The digits a leading-zero (octal) condition number may carry. */
    private static final Pattern CONDITION_OCTAL_DIGITS = Pattern.compile("[0-7]+");
    /** The digits a decimal condition number or a leading-zero initializer may carry. */
    private static final Pattern CONDITION_DECIMAL_DIGITS = Pattern.compile("[0-9]+");
    /** A block comment inside interface-block member text, dropped for the agreement form. */
    private static final Pattern BLOCK_MEMBER_BLOCK_COMMENT = Pattern.compile("(?s)/\\*.*?\\*/");
    /** A line comment inside interface-block member text, dropped for the agreement form. */
    private static final Pattern BLOCK_MEMBER_LINE_COMMENT = Pattern.compile("//[^\\n]*");
    /** A whitespace run inside interface-block member text, collapsed for the agreement form. */
    private static final Pattern BLOCK_MEMBER_WHITESPACE = Pattern.compile("\\s+");
    /** A float literal's suffix, dropped before the digits are read as a double. */
    private static final Pattern FLOAT_LITERAL_SUFFIX = Pattern.compile("(?:lf|LF|[fF])$");

    private ModGlslTranslator() {
    }

    /**
     * One parsed global declaration. {@code explicitLocation} is the source's own {@code layout(location = N)},
     * or -1 when it declared none; {@code interpolation} is its normalised qualifier run ({@code invariant},
     * {@code precise} and the interpolation qualifiers in canonical order), or "";
     * {@code memoryQualifiers} is its memory-qualifier run ({@code writeonly} and friends), or "" - only the
     * legacy-spelling parse captures it, and only image declarations consume it.
     * The qualifier vocabulary is the legacy one plus {@code fragout} for a fragment stage's own {@code out}:
     * modern spellings are mapped onto it at parse time (vertex {@code in} -> {@code attribute}, vertex
     * {@code out} / fragment {@code in} -> {@code varying}, fragment {@code out} -> {@code fragout}).
     */
    private record Declaration(String qualifier, String type, String name, int arrayLength, int explicitLocation,
                               String interpolation, String initializer, String memoryQualifiers, int explicitBinding) {
        Declaration(String qualifier, String type, String name, int arrayLength, int explicitLocation,
                    String interpolation, String initializer, String memoryQualifiers) {
            this(qualifier, type, name, arrayLength, explicitLocation, interpolation, initializer, memoryQualifiers, -1);
        }

        Declaration(String qualifier, String type, String name, int arrayLength, int explicitLocation,
                    String interpolation, String initializer) {
            this(qualifier, type, name, arrayLength, explicitLocation, interpolation, initializer, "", -1);
        }

        Declaration(String qualifier, String type, String name, int arrayLength) {
            this(qualifier, type, name, arrayLength, -1, "", null, "", -1);
        }
    }

    /** One member of an interface block as the source declares it, before flattening assigns it a name. */
    private record InterfaceMember(String type, String name, int arrayLength, int explicitLocation,
                                   String interpolation) { }

    /** A named interface block instance whose member accesses the flattening rewrites onto member names. */
    private record InterfaceInstance(String name, Map<String, String> flatNameByMember) { }

    /**
     * Lowers one program; a null vertex source means the program has no vertex shader and gets the fixed-function
     * one. Never throws: a source outside the subset comes back with {@link Result#failure}.
     */
    public static Result translate(String vertexSource, String fragmentSource) {
        return translate(vertexSource, fragmentSource, null, false, true, null, false, false, false);
    }

    /** Lane 3 always declares the std140 block at set 0, binding 0. */
    public static Result translateDirect(String vertexSource, String fragmentSource) {
        return translate(vertexSource, fragmentSource, null, true, false, null, false, true, false);
    }

    /**
     * As {@link #translateDirect(String, String)}, with the program's geometry stage.
     * The geometry lowering is route-independent - its inputs are the vertex stage's
     * outputs and its outputs the fragment stage's inputs, checked against the same
     * varying assignment the pair lowering already fixed - so the direct route lowers
     * it against the same un-extracted interface the pair sees. Only the GLSM stage-1
     * extraction route keeps refusing a geometry stage: the extraction rewrites the
     * interface into extra descriptors and has no geometry form.
     */
    public static Result translateDirect(String vertexSource, String fragmentSource,
                                         @Nullable String geometrySource) {
        return translate(vertexSource, fragmentSource, geometrySource, true, false, null, false, true, false);
    }

    /**
     * The shader-pack compiler's entry: same lowering as {@link #translate}, but WITHOUT the
     * GLSM stage-1 extraction. Extraction moves the region member and the per-frame members
     * out of the program's own block into two extra descriptors (the region SSBO after the
     * block, the shared per-frame block after that) - descriptors the pack route's binding
     * plan never declares and its executor never writes. On that route the extracted SPIR-V
     * references set-0 bindings that exist in no layout and no descriptor set: the leg-6
     * pack frames drew exactly that shape (VUID-vkCreateGraphicsPipelines-07988 naming the
     * undeclared bindings, VUID-vkCmdDrawIndirect-08114 at draw time) and the device was
     * lost seconds into the first presented pack frames
     * (PACK-DEVLOST-DIAGNOSIS-2026-11-30, finding F1). Until the pack plan and executor grow
     * the stage-1 declarations and writes, pack programs keep every uniform in the one
     * block the executor does supply.
     */
    public static Result translatePack(String vertexSource, String fragmentSource) {
        return translate(vertexSource, fragmentSource, null, false, false, null, true, false, false);
    }

    /** As {@link #translatePack(String, String)}, with the program's geometry stage. */
    public static Result translatePack(String vertexSource, String fragmentSource,
                                       @Nullable String geometrySource) {
        return translate(vertexSource, fragmentSource, geometrySource, false, false, null, true, false, false);
    }

    /**
     * The pack entry for the FINAL pass only (P21): the one pack program that renders into
     * the swapchain image, which - when the frame target is borrowed - is in display order
     * while every other pack target stays in GL order. Its fragment stage therefore takes
     * the branchless {@code facet_fragCoordY} injection (see {@code facet$injectFragCoordFlip});
     * every other pack program keeps the plain pack lowering, so no mid pass ever sees the
     * push constant or a flipped coordinate.
     */
    public static Result translatePackFinalPass(String vertexSource, String fragmentSource,
                                                @Nullable String geometrySource,
                                                @Nullable PackUniformLayout packLayout) {
        return translate(vertexSource, fragmentSource, geometrySource, false, false, packLayout, true, true, false, false);
    }

    /**
     * The pack entry for a RenderGraph-selected half-resolution fullscreen pass: injects the
     * branchless 8-byte {@code facet_fragCoordScaleBias} push constant at offset 0 whenever the
     * fragment stage reads {@code gl_FragCoord}, mapping half-res pixel centers to full-res texel
     * coordinates when executing at half resolution ({@code (2.0, 0.5)}) and remaining an identity
     * ({@code (1.0, 0.0)}) when executing at full resolution.
     */
    public static Result translatePackHalfResPass(String vertexSource, String fragmentSource,
                                                  @Nullable String geometrySource,
                                                  @Nullable PackUniformLayout packLayout) {
        return translate(vertexSource, fragmentSource, geometrySource, false, false, packLayout, true, false, false, true);
    }

    /**
     * The pack entry with the plan's uniform layout: the executor binds ONE buffer,
     * laid out by {@code Std140UniformPacker}, for every program of the pack, so the
     * block this lowering emits must BE that layout for the members the program
     * carries - the plan's offsets, in plan order, pinned with explicit
     * {@code layout(offset = ...)} qualifiers - instead of the declaration-order
     * packing the layout-free entry computes. Until the two agreed, a program read
     * other fields' bytes wherever its declaration order diverged from the plan's
     * registration order, and members the plan never registered (the
     * transformer-injected {@code iris_ProjectionMatrix} / {@code iris_ModelViewMatrix}
     * the fullscreen vertex transform reads) read unrelated matrices' fragments:
     * the G3 fidelity seat (G3-FIDELITY-SEAT-HUNT-2026-11-30). Every member must be
     * a plan field of the same std140 size; the pack compiler harvests all of the
     * pack's members into the plan before translating with it, so a miss here is a
     * compiler bug and fails the translation instead of shipping a shifted block.
     * The block size becomes the plan's, which also settles the route: the block
     * always travels as the bound buffer, never as push constants.
     */
    public static Result translatePack(String vertexSource, String fragmentSource,
                                       PackUniformLayout packLayout) {
        return translate(vertexSource, fragmentSource, null, false, false, packLayout, true, false, false);
    }

    /**
     * As {@link #translatePack(String, String, PackUniformLayout)}, with the
     * program's geometry stage: its declarations merge into the same interface
     * (one uniform block, one binding assignment), its inputs take the vertex
     * stage's output locations and its outputs the fragment stage's input
     * locations, so the three modules link by construction.
     */
    public static Result translatePack(String vertexSource, String fragmentSource,
                                       @Nullable String geometrySource, PackUniformLayout packLayout) {
        return translate(vertexSource, fragmentSource, geometrySource, false, false, packLayout, true, false, false);
    }

    /**
     * The pack entry for the Lane 2 catalog programs - the ones the frame's
     * windows draw per captured draw (pack conversion audit P0-4). On top of
     * the plain pack lowering, the per-draw supply takes its native form: the
     * eight {@link org.soutalab.facet.core.shader.PackDrawData} fields leave
     * the frame block (the block keeps the frame's values and the plan's
     * size; the fields' references are redirected at the draw's own record
     * by the defines in {@code PackDrawData.headerGlsl()}), the draw record
     * array's seat (set 0, binding 47) is reserved against pack-declared
     * blocks, and the atlas sampler - the one descriptor whose value is the
     * draw's own texture - is declared in set 1, the material set the
     * executor binds per texture. Every other pack program (terrain, the
     * fullscreen passes, the final) keeps the plain lowering: their values
     * are the frame's, and a draw record would be a lie there.
     */
    public static Result translatePackWindow(String vertexSource, String fragmentSource,
                                             @Nullable String geometrySource,
                                             PackUniformLayout packLayout) {
        return translate(vertexSource, fragmentSource, geometrySource, false, false,
                packLayout, true, false, true);
    }

    /** One block's member declarations, each pinned at its plan offset when a plan rides. */
    private static void appendBlockMembers(StringBuilder common, List<UniformMember> members,
                                           boolean pinPlanOffsets,
                                           Map<String, String> uniformBlockRenames) {
        for (UniformMember m : members) {
            common.append("    ");
            if (pinPlanOffsets) {
                // Pin the plan offset in the text itself: the compiled block then
                // carries the plan's offsets whatever order the members are in,
                // which the layout contract test reads back from the SPIR-V.
                common.append("layout(offset = ").append(m.offset).append(") ");
            }
            common.append(m.type).append(' ')
                    .append(uniformBlockRenames.getOrDefault(m.name(), glslName(m.name())))
                    .append(m.arrayLength > 0 ? "[" + m.arrayLength + "]" : "").append(";\n");
        }
    }

    /** The plan-agreed members minus the per-draw fields (the window partition, P0-4). */
    private static List<UniformMember> withoutDrawFields(List<UniformMember> members) {
        List<UniformMember> kept = new ArrayList<>(members.size());
        for (UniformMember member : members) {
            if (!PackDrawData.isDrawField(member.name())) {
                kept.add(member);
            }
        }
        return kept;
    }

    /**
     * The draw supply's header (P0-4): the record struct, the push draw
     * index and the record array, then the defines that turn every per-draw
     * field reference into a record read. A field the block-rename pass
     * claimed (its name collided with an in/out) has all its references
     * under the renamed spelling, so that spelling gets a define of its own.
     * Only the fields this program carries as uniform members
     * ({@code carriedDrawFields} - the ones the partition below removed from
     * its block) get a define: a field the program supplies itself (the
     * entity patcher localizes {@code currentRenderedItemId} into a plain
     * global assigned from the per-vertex attribute) keeps its own meaning,
     * and a whole-source define of its name would expand inside that
     * global's declaration and assignment instead.
     */
    private static void appendDrawSupplyHeader(StringBuilder common,
                                               Map<String, String> uniformBlockRenames,
                                               Set<String> carriedDrawFields) {
        Set<String> defined = new HashSet<>();
        for (String planName : carriedDrawFields) {
            if (!uniformBlockRenames.containsKey(planName)) {
                defined.add(planName);
            }
        }
        common.append(PackDrawData.headerGlsl(defined));
        for (PackDrawData.Field field : PackDrawData.FIELDS) {
            if (!carriedDrawFields.contains(field.planName())) {
                continue;
            }
            String renamed = uniformBlockRenames.get(field.planName());
            if (renamed != null) {
                common.append("#define ").append(renamed)
                        .append(" facetDrawData[facetDrawIndex].").append(field.member())
                        .append('\n');
            }
        }
    }

    /**
     * The converter's compute entry: lowers ONE compute stage under the direct route's
     * conventions - the packed loose-uniform block at set 0, binding 0, samplers and images
     * in set 1, and named blocks seated by {@link #assignBlockBindings} exactly as a graphics
     * stage's blocks are (the spelled GL binding point survives as the block's declared
     * point). The lowered source travels in {@link Result#vertex}; every graphics-only field
     * of the result is empty. Never throws, like the pair entries.
     * <p>
     * The single-stage shape is deliberately narrower than the pair lowering. A compute
     * stage has no attributes, no varyings and no fragment outputs, and its entry point
     * needs no wrapper (there is no clip depth to remap), so the user's {@code main} stays
     * the entry point and the {@code layout(local_size_...)} declaration - which matches
     * none of the declaration patterns - stays in the body where it belongs. The
     * fixed-function builtin lowering does not run: the legacy builtins it rewrites
     * (gl_ModelViewMatrix and friends) are vertex-stage state a compute stage cannot read
     * in GL either, so a source naming one is the compiler's own error, not a lowering.
     * Shared variables match no declaration pattern either and stay in the body.
     */
    public static Result translateComputeDirect(String computeSource) {
        try {
            return translateComputeOrThrow(computeSource);
        } catch (IllegalArgumentException outside) {
            return new Result(null, null, List.of(), List.of(), 0, List.of(), List.of(), List.of(), 0, false,
                    Map.of(), outside.getMessage(), null, List.of(), List.of(), List.of(), null);
        }
    }

    private static Result translateComputeOrThrow(String computeSource) {
        if (computeSource == null) {
            throw new IllegalArgumentException("a stage has no source");
        }
        computeSource = withoutNulTerminator(computeSource, "compute");
        String computeScan = commentBlanked(computeSource);
        String body = renameReserved(stripDirectives(computeScan), modernDialect(computeScan));
        body = renameBuiltinCollidingFunctions(body);
        // The compute entry is a direct route, so struct definitions are extracted and
        // hoisted exactly as on the direct pair route (see extractStructDefinitions).
        Map<String, StructDef> structDefs = new LinkedHashMap<>();
        body = extractStructDefinitions(body, structDefs, "compute");
        // A laid-out image's format qualifier rides the ImageBinding to the
        // re-declared header below (C4-01): the declaration is re-emitted
        // from the binding, so the format survives the trip instead of
        // refusing the program - a compute pass that names its output
        // image's format is the plain Iris spelling (shadowcomp writes
        // layout(rgba16f) uniform image2D ...), and refusing it left the
        // whole pack's compute passes unlowered.
        Map<String, String> imageFormats = imageFormatsOf(body);
        List<Declaration> decls = new ArrayList<>();
        body = removeDeclarations(body, decls, false);

        Map<String, Declaration> uniforms = new LinkedHashMap<>();
        for (Declaration d : decls) {
            if (!"uniform".equals(d.qualifier)) {
                continue;
            }
            Declaration seen = uniforms.putIfAbsent(d.name, d);
            if (seen != null && (!seen.type.equals(d.type) || seen.arrayLength != d.arrayLength)) {
                throw new IllegalArgumentException("uniform " + d.name + " is declared as " + seen.type + " and "
                        + d.type);
            }
        }
        // The packed block is emitted without an instance name, so its member names land
        // in the stage's global scope: a uniform whose name the stage also uses for a
        // non-uniform global would redefine that name, so it is emitted under an internal
        // name instead - the same collision the pair lowering renames around.
        java.util.Set<String> ioNames = new java.util.HashSet<>();
        for (Declaration d : decls) {
            if (!"uniform".equals(d.qualifier)) {
                ioNames.add(d.name);
            }
        }
        Map<String, String> uniformBlockRenames = new LinkedHashMap<>();
        for (Declaration d : uniforms.values()) {
            if (isSamplerType(d.type) || containsImageWord(d.type)
                    || !ioNames.contains(d.name)) {
                continue;
            }
            uniformBlockRenames.put(glName(d.name), "facet_u_" + d.name);
        }
        if (!uniformBlockRenames.isEmpty()) {
            body = renameUniformReferences(body, decls, uniformBlockRenames);
        }
        List<UniformMember> members = new ArrayList<>();
        List<UniformMember> reportedUniforms = new ArrayList<>();
        Map<String, float[]> uniformDefaults = new LinkedHashMap<>();
        List<SamplerBinding> samplers = new ArrayList<>();
        int offset = 0;
        for (Declaration d : uniforms.values()) {
            if (isSamplerType(d.type)) {
                if (d.arrayLength != 0) {
                    throw new IllegalArgumentException("sampler arrays are not lowered: " + d.name);
                }
                samplers.add(new SamplerBinding(glName(d.name), d.type, samplers.size(), Math.max(0, d.explicitBinding)));
                continue;
            }
            if (containsImageWord(d.type)) {
                if (!isStorageImageType(d.type)) {
                    throw new IllegalArgumentException("image uniform " + d.name + " has unsupported image type "
                            + d.type);
                }
                if (d.arrayLength != 0) {
                    throw new IllegalArgumentException("image uniform arrays are not lowered: " + d.name);
                }
                continue;
            }
            if (structDefs.containsKey(d.type) && d.initializer != null) {
                throw new IllegalArgumentException("struct uniform " + d.name
                        + " carries an initializer, which is not lowered");
            }
            int[] layout = std140(d.type, d.arrayLength, structDefs);
            offset = align(offset, layout[0]);
            UniformMember member = new UniformMember(glName(d.name), d.type, d.arrayLength, offset, layout[1]);
            members.add(member);
            reportMember(reportedUniforms, member, structDefs);
            if (d.initializer != null) {
                uniformDefaults.put(glName(d.name), constantInitializer(d));
            }
            offset += layout[1];
        }
        int blockSize = align(offset, 16);
        List<ImageBinding> images = new ArrayList<>();
        for (Declaration d : uniforms.values()) {
            if (isStorageImageType(d.type)) {
                images.add(new ImageBinding(glName(d.name), d.type, samplers.size() + images.size(),
                        imageFormats.get(d.name), d.memoryQualifiers));
            }
        }

        List<BlockBinding> blocks = new ArrayList<>();
        String[] blockStages = assignBlockBindings(body, "", true, samplers.size(), images.size(),
                true, false, false, false, false, blocks);
        body = blockStages[0];

        java.util.Set<String> shadowSamplers = new java.util.HashSet<>();
        for (Declaration d : uniforms.values()) {
            if (isSamplerType(d.type) && d.type.contains("Shadow")) {
                shadowSamplers.add(d.name);
            }
        }
        body = lowerTextureCalls(lowerModernShadowFetches(
                lowerShadowCalls(guardFractionalPow(body)), shadowSamplers));

        StringBuilder common = new StringBuilder();
        for (StructDef def : structDefs.values()) {
            common.append(def.text()).append('\n');
        }
        if (!members.isEmpty()) {
            common.append("layout(set = 0, binding = 0, std140) uniform FacetModUniforms {\n");
            for (UniformMember m : members) {
                common.append("    ").append(m.type).append(' ')
                        .append(uniformBlockRenames.getOrDefault(m.name(), glslName(m.name())))
                        .append(m.arrayLength > 0 ? "[" + m.arrayLength + "]" : "").append(";\n");
            }
            common.append("};\n");
        }
        for (SamplerBinding s : samplers) {
            common.append("layout(set = 1, binding = ").append(s.binding).append(") uniform ").append(s.type)
                    .append(' ').append(glslName(s.name)).append(";\n");
        }
        for (ImageBinding image : images) {
            common.append("layout(set = 1, binding = ").append(image.binding);
            if (image.format != null) {
                common.append(", ").append(image.format);
            }
            common.append(") uniform ");
            if (!image.memoryQualifiers.isEmpty()) {
                common.append(image.memoryQualifiers).append(' ');
            }
            common.append(image.type).append(' ').append(glslName(image.name)).append(";\n");
        }
        String lowered = "#version 450\n" + passthroughExtensions(computeSource, false) + common + body;
        return new Result(lowered, null, List.of(), Collections.unmodifiableList(reportedUniforms), blockSize,
                Collections.unmodifiableList(samplers), Collections.unmodifiableList(images),
                List.of(), 0, true, Collections.unmodifiableMap(uniformDefaults), null, null,
                List.of(), List.of(), Collections.unmodifiableList(blocks), null);
    }

    private static Result translate(String vertexSource, String fragmentSource,
                                    @Nullable String geometrySource, boolean direct,
                                    boolean extractShared, PackUniformLayout packLayout, boolean packRoute,
                                    boolean injectFragCoordYFlip, boolean windowSupply) {
        return translate(vertexSource, fragmentSource, geometrySource, direct, extractShared,
                packLayout, packRoute, injectFragCoordYFlip, windowSupply, false);
    }

    private static Result translate(String vertexSource, String fragmentSource,
                                    @Nullable String geometrySource, boolean direct,
                                    boolean extractShared, PackUniformLayout packLayout, boolean packRoute,
                                    boolean injectFragCoordYFlip, boolean windowSupply,
                                    boolean injectHalfResFragCoord) {
        try {
            return translateOrThrow(vertexSource, fragmentSource, geometrySource, direct, extractShared,
                    packLayout, packRoute, injectFragCoordYFlip, windowSupply, injectHalfResFragCoord);
        } catch (IllegalArgumentException outside) {
            return new Result(null, null, List.of(), List.of(), 0, List.of(), List.of(), List.of(), 0, false,
                    Map.of(), outside.getMessage(), null, List.of(), List.of(), List.of(), null);
        }
    }

    /**
     * The vertex stage a program without one runs: GL 2 lets a program attach only a fragment shader and keep the
     * fixed-function vertex path (measured: five of GTCEu's fragment programs read {@code gl_TexCoord[0]} and are
     * linked that way). Written in the same legacy dialect so it goes through the same lowering.
     */
    static final String FIXED_FUNCTION_VERTEX = """
            void main() {
                gl_Position = ftransform();
                gl_TexCoord[0] = gl_MultiTexCoord0;
                gl_FrontColor = gl_Color;
            }
            """;

    /**
     * A source may be NUL-terminated: GL's {@code length == NULL} form makes the driver stop at the terminator, and a
     * measured caller sends it (Iris's {@code GlShader}: {@code glShaderSource(handle, src + '\0')}). This lowering
     * appends its own entry point after the mod's body, which would leave that terminator mid-file, where glslang
     * refuses it as {@code '' : unexpected token} (item 371, Demonica's centerDepthSmooth program). Trailing
     * terminators are dropped; an interior one is a refusal naming the stage and the offset, not a silent splice.
     */
    private static String withoutNulTerminator(String source, String stage) {
        if (source == null) {
            // A missing stage is strip()'s refusal ("a stage has no source"), not this normalisation's.
            return null;
        }
        int end = source.length();
        while (end > 0 && source.charAt(end - 1) == '\u0000') {
            end--;
        }
        int interior = source.indexOf('\u0000');
        if (interior >= 0 && interior < end) {
            throw new IllegalArgumentException("the " + stage + " stage's source holds a NUL at offset " + interior
                    + " (a NUL is a terminator, not part of GLSL text)");
        }
        return source.substring(0, end);
    }

    private static Result translateOrThrow(String vertexSource, String fragmentSource,
                                           @Nullable String geometrySource, boolean direct,
                                           boolean extractShared, PackUniformLayout packLayout, boolean packRoute,
                                           boolean injectFragCoordYFlip, boolean windowSupply,
                                           boolean injectHalfResFragCoord) {
        if (vertexSource == null) {
            vertexSource = FIXED_FUNCTION_VERTEX;
        }
        if (geometrySource != null && extractShared) {
            // The GLSM stage-1 extraction has no geometry form: it rewrites
            // the interface into extra descriptors the geometry checks would
            // have to be made against, and no guest route that extracts ever
            // produced a geometry stage. Refuse the combination instead of
            // lowering a geometry stage against an interface the extraction
            // rewrote. The pack route and the direct (converter) route lower
            // geometry against the un-extracted interface below.
            throw new IllegalArgumentException(
                    "a geometry stage is not lowered on the stage-1 extraction route");
        }
        vertexSource = withoutNulTerminator(vertexSource, "vertex");
        fragmentSource = withoutNulTerminator(fragmentSource, "fragment");
        geometrySource = withoutNulTerminator(geometrySource, "geometry");
        String vertexScan = commentBlanked(vertexSource);
        String fragmentScan = commentBlanked(fragmentSource);
        String geometryScan = geometrySource == null ? null : commentBlanked(geometrySource);
        String vertex = renameReserved(stripDirectives(vertexScan), modernDialect(vertexScan));
        String fragment = renameReserved(stripDirectives(fragmentScan), modernDialect(fragmentScan));
        String geometry = geometrySource == null ? null
                : renameReserved(stripDirectives(geometryScan), modernDialect(geometryScan));
        vertex = renameBuiltinCollidingFunctions(vertex);
        fragment = renameBuiltinCollidingFunctions(fragment);
        if (geometry != null) {
            geometry = renameBuiltinCollidingFunctions(geometry);
        }
        // Struct-typed loose uniforms (Albedo's `uniform Light lights[100]`) lower only on
        // the direct route: their definitions are extracted from every stage body here and
        // hoisted into the common header the block is emitted from, and the layout walk
        // below resolves the type through them. On the pack route and the extraction route
        // the definitions stay in the body and a struct type keeps refusing in std140,
        // exactly as before - the pack plan has no leaf-expanded supply shape for them.
        Map<String, StructDef> structDefs = new LinkedHashMap<>();
        if (direct) {
            String[] bodies = extractStructDefinitions(vertex, fragment, geometry, structDefs);
            vertex = bodies[0];
            fragment = bodies[1];
            geometry = bodies[2];
        }
        // A laid-out image's format qualifier rides the ImageBinding to the
        // re-declared header below (C4-01), exactly as on the compute entry:
        // the declaration is re-emitted from the binding, so the format
        // survives instead of refusing the program.
        Map<String, String> imageFormats = imageFormatsOf(vertex, fragment, geometry);
        List<Declaration> vertexDecls = new ArrayList<>();
        List<Declaration> fragmentDecls = new ArrayList<>();
        List<Declaration> geometryDecls = new ArrayList<>();
        vertex = removeDeclarations(vertex, vertexDecls, true);
        fragment = removeDeclarations(fragment, fragmentDecls, false);
        if (geometry != null) {
            geometry = removeDeclarations(geometry, geometryDecls, STAGE_GEOMETRY);
        }

        // Fixed-function inputs become ordinary declarations, so everything below treats them like the mod's own.
        vertex = lowerBuiltins(vertex, vertexDecls, true);
        fragment = lowerBuiltins(fragment, fragmentDecls, false);
        if (geometry != null) {
            geometry = lowerGeometryBuiltins(geometry, geometryDecls);
            if (BLOCK_HEAD.matcher(geometry).find()) {
                // The block binding assignment runs over the vertex and
                // fragment bodies only; a block declared in the geometry stage
                // would reach shaderc with no seat. Loose uniforms - the pack
                // shape - merge into the shared block above instead.
                throw new IllegalArgumentException(
                        "a named uniform or buffer block in the geometry stage is not lowered");
            }
        }

        // gl_FragCoord needs no fix-up on the owned targets: this renderer keeps its own images in GL's row
        // order (row 0 at the bottom: the projection only has its depth remapped and viewports keep GL's y), so
        // Vulkan's upper-left origin counts the same rows GL's lower-left origin does. The borrowed present
        // image is the one exception - it is in display order - and the routes that can draw into it
        // (translateDirect, translatePackFinalPass) carry injectFragCoordYFlip, which rewrites the fragment
        // stage's window-coordinate reads branchlessly at assembly (facet$injectFragCoordFlip below).
        Map<String, Declaration> uniforms = new LinkedHashMap<>();
        for (List<Declaration> stage : List.of(vertexDecls, fragmentDecls, geometryDecls)) {
            for (Declaration d : stage) {
                if ("uniform".equals(d.qualifier)) {
                    mergeStageUniform(uniforms, d);
                }
            }
        }
        // The common block below is emitted without an instance name, so its member names land in the
        // global scope of BOTH stages. A uniform declared in one stage whose name another stage uses for a
        // varying (or either stage for an attribute / fragment output) therefore redefines that name in the
        // other stage's copy of the block - Twilight Forest's starburst and shield both declare
        // `uniform vec3 position` in the fragment stage while their shared vertex stage writes a
        // `varying vec3 position`, and glslang refuses the pair (item 726). Such a member is emitted under
        // an internal name instead; the reported interface (Result.uniforms, the defaults, the packing)
        // keeps the GL name, exactly as the reserved-word rename above does. References are rewritten only
        // in a stage that declares the uniform - in the other stage the name means the varying, and its
        // text is not touched.
        java.util.Set<String> ioNames = new java.util.HashSet<>();
        for (List<Declaration> stage : List.of(vertexDecls, fragmentDecls, geometryDecls)) {
            for (Declaration d : stage) {
                if (!"uniform".equals(d.qualifier)) {
                    ioNames.add(d.name);
                }
            }
        }
        // Keyed by the member's GL name; the value is the name the block and the declaring stages use.
        Map<String, String> uniformBlockRenames = new LinkedHashMap<>();
        for (Declaration d : uniforms.values()) {
            if (isSamplerType(d.type) || containsImageWord(d.type)
                    || !ioNames.contains(d.name)) {
                continue;
            }
            uniformBlockRenames.put(glName(d.name), "facet_u_" + d.name);
        }
        if (!uniformBlockRenames.isEmpty()) {
            vertex = renameUniformReferences(vertex, vertexDecls, uniformBlockRenames);
            fragment = renameUniformReferences(fragment, fragmentDecls, uniformBlockRenames);
            if (geometry != null) {
                geometry = renameUniformReferences(geometry, geometryDecls, uniformBlockRenames);
            }
        }
        List<UniformMember> members = new ArrayList<>();
        // The interface the supply side resolves against: identical to members except that a
        // struct-typed member is reported as its leaf expansion (lights[0].color and friends),
        // because a guest supplies a struct uniform leaf by leaf - Albedo resolves a location
        // per leaf name - and no single location names the whole struct. The block itself
        // keeps the one struct member; only the report expands. Struct types exist only on
        // the direct route (structDefs is empty elsewhere), where none of the passes below
        // re-seat members, so the expansion's offsets stay the block's offsets.
        List<UniformMember> reportedUniforms = new ArrayList<>();
        Map<String, float[]> uniformDefaults = new LinkedHashMap<>();
        List<SamplerBinding> samplers = new ArrayList<>();
        int offset = 0;
        for (Declaration d : uniforms.values()) {
            if (isSamplerType(d.type)) {
                if (d.arrayLength != 0) {
                    throw new IllegalArgumentException("sampler arrays are not lowered: " + d.name);
                }
                samplers.add(new SamplerBinding(glName(d.name), d.type, samplers.size(), Math.max(0, d.explicitBinding)));
                continue;
            }
            if (containsImageWord(d.type)) {
                if (!isImageType(d.type)) {
                    // The rectangle family is the one image shape with no Vulkan
                    // counterpart at all; anything else outside the family is a
                    // type this lowering does not know, named the same way.
                    throw new IllegalArgumentException(d.type.contains("Rect")
                            ? "image uniform " + d.name + " has rectangle image type " + d.type
                                    + ", which has no Vulkan counterpart"
                            : "image uniform " + d.name + " has unsupported image type " + d.type);
                }
                if (d.arrayLength != 0) {
                    throw new IllegalArgumentException("image uniform arrays are not lowered: " + d.name);
                }
                continue;
            }
            if (structDefs.containsKey(d.type) && d.initializer != null) {
                throw new IllegalArgumentException("struct uniform " + d.name
                        + " carries an initializer, which is not lowered");
            }
            int[] layout = std140(d.type, d.arrayLength, structDefs);
            offset = align(offset, layout[0]);
            UniformMember member = new UniformMember(glName(d.name), d.type, d.arrayLength, offset, layout[1]);
            members.add(member);
            reportMember(reportedUniforms, member, structDefs);
            if (d.initializer != null) {
                uniformDefaults.put(glName(d.name), constantInitializer(d));
            }
            offset += layout[1];
        }
        // Declared spellings of the aliased standard matrices (diagnosis T1-2):
        // the declaration supply further below covers a program that REFERENCES
        // a bare name (modelViewMatrix and friends) without declaring it, but a
        // program that DECLARES the bare name itself kept the bare member - a
        // member no writer knows, because the packer's writers key on the
        // canonical gbuffer* spellings - and the harvest zero-wrote it while an
        // undeclared reference in the next program got the real matrix. A
        // declared alias rests on the same host-declares premise as a referenced
        // one, so it converges the same way: references in both stages are
        // rewritten to the canonical spelling, the member takes the canonical
        // name (when both spellings are declared the first declaration wins,
        // as everywhere else in this lowering), and a declared default follows
        // the name. The stage texts had their declarations stripped above, so
        // the rewrite touches references only; the block is emitted from the
        // member list under the canonical name. Pack route only: the
        // extracting route's per-frame machinery keys on the bare spellings
        // itself and classifies them there.
        if (!direct && packRoute) {
            boolean aliased = false;
            for (UniformMember member : members) {
                if (PER_FRAME_NAME_ALIASES.containsKey(member.name())) {
                    aliased = true;
                    break;
                }
            }
            if (aliased) {
                for (Map.Entry<String, String> alias : PER_FRAME_NAME_ALIASES.entrySet()) {
                    boolean declaredBare = false;
                    for (UniformMember member : members) {
                        if (member.name().equals(alias.getKey())) {
                            declaredBare = true;
                            break;
                        }
                    }
                    if (!declaredBare) {
                        continue;
                    }
                    // The bare name is a necessary literal for its word-boundary
                    // pattern: a stage that never spells it cannot match, so only
                    // stages carrying the name pay the compile and the regex scan
                    // (a declared-but-unreferenced alias skips all three).
                    if (vertex.contains(alias.getKey()) || fragment.contains(alias.getKey())
                            || (geometry != null && geometry.contains(alias.getKey()))) {
                        Pattern reference = Pattern.compile("\\b" + Pattern.quote(alias.getKey()) + "\\b");
                        if (vertex.contains(alias.getKey())) {
                            vertex = reference.matcher(vertex).replaceAll(alias.getValue());
                        }
                        if (fragment.contains(alias.getKey())) {
                            fragment = reference.matcher(fragment).replaceAll(alias.getValue());
                        }
                        if (geometry != null && geometry.contains(alias.getKey())) {
                            geometry = reference.matcher(geometry).replaceAll(alias.getValue());
                        }
                    }
                    float[] declaredDefault = uniformDefaults.remove(alias.getKey());
                    if (declaredDefault != null) {
                        uniformDefaults.putIfAbsent(alias.getValue(), declaredDefault);
                    }
                }
                List<UniformMember> resolved = new ArrayList<>(members.size());
                java.util.Set<String> carried = new java.util.HashSet<>();
                int repackedOffset = 0;
                for (UniformMember member : members) {
                    String name = PER_FRAME_NAME_ALIASES.getOrDefault(member.name(), member.name());
                    if (!carried.add(name)) {
                        continue;
                    }
                    int[] layout = std140(member.type, member.arrayLength, structDefs);
                    repackedOffset = align(repackedOffset, layout[0]);
                    resolved.add(new UniformMember(name, member.type, member.arrayLength,
                            repackedOffset, layout[1]));
                    repackedOffset += layout[1];
                }
                members = resolved;
                offset = repackedOffset;
            }
        }
        // Iris-environment standard uniforms a program references but never declares: a pack
        // program is written against the premise that the host declares the standard per-frame
        // set for it (Complementary's gbuffers_basic line branch reads projectionMatrix and
        // modelViewMatrix and declares neither anywhere in the pack). While GLSM stage 1 ran on
        // the pack route, its shared per-frame header declared the full standard set as a side
        // effect and masked the gap; the pack route no longer extracts (see translatePack), so
        // the references reached shaderc undeclared and the whole pack failed to compile
        // (PACK-CONFIRM7-LEG-VERDICTS-2026-11-30). Declare each referenced-but-undeclared
        // standard name as a member of the program's own block instead: the declaration supply
        // the premise assumes, in the one layout the plan declares. On the extracting route the
        // injected members classify and extract exactly as declared ones do (an aliased matrix
        // classifies as its canonical namesake does), so both pack entries agree on the
        // program's interface.
        //
        // Four of the standard names are matrices the frame packer supplies under a canonical
        // gbuffer* spelling (PER_FRAME_NAME_ALIASES): a member declared under the bare name
        // would be a member no writer knows - the packer's registered writers key on the
        // canonical names, and the plan carries one shared layout for every program - so for
        // those names the reference itself is rewritten to the canonical spelling and the
        // member, when the canonical name is not already declared, is injected under it. The
        // plan, the writers and the descriptors do not change; the aliased member receives
        // exactly the value a declared gbuffer* member receives. The standard names with no
        // canonical counterpart (textureMatrix, normalMatrix, cameraUp) keep the plain
        // declaration supply below: those declarations are UNSUPPLIED - no registered writer
        // writes them - and stay that way until a pack actually reads one (neither yardstick
        // pack reads any of them; R139-VALUE-SUPPLY-HUNT-2026-11-30 §3.2).
        if (!direct) {
            java.util.Set<String> declared = new java.util.HashSet<>();
            for (UniformMember m : members) {
                declared.add(m.name());
            }
            for (SamplerBinding s : samplers) {
                declared.add(s.name());
            }
            for (Map.Entry<String, String> standard : GlsmPackState.PER_FRAME_MEMBERS.entrySet()) {
                String name = standard.getKey();
                if (declared.contains(name)) {
                    continue;
                }
                // Same necessary-literal guard as the declared-alias rewrite
                // above: most standard names appear in no stage of a given
                // program, and those skip the compile and every regex scan.
                if (!vertex.contains(name) && !fragment.contains(name)
                        && (geometry == null || !geometry.contains(name))) {
                    continue;
                }
                Pattern reference = Pattern.compile("\\b" + Pattern.quote(name) + "\\b");
                if (!(vertex.contains(name) && reference.matcher(vertex).find())
                        && !(fragment.contains(name) && reference.matcher(fragment).find())
                        && (geometry == null
                                || !(geometry.contains(name) && reference.matcher(geometry).find()))) {
                    continue;
                }
                String canonical = PER_FRAME_NAME_ALIASES.get(name);
                if (canonical != null) {
                    if (vertex.contains(name)) {
                        vertex = reference.matcher(vertex).replaceAll(canonical);
                    }
                    if (fragment.contains(name)) {
                        fragment = reference.matcher(fragment).replaceAll(canonical);
                    }
                    if (geometry != null && geometry.contains(name)) {
                        geometry = reference.matcher(geometry).replaceAll(canonical);
                    }
                    if (declared.contains(canonical)) {
                        continue;
                    }
                    name = canonical;
                    declared.add(canonical);
                }
                int[] layout = std140(standard.getValue(), 0, structDefs);
                offset = align(offset, layout[0]);
                members.add(new UniformMember(name, standard.getValue(), 0, offset, layout[1]));
                offset += layout[1];
            }
        }
        // A lowered gl_NormalScale carries a default of 1.0, the value GL presents when neither
        // GL_RESCALE_NORMAL nor GL_NORMALIZE is enabled: nothing in the stub records either enable, so
        // that is the only value a draw here can have. It travels in the defaults map, so a value a
        // program is actually written under the name replaces it, as a first glUniform write replaces
        // a declared initializer's default.
        for (UniformMember member : members) {
            if (member.name().equals("facet_NormalScale")) {
                uniformDefaults.putIfAbsent(member.name(), new float[] {1.0f});
            }
        }
        if (packLayout != null) {
            // Plan agreement (see translatePack with a layout): re-seat every member
            // at its plan offset and order the block by the plan. A member the plan
            // does not carry, or carries at another size, refuses the translation.
            List<UniformMember> laidOut = new ArrayList<>(members.size());
            for (UniformMember member : members) {
                PackUniformLayout.UniformField field = packLayout.fieldNamed(member.name)
                        .orElseThrow(() -> new IllegalArgumentException(
                                "uniform " + member.name + " is not a field of the pack plan layout"));
                int[] memberStd140 = std140(member.type, member.arrayLength, structDefs);
                if (field.sizeBytes() != memberStd140[1]) {
                    throw new IllegalArgumentException("uniform " + member.name + " is declared as "
                            + member.type + " (" + memberStd140[1] + " bytes) but the pack plan layout carries it as "
                            + field.type() + " (" + field.sizeBytes() + " bytes)");
                }
                // Size alone does not prove agreement (diagnosis T1-2): a float
                // and an int are both 4 bytes, an ivec2 and a vec2 both 8, and
                // the writer behind a plan field writes its own category's bit
                // pattern - the eyeBrightnessSmooth defect (an ivec2 member
                // written as float pairs) passed the size check silently. The
                // member's GLSL type must map to the field's category, through
                // the same table the harvest builds extras with.
                PackUniformLayout.UniformType memberType = uniformTypeOf(member.type);
                if (memberType != field.type()) {
                    throw new IllegalArgumentException("uniform " + member.name + " is declared as "
                            + member.type + " (" + memberType + ") but the pack plan layout carries it as "
                            + field.type() + " - same size, different type category");
                }
                laidOut.add(new UniformMember(member.name, member.type, member.arrayLength,
                        field.offsetBytes(), memberStd140[1]));
            }
            laidOut.sort(Comparator.comparingInt(member -> member.offset));
            members = laidOut;
        }
        // The window supply's partition (pack conversion audit P0-4): on the
        // window route the per-draw fields leave the block. The block keeps
        // the plan's size and every kept member keeps its plan offset - the
        // frame supply writes the whole block exactly as before - but the
        // lowered program declares only the frame members, and the header's
        // defines (below) redirect the per-draw references at the draw's own
        // record in the draw SSBO. The partition needs the plan agreement
        // above (the members must already carry their plan identity), so the
        // window route refuses a layout-free lowering outright.
        if (windowSupply && packLayout == null) {
            throw new IllegalArgumentException(
                    "the window supply lowering requires the pack plan layout");
        }
        boolean drawSupply = windowSupply && packLayout != null;
        Set<String> carriedDrawFields = Set.of();
        if (drawSupply) {
            Set<String> carried = new HashSet<>();
            for (UniformMember member : members) {
                if (PackDrawData.isDrawField(member.name())) {
                    carried.add(member.name());
                }
            }
            carriedDrawFields = carried;
            members = withoutDrawFields(members);
        }
        int blockSize = packLayout != null ? packLayout.blockSizeBytes() : align(offset, 16);
        // The block travels as push constants while it fits, and as a uniform buffer when it does not: the limit
        // is a property of the push route, not of the block, so a program above it (Demonica's deferred passes
        // carry 480/496 bytes, its gbuffers programs 1568) is lowered, not refused - the pipeline gives the
        // buffer route a descriptor binding after the samplers and images and a slot of its uniform ring, the
        // shape VulkanPostChain's own oversized programs already take. The threshold is the number
        // ModPushConstantLimit records (the device's limit, or the guaranteed minimum before selection), so a
        // program linked before selection takes the buffer route above 128 bytes: always valid, because the
        // buffer route does not depend on the push limit at all.
        boolean uniformsViaBuffer = direct || blockSize > ModPushConstantLimit.limit();
        if ((injectFragCoordYFlip || injectHalfResFragCoord) && !uniformsViaBuffer && !members.isEmpty()
                && (injectFragCoordYFlip
                        ? facet$fragCoordFlipReferenced(fragment)
                        : FRAG_COORD_TOKEN.matcher(fragment).find())) {
            // The flip/half-res scale rides its own 8-byte push constant block, and GLSL
            // allows ONE push constant block per stage: a program whose uniform block itself travels
            // as push constants cannot take a second one. Such a program takes the buffer route for
            // its uniform block instead - the binding plan already carries that shape - so the push
            // block is the stage's only push block. (The direct route never reaches this: it is
            // always on the buffer route.)
            uniformsViaBuffer = true;
        }
        List<ImageBinding> images = new ArrayList<>();
        for (Declaration d : uniforms.values()) {
            if (isImageType(d.type)) {
                images.add(new ImageBinding(glName(d.name), d.type, samplers.size() + images.size(),
                        imageFormats.get(d.name), d.memoryQualifiers));
            }
        }

        // GLSM stage 1 (glsm-stage1-design.md §2.2/§2.3), only on the buffer route.
        // Callers opt in via extractShared: the shader-pack compiler
        // does NOT (see translatePack - its plan declares no stage-1 bindings and its executor
        // writes none, so extraction there produced descriptors that exist nowhere).
        // the REGION member leaves the block for the indexed SSBO table the built-in route already
        // proves (FacetRegionOffsets, binding after the block's own), and PER_FRAME standard
        // members leave for the one shared block every program declares identically (binding after
        // the table). The pipeline declares the same binding arithmetic. Extracted members stay in
        // the reported interface as Result.extractedUniforms, so the registry still maps their
        // locations and records their values - the values are what the harvester packs and what a
        // region write records - they simply own no block bytes any more. A member the block-rename
        // pass above claimed (its name collides with an input/output) is not extracted: its body
        // references no longer spell the plain name this pass would rewrite.
        String glsmRegionMember = null;
        List<String> glsmSharedPerFrame = new ArrayList<>();
        List<UniformMember> glsmExtracted = new ArrayList<>();
        boolean glsmFragmentRegion = false;
        if (!direct && extractShared && uniformsViaBuffer) {
            for (UniformMember m : members) {
                GlsmPackState.Bucket bucket = GlsmPackState.classify(m.name(), m.type(), m.arrayLength());
                if (bucket == GlsmPackState.Bucket.REGION && glsmRegionMember == null
                        && !uniformBlockRenames.containsKey(m.name())) {
                    glsmRegionMember = m.name();
                } else if (bucket == GlsmPackState.Bucket.PER_FRAME
                        && !uniformBlockRenames.containsKey(m.name())) {
                    glsmSharedPerFrame.add(m.name());
                } else if (GlsmPackState.isRegionName(m.name())) {
                    // A region-named member whose shape or rename state refused extraction: counted,
                    // never silently left as a permanent fallback - the stage's exit condition reads this.
                    GlsmPackState.noteRegionUnextractable();
                }
            }
            if (glsmRegionMember != null || !glsmSharedPerFrame.isEmpty()) {
                if (glsmRegionMember != null) {
                    vertex = renameUniformReferences(vertex, vertexDecls,
                            Map.of(glsmRegionMember, "facet_regionOffset()"));
                    final String regionMemberForLambda = glsmRegionMember;
                    boolean fragmentDeclares = fragmentDecls.stream().anyMatch(
                            d -> "uniform".equals(d.qualifier) && glName(d.name).equals(regionMemberForLambda));
                    if (fragmentDeclares) {
                        fragment = renameUniformReferences(fragment, fragmentDecls,
                                Map.of(glsmRegionMember, "facet_v_regionOffset"));
                        glsmFragmentRegion = true;
                    }
                    GlsmPackState.noteRegionExtracted();
                }
                List<UniformMember> kept = new ArrayList<>();
                int keptOffset = 0;
                for (UniformMember m : members) {
                    if (m.name().equals(glsmRegionMember) || glsmSharedPerFrame.contains(m.name())) {
                        glsmExtracted.add(m);
                        continue;
                    }
                    int[] layout = std140(m.type(), m.arrayLength(), structDefs);
                    keptOffset = align(keptOffset, layout[0]);
                    kept.add(new UniformMember(m.name(), m.type(), m.arrayLength(), keptOffset, layout[1]));
                    keptOffset += layout[1];
                }
                members = kept;
                blockSize = align(keptOffset, 16);
            }
        }

        List<Attribute> attributes = new ArrayList<>();
        Map<String, Declaration> vertexAttributes = new LinkedHashMap<>();
        for (Declaration d : vertexDecls) {
            if ("attribute".equals(d.qualifier)) {
                Declaration prev = vertexAttributes.get(d.name);
                if (prev != null) {
                    if (!prev.type.equals(d.type)) {
                        throw new IllegalArgumentException("attribute " + d.name + " is declared as " + prev.type
                                + " and " + d.type);
                    }
                    continue;
                }
                vertexAttributes.put(d.name, d);
            }
        }
        // Explicit locations are claimed before any free assignment. The declaration scan
        // collects legacy spellings before modern ones, so claiming in scan order would let
        // an unlocated legacy attribute take a slot a modern declaration explicitly owns
        // (the Iris attribute patch's output is exactly that mix). Pure-legacy and
        // pure-modern sources claim identically under both orders.
        java.util.BitSet attributeLocations = new java.util.BitSet();
        Map<String, Integer> attributeLocationByName = new LinkedHashMap<>();
        for (Declaration d : vertexAttributes.values()) {
            if (d.explicitLocation >= 0) {
                int width = locationsFor(d.type) * Math.max(1, d.arrayLength);
                attributeLocationByName.put(d.name,
                        claimLocation(attributeLocations, d.explicitLocation, width, "attribute " + d.name));
            }
        }
        if (packRoute) {
            // The pack attribute contract (T0-3): the pack vocabulary attributes a
            // pack declares without a location take the seats the terrain transform
            // already assigns them, claimed here - after the source's own explicit
            // claims, before any free assignment - so declaration order can never
            // seat one of them on another's location. shaderc's optimising compile
            // strips every attribute name from the SPIR-V, so this location is the
            // only identity the Lane 2 repack (PackVertexRepack's location
            // contract) can still read; the repack's contract carries all three
            // seats (5 mc_midTexCoord, 6 mc_Entity, 13 at_tangent) and resolves
            // each to the same semantic its name resolves to. A seat the source
            // itself claimed for
            // something else wins: the attribute then takes a free location like
            // any other and the repack treats it as unrecognised, instead of the
            // compile refusing a pack whose author placed the seat deliberately.
            for (Declaration d : vertexAttributes.values()) {
                if (d.explicitLocation >= 0 || attributeLocationByName.containsKey(d.name)) {
                    continue;
                }
                int seat = switch (d.name) {
                    case "mc_midTexCoord" -> 5;
                    case "mc_Entity" -> 6;
                    case "at_tangent" -> 13;
                    default -> -1;
                };
                if (seat < 0) {
                    continue;
                }
                int width = locationsFor(d.type) * Math.max(1, d.arrayLength);
                if (!attributeLocations.get(seat, seat + width).isEmpty()) {
                    continue;
                }
                attributeLocationByName.put(d.name,
                        claimLocation(attributeLocations, seat, width, "attribute " + d.name));
            }
        }
        for (Declaration d : vertexAttributes.values()) {
            Integer claimed = attributeLocationByName.get(d.name);
            int width = locationsFor(d.type) * Math.max(1, d.arrayLength);
            int location = claimed != null ? claimed
                    : claimLocation(attributeLocations, -1, width, "attribute " + d.name);
            attributes.add(new Attribute(d.name, d.type, location));
        }
        List<String> varyings = new ArrayList<>();
        Map<String, Declaration> vertexVaryings = new LinkedHashMap<>();
        for (Declaration d : vertexDecls) {
            if ("varying".equals(d.qualifier)) {
                vertexVaryings.put(d.name, d);
                varyings.add(d.name);
            }
        }
        Map<String, Declaration> fragmentVaryings = new LinkedHashMap<>();
        List<Declaration> synthesizedVaryings = new ArrayList<>();
        for (Declaration d : fragmentDecls) {
            if ("varying".equals(d.qualifier)) {
                if (!vertexVaryings.containsKey(d.name)) {
                    // A varying only the fragment stage declares. Desktop GL links this shape: the
                    // vertex stage simply never writes the input, and the fragment stage reads an
                    // undefined-but-harmless value. The per-stage transformers upstream are not
                    // symmetric here - the GLSM transformer injects its glsm_TexCoordN
                    // declarations from each stage's own usage indices, so an index only the
                    // fragment stage reads (Colored Lux's lightmap coordinate, index 1) arrives
                    // with no vertex output even though the vertex stage's source computed it.
                    // Refusing made this lowering stricter than the driver it replaces, so the
                    // missing output is synthesized instead, in the fixed-function passthrough's
                    // own shape: where the vertex stage declares the matching multi-texcoord
                    // attribute the output is fed from it (the value the source's own assignment
                    // would have produced), and everywhere else it is zero-filled, the defined
                    // form of "never written". A type with no zero value (a struct) keeps the
                    // refusal: there is no honest constant to synthesize.
                    Declaration synthesized = synthesizeVertexOutput(d, vertexAttributes);
                    vertexVaryings.put(d.name, synthesized);
                    varyings.add(d.name);
                    synthesizedVaryings.add(synthesized);
                }
                fragmentVaryings.put(d.name, d);
            }
        }

        // Uniform and buffer blocks declared as blocks (Lux's light buffer is the measured
        // shape: `layout(std140) uniform lightBuffer0 { ... };` with no binding anywhere).
        // Desktop GL gives such a block binding point 0 until the program assigns one at
        // runtime with glUniformBlockBinding; shaderc has no such default and refuses the
        // unassigned block outright, so a source in the desktop language's regular form died
        // here. The blocks keep their place in the body text (their members reference the
        // source's own struct types, declared in the body in source order) and gain a
        // deterministic (set, binding) in their layout instead. What a spelled pair means
        // depends on the route. On the guest routes the pair is the lowering's own
        // assignment - the first set-0 binding this lowering does not itself own, in
        // first-appearance order - because a spelled pair there is GL state, not a
        // descriptor claim: desktop GL keeps uniform-block and buffer binding points in
        // separate index spaces, so two blocks may legally spell the same point, and a
        // spelled 0 is the common case, not a claim on the packed block's seat. The spelled
        // binding survives in the block table as the block's declared GL point, and the
        // runtime half of that contract - supply resolving each block against the ledger
        // point glUniformBlockBinding assigned, else that declared point, else 0 - is the
        // program store's block table (Result.blocks). On the pack route the source is
        // written against Vulkan and its binding plan is built from the spelled numbers
        // (the terrain fetch ABI spells bindings 48-51 and the plan declares exactly
        // those), so a spelled pair is a descriptor claim and is kept; a claim colliding
        // with a seat this lowering owns or with another block's claim refuses the
        // translation instead of silently re-pointing one side at the other's descriptor.
        List<BlockBinding> blocks = new ArrayList<>();
        boolean stage1Headers = glsmRegionMember != null || !glsmSharedPerFrame.isEmpty();
        String[] blockStages = assignBlockBindings(vertex, fragment, direct, samplers.size(), images.size(),
                uniformsViaBuffer && (!members.isEmpty() || stage1Headers),
                glsmRegionMember != null, !glsmSharedPerFrame.isEmpty(), drawSupply, packRoute, blocks);
        vertex = blockStages[0];
        fragment = blockStages[1];

        StringBuilder common = new StringBuilder();
        for (StructDef def : structDefs.values()) {
            common.append(def.text()).append('\n');
        }
        if (!images.isEmpty()) {
            // An image the source spelled a format for keeps it in the header
            // below (C4-01); one it declared bare is re-declared formatless,
            // and glslang accepts a formatless image load or store only under
            // this extension - GL itself asks for no format. Without the line
            // every stage of a formatless image program fails shaderc, the
            // fragment image2D included; with it the whole family compiles.
            common.append("#extension GL_EXT_shader_image_load_formatted : require\n");
        }
        if (!members.isEmpty()) {
            if (uniformsViaBuffer) {
                // The binding after every sampler and storage image: the pipeline declares the same index.
                common.append("layout(set = 0, binding = ").append(direct ? 0 : samplers.size() + images.size())
                        .append(", std140) uniform FacetModUniforms {\n");
            } else {
                common.append("layout(push_constant, std140) uniform FacetModUniforms {\n");
            }
            appendBlockMembers(common, members, packLayout != null, uniformBlockRenames);
            common.append("};\n");
        }
        for (SamplerBinding s : samplers) {
            // The window supply's material split (P0-4): the atlas sampler's
            // value is the draw's own captured texture, so on the window
            // route it is declared in set 1 - the material set the executor
            // binds per texture - while every other descriptor keeps the
            // frame's set 0. The direct route's set 1 is its own convention
            // and is untouched.
            boolean material = drawSupply && PackImageNames.isAtlasName(s.name());
            common.append(direct || material ? "layout(set = 1, binding = " : "layout(set = 0, binding = ").append(s.binding).append(") uniform ").append(s.type)
                    .append(' ').append(glslName(s.name)).append(";\n");
        }
        for (ImageBinding image : images) {
            common.append(direct ? "layout(set = 1, binding = " : "layout(set = 0, binding = ").append(image.binding);
            if (image.format != null) {
                common.append(", ").append(image.format);
            }
            common.append(") uniform ");
            if (!image.memoryQualifiers.isEmpty()) {
                common.append(image.memoryQualifiers).append(' ');
            }
            common.append(image.type).append(' ').append(glslName(image.name)).append(";\n");
        }

        if (drawSupply) {
            appendDrawSupplyHeader(common, uniformBlockRenames, carriedDrawFields);
        }

        // GLSM stage 1 headers: the shared per-frame block rides in the common header (both stages
        // declare it identically, at the binding after the region table's), and the region table
        // itself is vertex-only, exactly as the built-in route declares its binding-5 array. The
        // shared block declares the full standard member set in the classification's fixed order -
        // the layout GlsmPackState packs - whether or not this program reads every member.
        if (!glsmSharedPerFrame.isEmpty()) {
            common.append("layout(set = 0, binding = ").append(samplers.size() + images.size() + 2)
                    .append(", std140) uniform FacetPerFrame {\n");
            for (Map.Entry<String, String> member : GlsmPackState.PER_FRAME_MEMBERS.entrySet()) {
                common.append("    ").append(member.getValue()).append(' ').append(member.getKey()).append(";\n");
            }
            common.append("};\n");
        }
        StringBuilder glsmVertexHeader = new StringBuilder();
        if (glsmRegionMember != null) {
            glsmVertexHeader.append("layout(std430, set = 0, binding = ")
                    .append(samplers.size() + images.size() + 1)
                    .append(") readonly buffer FacetRegionOffsets {\n    vec4 facet_regionOffsets[];\n};\n")
                    .append("vec3 facet_regionOffset() { return facet_regionOffsets[gl_InstanceIndex].xyz; }\n");
        }

        StringBuilder vs = new StringBuilder("#version 450\n")
                .append(passthroughExtensions(vertexSource, !images.isEmpty()))
                .append(common).append(glsmVertexHeader);
        for (Attribute a : attributes) {
            vs.append("layout(location = ").append(a.location).append(") in ").append(a.type).append(' ')
                    .append(a.name).append(";\n");
        }
        StringBuilder fs = new StringBuilder("#version 450\n")
                .append(passthroughExtensions(fragmentSource, !images.isEmpty())).append(common);
        java.util.BitSet varyingLocations = new java.util.BitSet();
        // Locations are decided for every varying before any text is emitted, with explicit
        // locations claimed first (the same mixed-spelling reason as the attribute claims
        // above: the scan collects legacy varyings before modern ones).
        Map<String, Integer> varyingExplicitByName = new LinkedHashMap<>();
        for (Declaration d : vertexVaryings.values()) {
            Declaration f = fragmentVaryings.get(d.name);
            if (f != null) {
                // The interface the two stages share: GL fails the link when any of these disagree, and the
                // lowering compiles the stages separately (there is no link step to catch it), so a mismatch
                // checked nowhere would hand the fragment stage undefined values at the shared locations.
                if (!f.type.equals(d.type)) {
                    throw new IllegalArgumentException("varying " + d.name + " is declared as " + d.type
                            + " in the vertex stage and " + f.type + " in the fragment stage");
                }
                if (f.arrayLength != d.arrayLength) {
                    throw new IllegalArgumentException("varying " + d.name + " is declared with array length "
                            + d.arrayLength + " in the vertex stage and " + f.arrayLength
                            + " in the fragment stage");
                }
                if (!effectiveInterpolation(f).equals(effectiveInterpolation(d))) {
                    throw new IllegalArgumentException("varying " + d.name + " is " + effectiveInterpolation(d)
                            + " in the vertex stage and " + effectiveInterpolation(f) + " in the fragment stage");
                }
            }
            int explicit = d.explicitLocation;
            if (f != null && f.explicitLocation >= 0) {
                if (explicit >= 0 && explicit != f.explicitLocation) {
                    throw new IllegalArgumentException("varying " + d.name + " declares location " + explicit
                            + " in the vertex stage and " + f.explicitLocation + " in the fragment stage");
                }
                explicit = f.explicitLocation;
            }
            varyingExplicitByName.put(d.name, explicit);
        }
        Map<String, Integer> varyingLocationByName = new LinkedHashMap<>();
        for (int pass = 0; pass < 2; pass++) {
            for (Declaration d : vertexVaryings.values()) {
                int explicit = varyingExplicitByName.get(d.name);
                if ((pass == 0) != (explicit >= 0)) {
                    continue;
                }
                int width = locationsFor(d.type) * Math.max(1, d.arrayLength);
                varyingLocationByName.put(d.name,
                        claimLocation(varyingLocations, explicit, width, "varying " + d.name));
            }
        }
        for (Declaration d : vertexVaryings.values()) {
            Declaration f = fragmentVaryings.get(d.name);
            int location = varyingLocationByName.get(d.name);
            String array = d.arrayLength > 0 ? "[" + d.arrayLength + "]" : "";
            vs.append("layout(location = ").append(location).append(") ").append(interpolationPrefix(d, true))
                    .append("out ").append(d.type).append(' ').append(d.name).append(array).append(";\n");
            if (f != null) {
                String fragmentArray = f.arrayLength > 0 ? "[" + f.arrayLength + "]" : "";
                fs.append("layout(location = ").append(location).append(") ").append(interpolationPrefix(f, false))
                        .append("in ").append(f.type).append(' ').append(f.name).append(fragmentArray).append(";\n");
            }
        }
        // Draw buffers beyond the first lower to their own outputs (MRT): gl_FragData[n] becomes the output at
        // location n. The scan runs on the unlowered fragment so the indices are the source's own.
        java.util.TreeSet<Integer> fragDataIndices = new java.util.TreeSet<>();
        Matcher fragDataScan = FRAG_DATA_PATTERN.matcher(fragment);
        while (fragDataScan.find()) {
            int index = fragDataIndex(fragDataScan.group(1));
            if (index >= MAX_FRAG_OUTPUTS) {
                throw new IllegalArgumentException(
                        "gl_FragData[" + index + "] exceeds the " + MAX_FRAG_OUTPUTS + " lowered draw buffers");
            }
            fragDataIndices.add(index);
        }
        int legacyOutputCount = Math.max(1, fragDataIndices.isEmpty() ? 1 : fragDataIndices.last() + 1);
        int fragOutputCount = legacyOutputCount;
        List<Declaration> fragOutputs = new ArrayList<>();
        for (Declaration d : fragmentDecls) {
            if ("fragout".equals(d.qualifier)) {
                fragOutputs.add(d);
            }
        }
        if (fragOutputs.isEmpty()) {
            fs.append("layout(location = 0) out vec4 facet_FragColor;\n");
            for (int index : fragDataIndices) {
                if (index > 0) {
                    fs.append("layout(location = ").append(index).append(") out vec4 facet_FragData")
                            .append(index).append(";\n");
                }
            }
        } else {
            // The stage declares its own outputs (the GLSL 330 spelling). The lowered gl_FragColor output is
            // emitted only when the body still writes it, and the declared outputs take the locations after it.
            java.util.BitSet outputLocations = new java.util.BitSet();
            boolean legacyUsed = FRAG_COLOR_PATTERN.matcher(fragment).find() || !fragDataIndices.isEmpty();
            if (legacyUsed) {
                outputLocations.set(0, legacyOutputCount);
                fs.append("layout(location = 0) out vec4 facet_FragColor;\n");
                for (int index : fragDataIndices) {
                    if (index > 0) {
                        fs.append("layout(location = ").append(index).append(") out vec4 facet_FragData")
                                .append(index).append(";\n");
                    }
                }
            } else {
                fragOutputCount = 0;
            }
            for (Declaration d : fragOutputs) {
                int width = Math.max(1, d.arrayLength);
                int location = claimLocation(outputLocations, d.explicitLocation, width,
                        "fragment output " + d.name);
                String array = d.arrayLength > 0 ? "[" + d.arrayLength + "]" : "";
                fs.append("layout(location = ").append(location).append(") ").append(interpolationPrefix(d, true))
                        .append("out ").append(d.type).append(' ').append(d.name).append(array).append(";\n");
                fragOutputCount = Math.max(fragOutputCount, location + width);
            }
        }

        // GLSM stage 1: a fragment stage that reads the region offset gets it through a flat varying
        // the vertex stage fills from the table - the interface contract's own shape (the offset is
        // vertex-supplied; fragment consumption travels by varying). Its location is claimed after
        // every program varying, so it can never renumber one.
        if (glsmFragmentRegion) {
            int regionVaryingLocation = claimLocation(varyingLocations, -1, 1, "facet region varying");
            vs.append("layout(location = ").append(regionVaryingLocation)
                    .append(") flat out vec3 facet_v_regionOffset;\n");
            fs.append("layout(location = ").append(regionVaryingLocation)
                    .append(") flat in vec3 facet_v_regionOffset;\n");
        }
        vertex = renameMain(vertex, "vertex");
        fragment = renameMain(fragment, "fragment");
        fragment = lowerLegacyFragOutputs(fragment);
        if (fragment.contains("gl_FragData")) {
            throw new IllegalArgumentException("gl_FragData with a non-constant index is not lowered");
        }
        java.util.Set<String> shadowSamplers = new java.util.HashSet<>();
        for (Declaration d : uniforms.values()) {
            if (isSamplerType(d.type) && d.type.contains("Shadow")) {
                shadowSamplers.add(d.name);
            }
        }
        vertex = lowerTextureCalls(lowerModernShadowFetches(
                lowerShadowCalls(guardFractionalPow(vertex)), shadowSamplers));
        fragment = lowerTextureCalls(lowerModernShadowFetches(
                lowerShadowCalls(guardFractionalPow(fragment)), shadowSamplers));

        // The converter's pipelines include a point-list form (a guest draw with GL_POINTS):
        // Vulkan leaves the point size undefined when the vertex shader never writes
        // gl_PointSize, where GL's own answer for a program that does not write it is the
        // requested size - 1.0 unless glPointSize asked for more. On the direct route a guest
        // that never mentions gl_PointSize therefore gets the default written after its main,
        // and the requested size reaches that write through the 4-byte vertex push constant
        // below (the R-239 A-6 supply: the sink pushes the tracked glPointSize value, clamped
        // to the device's effective range, at every draw on the direct layouts). The block is
        // vertex-only - the fragment stage never reads it - and a guest that writes (or reads)
        // gl_PointSize itself keeps its own value, so no block is declared for it; the
        // non-point topologies ignore the write either way. The block sits at offset 8,
        // directly behind the fragment flip pair's 8 bytes: the direct layouts declare the
        // two ranges adjacently, because a push's stageFlags must cover every range its
        // bytes overlap (VUID-vkCmdPushConstants-offset-01796), so a vertex block at
        // offset 0 would sit inside the fragment range and every point-size push would
        // violate it.
        boolean pointSizeDefault = direct && !vertex.contains("gl_PointSize");
        if (pointSizeDefault) {
            vs.append("layout(push_constant) uniform FacetDirectPointSize {\n"
                    + "    layout(offset = 8) float facet_pointSize;\n};\n");
        }

        // The geometry stage, when the program declares one. Its interface is
        // not its own: an input is the vertex stage's output of the same name
        // (at the location the varying assignment above already fixed) read as
        // a per-vertex array, and an output is the fragment stage's input of
        // the same name at that input's location. The checks are the link
        // step's, done here because the stages compile separately: a geometry
        // input no vertex output feeds, a type or interpolation disagreement,
        // and a fragment input the geometry stage does not write (the direct
        // vertex-to-fragment path no longer exists once a geometry stage sits
        // between them, and there is no honest value to synthesize into an
        // already-emitted vertex) are refusals, not guesses.
        String geometryText = geometry == null ? null : buildGeometryStage(
                geometry, geometryDecls, vertexVaryings, fragmentVaryings,
                varyingLocationByName, varyingLocations, shadowSamplers, common,
                passthroughExtensions(geometrySource, !images.isEmpty()));

        boolean zeroToOne = facet$guestDepthAlreadyZeroToOne();
        if (geometryText == null) {
            org.soutalab.facet.vulkan.R287DepthCensus.noteTranslatorRemap(zeroToOne);
        }
        vs.append(vertex).append("\nvoid main() {\n")
                .append(glsmFragmentRegion ? "    facet_v_regionOffset = facet_regionOffset();\n" : "")
                .append("    facet_user_main();\n")
                .append(pointSizeDefault ? "    gl_PointSize = facet_pointSize;\n" : "")
                .append(synthesizedAssignments(synthesizedVaryings, vertexAttributes))
                // GL's clip depth is [-1, 1], Vulkan's [0, 1]. y is not flipped: like every other pass here the image
                // keeps GL's row order (Lane2ImmediateRecorder.remapClipDepth remaps depth only). With a
                // geometry stage the remap is the geometry stage's (see facet_emitVertex above): remapping
                // here as well would remap the positions the geometry stage copies through a second time.
                // Under GL_ZERO_TO_ONE (R-287 F1') guest clip z already spans [0, w], so no remap is injected.
                .append(geometryText == null && !zeroToOne
                        ? "    gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5;\n" : "")
                .append("}\n");
        if (injectFragCoordYFlip) {
            fragment = facet$injectFragCoordFlip(fs, fragment);
        } else if (injectHalfResFragCoord) {
            fragment = facet$injectHalfResFragCoord(fs, fragment);
        }
        fs.append(fragment).append("\nvoid main() {\n    facet_user_main();\n}\n");
        return new Result(vs.toString(), fs.toString(), Collections.unmodifiableList(attributes),
                Collections.unmodifiableList(structDefs.isEmpty() ? members : reportedUniforms), blockSize,
                Collections.unmodifiableList(samplers),
                Collections.unmodifiableList(images),
                Collections.unmodifiableList(varyings), fragOutputCount, uniformsViaBuffer,
                Collections.unmodifiableMap(uniformDefaults), null, glsmRegionMember,
                Collections.unmodifiableList(glsmSharedPerFrame),
                Collections.unmodifiableList(glsmExtracted),
                Collections.unmodifiableList(blocks),
                geometryText);
    }

    private static String buildGeometryStage(
            String geometry,
            List<Declaration> geometryDecls,
            Map<String, Declaration> vertexVaryings,
            Map<String, Declaration> fragmentVaryings,
            Map<String, Integer> varyingLocationByName,
            java.util.BitSet varyingLocations,
            java.util.Set<String> shadowSamplers,
            StringBuilder common,
            String extensions) {
        Map<String, Declaration> geometryIns = new LinkedHashMap<>();
        Map<String, Declaration> geometryOuts = new LinkedHashMap<>();
        for (Declaration d : geometryDecls) {
            if ("geomin".equals(d.qualifier)) {
                geometryIns.put(d.name, d);
            } else if ("geomout".equals(d.qualifier)) {
                geometryOuts.put(d.name, d);
            }
        }
        for (Declaration d : geometryIns.values()) {
            Declaration v = vertexVaryings.get(d.name);
            if (v == null) {
                throw new IllegalArgumentException(
                        "geometry input " + d.name + " has no vertex output of the same name");
            }
            if (d.arrayLength == 0) {
                throw new IllegalArgumentException("geometry input " + d.name
                        + " is not declared as an array over the primitive's vertices");
            }
            if (v.arrayLength != 0) {
                throw new IllegalArgumentException("varying " + d.name + " is an array of "
                        + v.arrayLength + " in the vertex stage; an arrayed varying through a "
                        + "geometry stage is not lowered");
            }
            if (!v.type.equals(d.type)) {
                throw new IllegalArgumentException("geometry input " + d.name + " is declared as "
                        + d.type + " and the vertex output as " + v.type);
            }
            if (!effectiveInterpolation(v).equals(effectiveInterpolation(d))) {
                throw new IllegalArgumentException("geometry input " + d.name + " is "
                        + effectiveInterpolation(d) + " and the vertex output is "
                        + effectiveInterpolation(v));
            }
            if (d.explicitLocation >= 0 && d.explicitLocation != varyingLocationByName.get(d.name)) {
                throw new IllegalArgumentException("geometry input " + d.name + " declares location "
                        + d.explicitLocation + " and the vertex output sits at "
                        + varyingLocationByName.get(d.name));
            }
        }
        for (Declaration d : geometryOuts.values()) {
            Declaration f = fragmentVaryings.get(d.name);
            if (f == null) {
                continue;
            }
            if (!f.type.equals(d.type)) {
                throw new IllegalArgumentException("geometry output " + d.name + " is declared as "
                        + d.type + " and the fragment input as " + f.type);
            }
            if (!effectiveInterpolation(f).equals(effectiveInterpolation(d))) {
                throw new IllegalArgumentException("geometry output " + d.name + " is "
                        + effectiveInterpolation(d) + " and the fragment input is "
                        + effectiveInterpolation(f));
            }
            if (d.explicitLocation >= 0 && d.explicitLocation != varyingLocationByName.get(d.name)) {
                throw new IllegalArgumentException("geometry output " + d.name + " declares location "
                        + d.explicitLocation + " and the fragment input sits at "
                        + varyingLocationByName.get(d.name));
            }
        }
        for (Declaration f : fragmentVaryings.values()) {
            if (!geometryOuts.containsKey(f.name)) {
                throw new IllegalArgumentException("fragment varying " + f.name
                        + " is not written by the geometry stage");
            }
        }
        geometry = renameMain(geometry, "geometry");
        geometry = lowerTextureCalls(lowerModernShadowFetches(
                lowerShadowCalls(guardFractionalPow(geometry)), shadowSamplers));
        // The depth remap the vertex wrapper performs (see below) belongs
        // to the LAST vertex-processing stage: with a geometry stage
        // present the vertex stage's outputs feed it in GL depth range,
        // and the remap moves to the one seat every emitted vertex passes
        // through, the EmitVertex call itself.
        boolean emits = EMIT_VERTEX_PATTERN.matcher(geometry).find();
        if (emits) {
            geometry = EMIT_VERTEX_PATTERN.matcher(geometry).replaceAll("facet_emitVertex()");
        }
        StringBuilder gs = new StringBuilder("#version 450\n").append(extensions).append(common);
        boolean zeroToOne = facet$guestDepthAlreadyZeroToOne();
        if (emits) {
            org.soutalab.facet.vulkan.R287DepthCensus.noteTranslatorRemap(zeroToOne);
            gs.append("void facet_emitVertex() {\n")
                    // R-287 F1': a guest that set GL_ZERO_TO_ONE clip depth (FP2's
                    // Reversed-Z) already emits z in [0, w]; the [-1, 1] remap would
                    // compress it into [0.5, 1] and halve its depth range, so the
                    // remap is skipped while the ledger is in that mode.
                    .append(zeroToOne
                            ? "" : "    gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5;\n")
                    .append("    EmitVertex();\n}\n");
        }
        for (Declaration d : geometryIns.values()) {
            gs.append("layout(location = ").append(varyingLocationByName.get(d.name)).append(") ")
                    .append(interpolationPrefix(d, false)).append("in ").append(d.type).append(' ')
                    .append(d.name).append("[];\n");
        }
        for (Declaration d : geometryOuts.values()) {
            Integer shared = varyingLocationByName.get(d.name);
            int width = locationsFor(d.type) * Math.max(1, d.arrayLength);
            int location = shared != null ? shared
                    : claimLocation(varyingLocations, d.explicitLocation, width,
                            "geometry output " + d.name);
            String array = d.arrayLength > 0 ? "[" + d.arrayLength + "]" : "";
            gs.append("layout(location = ").append(location).append(") ")
                    .append(interpolationPrefix(d, true)).append("out ").append(d.type).append(' ')
                    .append(d.name).append(array).append(";\n");
        }
        gs.append(geometry).append("\nvoid main() {\n    facet_user_main();\n}\n");
        return gs.toString();
    }

    // -- the borrowed-present window-coordinate flip (P21) ---------------------------------------

    private static final java.util.regex.Pattern FRAG_COORD_TOKEN =
            java.util.regex.Pattern.compile("\\bgl_FragCoord\\b");
    /** The window-coordinate tokens the borrowed-present flip rewrites, in wrapper order. */
    private static final String[] FRAG_COORD_FLIP_TOKENS = {
            "gl_FragCoord", "dFdy", "dFdyFine", "dFdyCoarse", "gl_PointCoord"};
    /** What each {@link #FRAG_COORD_FLIP_TOKENS} entry is renamed to. */
    private static final String[] FRAG_COORD_FLIP_REPLACEMENTS = {
            "facet_fragCoord()", "facet_dFdy", "facet_dFdyFine", "facet_dFdyCoarse",
            "facet_pointCoord()"};

    /**
     * R-287 F1': whether the guest's clip-depth ledger is in {@code GL_ZERO_TO_ONE}
     * mode, in which case its clip z already spans [0, w] and the [-1, 1] to [0, 1]
     * remap this translator injects must not run.
     */
    static boolean facet$guestDepthAlreadyZeroToOne() {
        return org.soutalab.facet.vulkan.ClipControlState.current().depthMode()
                == org.soutalab.facet.vulkan.ClipControlState.ZERO_TO_ONE;
    }

    /** Whether a lowered fragment body reads any window coordinate the borrowed-present flip rewrites. */
    static boolean facet$fragCoordFlipReferenced(String fragmentBody) {
        int from = 0;
        int candidates = 0;
        while (true) {
            int at = nextFragCoordFlipCandidate(fragmentBody, from);
            if (at < 0) {
                return false;
            }
            if (at < 512 && ++candidates >= 8) {
                // Candidate-dense head: the scalar scan is cheaper than repeated indexOf jumps.
                for (int i = from; i < fragmentBody.length(); i++) {
                    if (fragCoordFlipTokenAt(fragmentBody, i) >= 0) {
                        return true;
                    }
                }
                return false;
            }
            if (fragCoordFlipTokenAt(fragmentBody, at) >= 0) {
                return true;
            }
            from = at + 1;
        }
    }

    /**
     * The next index at or after {@code from} where a flip token could start, or -1. Every token
     * starts with one of these three spellings ({@code dFdy} also prefixes {@code dFdyFine} and
     * {@code dFdyCoarse}), so jumping between their {@code indexOf} hits visits every position
     * {@link #fragCoordFlipTokenAt} could accept and no ruling changes: a hit that is not a
     * whole word is refused there exactly as in the scalar scan.
     */
    private static int nextFragCoordFlipCandidate(String fragment, int from) {
        int fragCoord = fragment.indexOf(FRAG_COORD_FLIP_TOKENS[0], from);
        int derivative = fragment.indexOf(FRAG_COORD_FLIP_TOKENS[1], from);
        int pointCoord = fragment.indexOf(FRAG_COORD_FLIP_TOKENS[4], from);
        int at = fragCoord;
        if (derivative >= 0 && (at < 0 || derivative < at)) {
            at = derivative;
        }
        if (pointCoord >= 0 && (at < 0 || pointCoord < at)) {
            at = pointCoord;
        }
        return at;
    }

    /**
     * The {@link #FRAG_COORD_FLIP_TOKENS} index starting at {@code at} as a whole word, or -1:
     * exactly the old {@code \b token \b} patterns, so a letter, digit or underscore neighbour
     * refuses the match (which is also what keeps {@code dFdy} from matching inside
     * {@code dFdyFine}) while any other neighbour, a non-ASCII letter included, allows it.
     */
    private static int fragCoordFlipTokenAt(String fragment, int at) {
        char first = fragment.charAt(at);
        if (first != 'g' && first != 'd') {
            return -1;
        }
        if (at > 0 && isAsciiWordChar(fragment.charAt(at - 1))) {
            return -1;
        }
        for (int token = 0; token < FRAG_COORD_FLIP_TOKENS.length; token++) {
            String name = FRAG_COORD_FLIP_TOKENS[token];
            if (name.charAt(0) == first && fragment.startsWith(name, at)) {
                int end = at + name.length();
                if (end == fragment.length() || !isAsciiWordChar(fragment.charAt(end))) {
                    return token;
                }
            }
        }
        return -1;
    }

    private static boolean isAsciiWordChar(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_';
    }

    /**
     * Renames every whole-word flip token and records which tokens were present. The scan jumps
     * between {@link #nextFragCoordFlipCandidate} hits instead of walking every character, so a
     * fragment that reads no window coordinate (the common case) costs three intrinsic
     * {@code indexOf} passes rather than a scalar pass, and still comes back as the same string.
     * A candidate-dense head (eight candidate starts inside the first 512 characters) restarts
     * as the scalar scan below, which is cheaper there than repeated jumps; short fragments take
     * the scalar scan directly. Occurrences are consumed left to right and a replacement is
     * never rescanned, exactly as the old sequential patterns ruled (no replacement contains a
     * later token as a whole word).
     */
    static String facet$renameFragCoordFlipTokens(String fragment, boolean[] present) {
        java.util.Arrays.fill(present, false);
        if (fragment.length() < 64) {
            return renameFragCoordFlipTokensScalar(fragment, present);
        }
        StringBuilder renamed = null;
        int copied = 0;
        int from = 0;
        int candidates = 0;
        while (true) {
            int at = nextFragCoordFlipCandidate(fragment, from);
            if (at < 0) {
                break;
            }
            if (at < 512 && ++candidates >= 8) {
                return renameFragCoordFlipTokensScalar(fragment, present);
            }
            int token = fragCoordFlipTokenAt(fragment, at);
            if (token < 0) {
                from = at + 1;
                continue;
            }
            if (renamed == null) {
                renamed = new StringBuilder(fragment.length() + 16);
            }
            renamed.append(fragment, copied, at).append(FRAG_COORD_FLIP_REPLACEMENTS[token]);
            present[token] = true;
            from = at + FRAG_COORD_FLIP_TOKENS[token].length();
            copied = from;
        }
        if (renamed == null) {
            return fragment;
        }
        return renamed.append(fragment, copied, fragment.length()).toString();
    }

    /** The scalar whole-word scan: short fragments and candidate-dense heads. */
    private static String renameFragCoordFlipTokensScalar(String fragment, boolean[] present) {
        java.util.Arrays.fill(present, false);
        StringBuilder renamed = null;
        int copied = 0;
        int i = 0;
        while (i < fragment.length()) {
            int token = fragCoordFlipTokenAt(fragment, i);
            if (token < 0) {
                i++;
                continue;
            }
            if (renamed == null) {
                renamed = new StringBuilder(fragment.length() + 16);
            }
            renamed.append(fragment, copied, i).append(FRAG_COORD_FLIP_REPLACEMENTS[token]);
            present[token] = true;
            i += FRAG_COORD_FLIP_TOKENS[token].length();
            copied = i;
        }
        if (renamed == null) {
            return fragment;
        }
        return renamed.append(fragment, copied, fragment.length()).toString();
    }

    /**
     * The branchless {@code facet_fragCoordY} injection (Neon ruling P21): on the routes that can
     * draw into the borrowed present image, a fragment stage that reads window coordinates gets
     * an 8-byte push constant {@code facet_fragCoordY = (scale, bias)} - {@code (+1, 0)} on owned
     * targets, {@code (-1, frameHeight)} on the borrowed one - and its reads are rewritten onto
     * wrapper functions that apply the ruling's formulas: {@code gl_FragCoord.y} becomes
     * {@code y * scale + bias}, the {@code dFdy} family scales by {@code scale}, and
     * {@code gl_PointCoord.y} becomes {@code y * scale + max(0, -scale)}. A fragment that reads
     * none of them is returned unchanged, and only the wrapper families actually read are
     * declared. The push block is the stage's only one: the assembly's caller forced the buffer
     * route for the uniform block whenever this injection can fire over a push-routed block.
     *
     * @param fs       the fragment stage's builder, holding everything before the body; the
     *                 push block and wrappers are appended to it
     * @param fragment the lowered fragment body
     * @return the rewritten body (or the body unchanged when nothing is read)
     */
    private static String facet$injectFragCoordFlip(StringBuilder fs, String fragment) {
        boolean[] present = new boolean[FRAG_COORD_FLIP_TOKENS.length];
        String renamed = facet$renameFragCoordFlipTokens(fragment, present);
        if (renamed == fragment) {
            return fragment;
        }
        fs.append("layout(push_constant) uniform FacetFragCoordFlip { vec2 facet_fragCoordY; };\n");
        if (present[0]) {
            fs.append("vec4 facet_fragCoord() { return vec4(gl_FragCoord.x, "
                    + "gl_FragCoord.y * facet_fragCoordY.x + facet_fragCoordY.y, "
                    + "gl_FragCoord.z, gl_FragCoord.w); }\n");
        }
        if (present[1]) {
            facet$appendDerivativeWrappers(fs, "dFdy", "facet_dFdy");
        }
        if (present[2]) {
            facet$appendDerivativeWrappers(fs, "dFdyFine", "facet_dFdyFine");
        }
        if (present[3]) {
            facet$appendDerivativeWrappers(fs, "dFdyCoarse", "facet_dFdyCoarse");
        }
        if (present[4]) {
            fs.append("vec2 facet_pointCoord() { return vec2(gl_PointCoord.x, "
                    + "gl_PointCoord.y * facet_fragCoordY.x + max(0.0, -facet_fragCoordY.x)); }\n");
        }
        return renamed;
    }

    private static String facet$injectHalfResFragCoord(StringBuilder fs, String fragment) {
        if (!FRAG_COORD_TOKEN.matcher(fragment).find()) {
            return fragment;
        }
        fs.append("layout(push_constant) uniform FacetHalfResFragCoord { vec2 facet_fragCoordScaleBias; };\n");
        fs.append("vec4 facet_fragCoord() { return vec4("
                + "gl_FragCoord.xy * facet_fragCoordScaleBias.x + facet_fragCoordScaleBias.y, "
                + "gl_FragCoord.z, gl_FragCoord.w); }\n");
        return FRAG_COORD_TOKEN.matcher(fragment).replaceAll("facet_fragCoord()");
    }

    /** The four overloads of one derivative wrapper family: the value scales by facet_fragCoordY.x. */
    private static void facet$appendDerivativeWrappers(StringBuilder fs, String builtin, String wrapper) {
        for (String type : new String[] {"float", "vec2", "vec3", "vec4"}) {
            fs.append(type).append(' ').append(wrapper).append('(').append(type)
                    .append(" facet_v) { return ").append(builtin)
                    .append("(facet_v) * facet_fragCoordY.x; }\n");
        }
    }

    // -- synthesized vertex outputs for fragment-only varyings ----------------------------------

    private static final Pattern SYNTHESIZED_TEXCOORD = Pattern.compile("^(glsm|facet)_TexCoord(\\d+)$");

    /**
     * The vertex output a fragment-only varying is synthesized from: the fragment declaration's own
     * shape under the vertex qualifier, so the cross-stage consistency checks below compare it
     * against the declaration it was copied from and pass by construction. Two shapes keep the
     * refusal instead: a name the vertex stage already declares as an attribute (the synthesized
     * output would collide with it in the emitted stage), and a type with no zero value.
     */
    private static void mergeStageUniform(Map<String, Declaration> uniforms, Declaration d) {
        Declaration seen = uniforms.putIfAbsent(d.name, d);
        if (seen == null) {
            return;
        }
        if (!seen.type.equals(d.type) || seen.arrayLength != d.arrayLength) {
            throw new IllegalArgumentException("uniform " + d.name + " is declared as " + seen.type
                    + " and " + d.type);
        }
        int mergedBinding = seen.explicitBinding >= 0 ? seen.explicitBinding : d.explicitBinding;
        if (seen.initializer == null && d.initializer != null) {
            uniforms.put(d.name, new Declaration(seen.qualifier, seen.type, seen.name,
                    seen.arrayLength, seen.explicitLocation, seen.interpolation, d.initializer,
                    seen.memoryQualifiers, mergedBinding));
        } else if (seen.initializer != null && d.initializer != null
                && !java.util.Arrays.equals(constantInitializer(seen), constantInitializer(d))) {
            throw new IllegalArgumentException("uniform " + d.name
                    + " is declared with different initializers in the two stages");
        } else if (mergedBinding != seen.explicitBinding) {
            uniforms.put(d.name, new Declaration(seen.qualifier, seen.type, seen.name,
                    seen.arrayLength, seen.explicitLocation, seen.interpolation, seen.initializer,
                    seen.memoryQualifiers, mergedBinding));
        }
    }

    private static Declaration synthesizeVertexOutput(Declaration fragmentDecl,
                                                      Map<String, Declaration> vertexAttributes) {
        if (vertexAttributes.containsKey(fragmentDecl.name)) {
            throw new IllegalArgumentException("fragment varying " + fragmentDecl.name + " has no vertex output"
                    + " and the vertex stage declares an attribute of the same name");
        }
        if (zeroValue(fragmentDecl.type) == null) {
            throw new IllegalArgumentException("fragment varying " + fragmentDecl.name + " has no vertex output"
                    + " and a value of type " + fragmentDecl.type + " cannot be synthesized");
        }
        return new Declaration("varying", fragmentDecl.type, fragmentDecl.name, fragmentDecl.arrayLength,
                fragmentDecl.explicitLocation, fragmentDecl.interpolation, null);
    }

    /**
     * The wrapper-main assignments for the synthesized outputs, in synthesis order: fed from the
     * matching multi-texcoord attribute where the vertex stage declares one of the same type (the
     * fixed-function passthrough's own feed shape), zero-filled everywhere else.
     */
    private static String synthesizedAssignments(List<Declaration> synthesized,
                                                 Map<String, Declaration> vertexAttributes) {
        if (synthesized.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (Declaration d : synthesized) {
            String feed = null;
            Matcher texCoord = SYNTHESIZED_TEXCOORD.matcher(d.name);
            if (d.arrayLength == 0 && texCoord.matches()) {
                Declaration attribute = vertexAttributes.get(
                        texCoord.group(1) + "_MultiTexCoord" + texCoord.group(2));
                if (attribute != null && attribute.type.equals(d.type)) {
                    feed = attribute.name;
                }
            }
            if (feed != null) {
                out.append("    ").append(d.name).append(" = ").append(feed).append(";\n");
            } else if (d.arrayLength > 0) {
                for (int i = 0; i < d.arrayLength; i++) {
                    out.append("    ").append(d.name).append('[').append(i).append("] = ")
                            .append(zeroValue(d.type)).append(";\n");
                }
            } else {
                out.append("    ").append(d.name).append(" = ").append(zeroValue(d.type)).append(";\n");
            }
        }
        return out.toString();
    }

    /** The constant zero of a synthesizable varying type, or null for a type with no zero (a struct). */
    private static String zeroValue(String type) {
        return switch (type) {
            case "float", "double" -> "0.0";
            case "int" -> "0";
            case "uint" -> "0u";
            case "bool" -> "false";
            case "vec2", "vec3", "vec4", "dvec2", "dvec3", "dvec4" -> type + "(0.0)";
            case "ivec2", "ivec3", "ivec4" -> type + "(0)";
            case "uvec2", "uvec3", "uvec4" -> type + "(0)";
            case "bvec2", "bvec3", "bvec4" -> type + "(false)";
            case "mat2", "mat3", "mat4", "mat2x2", "mat2x3", "mat2x4", "mat3x2", "mat3x3", "mat3x4",
                    "mat4x2", "mat4x3", "mat4x4" -> type + "(0.0)";
            default -> null;
        };
    }

    // -- uniform/buffer block binding assignment --------------------------------------------------

    /**
     * A block declaration's head: an optional layout, optional memory qualifiers, the storage
     * word, the block name and the opening brace. Group 1 is the layout's inside (null when the
     * declaration carries no layout), group 2 the storage word, group 3 the block name. Anonymous
     * blocks (no name before the brace) do not match and keep the refusal they get today: GL
     * itself cannot address one by name either, so there is no runtime contract to honour.
     */
    private static final Pattern BLOCK_HEAD = Pattern.compile(
            "(?<![\\w.])(?:layout\\s*\\(([^)]*)\\)\\s*)?"
                    + "(?:(?:readonly|writeonly|coherent|volatile|restrict)\\s+)*"
                    + "(uniform|buffer)\\s+(\\w+)\\s*\\{");
    /** What may follow a block's closing brace: an optional instance name (optionally arrayed) and the semicolon. */
    private static final Pattern BLOCK_TAIL = Pattern.compile(
            "\\s*(?:\\w+\\s*(?:\\[\\s*\\d*\\s*\\])?\\s*)?;");
    private static final Pattern LAYOUT_SET = Pattern.compile("\\bset\\s*=\\s*" + LAYOUT_VALUE);
    private static final Pattern LAYOUT_BINDING = Pattern.compile("\\bbinding\\s*=\\s*" + LAYOUT_VALUE);
    private static final Pattern LAYOUT_PAIR_TOKEN = Pattern.compile("^(?:set|binding)\\s*=.*$");

    /** One block declaration found in one stage's body text, with the spans the rewrite needs. */
    private static final class BlockDecl {
        final String name;
        final String storage;
        final String members;
        final String layoutText;
        final int layoutStart;
        final int layoutEnd;
        final int headStart;

        BlockDecl(String name, String storage, String members, String layoutText,
                  int layoutStart, int layoutEnd, int headStart) {
            this.name = name;
            this.storage = storage;
            this.members = members;
            this.layoutText = layoutText;
            this.layoutStart = layoutStart;
            this.layoutEnd = layoutEnd;
            this.headStart = headStart;
        }
    }

    /** One block name merged across the stages that declare it, with its resolved descriptor pair. */
    private static final class MergedBlock {
        final String name;
        final String storage;
        final String membersNormalized;
        BlockDecl vertexDecl;
        BlockDecl fragmentDecl;
        Integer specifiedSet;
        Integer specifiedBinding;
        int set;
        int binding;
        boolean resolved;

        MergedBlock(BlockDecl first) {
            this.name = first.name;
            this.storage = first.storage;
            this.membersNormalized = normalizeBlockMembers(first.members);
        }
    }

    private static long descriptorPair(int set, int binding) {
        return ((long) set << 32) | (binding & 0xFFFFFFFFL);
    }

    /**
     * Gives every named uniform/buffer block in the two stage bodies a deterministic descriptor
     * pair and rewrites the declarations' layouts to carry it, in place. Returns the rewritten
     * stage bodies and appends the resolved table to {@code out}, in first-appearance order
     * (vertex stage first). An unspelled block's pair is assigned here - the first set-0
     * binding this lowering does not itself own (the packed uniform block, the samplers and
     * images, the GLSM stage-1 headers). A spelled pair's fate depends on
     * {@code spelledPairsAreClaims}: on the guest routes a spelled binding is a GL binding
     * point, state in a per-storage-class index space, never a descriptor claim, so the pair
     * is assigned the same way and the spelling is recorded in the table as the block's
     * declared point instead; on the pack route the spelled pair is a descriptor claim the
     * pack's binding plan is built from, so it is kept - and a claim that collides with a
     * seat this lowering owns or with another block's claim is a refusal, never a silent
     * renumbering of one side away from the other. A block declared in both stages must
     * agree on storage, member text and spelled layout, the same agreement GL's link step
     * demands.
     */
    private static String[] assignBlockBindings(String vertex, String fragment, boolean direct,
                                                int samplerCount, int imageCount, boolean packedBlockReserved,
                                                boolean regionReserved, boolean perFrameReserved,
                                                boolean drawDataReserved,
                                                boolean spelledPairsAreClaims,
                                                List<BlockBinding> out) {
        List<BlockDecl> vertexBlocks = scanBlocks(vertex, "vertex");
        List<BlockDecl> fragmentBlocks = scanBlocks(fragment, "fragment");
        if (vertexBlocks.isEmpty() && fragmentBlocks.isEmpty()) {
            return new String[] {vertex, fragment};
        }
        Map<String, MergedBlock> merged = new LinkedHashMap<>();
        for (BlockDecl decl : vertexBlocks) {
            MergedBlock block = merged.computeIfAbsent(decl.name, name -> new MergedBlock(decl));
            if (block.vertexDecl != null) {
                throw new IllegalArgumentException(
                        "block " + decl.name + " is declared twice in the vertex stage");
            }
            mergeBlock(block, decl);
            block.vertexDecl = decl;
        }
        for (BlockDecl decl : fragmentBlocks) {
            MergedBlock block = merged.computeIfAbsent(decl.name, name -> new MergedBlock(decl));
            if (block.fragmentDecl != null) {
                throw new IllegalArgumentException(
                        "block " + decl.name + " is declared twice in the fragment stage");
            }
            mergeBlock(block, decl);
            block.fragmentDecl = decl;
        }
        java.util.Set<Long> used = new java.util.HashSet<>();
        if (direct) {
            // The direct route's pipeline layout owns set 0 binding 0 for the packed block
            // unconditionally, and its samplers and images live in set 1, samplers first.
            used.add(descriptorPair(0, 0));
            for (int i = 0; i < samplerCount + imageCount; i++) {
                used.add(descriptorPair(1, i));
            }
        } else {
            for (int i = 0; i < samplerCount + imageCount; i++) {
                used.add(descriptorPair(0, i));
            }
            if (packedBlockReserved) {
                used.add(descriptorPair(0, samplerCount + imageCount));
            }
            if (regionReserved) {
                used.add(descriptorPair(0, samplerCount + imageCount + 1));
            }
            if (perFrameReserved) {
                used.add(descriptorPair(0, samplerCount + imageCount + 2));
            }
            if (drawDataReserved) {
                // The window supply's draw record array (P0-4): its seat is
                // fixed by PackDrawData, not by the sampler arithmetic, so a
                // pack block claiming it refuses as a claim on an owned seat
                // and the free-seat assignment below never lands on it.
                used.add(descriptorPair(0, PackDrawData.BINDING));
            }
        }
        if (spelledPairsAreClaims) {
            // Claims are seated before any assignment, so an unspelled block can never
            // take a claimed seat; a claim on a seat this lowering owns, or on another
            // block's claim, refuses instead of re-pointing either side.
            for (MergedBlock block : merged.values()) {
                if (block.specifiedBinding == null) {
                    continue;
                }
                block.set = block.specifiedSet == null ? 0 : block.specifiedSet;
                block.binding = block.specifiedBinding;
                if (!used.add(descriptorPair(block.set, block.binding))) {
                    throw new IllegalArgumentException("block " + block.name + " declares set " + block.set
                            + ", binding " + block.binding + ", which another part of the lowered program owns");
                }
                block.resolved = true;
            }
        }
        for (MergedBlock block : merged.values()) {
            if (!block.resolved) {
                int binding = 0;
                while (used.contains(descriptorPair(0, binding))) {
                    binding++;
                }
                block.set = 0;
                block.binding = binding;
                used.add(descriptorPair(0, binding));
            }
            out.add(new BlockBinding(block.name, block.storage, block.set, block.binding,
                    block.specifiedBinding == null ? -1 : block.specifiedBinding));
        }
        return new String[] {rewriteBlocks(vertex, vertexBlocks, merged),
                rewriteBlocks(fragment, fragmentBlocks, merged)};
    }

    private static void mergeBlock(MergedBlock block, BlockDecl decl) {
        if (!block.storage.equals(decl.storage)) {
            throw new IllegalArgumentException("block " + decl.name + " is declared as " + block.storage
                    + " in one stage and " + decl.storage + " in the other");
        }
        if (!block.membersNormalized.equals(normalizeBlockMembers(decl.members))) {
            throw new IllegalArgumentException(
                    "block " + decl.name + " is declared with different members across the stages");
        }
        if (decl.layoutText == null) {
            return;
        }
        Matcher set = LAYOUT_SET.matcher(decl.layoutText);
        if (set.find()) {
            int value = layoutQualifierValue(set.group(1));
            if (block.specifiedSet != null && block.specifiedSet != value) {
                throw new IllegalArgumentException("block " + decl.name + " declares set " + block.specifiedSet
                        + " in one stage and " + value + " in the other");
            }
            block.specifiedSet = value;
        }
        Matcher binding = LAYOUT_BINDING.matcher(decl.layoutText);
        if (binding.find()) {
            int value = layoutQualifierValue(binding.group(1));
            if (block.specifiedBinding != null && block.specifiedBinding != value) {
                throw new IllegalArgumentException("block " + decl.name + " declares binding "
                        + block.specifiedBinding + " in one stage and " + value + " in the other");
            }
            block.specifiedBinding = value;
        }
    }

    private static List<BlockDecl> scanBlocks(String source, String stage) {
        List<BlockDecl> out = new ArrayList<>();
        List<int[]> commentSpans = commentSpans(source);
        Matcher m = BLOCK_HEAD.matcher(source);
        int from = 0;
        while (from < source.length()) {
            m.region(from, source.length());
            if (!m.find()) {
                break;
            }
            if (onPreprocessorLine(source, m.start()) || insideSpans(commentSpans, m.start())) {
                from = m.end();
                continue;
            }
            String name = m.group(3);
            int open = m.end() - 1;
            int close = matchBrace(source, open);
            if (close < 0) {
                throw new IllegalArgumentException(
                        "block " + name + " in the " + stage + " stage has no closing brace");
            }
            Matcher tail = BLOCK_TAIL.matcher(source);
            tail.region(close + 1, source.length());
            if (!tail.lookingAt()) {
                throw new IllegalArgumentException("block " + name + " in the " + stage
                        + " stage is not closed by an instance name or a semicolon");
            }
            int layoutStart = -1;
            int layoutEnd = -1;
            if (m.group(1) != null) {
                layoutStart = m.start();
                layoutEnd = m.end(1) + 1;
            }
            out.add(new BlockDecl(name, m.group(2), source.substring(open + 1, close), m.group(1),
                    layoutStart, layoutEnd, m.start()));
            from = tail.end();
        }
        return out;
    }

    /** The [start, end) spans of the source's comments and string literals, in order. */
    private static List<int[]> commentSpans(String source) {
        List<int[]> spans = new ArrayList<>();
        int i = 0;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '/') {
                int eol = source.indexOf('\n', i + 2);
                int end = eol < 0 ? n : eol;
                spans.add(new int[] {i, end});
                i = end;
            } else if (c == '/' && i + 1 < n && source.charAt(i + 1) == '*') {
                int close = source.indexOf("*/", i + 2);
                int end = close < 0 ? n : close + 2;
                spans.add(new int[] {i, end});
                i = end;
            } else if (c == '"') {
                int j = i + 1;
                while (j < n && source.charAt(j) != '"') {
                    if (source.charAt(j) == '\\') {
                        j++;
                    }
                    j++;
                }
                int end = Math.min(n, j + 1);
                spans.add(new int[] {i, end});
                i = end;
            } else {
                i++;
            }
        }
        return spans;
    }

    private static boolean insideSpans(List<int[]> spans, int offset) {
        for (int[] span : spans) {
            if (offset >= span[0] && offset < span[1]) {
                return true;
            }
            if (span[0] > offset) {
                return false;
            }
        }
        return false;
    }

    /** The offset of the brace closing the one at {@code open}, skipping comments and string literals; -1 if none. */
    private static int matchBrace(String source, int open) {
        int depth = 0;
        int i = open;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '/') {
                int eol = source.indexOf('\n', i + 2);
                i = eol < 0 ? n : eol + 1;
                continue;
            }
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '*') {
                int end = source.indexOf("*/", i + 2);
                if (end < 0) {
                    return -1;
                }
                i = end + 2;
                continue;
            }
            if (c == '"') {
                i++;
                while (i < n && source.charAt(i) != '"') {
                    if (source.charAt(i) == '\\') {
                        i++;
                    }
                    i++;
                }
                i++;
                continue;
            }
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
            i++;
        }
        return -1;
    }

    /** Member text with comments stripped and whitespace collapsed: the cross-stage agreement form. */
    private static String normalizeBlockMembers(String members) {
        String withoutComments = BLOCK_MEMBER_LINE_COMMENT
                .matcher(BLOCK_MEMBER_BLOCK_COMMENT.matcher(members).replaceAll(" ")).replaceAll(" ");
        return BLOCK_MEMBER_WHITESPACE.matcher(withoutComments).replaceAll(" ").trim();
    }

    /**
     * Rewrites one stage's block layouts to the merged pairs. The declaration stays where the
     * source put it; only its layout token changes (or is inserted at the head). A declaration
     * whose layout names no memory layout standard gains the storage's default (std140 for a
     * uniform block, std430 for a buffer block): the pair alone is what shaderc demands, and a
     * standard the source never chose must not be invented beyond that default.
     */
    private static String rewriteBlocks(String source, List<BlockDecl> decls, Map<String, MergedBlock> merged) {
        if (decls.isEmpty()) {
            return source;
        }
        StringBuilder out = new StringBuilder(source);
        for (int i = decls.size() - 1; i >= 0; i--) {
            BlockDecl decl = decls.get(i);
            MergedBlock block = merged.get(decl.name);
            List<String> tokens = new ArrayList<>();
            boolean hasStandard = false;
            if (decl.layoutText != null) {
                for (String trimmed : layoutCommaTokens(decl.layoutText, false)) {
                    if (LAYOUT_PAIR_TOKEN.matcher(trimmed).matches()) {
                        continue;
                    }
                    if (trimmed.equals("std140") || trimmed.equals("std430")
                            || trimmed.equals("shared") || trimmed.equals("packed")) {
                        hasStandard = true;
                    }
                    tokens.add(trimmed);
                }
            }
            if (!hasStandard) {
                tokens.add("uniform".equals(decl.storage) ? "std140" : "std430");
            }
            String layout = "layout(set = " + block.set + ", binding = " + block.binding
                    + ", " + String.join(", ", tokens) + ")";
            if (decl.layoutStart >= 0) {
                out.replace(decl.layoutStart, decl.layoutEnd, layout);
            } else {
                out.insert(decl.headStart, layout + " ");
            }
        }
        return out.toString();
    }

    /**
     * {@return one layout token with its token whitespace removed}.
     * Token whitespace is ASCII: {@code String.trim} would also strip
     * control pads, recognising a control-padded {@code std140} or
     * set/binding pair as canonical, even though an em-space pad already
     * keeps its pad and is carried unrecognised into the rewritten layout.
     * Pure, so the contract test judges it without a shader.
     */
    static String layoutToken(String token) {
        return asciiTrim(token);
    }

    /**
     * The non-empty comma-separated tokens of one layout qualifier list,
     * each trimmed, in written order. The commas and the trim bounds are
     * found in {@code layoutText} itself and each kept token is copied out
     * once, instead of {@code split(",")} copying every raw token into an
     * array and the trim then copying each padded token again (the usual
     * {@code std140, binding = 1} spelling pads every token after the
     * first). Both callers skipped empty tokens, so the split's
     * trailing-empty ruling is unobservable here. The two callers trim
     * differently and keep doing so: the block rewrite trims ASCII token
     * whitespace only ({@link #layoutToken}), while the image-format scan
     * strips Unicode whitespace ({@code String.strip}, whose alphabet is
     * {@link Character#isWhitespace(char)} for the BMP pads a layout can
     * carry); {@code unicodeStrip} selects that alphabet, never a merged
     * one. Pure, so the contract test judges it without a shader.
     */
    static List<String> layoutCommaTokens(String layoutText, boolean unicodeStrip) {
        List<String> tokens = new ArrayList<>();
        int partStart = 0;
        for (int i = 0; i <= layoutText.length(); i++) {
            if (i < layoutText.length() && layoutText.charAt(i) != ',') {
                continue;
            }
            int start = partStart;
            int end = i;
            partStart = i + 1;
            while (start < end && isLayoutPad(layoutText.charAt(start), unicodeStrip)) {
                start++;
            }
            while (end > start && isLayoutPad(layoutText.charAt(end - 1), unicodeStrip)) {
                end--;
            }
            if (start < end) {
                tokens.add(layoutText.substring(start, end));
            }
        }
        return tokens;
    }

    private static boolean isLayoutPad(char c, boolean unicodeStrip) {
        return unicodeStrip ? Character.isWhitespace(c) : isAsciiWhitespace(c);
    }

    /**
     * The value of one captured layout qualifier constant ({@link #LAYOUT_VALUE}),
     * read in its written radix: {@code 0x}/{@code 0X} hex, a leading {@code 0}
     * octal, otherwise decimal, with an optional {@code u}/{@code U} suffix.
     * Decimal spellings read exactly as the bare {@code Integer.parseInt} this
     * replaces; {@code 08}/{@code 09} are not GLSL literals and refuse with the
     * same {@link NumberFormatException} an overflowing decimal already threw,
     * instead of seating the declaration at 8/9.
     */
    static int layoutQualifierValue(String token) {
        // Perf seat 485 under #1822: the token is read from bounds in place
        // instead of copying the digits out (and, for hex, copying them
        // again past the prefix) just to parse them. Decimal spellings use
        // the bounds parseInt; hex/octal scan their digits in place, which
        // measured faster than the bounds parseInt at those radices. Every
        // spelling and refusal is unchanged, including the signed hex form
        // (0x+10), invalid octal (08), overflow, and the non-ASCII digits
        // Integer.parseInt accepts, which fall back to it below.
        int end = token.length();
        if (end > 0 && (token.charAt(end - 1) == 'u' || token.charAt(end - 1) == 'U')) {
            end--;
        }
        if (end >= 2 && token.charAt(0) == '0'
                && (token.charAt(1) == 'x' || token.charAt(1) == 'X')) {
            return scanRadixDigits(token, 2, end, 16);
        }
        if (end > 1 && token.charAt(0) == '0') {
            return scanRadixDigits(token, 0, end, 8);
        }
        return parseIntBounds(token, 0, end, 10);
    }

    /**
     * {@code Integer.parseInt} over {@code text[start, end)} at {@code radix},
     * with the refusal message naming only that span, exactly as parsing the
     * copied substring named it (the bounds form names the whole string).
     * The copy is made only on the refusal path.
     */
    private static int parseIntBounds(String text, int start, int end, int radix) {
        try {
            return Integer.parseInt(text, start, end, radix);
        } catch (NumberFormatException refusal) {
            String message = "For input string: \"" + text.substring(start, end) + "\""
                    + (radix == 10 ? "" : " under radix " + radix);
            if (message.equals(refusal.getMessage())) {
                throw refusal;
            }
            throw new NumberFormatException(message);
        }
    }

    /**
     * The value of the ASCII digits in {@code text[start, end)} at
     * {@code radix}, ruling exactly as {@code Integer.parseInt} on that span:
     * an optional sign, at least one digit, no digit at or past the radix,
     * and the same overflow refusal. A non-ASCII character hands the whole
     * span back to {@link #parseIntBounds}, so the Unicode digits parseInt
     * accepts keep their value and every other spelling its refusal.
     */
    private static int scanRadixDigits(String text, int start, int end, int radix) {
        int i = start;
        boolean negative = false;
        if (i < end && (text.charAt(i) == '+' || text.charAt(i) == '-')) {
            negative = text.charAt(i) == '-';
            i++;
        }
        if (i >= end) {
            throw radixRefusal(text, start, end, radix);
        }
        int limit = negative ? Integer.MIN_VALUE : -Integer.MAX_VALUE;
        int multiplyLimit = limit / radix;
        int result = 0;
        while (i < end) {
            char c = text.charAt(i++);
            if (c > 0x7F) {
                return parseIntBounds(text, start, end, radix);
            }
            int digit = c - '0';
            if (digit > 9) {
                digit = (c | 32) - 'a' + 10;
                if (digit < 10 || digit > 35) {
                    digit = -1;
                }
            }
            if (digit < 0 || digit >= radix || result < multiplyLimit) {
                throw radixRefusal(text, start, end, radix);
            }
            result *= radix;
            if (result < limit + digit) {
                throw radixRefusal(text, start, end, radix);
            }
            result -= digit;
        }
        return negative ? result : -result;
    }

    private static NumberFormatException radixRefusal(String text, int start, int end, int radix) {
        return new NumberFormatException("For input string: \"" + text.substring(start, end)
                + "\" under radix " + radix);
    }

    /**
     * The draw-buffer index of one captured {@code gl_FragData[...]} constant, read in its
     * written radix by {@link #layoutQualifierValue}. An invalid octal spelling
     * ({@code 08}) or an overflowing constant refuses as the same
     * {@link IllegalArgumentException} the ceiling and dynamic-index refusals use,
     * instead of escaping as a bare {@link NumberFormatException}.
     */
    private static int fragDataIndex(String token) {
        try {
            return layoutQualifierValue(token);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "gl_FragData[" + token + "] is not a valid constant draw-buffer index", e);
        }
    }

    /**
     * Lowers the legacy fragment outputs ({@code gl_FragColor} and
     * {@code gl_FragData[n]}) to the declared {@code facet_} outputs, exactly
     * as the three regex passes ruled, in one candidate pass over the
     * {@code gl_Frag} occurrences instead of three whole-source regex scans
     * and their intermediate copies on every fragment stage, including a
     * modern stage that mentions neither name. A candidate lowers exactly
     * when it spells {@code gl_FragColor} with no ASCII word character on
     * either flank, or {@code gl_FragData} with no ASCII word character
     * before it and a layout-value index in brackets after optional regex
     * whitespace, so longer identifiers and dynamic indices stay verbatim
     * (the caller's {@code gl_FragData} check then refuses a dynamic index)
     * and a source with no lowering comes back as the same instance. The
     * flank ruling comes before the index parse, so a glued
     * {@code xgl_FragData[08]} stays verbatim instead of throwing. One
     * cross-pass ruling is kept: an exact-zero {@code gl_FragData[0]} was
     * replaced by the earlier pass, whose {@code facet_FragColor} ends in a
     * word character, so a {@code gl_FragData} candidate glued directly
     * behind it (and not itself exact-zero) never matched the later pass
     * and stays verbatim here too. A candidate that would lower beside a
     * non-ASCII neighbour hands the whole source back to the original
     * patterns, whose combining-mark boundary ruling is not the ASCII one.
     */
    // Package-private so the contract tests can pin it directly.
    static String lowerLegacyFragOutputs(String s) {
        int at = s.indexOf("gl_Frag");
        if (at < 0) {
            return s;
        }
        StringBuilder out = null;
        int copied = 0;
        int prevExactZeroEnd = -1;
        while (at >= 0) {
            String replacement = null;
            int end = -1;
            boolean exactZeroData = false;
            boolean nonAsciiFlank = false;
            if (s.startsWith("gl_FragColor", at)) {
                int tail = at + 12;
                if (tail == s.length() || !isAsciiWordChar(s.charAt(tail))) {
                    replacement = "facet_FragColor";
                    end = tail;
                    nonAsciiFlank = tail < s.length() && s.charAt(tail) > 127;
                }
            } else if (s.startsWith("gl_FragData", at)) {
                int i = skipRegexWhitespace(s, at + 11);
                if (i < s.length() && s.charAt(i) == '[') {
                    i = skipRegexWhitespace(s, i + 1);
                    int tokenStart = i;
                    i = layoutValueEnd(s, i);
                    if (i > tokenStart) {
                        int j = skipRegexWhitespace(s, i);
                        if (j < s.length() && s.charAt(j) == ']') {
                            boolean exactZero = exactZeroData =
                                    i - tokenStart == 1 && s.charAt(tokenStart) == '0';
                            if (at == prevExactZeroEnd && !exactZero) {
                                // Glued by the exact-zero replacement above.
                            } else if (at > 0 && s.charAt(at - 1) > 127) {
                                return lowerLegacyFragOutputsByPattern(s);
                            } else if (at == 0 || !isAsciiWordChar(s.charAt(at - 1))) {
                                int index = fragDataIndex(s.substring(tokenStart, i));
                                replacement = index == 0
                                        ? "facet_FragColor" : "facet_FragData" + index;
                                end = j + 1;
                            }
                        }
                    }
                }
            }
            if (replacement != null && at > 0 && s.charAt(at - 1) > 127) {
                nonAsciiFlank = true;
            }
            if (replacement != null && nonAsciiFlank
                    && (at == 0 || !isAsciiWordChar(s.charAt(at - 1)))) {
                return lowerLegacyFragOutputsByPattern(s);
            }
            if (replacement != null && at > 0 && isAsciiWordChar(s.charAt(at - 1))) {
                replacement = null;
            }
            if (replacement != null) {
                if (out == null) {
                    out = new StringBuilder(s.length());
                }
                out.append(s, copied, at).append(replacement);
                copied = end;
                prevExactZeroEnd = exactZeroData ? end : -1;
                at = s.indexOf("gl_Frag", end);
            } else {
                at = s.indexOf("gl_Frag", at + 1);
            }
        }
        return out == null ? s : out.append(s, copied, s.length()).toString();
    }

    /** The original three regex passes, kept for the non-ASCII flank ruling above. */
    private static String lowerLegacyFragOutputsByPattern(String fragment) {
        fragment = FRAG_DATA0_PATTERN.matcher(
                FRAG_COLOR_PATTERN.matcher(fragment).replaceAll("facet_FragColor"))
                .replaceAll("facet_FragColor");
        Matcher fragData = FRAG_DATA_PATTERN.matcher(fragment);
        StringBuffer lowered = new StringBuffer(fragment.length());
        while (fragData.find()) {
            int index = fragDataIndex(fragData.group(1));
            fragData.appendReplacement(lowered, Matcher.quoteReplacement(
                    index == 0 ? "facet_FragColor" : "facet_FragData" + index));
        }
        fragData.appendTail(lowered);
        return lowered.toString();
    }

    /** End of the {@link #LAYOUT_VALUE} token starting at {@code i}, or {@code i} if none starts there. */
    private static int layoutValueEnd(String s, int i) {
        int n = s.length();
        if (i + 2 < n && s.charAt(i) == '0' && (s.charAt(i + 1) == 'x' || s.charAt(i + 1) == 'X')
                && isHexDigit(s.charAt(i + 2))) {
            i += 2;
            while (i < n && isHexDigit(s.charAt(i))) {
                i++;
            }
        } else {
            int start = i;
            while (i < n && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                i++;
            }
            if (i == start) {
                return i;
            }
        }
        if (i < n && (s.charAt(i) == 'u' || s.charAt(i) == 'U')) {
            i++;
        }
        return i;
    }

    private static boolean isHexDigit(char c) {
        return c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F';
    }

    private static int skipRegexWhitespace(String s, int i) {
        while (i < s.length() && isAsciiWhitespace(s.charAt(i))) {
            i++;
        }
        return i;
    }

    private static String asciiTrim(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isAsciiWhitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000b' || c == '\f' || c == '\r';
    }

    /**
     * Words a {@code #version 110/120} source may use as names that GLSL 450 reserves (measured: GTCEu's
     * {@code blackhole.frag} names its sampler {@code texture}; Albedo's fastlight/entitylight name theirs
     * {@code sampler}, which 450 tokenises as the SAMPLER keyword, so the re-emitted declaration died in
     * shaderc with "syntax error, unexpected SAMPLER"). They are renamed in both stages; the reported
     * interface keeps the GL name, because that is what {@code glGetUniformLocation} is asked for.
     * In a modern-dialect source {@code sampler} is also the sampler-object type keyword, and
     * {@code shared} is the compute shared-memory storage qualifier; those keyword positions
     * ({@code uniform highp sampler name;}, {@code shared float tile[64];}) are guarded in
     * {@link #renameReserved} and survive, while every name-position occurrence is renamed on
     * both dialect patterns.
     */
    private static final java.util.Set<String> RESERVED_IN_450 = java.util.Set.of("texture", "sample", "sampler",
            "buffer", "shared", "input", "output", "filter", "image", "active", "common", "partition", "patch", "resource",
            "subroutine", "precise", "coherent", "restrict", "readonly", "writeonly", "smooth", "noperspective",
            "centroid", "flat", "layout", "superp", "in", "out");
    private static final String RENAMED = "facet_r_";
    /** The escape {@code GlslTransformHelpers} leaves on a word reserved at the emitted version. */
    private static final String TRANSFORM_RENAMED = "facet_resv_";

    /**
     * {@return whether the comment-blanked source declares a {@code #version} of the modern dialect
     * (300 or above)}. Scanning the comment-blanked text keeps a {@code #version} mentioned inside a
     * line or block comment from selecting the modern reserved-word set for a legacy program, which
     * would then leave names such as {@code texture} unrenamed for GLSL 450 to refuse.
     */
    private static boolean modernDialect(String commentBlanked) {
        if (commentBlanked == null) {
            return false;
        }
        Matcher m = VERSION_NUMBER.matcher(commentBlanked);
        return m.find() && Integer.parseInt(m.group(1)) >= 300;
    }

    /**
     * Rewrites the {@code facet_resv_}-prefixed identifiers the shader transform leaves on
     * words reserved at the emitted version into this lowerer's {@code facet_r_} spelling.
     * Both prefixes are legal GLSL 450 identifiers, but the lowering's declaration parsing,
     * qualifier runs and source-level rewrites key on {@code facet_r_}; folding the two
     * spellings here also makes {@link #glName} report the source's GL name everywhere.
     */
    public static String normalizeReservedNames(String source) {
        if (source == null || !source.contains(TRANSFORM_RENAMED)) {
            return source;
        }
        StringBuilder out = null;
        int copied = 0;
        int at = 0;
        int length = source.length();
        while (at < length) {
            if (!isAsciiWordChar(source.charAt(at))) {
                at++;
                continue;
            }
            int start = at;
            while (at < length && isAsciiWordChar(source.charAt(at))) {
                at++;
            }
            if (source.startsWith(TRANSFORM_RENAMED, start)) {
                if (out == null) {
                    out = new StringBuilder(length + 16);
                }
                out.append(source, copied, start).append(RENAMED)
                        .append(source, start + TRANSFORM_RENAMED.length(), at);
                copied = at;
            }
        }
        if (out == null) {
            return source;
        }
        return out.append(source, copied, length).toString();
    }

    // Package-private pure seat so the contract test judges it without a shader.
    static String renameReserved(String source, boolean modernDialect) {
        source = normalizeReservedNames(source);
        Matcher m = (modernDialect ? RESERVED_WORDS_MODERN_PATTERN : RESERVED_WORDS_PATTERN).matcher(source);
        if (!m.find()) {
            return source;
        }
        // A block head spells its storage and memory words in keyword position
        // (layout(...) readonly buffer Name {): those words are the declaration's
        // grammar, not names the source chose, and renaming one unmakes the block
        // the binding assignment keys on - a source-declared SSBO in a graphics
        // stage (the terrain fetch blocks are the measured case) died in shaderc
        // as a syntax error at the renamed head. Reserved words inside a block
        // head's span are left exactly as spelled.
        List<int[]> headSpans = new ArrayList<>();
        Matcher heads = BLOCK_HEAD.matcher(source);
        while (heads.find()) {
            headSpans.add(new int[]{heads.start(), heads.end()});
        }
        StringBuilder sb = new StringBuilder(source.length() + 32);
        do {
            boolean inHead = false;
            for (int[] span : headSpans) {
                if (m.start() >= span[0] && m.start() < span[1]) {
                    inHead = true;
                    break;
                }
            }
            // The keyword positions the words sampler and shared legitimately occupy in a
            // modern source: the sampler-object type, spelled `uniform sampler name;` or
            // precision-qualified `uniform highp sampler name;`, and as a function
            // parameter `in sampler name` / `inout sampler name`; and the compute
            // shared-memory storage qualifier at a declaration head, spelled
            // `shared float tile[64];`. Those occurrences are grammar, not chosen names,
            // and renaming one unmakes the declaration (the precision-qualified sampler
            // died as an unlowered `facet_r_sampler` uniform type, the shared tile as a
            // syntax error at the renamed head). Every other occurrence is a name the
            // source chose (Albedo's `uniform sampler2D sampler;`, a local
            // `float shared;`), which 450 tokenises as a keyword and refuses.
            boolean samplerType = "sampler".equals(m.group())
                    && SAMPLER_TYPE_PRECEDERS.contains(precedingWord(source, m.start()));
            boolean sharedStorage = "shared".equals(m.group())
                    && sharedDeclaration(source, m.start(), m.end());
            m.appendReplacement(sb,
                    inHead || samplerType || sharedStorage ? m.group() : RENAMED + m.group());
        } while (m.find());
        m.appendTail(sb);
        return sb.toString();
    }

    /** The word (letters/digits/underscore run) immediately before {@code at}, skipping whitespace. */
    private static String precedingWord(String source, int at) {
        int end = at;
        // GLSL whitespace is ASCII: Character.isWhitespace also skips Unicode
        // whitespace and the FS-GS-RS-US controls, so a Unicode pad still
        // seated the following reserved word in keyword position.
        while (end > 0 && isAsciiWhitespace(source.charAt(end - 1))) {
            end--;
        }
        int start = end;
        while (start > 0) {
            char c = source.charAt(start - 1);
            if (!Character.isLetterOrDigit(c) && c != '_') {
                break;
            }
            start--;
        }
        return source.substring(start, end);
    }

    /** Words that may immediately precede the {@code sampler} object type in keyword position. */
    private static final java.util.Set<String> SAMPLER_TYPE_PRECEDERS = java.util.Set.of(
            "uniform", "lowp", "mediump", "highp", "in", "inout");
    /** Precision qualifiers, which may sit between {@code shared} and its type. */
    private static final java.util.Set<String> PRECISION_QUALIFIERS = java.util.Set.of(
            "lowp", "mediump", "highp");

    /**
     * {@return whether the {@code shared} at {@code [start, end)} is the compute
     * shared-memory storage qualifier}: it stands at a declaration head and is
     * followed by an optional precision qualifier, a type and a declarator name
     * ({@code shared float tile[64];}, {@code shared highp vec4 acc;}). A variable
     * the source named {@code shared} never has that shape: its declaration puts a
     * type before it and its uses put an operator, bracket or semicolon after it.
     */
    private static boolean sharedDeclaration(String source, int start, int end) {
        if (!declarationHead(source, start)) {
            return false;
        }
        int at = skipWhitespace(source, end);
        String word = wordAt(source, at);
        if (PRECISION_QUALIFIERS.contains(word)) {
            at = skipWhitespace(source, at + word.length());
            word = wordAt(source, at);
        }
        if (word.isEmpty()) {
            return false;
        }
        at = skipWhitespace(source, at + word.length());
        String name = wordAt(source, at);
        if (name.isEmpty()) {
            return false;
        }
        at = skipWhitespace(source, at + name.length());
        if (at >= source.length()) {
            return false;
        }
        char next = source.charAt(at);
        return next == ';' || next == '[' || next == ',' || next == '=';
    }

    /**
     * {@return whether {@code start} opens a declaration}: nothing but whitespace
     * before it on its line and the previous token ends a declaration or a block,
     * a preprocessor line precedes it, or it follows a {@code ;}/{@code {}/{@code }}
     * on the same line. A type or operator before the word means the word is a
     * name the source chose, not a qualifier.
     */
    private static boolean declarationHead(String source, int start) {
        int before = start;
        while (before > 0 && isAsciiWhitespace(source.charAt(before - 1))) {
            before--;
        }
        if (before == 0) {
            return true;
        }
        char prev = source.charAt(before - 1);
        if (prev == ';' || prev == '{' || prev == '}') {
            return true;
        }
        // First token on its line, with a preprocessor line above it: the
        // directive's own last word is not a type qualifying this one.
        int lineStart = source.lastIndexOf('\n', start - 1) + 1;
        if (!asciiTrim(source.substring(lineStart, start)).isEmpty()) {
            return false;
        }
        int prevLineEnd = lineStart - 1;
        while (prevLineEnd > 0) {
            int prevLineStart = source.lastIndexOf('\n', prevLineEnd - 1) + 1;
            String prevLine = asciiTrim(source.substring(prevLineStart, prevLineEnd));
            if (!prevLine.isEmpty()) {
                return prevLine.startsWith("#");
            }
            prevLineEnd = prevLineStart - 1;
        }
        return false;
    }

    /** The index of the first non-whitespace character at or after {@code at}. */
    private static int skipWhitespace(String source, int at) {
        while (at < source.length() && isAsciiWhitespace(source.charAt(at))) {
            at++;
        }
        return at;
    }

    /** The word (letters/digits/underscore run) starting at {@code at}, or empty if there is none. */
    private static String wordAt(String source, int at) {
        int end = at;
        while (end < source.length()) {
            char c = source.charAt(end);
            if (!Character.isLetterOrDigit(c) && c != '_') {
                break;
            }
            end++;
        }
        return source.substring(at, end);
    }

    /**
     * Function names GLSL 1.30 added as built-ins. A {@code #version} 120 (or unversioned) source may define
     * its own function under one of these names - Twilight Forest's pulsing_yellow defines
     * {@code float round(float)} - and in 120 that definition is the only {@code round} there is. Lowered to
     * {@code #version 450} it lands in the same overload set as glslang's built-in declaration, whose
     * parameter carries a {@code highp} precision qualifier the source's definition does not, and glslang
     * refuses the pair ("overloaded functions must have the same parameter precision qualifiers", item 726).
     */
    private static final Pattern BUILTIN_COLLIDING_DEFINITION = Pattern.compile(
            "(?<![\\w.])(\\w+)\\s+(round|roundEven|trunc)\\s*\\(([^;{}]*)\\)\\s*[{;]");
    /** Words the definition pattern's return-type slot must not hold: {@code return round(x);} is a call. */
    private static final java.util.Set<String> NOT_A_RETURN_TYPE = java.util.Set.of(
            "return", "if", "while", "for", "else", "do", "switch", "case", "sizeof");
    /** A call-shaped occurrence of a {@link #BUILTIN_COLLIDING_DEFINITION} name. */
    private static final Pattern BUILTIN_COLLIDING_CALL = Pattern.compile(
            "(?<![\\w.])(round|roundEven|trunc)\\s*\\(");

    /**
     * Renames a stage's own definitions of {@link #BUILTIN_COLLIDING_DEFINITION} names to
     * {@code facet_r_<name>}, the {@link #renameReserved} prefix, together with the calls that can
     * only mean those definitions: a call spelled after a definition of the same name whose
     * top-level argument count equals that definition's parameter count. Every other call keeps
     * the built-in's name - before the definition the name is not yet the source's function, and
     * at a different arity it cannot resolve to it - so a call that means the built-in keeps
     * meaning the built-in.
     * <p>
     * The rename used to stop at {@code #version} 130, on the ground that a 1.30+ definition and
     * a built-in call cannot be told apart. Measured since (Albedo, q-facet-v041-0067): the
     * direct route's modern-dialect inputs are legacy programs the GLSM transformer upgraded to
     * {@code #version 330 core}, definitions included, and the definition alone - no call needed -
     * already fails glslang at 450 with the precision-qualifier error above. A colliding
     * definition therefore never survives lowering today at any version, so renaming it (and
     * only the calls that can mean it) cannot change a program that compiles: it can only turn
     * a refused program into the one its author wrote. A function name is not part of the
     * uniform interface, so nothing in the reported {@code Result} changes.
     */
    private static String renameBuiltinCollidingFunctions(String source) {
        // name -> (parameter count -> end offset of the earliest definition with that count;
        // the definition pattern ends at the body's opening brace or the prototype's
        // semicolon, so a call inside the body already counts as "after the definition").
        Map<String, Map<Integer, Integer>> definitions = new LinkedHashMap<>();
        List<int[]> definitionNameSpans = new ArrayList<>();
        Matcher defs = BUILTIN_COLLIDING_DEFINITION.matcher(source);
        while (defs.find()) {
            if (NOT_A_RETURN_TYPE.contains(defs.group(1))) {
                continue;
            }
            definitions.computeIfAbsent(defs.group(2), name -> new LinkedHashMap<>())
                    .merge(parameterCount(defs.group(3)), defs.end(), Math::min);
            definitionNameSpans.add(new int[]{defs.start(2), defs.end(2)});
        }
        if (definitions.isEmpty()) {
            return source;
        }
        StringBuilder out = new StringBuilder(source.length() + 32);
        int copied = 0;
        Matcher calls = BUILTIN_COLLIDING_CALL.matcher(source);
        while (calls.find()) {
            Map<Integer, Integer> byArity = definitions.get(calls.group(1));
            if (byArity == null) {
                continue;
            }
            boolean rename;
            boolean isDefinitionName = false;
            for (int[] span : definitionNameSpans) {
                if (span[0] == calls.start(1) && span[1] == calls.end(1)) {
                    isDefinitionName = true;
                    break;
                }
            }
            if (isDefinitionName) {
                rename = true;
            } else {
                int openParen = calls.end() - 1;
                int closeParen = matchingParen(source, openParen);
                if (closeParen < 0) {
                    continue;
                }
                Integer definitionEnd = byArity.get(parameterCount(source.substring(openParen + 1, closeParen)));
                rename = definitionEnd != null && calls.start() >= definitionEnd;
            }
            if (rename) {
                out.append(source, copied, calls.start(1)).append(RENAMED).append(calls.group(1));
                copied = calls.end(1);
            }
        }
        out.append(source, copied, source.length());
        return out.toString();
    }

    /** The parameter count of a definition's parameter list text (empty or {@code void} is zero). */
    private static int parameterCount(String list) {
        String trimmed = list.strip();
        if (trimmed.isEmpty() || trimmed.equals("void")) {
            return 0;
        }
        int depth = 0;
        int count = 1;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == '(' || c == '[') {
                depth++;
            } else if (c == ')' || c == ']') {
                depth--;
            } else if (c == ',' && depth == 0) {
                count++;
            }
        }
        return count;
    }

    /**
     * Rewrites one stage's references to the uniforms {@code renames} covers (keyed by GL name), for the
     * stages that declare them. A stage that also declares the same name as an input/output, or whose body
     * declares a local variable or parameter under it, makes the name's meaning in that stage ambiguous to
     * a word-level rewrite, so those shapes are refused by name instead of renamed into a wrong program.
     */
    private static String renameUniformReferences(String body, List<Declaration> stageDecls,
                                                  Map<String, String> renames) {
        for (Declaration d : stageDecls) {
            if (!"uniform".equals(d.qualifier)) {
                continue;
            }
            String blockName = renames.get(glName(d.name));
            if (blockName == null) {
                continue;
            }
            for (Declaration other : stageDecls) {
                if (!"uniform".equals(other.qualifier) && other.name.equals(d.name)) {
                    throw new IllegalArgumentException("uniform " + d.name + " is also declared as a "
                            + other.qualifier + " in the same stage: the name collision this lowering "
                            + "renames around spans both meanings in one stage and is not lowered");
                }
            }
            Pattern shadowed = Pattern.compile(
                    "(?<![\\w.])(?!(?:return|if|while|for|switch|else|do|case)\\s)\\w+\\s+"
                            + Pattern.quote(d.name) + "(?=\\s*[,;=\\)\\[])");
            if (shadowed.matcher(body).find()) {
                throw new IllegalArgumentException("uniform " + d.name + " collides with an input/output "
                        + "name and is shadowed by a local declaration in a stage that declares it: "
                        + "not lowered");
            }
            body = Pattern.compile("\\b" + Pattern.quote(d.name) + "\\b").matcher(body)
                    .replaceAll(blockName);
        }
        return body;
    }

    /**
     * {@return the GL name an escaped identifier stands for} - the inverse of both the
     * shader transform's {@code facet_resv_} escape and this lowerer's {@code facet_r_}
     * escape, so reporting, binding tables and supply lookups key on the source's name.
     */
    public static String glName(String glslName) {
        if (glslName.startsWith(RENAMED)) {
            return glslName.substring(RENAMED.length());
        }
        if (glslName.startsWith(TRANSFORM_RENAMED)) {
            return glslName.substring(TRANSFORM_RENAMED.length());
        }
        return glslName;
    }

    /** {@return {@code glName} escaped out of the GLSL 450 reserved words, for re-emission}. */
    public static String glslName(String glName) {
        return RESERVED_IN_450.contains(glName) ? RENAMED + glName : glName;
    }

    /**
     * The whitelisted {@code #extension} lines {@code source} leaves in force,
     * in declaration order, ready to re-emit directly after {@code #version 450}
     * (the only seat glslang accepts). Read from the comment-stripped text, so a
     * commented-out declaration does not count, and a declaration in a branch the
     * source's own conditionals certainly reject does not count either: the
     * driver's preprocessor never sees it, so neither may this scan. The last
     * in-force declaration wins, so {@code enable} followed by {@code disable}
     * (or {@code all : disable}) leaves nothing to re-emit and a later
     * {@code enable} after a {@code disable} restores it; {@code warn} passes
     * through as written. A declaration in a branch the source's defines cannot
     * decide keeps the old count-it behaviour, matching extraction.
     * {@code imageExtensionAlreadyEmitted} suppresses the formatless-image line
     * when the shared header already carries it for a program with images.
     */
    private static String passthroughExtensions(String source, boolean imageExtensionAlreadyEmitted) {
        if (source == null) {
            return "";
        }
        String cleaned = VERSION.matcher(commentBlanked(source)).replaceAll("");
        byte[] activity = conditionalActivity(cleaned, true);
        java.util.Map<String, String> inForce = new java.util.LinkedHashMap<>();
        java.util.regex.Matcher matcher = EXTENSION_DECLARATION.matcher(cleaned);
        while (matcher.find()) {
            if (activity[matcher.start()] == REGION_INACTIVE) {
                continue;
            }
            String name = matcher.group(1);
            String behaviour = matcher.group(2);
            if ("all".equals(name)) {
                if ("disable".equals(behaviour)) {
                    inForce.clear();
                }
                continue;
            }
            if (!PASSTHROUGH_EXTENSIONS.contains(name)) {
                continue;
            }
            inForce.remove(name);
            if (!"disable".equals(behaviour)) {
                inForce.put(name, behaviour);
            }
        }
        StringBuilder out = new StringBuilder();
        for (java.util.Map.Entry<String, String> entry : inForce.entrySet()) {
            if (imageExtensionAlreadyEmitted
                    && "GL_EXT_shader_image_load_formatted".equals(entry.getKey())) {
                continue;
            }
            out.append("#extension ").append(entry.getKey()).append(" : ")
                    .append(entry.getValue()).append('\n');
        }
        return out.toString();
    }

    /** Public for the converter program machine's fallback stage heuristic, which reads the same cleaned text. */
    public static String strip(String source) {
        return stripDirectives(commentBlanked(source));
    }

    /**
     * {@return the source with comments blanked and CRLF normalised}, the text every scan pass reads.
     * A null source stays null so {@link #stripDirectives} keeps {@link #strip}'s refusal.
     */
    private static String commentBlanked(String source) {
        return source == null ? null : stripComments(source.replace("\r\n", "\n"));
    }

    /** {@return the comment-blanked text with {@code #version} and {@code #extension} lines removed}. */
    private static String stripDirectives(String commentBlanked) {
        if (commentBlanked == null) {
            throw new IllegalArgumentException("a stage has no source");
        }
        String s = VERSION.matcher(commentBlanked).replaceAll("");
        return EXTENSION.matcher(s).replaceAll("");
    }

    /**
     * Blanks the comments out of a source, one pass, the way GLSL itself lexes them: whichever comment form
     * opens first owns the text until its own end, so a {@code /*} inside a {@code //} comment opens nothing
     * and a {@code //} inside a block comment ends nothing. The two-pattern version this replaces ran the
     * block pattern over the whole text first, so a {@code /*} mentioned in a line comment (a note about a
     * block comment, a commented-out line carrying one) paired with the next real {@code *}{@code /} anywhere
     * below and ate the live code in between - declarations included, which then never reached the interface.
     * Comment characters become spaces and newlines stay, so the cleaned text keeps the source's line layout
     * for the line-anchored patterns that run on it. An unterminated block comment blanks to the end of the
     * source: the text after it is comment by the same lexing, and what it held is not code this lowering
     * may extract declarations from.
     */
    private static String stripComments(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '/') {
                out.append("  ");
                i += 2;
                while (i < n && source.charAt(i) != '\n') {
                    out.append(' ');
                    i++;
                }
            } else if (c == '/' && i + 1 < n && source.charAt(i + 1) == '*') {
                out.append("  ");
                i += 2;
                while (i < n && !(source.charAt(i) == '*' && i + 1 < n && source.charAt(i + 1) == '/')) {
                    out.append(source.charAt(i) == '\n' ? '\n' : ' ');
                    i++;
                }
                if (i < n) {
                    out.append("  ");
                    i += 2;
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    /**
     * {@return whether {@code offset} sits on a preprocessor line} - a line whose first non-whitespace
     * character is {@code #}. Declaration patterns run on raw text, and a preprocessor line's text is not
     * code: a {@code #define} body is stamped out by the compiler's expansion, at sites this lowering does
     * not model, so a declaration shape found there names the macro's own text, not an interface member.
     */
    private static boolean onPreprocessorLine(String text, int offset) {
        int lineStart = offset == 0 ? 0 : text.lastIndexOf('\n', offset - 1) + 1;
        int i = lineStart;
        while (i < offset && (text.charAt(i) == ' ' || text.charAt(i) == '\t' || text.charAt(i) == '\r')) {
            i++;
        }
        return i < offset && text.charAt(i) == '#';
    }

    // ----- Extraction-side conditional evaluation ----------------------------------------------------
    //
    // Declaration extraction used to read every branch of every preprocessor conditional, so one name spelled
    // with two types in exclusive branches (Complementary's shadowtex0: sampler2D under #ifdef COMPOSITE1,
    // sampler2DShadow in the #else) merged into a single interface entry and refused as a type collision, even
    // though the driver only ever compiles one of the spellings. The classification below follows the branch
    // the source's own #defines select - the same text the driver's preprocessor sees, and glShaderSource has
    // no other define route into it. Only extraction follows it: the body, conditional directives and rejected
    // branches included, is emitted exactly as before, and shaderc's preprocessor makes the same selection
    // there. A condition the source's own defines cannot decide (an implementation-reserved name, a
    // function-like macro call, a non-integer token) classifies as REGION_UNKNOWN and keeps the
    // extract-everything behaviour, collision refusal included.

    /** A position is in a branch the enclosing conditionals certainly select. */
    private static final byte REGION_ACTIVE = 0;
    /** A position is in a branch the enclosing conditionals certainly reject. */
    private static final byte REGION_INACTIVE = 1;
    /** The enclosing conditionals cannot be decided from the source's own {@code #define}s. */
    private static final byte REGION_UNKNOWN = 2;

    private static final Pattern DIRECTIVE = Pattern.compile("^\\s*#\\s*([A-Za-z]+)\\s*(.*)$");
    private static final Pattern DEFINE_HEAD = Pattern.compile("^([A-Za-z_]\\w*)(\\([^)]*\\))?\\s*(.*)$");
    private static final Pattern IDENTIFIER_HEAD = Pattern.compile("^\\s*([A-Za-z_]\\w*)");

    /** Control flow for "this condition is not decidable here"; never escapes {@link #evalCondition}. */
    private static final class Undecidable extends RuntimeException {
        private Undecidable() {
            super(null, null, false, false);
        }
    }

    private static final Undecidable UNDECIDABLE = new Undecidable();

    private static byte and3(byte a, byte b) {
        return a == REGION_INACTIVE || b == REGION_INACTIVE ? REGION_INACTIVE
                : a == REGION_UNKNOWN || b == REGION_UNKNOWN ? REGION_UNKNOWN : REGION_ACTIVE;
    }

    private static byte or3(byte a, byte b) {
        return a == REGION_ACTIVE || b == REGION_ACTIVE ? REGION_ACTIVE
                : a == REGION_UNKNOWN || b == REGION_UNKNOWN ? REGION_UNKNOWN : REGION_INACTIVE;
    }

    private static byte not3(byte a) {
        return a == REGION_ACTIVE ? REGION_INACTIVE : a == REGION_INACTIVE ? REGION_ACTIVE : REGION_UNKNOWN;
    }

    /** The {@code #define} state at one point of a stage source, applied in source order. */
    private static final class DefineTable {
        /** Object-like macros: name -> replacement text. */
        private final Map<String, String> objectLike = new LinkedHashMap<>();
        /** Function-like macros: name -> parameter list and replacement text (kept for redefinition checks). */
        private final Map<String, String> functionLike = new LinkedHashMap<>();
        /** Names whose defined-ness an undecidable region left open: defined on one possible path only. */
        private final Set<String> poisoned = new HashSet<>();

        /** {@return 1 when the name is certainly defined here, 0 when certainly not, -1 when undecidable}. */
        private int definedness(String name) {
            if (this.poisoned.contains(name)) {
                return -1;
            }
            if (this.objectLike.containsKey(name) || this.functionLike.containsKey(name)) {
                return 1;
            }
            // A name in the implementation's reserved space (GL_/__/gl_) may be predefined by the compiler
            // itself, so the source's own text cannot settle it either way.
            return name.startsWith("GL_") || name.startsWith("__") || name.startsWith("gl_") ? -1 : 0;
        }

        private void poison(String name) {
            this.objectLike.remove(name);
            this.functionLike.remove(name);
            this.poisoned.add(name);
        }

        private void define(String name, String replacement, boolean function, byte region) {
            if (region == REGION_INACTIVE) {
                return;
            }
            if (region == REGION_UNKNOWN) {
                poison(name);
                return;
            }
            this.poisoned.remove(name);
            boolean wasFunction = this.functionLike.containsKey(name);
            boolean wasObject = this.objectLike.containsKey(name);
            if (wasFunction || wasObject) {
                String previous = wasFunction ? this.functionLike.get(name) : this.objectLike.get(name);
                if (function != wasFunction || !replacement.equals(previous)) {
                    // A redefinition with a different body: which value a later condition sees is not this
                    // classification's to guess (GLSL calls it an error; drivers differ).
                    poison(name);
                }
                return;
            }
            if (function) {
                this.functionLike.put(name, replacement);
            } else {
                this.objectLike.put(name, replacement);
            }
        }

        private void undef(String name, byte region) {
            if (region == REGION_ACTIVE) {
                this.objectLike.remove(name);
                this.functionLike.remove(name);
                this.poisoned.remove(name);
            } else if (region == REGION_UNKNOWN) {
                poison(name);
            }
        }

        /** {@return an independent copy of this state}, for the snapshot a later position reads. */
        private DefineTable snapshot() {
            DefineTable copy = new DefineTable();
            copy.objectLike.putAll(this.objectLike);
            copy.functionLike.putAll(this.functionLike);
            copy.poisoned.addAll(this.poisoned);
            return copy;
        }
    }

    /** One open {@code #if} chain: the current branch's activity, and whether an earlier branch was taken. */
    private static final class ConditionalFrame {
        private byte branch;
        private byte taken;
        private boolean seenElse;

        private ConditionalFrame(byte branch) {
            this.branch = branch;
            this.taken = branch;
        }
    }

    private static byte regionOf(List<ConditionalFrame> frames) {
        byte region = REGION_ACTIVE;
        for (ConditionalFrame frame : frames) {
            region = and3(region, frame.branch);
        }
        return region;
    }

    /**
     * One conditional scan of a stage source: the activity of every position, and the {@code #define}
     * state as it stood after each {@code #define}/{@code #undef} line (parallel lists of the offset the
     * state takes effect at and a snapshot of it). The snapshots are what an array-size expression reads:
     * a size spelled {@code [N]} means the {@code N} defined before that declaration, in the branch that
     * declaration sits in - not whatever {@code N} means by the end of the source.
     */
    private record ConditionalScan(byte[] activity, List<Integer> defineOffsets,
                                   List<DefineTable> defineSnapshots) {
        /** {@return the define state in effect at {@code offset}} (empty before the first directive). */
        private DefineTable definesAt(int offset) {
            int lo = 0;
            int hi = this.defineOffsets.size() - 1;
            int found = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (this.defineOffsets.get(mid) <= offset) {
                    found = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            return found < 0 ? new DefineTable() : this.defineSnapshots.get(found);
        }
    }

    /**
     * {@return the activity of every position of a stripped stage source} under the preprocessor conditionals
     * enclosing it. Directive lines themselves classify {@link #REGION_UNKNOWN} (a declaration spelled inside a
     * {@code #define} body is extracted exactly as before this classification existed), and a structurally
     * broken conditional (an {@code #else} with no open chain, a second {@code #else}) makes everything after
     * it unknown rather than risk following a chain that has lost its shape.
     */
    private static byte[] conditionalActivity(String source) {
        return conditionalScan(source).activity();
    }

    /**
     * As {@link #conditionalActivity(String)}, except directive lines classify by the
     * region enclosing them instead of {@link #REGION_UNKNOWN} when
     * {@code directiveRegion} is set. The extension-passthrough scan reads the
     * activity at an {@code #extension} line itself, which the extraction
     * classification deliberately leaves unknown.
     */
    private static byte[] conditionalActivity(String source, boolean directiveRegion) {
        return conditionalScan(source, directiveRegion).activity();
    }

    /** {@return the conditional scan of a stage source}: its activity map and define snapshots. */
    private static ConditionalScan conditionalScan(String source) {
        return conditionalScan(source, false);
    }

    /** As {@link #conditionalScan(String)}, with the directive-line classification of {@link #conditionalActivity(String, boolean)}. */
    private static ConditionalScan conditionalScan(String source, boolean directiveRegion) {
        byte[] activity = new byte[source.length()];
        DefineTable defines = new DefineTable();
        List<Integer> defineOffsets = new ArrayList<>();
        List<DefineTable> defineSnapshots = new ArrayList<>();
        List<ConditionalFrame> frames = new ArrayList<>();
        boolean broken = false;
        int pos = 0;
        while (pos < source.length()) {
            int lineEnd = source.indexOf('\n', pos);
            if (lineEnd < 0) {
                lineEnd = source.length();
            }
            // A logical line: a trailing backslash splices the next physical line, as the preprocessor does.
            StringBuilder logical = new StringBuilder(source.substring(pos, lineEnd));
            int logicalEnd = lineEnd;
            while (logical.length() > 0 && logical.charAt(logical.length() - 1) == '\\'
                    && logicalEnd < source.length()) {
                logical.setLength(logical.length() - 1);
                int nextEnd = source.indexOf('\n', logicalEnd + 1);
                if (nextEnd < 0) {
                    nextEnd = source.length();
                }
                logical.append(' ').append(source, logicalEnd + 1, nextEnd);
                logicalEnd = nextEnd;
            }
            int spanEnd = Math.min(logicalEnd + 1, source.length());
            Matcher directive = DIRECTIVE.matcher(logical);
            if (broken || !directive.find()) {
                Arrays.fill(activity, pos, spanEnd, broken ? REGION_UNKNOWN : regionOf(frames));
                pos = spanEnd;
                continue;
            }
            Arrays.fill(activity, pos, spanEnd, directiveRegion ? regionOf(frames) : REGION_UNKNOWN);
            pos = spanEnd;
            String rest = directive.group(2);
            switch (directive.group(1)) {
                case "if" -> frames.add(new ConditionalFrame(evalCondition(rest, defines)));
                case "ifdef", "ifndef" -> {
                    byte branch = REGION_UNKNOWN;
                    Matcher id = IDENTIFIER_HEAD.matcher(rest);
                    if (id.find()) {
                        int defined = defines.definedness(id.group(1));
                        branch = defined > 0 ? REGION_ACTIVE
                                : defined == 0 ? REGION_INACTIVE : REGION_UNKNOWN;
                        if ("ifndef".equals(directive.group(1))) {
                            branch = not3(branch);
                        }
                    }
                    frames.add(new ConditionalFrame(branch));
                }
                case "elif" -> {
                    ConditionalFrame top = frames.isEmpty() ? null : frames.get(frames.size() - 1);
                    if (top == null || top.seenElse) {
                        broken = true;
                    } else {
                        top.branch = and3(not3(top.taken), evalCondition(rest, defines));
                        top.taken = or3(top.taken, top.branch);
                    }
                }
                case "else" -> {
                    ConditionalFrame top = frames.isEmpty() ? null : frames.get(frames.size() - 1);
                    if (top == null || top.seenElse) {
                        broken = true;
                    } else {
                        top.branch = not3(top.taken);
                        top.taken = or3(top.taken, top.branch);
                        top.seenElse = true;
                    }
                }
                case "endif" -> {
                    if (frames.isEmpty()) {
                        broken = true;
                    } else {
                        frames.remove(frames.size() - 1);
                    }
                }
                case "define" -> {
                    Matcher head = DEFINE_HEAD.matcher(rest);
                    if (head.find()) {
                        boolean function = head.group(2) != null;
                        String replacement = function
                                ? head.group(2) + " " + head.group(3).strip()
                                : head.group(3).strip();
                        defines.define(head.group(1), replacement, function, regionOf(frames));
                    }
                    defineOffsets.add(spanEnd);
                    defineSnapshots.add(defines.snapshot());
                }
                case "undef" -> {
                    Matcher id = IDENTIFIER_HEAD.matcher(rest);
                    if (id.find()) {
                        defines.undef(id.group(1), regionOf(frames));
                    }
                    defineOffsets.add(spanEnd);
                    defineSnapshots.add(defines.snapshot());
                }
                default -> {
                    // #pragma, #error, #line and friends carry no conditional state.
                }
            }
        }
        return new ConditionalScan(activity, defineOffsets, defineSnapshots);
    }

    /** {@return the branch activity a {@code #if}/{@code #elif} condition selects}, or unknown. */
    private static byte evalCondition(String text, DefineTable defines) {
        try {
            List<CondToken> tokens = expandCondition(tokenizeCondition(text), defines, Set.of(), 0);
            long value = new ConditionParser(tokens, defines).parse();
            return value != 0 ? REGION_ACTIVE : REGION_INACTIVE;
        } catch (Undecidable undecidable) {
            return REGION_UNKNOWN;
        }
    }

    private enum CondKind { NUMBER, IDENT, DEFINED, OP, LPAREN, RPAREN, QUESTION, COLON, END }

    private record CondToken(CondKind kind, long value, String text) { }

    private static List<CondToken> tokenizeCondition(String text) {
        List<CondToken> tokens = new ArrayList<>();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (Character.isDigit(c)) {
                int j = i + 1;
                while (j < text.length()) {
                    char d = text.charAt(j);
                    if (!Character.isLetterOrDigit(d) && d != '.' && d != '\'') {
                        break;
                    }
                    j++;
                }
                tokens.add(new CondToken(CondKind.NUMBER, conditionNumber(text.substring(i, j)), null));
                i = j;
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int j = i + 1;
                while (j < text.length()
                        && (Character.isLetterOrDigit(text.charAt(j)) || text.charAt(j) == '_')) {
                    j++;
                }
                String word = text.substring(i, j);
                tokens.add(new CondToken("defined".equals(word) ? CondKind.DEFINED : CondKind.IDENT, 0, word));
                i = j;
                continue;
            }
            if (i + 1 < text.length()) {
                String pair = text.substring(i, i + 2);
                if (List.of("<<", ">>", "<=", ">=", "==", "!=", "&&", "||").contains(pair)) {
                    tokens.add(new CondToken(CondKind.OP, 0, pair));
                    i += 2;
                    continue;
                }
            }
            switch (c) {
                case '+', '-', '*', '/', '%', '<', '>', '&', '|', '^', '~', '!' ->
                        tokens.add(new CondToken(CondKind.OP, 0, String.valueOf(c)));
                case '(' -> tokens.add(new CondToken(CondKind.LPAREN, 0, null));
                case ')' -> tokens.add(new CondToken(CondKind.RPAREN, 0, null));
                case '?' -> tokens.add(new CondToken(CondKind.QUESTION, 0, null));
                case ':' -> tokens.add(new CondToken(CondKind.COLON, 0, null));
                default -> throw UNDECIDABLE;
            }
            i++;
        }
        tokens.add(new CondToken(CondKind.END, 0, null));
        return tokens;
    }

    /** {@return an integer literal of a condition} (decimal, hex or octal, suffixes dropped), or undecidable. */
    private static long conditionNumber(String raw) {
        String core = CONDITION_NUMBER_SUFFIX.matcher(raw).replaceAll("");
        try {
            if (core.startsWith("0x") || core.startsWith("0X")) {
                String hex = core.substring(2);
                if (hex.isEmpty() || !CONDITION_HEX_DIGITS.matcher(hex).matches()) {
                    throw UNDECIDABLE;
                }
                return Long.parseUnsignedLong(hex, 16);
            }
            if (core.length() > 1 && core.startsWith("0")) {
                if (!CONDITION_OCTAL_DIGITS.matcher(core).matches()) {
                    throw UNDECIDABLE;
                }
                return Long.parseUnsignedLong(core, 8);
            }
            if (!CONDITION_DECIMAL_DIGITS.matcher(core).matches()) {
                throw UNDECIDABLE;
            }
            return Long.parseUnsignedLong(core, 10);
        } catch (NumberFormatException overflow) {
            throw UNDECIDABLE;
        }
    }

    /**
     * Expands object-like macros in a condition's tokens. The operand of {@code defined} is copied verbatim
     * (it is the one place expansion must not reach), a function-like macro invocation is undecidable, and a
     * name already being expanded stays an identifier, which the parser then refuses as a cycle.
     */
    private static List<CondToken> expandCondition(List<CondToken> tokens, DefineTable defines,
                                                   Set<String> expanding, int depth) {
        if (depth > 32) {
            throw UNDECIDABLE;
        }
        List<CondToken> out = new ArrayList<>();
        for (int i = 0; i < tokens.size(); i++) {
            CondToken token = tokens.get(i);
            if (token.kind() == CondKind.DEFINED) {
                out.add(token);
                int j = i + 1;
                if (j < tokens.size() && tokens.get(j).kind() == CondKind.LPAREN) {
                    out.add(tokens.get(j++));
                }
                if (j < tokens.size() && tokens.get(j).kind() == CondKind.IDENT) {
                    out.add(tokens.get(j++));
                }
                if (j < tokens.size() && tokens.get(j).kind() == CondKind.RPAREN) {
                    out.add(tokens.get(j++));
                }
                i = j - 1;
                continue;
            }
            if (token.kind() == CondKind.IDENT) {
                String name = token.text();
                if (defines.poisoned.contains(name)) {
                    throw UNDECIDABLE;
                }
                String replacement = defines.objectLike.get(name);
                if (replacement != null && !expanding.contains(name)) {
                    Set<String> nested = new HashSet<>(expanding);
                    nested.add(name);
                    for (CondToken expanded : expandCondition(tokenizeCondition(replacement), defines, nested,
                            depth + 1)) {
                        if (expanded.kind() != CondKind.END) {
                            out.add(expanded);
                        }
                    }
                    continue;
                }
                if (defines.functionLike.containsKey(name) && i + 1 < tokens.size()
                        && tokens.get(i + 1).kind() == CondKind.LPAREN) {
                    throw UNDECIDABLE;
                }
            }
            out.add(token);
        }
        return out;
    }

    /** A recursive-descent evaluator for a condition's integer expression, after macro expansion. */
    private static final class ConditionParser {
        private final List<CondToken> tokens;
        private final DefineTable defines;
        private int pos;

        private ConditionParser(List<CondToken> tokens, DefineTable defines) {
            this.tokens = tokens;
            this.defines = defines;
        }

        private long parse() {
            long value = parseTernary();
            if (peek().kind() != CondKind.END) {
                throw UNDECIDABLE;
            }
            return value;
        }

        private CondToken peek() {
            return this.tokens.get(Math.min(this.pos, this.tokens.size() - 1));
        }

        private CondToken next() {
            CondToken token = peek();
            this.pos++;
            return token;
        }

        private boolean atOp(String op) {
            CondToken token = peek();
            return token.kind() == CondKind.OP && op.equals(token.text());
        }

        private long parseTernary() {
            long condition = parseOr();
            if (peek().kind() != CondKind.QUESTION) {
                return condition;
            }
            next();
            long thenValue = 0;
            boolean thenUnknown = false;
            try {
                thenValue = parseTernary();
            } catch (Undecidable undecidable) {
                thenUnknown = true;
            }
            if (peek().kind() != CondKind.COLON) {
                throw UNDECIDABLE;
            }
            next();
            long elseValue = 0;
            boolean elseUnknown = false;
            try {
                elseValue = parseTernary();
            } catch (Undecidable undecidable) {
                elseUnknown = true;
            }
            if (condition != 0) {
                if (thenUnknown) {
                    throw UNDECIDABLE;
                }
                return thenValue;
            }
            if (elseUnknown) {
                throw UNDECIDABLE;
            }
            return elseValue;
        }

        private long parseOr() {
            long left = parseAnd();
            while (atOp("||")) {
                next();
                long right = 0;
                boolean unknown = false;
                try {
                    right = parseAnd();
                } catch (Undecidable undecidable) {
                    unknown = true;
                }
                if (left != 0) {
                    left = 1;
                } else if (unknown) {
                    throw UNDECIDABLE;
                } else {
                    left = right != 0 ? 1 : 0;
                }
            }
            return left;
        }

        private long parseAnd() {
            long left = parseBitOr();
            while (atOp("&&")) {
                next();
                long right = 0;
                boolean unknown = false;
                try {
                    right = parseBitOr();
                } catch (Undecidable undecidable) {
                    unknown = true;
                }
                if (left == 0) {
                    left = 0;
                } else if (unknown) {
                    throw UNDECIDABLE;
                } else {
                    left = right != 0 ? 1 : 0;
                }
            }
            return left;
        }

        private long parseBitOr() {
            long left = parseBitXor();
            while (atOp("|")) {
                next();
                left |= parseBitXor();
            }
            return left;
        }

        private long parseBitXor() {
            long left = parseBitAnd();
            while (atOp("^")) {
                next();
                left ^= parseBitAnd();
            }
            return left;
        }

        private long parseBitAnd() {
            long left = parseEquality();
            while (atOp("&")) {
                next();
                left &= parseEquality();
            }
            return left;
        }

        private long parseEquality() {
            long left = parseRelational();
            while (true) {
                if (atOp("==")) {
                    next();
                    left = left == parseRelational() ? 1 : 0;
                } else if (atOp("!=")) {
                    next();
                    left = left != parseRelational() ? 1 : 0;
                } else {
                    return left;
                }
            }
        }

        private long parseRelational() {
            long left = parseShift();
            while (true) {
                if (atOp("<")) {
                    next();
                    left = left < parseShift() ? 1 : 0;
                } else if (atOp("<=")) {
                    next();
                    left = left <= parseShift() ? 1 : 0;
                } else if (atOp(">")) {
                    next();
                    left = left > parseShift() ? 1 : 0;
                } else if (atOp(">=")) {
                    next();
                    left = left >= parseShift() ? 1 : 0;
                } else {
                    return left;
                }
            }
        }

        private long parseShift() {
            long left = parseAdditive();
            while (true) {
                if (atOp("<<")) {
                    next();
                    long count = parseAdditive();
                    if (count < 0 || count > 63) {
                        throw UNDECIDABLE;
                    }
                    left <<= count;
                } else if (atOp(">>")) {
                    next();
                    long count = parseAdditive();
                    if (count < 0 || count > 63) {
                        throw UNDECIDABLE;
                    }
                    left >>= count;
                } else {
                    return left;
                }
            }
        }

        private long parseAdditive() {
            long left = parseMultiplicative();
            while (true) {
                if (atOp("+")) {
                    next();
                    left += parseMultiplicative();
                } else if (atOp("-")) {
                    next();
                    left -= parseMultiplicative();
                } else {
                    return left;
                }
            }
        }

        private long parseMultiplicative() {
            long left = parseUnary();
            while (true) {
                if (atOp("*")) {
                    next();
                    left *= parseUnary();
                } else if (atOp("/")) {
                    next();
                    long right = parseUnary();
                    if (right == 0) {
                        throw UNDECIDABLE;
                    }
                    left /= right;
                } else if (atOp("%")) {
                    next();
                    long right = parseUnary();
                    if (right == 0) {
                        throw UNDECIDABLE;
                    }
                    left %= right;
                } else {
                    return left;
                }
            }
        }

        private long parseUnary() {
            if (atOp("!")) {
                next();
                return parseUnary() == 0 ? 1 : 0;
            }
            if (atOp("~")) {
                next();
                return ~parseUnary();
            }
            if (atOp("-")) {
                next();
                return -parseUnary();
            }
            if (atOp("+")) {
                next();
                return parseUnary();
            }
            return parsePrimary();
        }

        private long parsePrimary() {
            CondToken token = next();
            switch (token.kind()) {
                case NUMBER -> {
                    return token.value();
                }
                case LPAREN -> {
                    long value = parseTernary();
                    if (next().kind() != CondKind.RPAREN) {
                        throw UNDECIDABLE;
                    }
                    return value;
                }
                case DEFINED -> {
                    String name;
                    if (peek().kind() == CondKind.LPAREN) {
                        next();
                        CondToken id = next();
                        if (id.kind() != CondKind.IDENT) {
                            throw UNDECIDABLE;
                        }
                        name = id.text();
                        if (next().kind() != CondKind.RPAREN) {
                            throw UNDECIDABLE;
                        }
                    } else {
                        CondToken id = next();
                        if (id.kind() != CondKind.IDENT) {
                            throw UNDECIDABLE;
                        }
                        name = id.text();
                    }
                    int defined = this.defines.definedness(name);
                    if (defined < 0) {
                        throw UNDECIDABLE;
                    }
                    return defined;
                }
                case IDENT -> {
                    // An identifier that survived expansion: a macro cycle, or a name whose defined-ness the
                    // source cannot settle, is undecidable; any other name was never defined, and the
                    // preprocessor reads it as 0 (a bare function-like macro name included).
                    if (this.defines.objectLike.containsKey(token.text())
                            || this.defines.definedness(token.text()) < 0) {
                        throw UNDECIDABLE;
                    }
                    return 0;
                }
                default -> throw UNDECIDABLE;
            }
        }    }

    // ----- Array-size expressions -----------------------------------------------------------------
    //
    // A declaration's array size is an integer constant expression in GLSL, and packs spell it with
    // symbols as often as with digits: a #define, a global const int, or arithmetic over either. The
    // lowering needs the number itself (the std140 geometry, the location claims and the cross-stage
    // match all count elements), so the expression is evaluated here, at the declaration's own point
    // in the source: object-like macros defined before it (the conditional scan's snapshots, poisoned
    // names included), global const int declarations before it, and + - * / % over parentheses. What
    // that cannot settle - an unknown name, defined(), a function-like macro, a non-positive or
    // overflowing result - refuses naming the declaration. It never reads an unknown name as 0 the
    // way a #if condition does: in a condition that is the preprocessor's own rule, in a size it
    // would file the array under a length the source never declared.

    /** A global {@code const int} declaration: the declarators (group 1), each {@code NAME = expression}. */
    private static final Pattern CONST_INT_DECLARATION = Pattern.compile(
            "(?<![\\w.])const\\s+(?:(?:lowp|mediump|highp)\\s+)?int\\s+([^;{}]+);");

    /** The symbols an array-size expression at one point of a source may read. */
    private record ArraySizeContext(DefineTable defines, Map<String, Long> constInts,
                                    Set<String> poisonedConstInts) { }

    /**
     * The array-size symbols of one stage source, in source order: the conditional scan's define
     * snapshots plus the global {@code const int} declarations, each evaluated against the symbols
     * before it and snapshotted after it. A const declaration in a certainly-rejected branch is not
     * a definition; one in an undecidable branch, one whose initializer this evaluation cannot
     * settle, and a redefinition with a different value poison the name, so a size that reads it
     * refuses instead of guessing which definition compiled. A poisoned or unevaluable const that
     * no size reads refuses nothing by itself - its declaration stays in the body for shaderc.
     */
    private static final class ArraySizeScope {
        private final ConditionalScan scan;
        private final List<Integer> constOffsets = new ArrayList<>();
        private final List<Map<String, Long>> constSnapshots = new ArrayList<>();
        private final List<Set<String>> poisonedSnapshots = new ArrayList<>();

        private ArraySizeScope(String source, ConditionalScan scan) {
            this.scan = scan;
            Map<String, Long> constInts = new LinkedHashMap<>();
            Set<String> poisoned = new HashSet<>();
            Matcher m = CONST_INT_DECLARATION.matcher(source);
            while (m.find()) {
                if (onPreprocessorLine(source, m.start()) || braceDepth(source, m.start()) != 0) {
                    continue;
                }
                byte region = scan.activity()[m.start()];
                if (region == REGION_INACTIVE) {
                    continue;
                }
                for (String declarator : splitDeclarators(m.group(1))) {
                    Matcher d = DECLARATOR.matcher(declarator);
                    if (!d.matches()) {
                        continue;
                    }
                    String name = d.group(1);
                    if (region == REGION_UNKNOWN || d.group(2) != null || d.group(3) == null) {
                        constInts.remove(name);
                        poisoned.add(name);
                        continue;
                    }
                    try {
                        long value = evaluateArraySizeExpression(d.group(3),
                                new ArraySizeContext(scan.definesAt(m.start()), constInts, poisoned),
                                "const int " + name);
                        Long previous = constInts.get(name);
                        if (previous != null && previous.longValue() != value) {
                            constInts.remove(name);
                            poisoned.add(name);
                        } else {
                            constInts.put(name, value);
                            poisoned.remove(name);
                        }
                    } catch (IllegalArgumentException unevaluable) {
                        constInts.remove(name);
                        poisoned.add(name);
                    }
                }
                this.constOffsets.add(m.end());
                this.constSnapshots.add(new LinkedHashMap<>(constInts));
                this.poisonedSnapshots.add(new HashSet<>(poisoned));
            }
        }

        /** {@return the symbols in effect at {@code offset}}: defines and const ints declared before it. */
        private ArraySizeContext at(int offset) {
            int lo = 0;
            int hi = this.constOffsets.size() - 1;
            int found = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (this.constOffsets.get(mid) <= offset) {
                    found = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            return new ArraySizeContext(this.scan.definesAt(offset),
                    found < 0 ? Map.of() : this.constSnapshots.get(found),
                    found < 0 ? Set.of() : this.poisonedSnapshots.get(found));
        }
    }

    /** {@return the refusal for an array size this lowering cannot evaluate}, naming the declaration. */
    private static IllegalArgumentException arraySizeRefusal(String declaration, String expression,
                                                             String detail) {
        return new IllegalArgumentException("declaration " + declaration + " declares an array size ["
                + expression.strip() + "] that is not lowered" + (detail == null ? "" : ": " + detail));
    }

    /**
     * {@return the value of an array-size expression} against the symbols in effect at its declaration:
     * object-like macros expand first (the conditional machinery's own expansion, so a macro body may
     * itself name a const int), remaining identifiers must be const ints, and the arithmetic is
     * {@code + - * / %} over parentheses and unary signs, exact - overflow, division by zero, an
     * unknown or poisoned name, {@code defined()} and any other operator refuse naming the declaration.
     */
    private static long evaluateArraySizeExpression(String expression, ArraySizeContext context,
                                                    String declaration) {
        List<CondToken> tokens;
        try {
            tokens = tokenizeCondition(expression);
            for (int i = 0; i < tokens.size(); i++) {
                CondToken token = tokens.get(i);
                if (token.kind() == CondKind.DEFINED) {
                    throw arraySizeRefusal(declaration, expression, "defined() is not a size");
                }
                if (token.kind() == CondKind.IDENT && context.defines().poisoned.contains(token.text())) {
                    throw arraySizeRefusal(declaration, expression,
                            token.text() + " is defined on only one side of a conditional");
                }
                if (token.kind() == CondKind.IDENT && context.defines().functionLike.containsKey(token.text())
                        && i + 1 < tokens.size() && tokens.get(i + 1).kind() == CondKind.LPAREN) {
                    throw arraySizeRefusal(declaration, expression,
                            token.text() + " is a function-like macro");
                }
            }
            tokens = expandCondition(tokens, context.defines(), Set.of(), 0);
        } catch (Undecidable undecidable) {
            throw arraySizeRefusal(declaration, expression, null);
        }
        List<CondToken> resolved = new ArrayList<>();
        for (CondToken token : tokens) {
            switch (token.kind()) {
                case DEFINED -> throw arraySizeRefusal(declaration, expression, "defined() is not a size");
                case IDENT -> {
                    Long value = context.constInts().get(token.text());
                    if (value == null) {
                        throw arraySizeRefusal(declaration, expression, context.poisonedConstInts()
                                .contains(token.text())
                                ? "const int " + token.text() + " has no value this lowering can settle"
                                : context.defines().objectLike.containsKey(token.text())
                                        ? token.text() + " expands to itself"
                                        : token.text() + " is not a #define or const int defined before it");
                    }
                    resolved.add(new CondToken(CondKind.NUMBER, value, null));
                }
                case NUMBER -> {
                    if (token.value() < 0) {
                        throw arraySizeRefusal(declaration, expression, "the size overflows");
                    }
                    resolved.add(token);
                }
                case OP -> {
                    if (!List.of("+", "-", "*", "/", "%").contains(token.text())) {
                        throw arraySizeRefusal(declaration, expression,
                                "the operator " + token.text() + " is not a size operator");
                    }
                    resolved.add(token);
                }
                case LPAREN, RPAREN, END -> resolved.add(token);
                default -> throw arraySizeRefusal(declaration, expression, null);
            }
        }
        return new ArraySizeParser(resolved, declaration, expression).parse();
    }

    /** A recursive-descent evaluator for a resolved array-size expression, with exact arithmetic. */
    private static final class ArraySizeParser {
        private final List<CondToken> tokens;
        private final String declaration;
        private final String expression;
        private int pos;

        private ArraySizeParser(List<CondToken> tokens, String declaration, String expression) {
            this.tokens = tokens;
            this.declaration = declaration;
            this.expression = expression;
        }

        private long parse() {
            long value = parseAdditive();
            if (peek().kind() != CondKind.END) {
                throw refusal(null);
            }
            return value;
        }

        private IllegalArgumentException refusal(String detail) {
            return arraySizeRefusal(this.declaration, this.expression, detail);
        }

        private CondToken peek() {
            return this.tokens.get(Math.min(this.pos, this.tokens.size() - 1));
        }

        private CondToken next() {
            CondToken token = peek();
            this.pos++;
            return token;
        }

        private boolean atOp(String op) {
            CondToken token = peek();
            return token.kind() == CondKind.OP && op.equals(token.text());
        }

        private long parseAdditive() {
            long left = parseMultiplicative();
            while (atOp("+") || atOp("-")) {
                boolean add = atOp("+");
                next();
                long right = parseMultiplicative();
                try {
                    left = add ? Math.addExact(left, right) : Math.subtractExact(left, right);
                } catch (ArithmeticException overflow) {
                    throw refusal("the size overflows");
                }
            }
            return left;
        }

        private long parseMultiplicative() {
            long left = parseUnary();
            while (atOp("*") || atOp("/") || atOp("%")) {
                String op = next().text();
                long right = parseUnary();
                if ("*".equals(op)) {
                    try {
                        left = Math.multiplyExact(left, right);
                    } catch (ArithmeticException overflow) {
                        throw refusal("the size overflows");
                    }
                } else {
                    if (right == 0) {
                        throw refusal("division by zero");
                    }
                    if ("/".equals(op) && left == Long.MIN_VALUE && right == -1) {
                        throw refusal("the size overflows");
                    }
                    left = "/".equals(op) ? left / right : left % right;
                }
            }
            return left;
        }

        private long parseUnary() {
            if (atOp("-")) {
                next();
                long value = parseUnary();
                if (value == Long.MIN_VALUE) {
                    throw refusal("the size overflows");
                }
                return -value;
            }
            if (atOp("+")) {
                next();
                return parseUnary();
            }
            return parsePrimary();
        }

        private long parsePrimary() {
            CondToken token = next();
            if (token.kind() == CondKind.NUMBER) {
                return token.value();
            }
            if (token.kind() == CondKind.LPAREN) {
                long value = parseAdditive();
                if (next().kind() != CondKind.RPAREN) {
                    throw refusal(null);
                }
                return value;
            }
            throw refusal(null);
        }
    }

    /** The stage kinds {@link #removeDeclarations} maps modern {@code in}/{@code out} spellings for. */
    private static final int STAGE_VERTEX = 0;
    private static final int STAGE_FRAGMENT = 1;
    private static final int STAGE_GEOMETRY = 2;

    /**
     * Extracts the global-scope struct definitions of one stage body into {@code into}
     * (keyed by name, first definition wins) and returns the body without them; the caller
     * re-emits them in the common header, ahead of the packed uniform block that names
     * their types. A definition is this lowering's only when it stands at global scope in
     * unconditionally compiled text: one inside a function body is a local type and stays
     * where it is, one inside a preprocessor conditional refuses (which branch compiles is
     * the preprocessor's business, and hoisting either spelling would invent the other
     * branch's type), and one carrying a declarator ({@code struct S { ... } x;}) refuses
     * as a shape of its own. Two stages defining the same name with different members
     * refuse: the header is shared, so there is only one type the name can mean.
     */
    /** The pair/geometry route's extraction over all stage bodies at once; returns {vertex, fragment, geometry}. */
    private static String[] extractStructDefinitions(String vertex, String fragment, String geometry,
                                                     Map<String, StructDef> into) {
        return new String[] {
                extractStructDefinitions(vertex, into, "vertex"),
                extractStructDefinitions(fragment, into, "fragment"),
                geometry == null ? null : extractStructDefinitions(geometry, into, "geometry")};
    }

    private static String extractStructDefinitions(String source, Map<String, StructDef> into, String stage) {
        ConditionalScan scan = conditionalScan(source);
        byte[] activity = scan.activity();
        ArraySizeScope sizes = new ArraySizeScope(source, scan);
        Matcher m = STRUCT_DEFINITION.matcher(source);
        StringBuilder rest = new StringBuilder();
        while (m.find()) {
            if (onPreprocessorLine(source, m.start()) || braceDepth(source, m.start()) != 0) {
                m.appendReplacement(rest, Matcher.quoteReplacement(m.group()));
                continue;
            }
            if (activity[m.start()] != REGION_ACTIVE) {
                throw new IllegalArgumentException("struct " + m.group(1)
                        + " is defined inside a conditional region of the " + stage
                        + " stage, which is not lowered");
            }
            if (!m.group(3).isBlank()) {
                throw new IllegalArgumentException("struct " + m.group(1) + " is defined with a declarator ("
                        + m.group(3).strip() + "), which is not lowered");
            }
            StructDef def = parseStructDef(m.group(1), m.group(2), sizes.at(m.start()));
            StructDef seen = into.putIfAbsent(def.name(), def);
            if (seen != null && !seen.members().equals(def.members())) {
                throw new IllegalArgumentException("struct " + def.name()
                        + " is defined with different members across the program's stages");
            }
            m.appendReplacement(rest, "");
        }
        m.appendTail(rest);
        return rest.toString();
    }

    /** Parses one struct definition's member body and rebuilds the definition in normalised spelling. */
    private static StructDef parseStructDef(String name, String body, ArraySizeContext sizes) {
        List<StructMember> members = new ArrayList<>();
        for (String part : body.split(";")) {
            if (part.isBlank()) {
                continue;
            }
            Matcher mm = STRUCT_MEMBER.matcher(part);
            if (!mm.matches()) {
                throw new IllegalArgumentException("struct " + name
                        + " has a member declaration that is not lowered: " + part.strip());
            }
            for (String declarator : splitDeclarators(mm.group(2))) {
                Matcher d = DECLARATOR.matcher(declarator);
                if (!d.matches()) {
                    throw new IllegalArgumentException("struct " + name
                            + " has a member declaration that is not lowered: " + part.strip());
                }
                if (d.group(3) != null) {
                    throw new IllegalArgumentException("struct " + name + " member " + d.group(1)
                            + " carries an initializer, which is not lowered");
                }
                if (members.stream().anyMatch(member -> member.name().equals(d.group(1)))) {
                    throw new IllegalArgumentException("struct " + name + " declares member "
                            + d.group(1) + " twice, which is not lowered");
                }
                int length = sizedArrayLength(d.group(2),
                        "struct " + name + " member " + d.group(1), sizes);
                members.add(new StructMember(mm.group(1), d.group(1), length));
            }
        }
        if (members.isEmpty()) {
            throw new IllegalArgumentException("struct " + name + " declares no members, which is not lowered");
        }
        StringBuilder text = new StringBuilder("struct ").append(name).append(" {\n");
        for (StructMember member : members) {
            text.append("    ").append(member.type()).append(' ').append(member.name());
            if (member.arrayLength() > 0) {
                text.append('[').append(member.arrayLength()).append(']');
            }
            text.append(";\n");
        }
        text.append("};");
        return new StructDef(name, List.copyOf(members), text.toString());
    }

    /** The brace depth of {@code offset} in {@code text}: 0 is global scope. */
    private static int braceDepth(String text, int offset) {
        int depth = 0;
        for (int i = 0; i < offset; i++) {
            char c = text.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
            }
        }
        return depth;
    }

    /**
     * The std140 geometry of the struct type {@code name}: each member sits at the first
     * offset at or after the previous member's end that its own alignment allows, the
     * struct's alignment is the largest member alignment rounded up to a multiple of 16,
     * and its size is the end of the last member rounded up to that alignment - so
     * {@code Light} (vec4, vec3, vec3, float) is 48 bytes with its members at 0, 16, 32
     * and 44. A member whose type is itself a struct recurses; a cycle refuses.
     */
    private static StructLayout structLayout(String name, Map<String, StructDef> structs,
                                             java.util.Set<String> visiting) {
        StructDef def = structs.get(name);
        if (def == null) {
            throw new IllegalArgumentException("uniform type " + name + " is not lowered");
        }
        if (!visiting.add(name)) {
            throw new IllegalArgumentException("struct " + name + " is recursive, which is not lowered");
        }
        try {
            int[] offsets = new int[def.members().size()];
            int offset = 0;
            int maxAlign = 0;
            for (int i = 0; i < def.members().size(); i++) {
                StructMember member = def.members().get(i);
                int[] layout = std140(member.type(), member.arrayLength(), structs, visiting);
                offset = align(offset, layout[0]);
                offsets[i] = offset;
                offset += layout[1];
                maxAlign = Math.max(maxAlign, layout[0]);
            }
            int structAlign = align(Math.max(maxAlign, 4), 16);
            return new StructLayout(structAlign, align(offset, structAlign), offsets);
        } finally {
            visiting.remove(name);
        }
    }

    /** Records one block member in the reported interface: a struct-typed member as its leaf expansion, any other as itself. */
    private static void reportMember(List<UniformMember> reported, UniformMember member,
                                     Map<String, StructDef> structs) {
        if (structs.containsKey(member.type())) {
            expandStructLeaves(reported, member, structs);
        } else {
            reported.add(member);
        }
    }

    /** The leaf count one struct-typed uniform expands into (arrays multiply, nested structs recurse). */
    private static int structLeafCount(String type, int arrayLength, Map<String, StructDef> structs,
                                       java.util.Set<String> visiting) {
        StructDef def = structs.get(type);
        if (def == null) {
            throw new IllegalArgumentException("uniform type " + type + " is not lowered");
        }
        if (!visiting.add(type)) {
            throw new IllegalArgumentException("struct " + type + " is recursive, which is not lowered");
        }
        try {
            int perElement = 0;
            for (StructMember member : def.members()) {
                perElement += structs.containsKey(member.type())
                        ? structLeafCount(member.type(), member.arrayLength(), structs, visiting)
                        : 1;
            }
            return perElement * Math.max(1, arrayLength);
        } finally {
            visiting.remove(type);
        }
    }

    /**
     * Appends the leaf expansion of one struct-typed block member to {@code out}: one
     * reported member per scalar/vector/matrix leaf, named the way the guest names it
     * ({@code lights[3].heading}), at the block offset the std140 geometry assigns it.
     * A member array of a plain type stays one reported member with its array length,
     * exactly as a plain uniform array reports; a member of struct type recurses.
     */
    private static void expandStructLeaves(List<UniformMember> out, UniformMember member,
                                           Map<String, StructDef> structs) {
        int leaves = structLeafCount(member.type(), member.arrayLength(), structs, new java.util.HashSet<>());
        if (leaves > MAX_STRUCT_LEAF_UNIFORMS) {
            throw new IllegalArgumentException("struct uniform " + member.name() + " expands to " + leaves
                    + " leaf uniforms, over the limit of " + MAX_STRUCT_LEAF_UNIFORMS);
        }
        expandStructLeaves(out, member.name(), member.type(), member.arrayLength(), member.offset(), structs);
    }

    private static void expandStructLeaves(List<UniformMember> out, String name, String type, int arrayLength,
                                           int baseOffset, Map<String, StructDef> structs) {
        StructLayout layout = structLayout(type, structs, new java.util.HashSet<>());
        StructDef def = structs.get(type);
        int stride = arrayLength > 0 ? align(Math.max(layout.size(), 16), 16) : layout.size();
        for (int i = 0, elements = Math.max(1, arrayLength); i < elements; i++) {
            String prefix = arrayLength > 0 ? name + "[" + i + "]" : name;
            int elementBase = baseOffset + i * stride;
            for (int j = 0; j < def.members().size(); j++) {
                StructMember member = def.members().get(j);
                String leafName = prefix + "." + member.name();
                int leafOffset = elementBase + layout.memberOffsets()[j];
                if (structs.containsKey(member.type())) {
                    expandStructLeaves(out, leafName, member.type(), member.arrayLength(), leafOffset, structs);
                } else {
                    int[] layoutOfLeaf = std140(member.type(), member.arrayLength(), structs);
                    out.add(new UniformMember(leafName, member.type(), member.arrayLength(),
                            leafOffset, layoutOfLeaf[1]));
                }
            }
        }
    }

    private static String removeDeclarations(String source, List<Declaration> out, boolean vertexStage) {
        return removeDeclarations(source, out, vertexStage ? STAGE_VERTEX : STAGE_FRAGMENT);
    }

    private static String removeDeclarations(String source, List<Declaration> out, int stage) {
        ConditionalScan scan = conditionalScan(source);
        byte[] activity = scan.activity();
        ArraySizeScope sizes = new ArraySizeScope(source, scan);
        Matcher m = DECLARATION.matcher(source);
        StringBuilder rest = new StringBuilder();
        while (m.find()) {
            if (onPreprocessorLine(source, m.start())) {
                // A declaration inside a #define body is macro text, not a declaration: extracting it would
                // file the macro's parameter name (or whatever name the macro would have stamped out) as a
                // real member of the interface and leave the define itself gutted. Preprocessor lines are
                // left exactly as they are; an invocation's expansion is the compiler's, not this lowering's.
                m.appendReplacement(rest, Matcher.quoteReplacement(m.group()));
                continue;
            }
            if (activity[m.start()] == REGION_INACTIVE) {
                // Certainly not compiled: the declaration stays in the body inside its conditional, where
                // shaderc's preprocessor drops it; only the selected branch's declaration is hoisted.
                m.appendReplacement(rest, Matcher.quoteReplacement(m.group(0)));                continue;
            }
            String layoutText = m.group(1);
            int explicit = -1;
            int explicitBinding = -1;
            if (layoutText != null) {
                Matcher loc = LAYOUT_LOCATION.matcher(layoutText);
                if (loc.find()) {
                    explicit = layoutQualifierValue(loc.group(1));
                }
                Matcher bnd = LAYOUT_BINDING.matcher(layoutText);
                if (bnd.find()) {
                    explicitBinding = layoutQualifierValue(bnd.group(1));
                }
            }
            String interpolation = qualifierRun(m.group(2), m.group(0).strip());
            String qualifier = m.group(4);
            if (!"varying".equals(qualifier)) {
                refuseUncarriedQualifiers(interpolation, qualifier, m.group(0).strip());
            }
            // The reserved-word rename runs before this parse and rewrites
            // the qualifier words themselves (writeonly -> facet_r_writeonly:
            // they are GLSL reserved words), so the runs accept both
            // spellings and the stored form is the source's own. The memory
            // run is captured on both sides of the storage qualifier (groups
            // 3 and 5) and merged in source order.
            String memoryQualifiers = ((m.group(3) == null ? "" : m.group(3)) + (m.group(5) == null ? "" : m.group(5)))
                    .replace("facet_r_", "").strip();
            String type = m.group(6);
            for (String declarator : splitDeclarators(m.group(7))) {
                Matcher d = DECLARATOR.matcher(declarator);
                if (!d.matches()) {
                    throw new IllegalArgumentException("unparsed declaration: " + m.group(0).strip());
                }
                int length = sizedArrayLength(d.group(2), m.group(0).strip(), sizes.at(m.start()));
                String initializer = d.group(3) == null ? null : d.group(3).strip();
                out.add(new Declaration(qualifier, type, d.group(1), length, explicit, interpolation, initializer,
                        memoryQualifiers, explicitBinding));
            }
            m.appendReplacement(rest, "");
        }
        m.appendTail(rest);
        // The modern spelling of the same declarations. A built-in name (a gl_FragCoord redeclaration is the
        // sane case) is not user input/output: its text stays, and the leftover check below judges it as before.
        String restText = rest.toString();
        // The conditional structure survives the first pass (directive lines are never removed), so the second
        // pass classifies its own text the same way.
        ConditionalScan modernScan = conditionalScan(restText);
        byte[] modernActivity = modernScan.activity();
        ArraySizeScope modernSizes = new ArraySizeScope(restText, modernScan);
        Matcher io = IO_DECLARATION.matcher(restText);
        StringBuilder modern = new StringBuilder();
        while (io.find()) {
            if (onPreprocessorLine(restText, io.start())) {
                io.appendReplacement(modern, Matcher.quoteReplacement(io.group(0)));
                continue;
            }
            if (modernActivity[io.start()] == REGION_INACTIVE) {                io.appendReplacement(modern, Matcher.quoteReplacement(io.group(0)));
                continue;
            }
            String type = io.group(4);
            String ioQualifiers = qualifierRun(io.group(2), io.group(0).strip());
            if (stage == STAGE_VERTEX && "in".equals(io.group(3))) {
                refuseUncarriedQualifiers(ioQualifiers, "attribute", io.group(0).strip());
            }
            List<Declaration> parsed = new ArrayList<>();
            boolean builtin = false;
            for (String declarator : splitDeclarators(io.group(5))) {
                Matcher d = DECLARATOR.matcher(declarator);
                if (!d.matches()) {
                    throw new IllegalArgumentException("unparsed declaration: " + io.group(0).strip());
                }
                builtin |= d.group(1).startsWith("gl_");
                // A built-in redeclaration's text stays in the body for shaderc, size expression and
                // all; only a user declaration's size is this lowering's to evaluate.
                int length = d.group(1).startsWith("gl_") ? 0
                        : ioArrayLength(d.group(2), stage, io.group(0).strip(), modernSizes.at(io.start()));
                String qualifier = switch (stage) {
                    case STAGE_VERTEX -> "in".equals(io.group(3)) ? "attribute" : "varying";
                    case STAGE_GEOMETRY -> "in".equals(io.group(3)) ? "geomin" : "geomout";
                    default -> "in".equals(io.group(3)) ? "varying" : "fragout";
                };
                int explicit = io.group(1) == null ? -1 : layoutQualifierValue(io.group(1));
                String interpolation = ioQualifiers;
                parsed.add(new Declaration(qualifier, type, d.group(1), length, explicit, interpolation, null));
            }
            if (builtin) {
                io.appendReplacement(modern, Matcher.quoteReplacement(io.group(0)));
            } else {
                out.addAll(parsed);
                io.appendReplacement(modern, "");
            }
        }
        io.appendTail(modern);
        // The third spelling of the same interface: named interface blocks, flattened onto member
        // varyings (see flattenInterfaceBlocks). The conditional structure still survives in this text,
        // so the pass classifies its own matches the same way the two above do.
        return flattenInterfaceBlocks(modern.toString(), out, stage);
    }

    /**
     * The array length of a declarator whose brackets must carry a size: 0 for
     * no brackets. An unsized bracket here is a refusal, not a parse failure -
     * outside a geometry stage's per-vertex inputs (see {@link #ioArrayLength})
     * GLSL itself gives an unsized array no meaning this lowering could keep.
     */
    private static int sizedArrayLength(String bracket, String declaration, ArraySizeContext sizes) {
        if (bracket == null) {
            return 0;
        }
        if (bracket.isBlank()) {
            throw new IllegalArgumentException(
                    "declaration " + declaration + " declares an unsized array, which is not lowered");
        }
        return evaluatedArrayLength(bracket, declaration, sizes);
    }

    /**
     * {@return the positive length a size expression evaluates to}. A size of zero or less and a size
     * past an {@code int} refuse naming the declaration: filing either under 0 would read as "not an
     * array" downstream, which is a different interface than the source declared.
     */
    private static int evaluatedArrayLength(String bracket, String declaration, ArraySizeContext sizes) {
        long value = evaluateArraySizeExpression(bracket, sizes, declaration);
        if (value <= 0) {
            throw new IllegalArgumentException("declaration " + declaration + " declares an array of size "
                    + value + ", which is not lowered");
        }
        if (value > Integer.MAX_VALUE) {
            throw arraySizeRefusal(declaration, bracket, "the size overflows");
        }
        return (int) value;
    }

    /**
     * The array length of an {@code in}/{@code out} declarator. A geometry
     * stage's inputs are arrays over the primitive's vertices and are spelled
     * unsized as often as sized; the unsized form is recorded as -1 and the
     * geometry emission spells it unsized again, letting the stage's own
     * primitive layout fix the count.
     */
    private static int ioArrayLength(String bracket, int stage, String declaration, ArraySizeContext sizes) {
        if (bracket == null) {
            return 0;
        }
        if (bracket.isBlank()) {
            if (stage == STAGE_GEOMETRY) {
                return -1;
            }
            throw new IllegalArgumentException(
                    "declaration " + declaration + " declares an unsized array, which is not lowered");
        }
        return evaluatedArrayLength(bracket, declaration, sizes);
    }

    /**
     * Flattens a stage's named interface blocks onto one declaration per member and returns the body text
     * with the block declarations removed and the member accesses rewritten onto the flattened names.
     * <p>
     * The flattened name is built from the BLOCK name ({@code VS_OUT_pos}), not the instance name: the
     * block name is the identity the two stages share, where instance names are stage-local - fp2's
     * heightmap writes {@code vs_out} in the vertex stage and reads {@code fs_in} in the fragment stage,
     * and the varying match downstream is by name, so an instance-named member would arrive as a
     * fragment-only varying and be synthesized zero-filled while the vertex stage's real output went
     * unread. A block with no instance name flattens onto the member names themselves, which is what
     * GLSL's own scoping does with them. A {@code location} on the block is the members' base location
     * (each member's own, when it declares one, wins), and the flattened members ride the same
     * cross-stage type/array/interpolation checks and location claims as scalar varyings, so a block
     * program links exactly when its scalar spelling would. The shapes with no honest flattening are
     * refusals, not guesses: an instance used as a whole value (only its members cross the boundary),
     * an explicit location anywhere on an arrayed instance (a block array's members stride by the
     * whole block, a flattened array varying's elements do not), and an array member inside an arrayed
     * instance. An unsized instance array is a refusal everywhere except the geometry stage, whose
     * block instances are per-vertex arrays by definition and are spelled unsized as often as sized.
     */
    private static String flattenInterfaceBlocks(String source, List<Declaration> out, int stage) {
        ConditionalScan scan = conditionalScan(source);
        byte[] activity = scan.activity();
        ArraySizeScope sizes = new ArraySizeScope(source, scan);
        Matcher m = INTERFACE_BLOCK_HEAD.matcher(source);
        StringBuilder rest = new StringBuilder();
        List<InterfaceInstance> instances = new ArrayList<>();
        java.util.Set<String> blockNames = new java.util.HashSet<>();
        int copied = 0;
        while (m.find()) {
            if (onPreprocessorLine(source, m.start()) || activity[m.start()] == REGION_INACTIVE) {
                continue;
            }
            String blockName = m.group(4);
            if (!blockNames.add(blockName)) {
                throw new IllegalArgumentException("interface block " + blockName
                        + " is declared more than once in one stage");
            }
            int close = matchingBrace(source, m.end() - 1);
            if (close < 0) {
                throw new IllegalArgumentException("interface block " + blockName + " has no closing brace");
            }
            Matcher tail = INTERFACE_BLOCK_TAIL.matcher(source).region(close + 1, source.length());
            if (!tail.lookingAt()) {
                throw new IllegalArgumentException("unparsed interface block declaration of " + blockName);
            }
            String instance = tail.group(1);
            int instanceLength = 0;
            if (tail.group(2) != null) {
                if (tail.group(3).isBlank()) {
                    // A geometry stage's block instances are arrays over the
                    // primitive's vertices and are spelled unsized as often as
                    // sized; the unsized form is recorded as -1, like a scalar
                    // geometry input's. Everywhere else it stays a refusal.
                    if (stage != STAGE_GEOMETRY) {
                        throw new IllegalArgumentException("interface block " + blockName
                                + " declares an instance array with no size, which is not lowered");
                    }
                    instanceLength = -1;
                } else {
                    instanceLength = evaluatedArrayLength(tail.group(3),
                            "interface block " + blockName + " instance", sizes.at(close + 1));
                }
            }
            int base = m.group(1) == null ? -1 : layoutQualifierValue(m.group(1));
            if (base >= 0 && instanceLength != 0) {
                throw new IllegalArgumentException("interface block " + blockName
                        + " carries a location on an arrayed instance, which is not lowered");
            }
            String blockInterpolation = qualifierRun(m.group(2), m.group(0).strip());
            if (stage == STAGE_VERTEX && "in".equals(m.group(3))) {
                refuseUncarriedQualifiers(blockInterpolation, "attribute", m.group(0).strip());
            }
            List<InterfaceMember> members = parseInterfaceBlockMembers(blockName,
                    source.substring(m.end(), close), sizes, m.end());
            String qualifier = switch (stage) {
                case STAGE_VERTEX -> "in".equals(m.group(3)) ? "attribute" : "varying";
                case STAGE_GEOMETRY -> "in".equals(m.group(3)) ? "geomin" : "geomout";
                default -> "in".equals(m.group(3)) ? "varying" : "fragout";
            };
            Map<String, String> flatNameByMember = new LinkedHashMap<>();
            int running = 0;
            for (InterfaceMember member : members) {
                if (member.explicitLocation() >= 0 && instanceLength != 0) {
                    throw new IllegalArgumentException("interface block member " + blockName + "."
                            + member.name() + " carries a location on an arrayed instance, which is not lowered");
                }
                if (member.arrayLength() > 0 && instanceLength != 0) {
                    throw new IllegalArgumentException("interface block member " + blockName + "."
                            + member.name() + " is an array inside an arrayed instance, which is not lowered");
                }
                int explicit = member.explicitLocation();
                if (explicit < 0 && base >= 0) {
                    explicit = base + running;
                }
                if ("attribute".equals(qualifier)) {
                    refuseUncarriedQualifiers(member.interpolation(), "attribute",
                            blockName + "." + member.name());
                }
                running += locationsFor(member.type()) * Math.max(1, member.arrayLength());
                String flat = instance == null ? member.name() : blockName + "_" + member.name();
                flatNameByMember.put(member.name(), flat);
                out.add(new Declaration(qualifier, member.type(), flat,
                        instanceLength == -1 ? -1 : Math.max(member.arrayLength(), instanceLength), explicit,
                        mergeQualifierRuns(blockInterpolation, member.interpolation(),
                                blockName + "." + member.name()), null));
            }
            if (instance != null) {
                instances.add(new InterfaceInstance(instance, flatNameByMember));
            }
            rest.append(source, copied, m.start());
            copied = tail.end();
        }
        rest.append(source, copied, source.length());
        String text = rest.toString();
        for (InterfaceInstance instance : instances) {
            text = rewriteInterfaceAccesses(text, instance);
        }
        return text;
    }

    /** Parses the member declarations between an interface block's braces, in declaration order. */
    private static List<InterfaceMember> parseInterfaceBlockMembers(String blockName, String text,
                                                                    ArraySizeScope sizes, int bodyOffset) {
        List<InterfaceMember> members = new ArrayList<>();
        int cursor = 0;
        while (cursor < text.length()) {
            Matcher mm = INTERFACE_BLOCK_MEMBER.matcher(text).region(cursor, text.length());
            if (!mm.lookingAt()) {
                break;
            }
            int explicit = mm.group(1) == null ? -1 : layoutQualifierValue(mm.group(1));
            String interpolation = qualifierRun(mm.group(2), mm.group(0).strip());
            for (String declarator : splitDeclarators(mm.group(4))) {
                Matcher d = DECLARATOR.matcher(declarator);
                if (!d.matches()) {
                    throw new IllegalArgumentException("unparsed member of interface block " + blockName
                            + ": " + declarator.strip());
                }
                if (d.group(3) != null) {
                    throw new IllegalArgumentException("interface block member " + d.group(1)
                            + " carries an initializer, which is not lowered");
                }
                int length = sizedArrayLength(d.group(2), declarator.strip(), sizes.at(bodyOffset + mm.start()));
                members.add(new InterfaceMember(mm.group(3), d.group(1), length, explicit, interpolation));
            }
            cursor = mm.end();
        }
        if (!text.substring(cursor).isBlank()) {
            throw new IllegalArgumentException("unparsed member of interface block " + blockName
                    + ": " + text.substring(cursor).strip());
        }
        if (members.isEmpty()) {
            throw new IllegalArgumentException("interface block " + blockName + " declares no members");
        }
        return members;
    }

    /**
     * Rewrites one instance's member accesses ({@code vs_out.pos}, {@code vs_out[1].pos}) onto the
     * flattened member names, the array index riding along after the name. Any use of the instance name
     * the rewrite leaves behind is a whole-value use - an assignment of the block, a call argument - and
     * is a refusal naming the instance: only the members cross the stage boundary, so there is no value
     * the flattened interface could hand it.
     */
    private static String rewriteInterfaceAccesses(String text, InterfaceInstance instance) {
        String alternation = instance.flatNameByMember().keySet().stream()
                .map(Pattern::quote).collect(java.util.stream.Collectors.joining("|"));
        Pattern access = Pattern.compile("\\b" + Pattern.quote(instance.name())
                + "\\s*(\\[[^\\]]*\\])?\\s*\\.\\s*(" + alternation + ")\\b");
        Matcher am = access.matcher(text);
        StringBuilder rewritten = new StringBuilder();
        while (am.find()) {
            String flat = instance.flatNameByMember().get(am.group(2));
            am.appendReplacement(rewritten, Matcher.quoteReplacement(
                    flat + (am.group(1) == null ? "" : am.group(1))));
        }
        am.appendTail(rewritten);
        String result = rewritten.toString();
        if (Pattern.compile("\\b" + Pattern.quote(instance.name()) + "\\b").matcher(result).find()) {
            throw new IllegalArgumentException("interface block instance " + instance.name()
                    + " is used as a whole value, which is not lowered: only its members cross"
                    + " the stage boundary");
        }
        return result;
    }

    /** {@return the index of the brace closing the one at {@code open}}, or -1 when the text never closes it. */
    private static int matchingBrace(String text, int open) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static String lowerBuiltins(String source, List<Declaration> decls, boolean vertexStage) {
        String s = source;
        if (vertexStage) {
            s = lowerVertexInstanceIds(s);
            s = FTRANSFORM_PATTERN.matcher(s).replaceAll(
                    // Expanded to the built-ins, not to their lowered names, so the two lowerings below declare them.
                    "(gl_ModelViewProjectionMatrix * gl_Vertex)");
            s = replaceBuiltinPattern(s, GL_VERTEX_PATTERN, "facet_Vertex", "attribute", "vec4", decls);
            s = replaceBuiltinPattern(s, GL_COLOR_PATTERN, "facet_Color", "attribute", "vec4", decls);
            s = replaceBuiltinPattern(s, GL_MULTI_TEXCOORD0_PATTERN, "facet_MultiTexCoord0", "attribute", "vec4",
                    decls);
            s = replaceBuiltinPattern(s, GL_FRONT_COLOR_PATTERN, "facet_FrontColor", "varying", "vec4", decls);
        } else {
            s = replaceBuiltinPattern(s, GL_COLOR_PATTERN, "facet_FrontColor", "varying", "vec4", decls);
        }
        if (TEXCOORD_BAD_PATTERN.matcher(s).matches()) {
            throw new IllegalArgumentException("only gl_TexCoord[0] is lowered");
        }
        s = replaceBuiltinPattern(s, TEXCOORD0_PATTERN, "facet_TexCoord0", "varying", "vec4", decls);
        s = replaceBuiltinPattern(s, GL_MVP_PATTERN, "facet_ModelViewProjectionMatrix", "uniform", "mat4", decls);
        s = replaceBuiltinPattern(s, GL_MV_PATTERN, "facet_ModelViewMatrix", "uniform", "mat4", decls);
        s = replaceBuiltinPattern(s, GL_PROJ_PATTERN, "facet_ProjectionMatrix", "uniform", "mat4", decls);
        s = replaceBuiltinPattern(s, GL_NORMAL_SCALE_PATTERN, "facet_NormalScale", "uniform", "float", decls);
        Matcher leftover = GL_LEFTOVER_PATTERN.matcher(s);
        if (leftover.find()) {
            throw new IllegalArgumentException("built-in gl_" + leftover.group(1) + " is not lowered");
        }
        return s;
    }

    /**
     * The vertex stage's two index built-ins renamed to their Vulkan
     * spellings, exactly as the {@code \bgl_VertexID\b} and
     * {@code \bgl_InstanceID\b} replaceAll scans ruled, in one
     * candidate pass instead of two whole-source regex scans and the
     * intermediate copy between them on every vertex translation. A
     * candidate renames exactly when its ASCII flanks are not word
     * characters, which is the patterns' word-boundary ruling, so
     * longer identifiers containing a built-in stay untouched, and a
     * source naming neither (or only longer identifiers) is returned
     * as the same instance. A non-ASCII flank falls back to the
     * original patterns, whose combining-mark boundary ruling is not
     * the ASCII one.
     */
    private static String lowerVertexInstanceIds(String source) {
        int nextVertex = source.indexOf("gl_VertexID");
        int nextInstance = source.indexOf("gl_InstanceID");
        if (nextVertex < 0 && nextInstance < 0) {
            return source;
        }
        StringBuilder out = null;
        int copied = 0;
        while (nextVertex >= 0 || nextInstance >= 0) {
            boolean vertex = nextInstance < 0
                    || (nextVertex >= 0 && nextVertex < nextInstance);
            int at = vertex ? nextVertex : nextInstance;
            int end = at + (vertex ? 11 : 13);
            if ((at > 0 && source.charAt(at - 1) > 127)
                    || (end < source.length() && source.charAt(end) > 127)) {
                return GL_INSTANCE_ID_PATTERN.matcher(
                        GL_VERTEX_ID_PATTERN.matcher(source)
                                .replaceAll("gl_VertexIndex"))
                        .replaceAll("gl_InstanceIndex");
            }
            boolean standalone = (at == 0 || !isAsciiWordChar(source.charAt(at - 1)))
                    && (end == source.length()
                            || !isAsciiWordChar(source.charAt(end)));
            if (standalone) {
                if (out == null) {
                    out = new StringBuilder(source.length() + 16);
                }
                out.append(source, copied, at)
                        .append(vertex ? "gl_VertexIndex" : "gl_InstanceIndex");
                copied = end;
            }
            if (vertex) {
                nextVertex = source.indexOf("gl_VertexID", at + 1);
            } else {
                nextInstance = source.indexOf("gl_InstanceID", at + 1);
            }
        }
        if (out == null) {
            return source;
        }
        return out.append(source, copied, source.length()).toString();
    }

    /** A geometry stage's vertex emission call, rewritten onto the depth-remapping wrapper at emission. */
    private static final Pattern EMIT_VERTEX_PATTERN = Pattern.compile("\\bEmitVertex\\s*\\(\\s*\\)");
    private static final Pattern GL_PRIMITIVE_ID_IN_PATTERN = Pattern.compile("\\bgl_PrimitiveIDIn\\b");
    private static final Pattern GL_POSITION_IN_PATTERN = Pattern.compile("\\bgl_PositionIn\\s*\\[");
    /**
     * The geometry stage's leftover check: the shared list plus the two
     * built-ins only a geometry stage has (the per-vertex input block
     * {@code gl_in} and {@code gl_InvocationID}), which are valid 450 as
     * spelled and need no lowering.
     */
    private static final Pattern GL_GEOMETRY_LEFTOVER_PATTERN = Pattern.compile(
            "\\bgl_(?!Position\\b|FragColor\\b|FragData\\b|FragCoord\\b|FragDepth\\b|FrontFacing\\b|PointSize\\b|PointCoord\\b|ClipDistance\\b|PrimitiveID\\b|Layer\\b|VertexIndex\\b|InstanceIndex\\b|in\\b|InvocationID\\b)(\\w+)");

    /**
     * The geometry stage's built-in lowerings: the two legacy input spellings
     * with modern counterparts (the per-vertex position array, the primitive
     * id), the shared uniform built-ins (a geometry stage reads the same
     * matrices a vertex stage does), and the leftover refusal every stage
     * gets. The fixed-function vertex inputs and {@code gl_TexCoord} have no
     * geometry meaning, so a source naming one meets the refusal by name.
     */
    private static String lowerGeometryBuiltins(String source, List<Declaration> decls) {
        String s = source;
        s = GL_POSITION_IN_PATTERN.matcher(s).replaceAll("gl_in[");
        s = GL_PRIMITIVE_ID_IN_PATTERN.matcher(s).replaceAll("gl_PrimitiveID");
        s = replaceBuiltinPattern(s, GL_MVP_PATTERN, "facet_ModelViewProjectionMatrix", "uniform", "mat4", decls);
        s = replaceBuiltinPattern(s, GL_MV_PATTERN, "facet_ModelViewMatrix", "uniform", "mat4", decls);
        s = replaceBuiltinPattern(s, GL_PROJ_PATTERN, "facet_ProjectionMatrix", "uniform", "mat4", decls);
        s = replaceBuiltinPattern(s, GL_NORMAL_SCALE_PATTERN, "facet_NormalScale", "uniform", "float", decls);
        Matcher leftover = GL_GEOMETRY_LEFTOVER_PATTERN.matcher(s);
        if (leftover.find()) {
            throw new IllegalArgumentException("built-in gl_" + leftover.group(1) + " is not lowered");
        }
        return s;
    }

    private static String replaceBuiltinPattern(String s, Pattern pattern, String name, String qualifier, String type,
                                                List<Declaration> decls) {
        Matcher m = pattern.matcher(s);
        if (!m.find()) {
            return s;
        }
        boolean declared = false;
        for (Declaration d : decls) {
            declared |= d.name.equals(name);
        }
        if (!declared) {
            decls.add(new Declaration(qualifier, type, name, 0));
        }
        return m.replaceAll(name);
    }

    private static String renameMain(String source, String stage) {
        Matcher m = MAIN.matcher(source);
        if (!m.find()) {
            throw new IllegalArgumentException("the " + stage + " stage has no main()");
        }
        return m.replaceFirst("void facet_user_main()");
    }

    private static boolean isSamplerType(String type) {
        return type.startsWith("sampler") || type.startsWith("isampler") || type.startsWith("usampler");
    }

    /**
     * Whether a type name carries the word {@code image} in any ASCII
     * case, read in place: the {@code toLowerCase(Locale.ROOT)} copy this
     * replaces allocated a lowered twin of every uniform's type name on
     * every program translation, only to search it for those five
     * letters. The rulings are the copy's: a type token is a word
     * character run, and no non-ASCII character lowers onto
     * {@code i}, {@code m}, {@code a}, {@code g} or {@code e}, so the
     * ASCII fold finds exactly the spellings the lowered copy did -
     * {@code image2D} and {@code IMAGE2D} alike, both then judged by
     * the exact image-type patterns beside this check.
     */
    private static boolean containsImageWord(String type) {
        for (int i = 0; i + 5 <= type.length(); i++) {
            if (asciiLower(type.charAt(i)) == 'i'
                    && asciiLower(type.charAt(i + 1)) == 'm'
                    && asciiLower(type.charAt(i + 2)) == 'a'
                    && asciiLower(type.charAt(i + 3)) == 'g'
                    && asciiLower(type.charAt(i + 4)) == 'e') {
                return true;
            }
        }
        return false;
    }

    private static char asciiLower(char c) {
        return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
    }

    /**
     * The storage-image types with a Vulkan counterpart: the full GLSL family
     * (an optional {@code i}/{@code u} prefix over every dimensionality), not
     * only the 2D trio this lowering first carried. The rectangle types are
     * deliberately absent - Vulkan has no rectangle image, so a source naming
     * one keeps a refusal, with its own reason at the check. Multisampled
     * storage types are in the family: whether the device accepts one is
     * shaderc's verdict, not a reason to refuse the type by name here.
     */
    private static final Pattern IMAGE_TYPE = Pattern.compile(
            "[iu]?image(?:1D|2D|3D|Cube|1DArray|2DArray|CubeArray|Buffer|2DMS|2DMSArray)");

    private static boolean isImageType(String type) {
        return IMAGE_TYPE.matcher(type).matches();
    }

    /**
     * The storage-image types the lowering re-declares itself: 1D, 2D and 3D
     * in all three signednesses. The cube, array, buffer and multisampled
     * members of {@link #isImageType} ride the pack path's wider harvest
     * (their descriptors come from the source's own declarations there), but
     * a stage this lowering re-declares headers for - the compute entry -
     * carries only these: the executor's image placeholders exist for these
     * dimensionalities, and the rest stay refused at the check until they
     * have one (C4-01's boundary; 3D and 1D placeholders are the L-J seat).
     */
    private static final Pattern STORAGE_IMAGE_TYPE = Pattern.compile("[iu]?image(?:1D|2D|3D)");

    private static boolean isStorageImageType(String type) {
        return STORAGE_IMAGE_TYPE.matcher(type).matches();
    }

    /** Every GLSL image format qualifier: the layout tokens that are an image's format. */
    private static final java.util.Set<String> IMAGE_FORMAT_QUALIFIERS = java.util.Set.of(
            "rgba32f", "rgba16f", "rg32f", "rg16f", "r11f_g11f_b10f", "r32f", "r16f",
            "rgba16", "rgb10_a2", "rgba8", "rg16", "rg8", "r16", "r8",
            "rgba16_snorm", "rgba8_snorm", "rg16_snorm", "rg8_snorm", "r16_snorm", "r8_snorm",
            "rgba32i", "rgba16i", "rgba8i", "rg32i", "rg16i", "rg8i", "r32i", "r16i", "r8i",
            "rgba32ui", "rgba16ui", "rgba8ui", "rgb10_a2ui", "rg32ui", "rg16ui", "rg8ui",
            "r32ui", "r16ui", "r8ui");

    /**
     * The format qualifier each laid-out image declaration carries, by image
     * name, across the given stage texts. A bare layout token that is
     * neither a format nor an assignment ({@code layout(foo)}) is refused
     * with the image's name: it is not a spelling this lowering can carry,
     * and silently dropping it could change the image's type. Two stages
     * declaring one image with different formats are refused the same way.
     * The scan runs on the renamed stage texts - the same texts the
     * declaration parse reads - so the names here are the parse's names.
     */
    private static Map<String, String> imageFormatsOf(String... stages) {
        Map<String, String> formats = new LinkedHashMap<>();
        for (String stage : stages) {
            if (stage == null) {
                continue;
            }
            Matcher m = LAID_OUT_IMAGE.matcher(stage);
            while (m.find()) {
                String format = null;
                for (String trimmed : layoutCommaTokens(m.group(1), true)) {
                    if (IMAGE_FORMAT_QUALIFIERS.contains(trimmed)) {
                        format = trimmed;
                        continue;
                    }
                    if (trimmed.contains("=")) {
                        continue;
                    }
                    throw new IllegalArgumentException("image " + m.group(2) + " declares layout token "
                            + trimmed + ", which is not an image format qualifier this lowering carries");
                }
                if (format == null) {
                    continue;
                }
                String previous = formats.putIfAbsent(m.group(2), format);
                if (previous != null && !previous.equals(format)) {
                    throw new IllegalArgumentException("image " + m.group(2) + " is declared with format "
                            + previous + " in one stage and " + format + " in another");
                }
            }
        }
        return formats;
    }

    /**
     * Lowers one stage's legacy shadow-sampling calls (see {@link #SHADOW_CALL_PATTERN} for the shapes and
     * the wrap). The scan is positional rather than a pattern replacement because the wrap has to span the
     * whole call: a name-only rewrite would leave the fetch returning a scalar where the source's {@code .z}
     * swizzle or {@code vec4} assignment expects the legacy four components. The scan resumes after each
     * call it wraps, so a legacy call nested inside another's arguments is not wrapped twice. This runs
     * before {@link #lowerTextureCalls}, so a legacy fetch inside a shadow call's own arguments is still
     * lowered by that pass, and the {@code texture}/{@code textureProj} this pass inserts are not its
     * patterns' targets.
     */
    private static String lowerShadowCalls(String s) {
        Matcher m = SHADOW_CALL_PATTERN.matcher(s);
        if (!m.find()) {
            return s;
        }
        StringBuilder out = new StringBuilder(s.length() + 64);
        int copied = 0;
        while (true) {
            String call = m.group(1);
            int open = m.end() - 1;
            int close = matchingParen(s, open);
            if (close < 0) {
                throw new IllegalArgumentException(
                        "shadow sampling call " + call + " is not lowered: its argument list does not close");
            }
            List<String> args = new ArrayList<>();
            for (String arg : splitDeclarators(s.substring(open + 1, close))) {
                args.add(arg.strip());
            }
            // The modern name and the argument count follow from the form's suffix: GradARB forms
            // take the sampler, coordinate and two derivatives, Lod forms the sampler, coordinate
            // and lod, the rectangle forms the sampler and coordinate alone, and the plain and
            // Proj forms the sampler, coordinate and an optional bias.
            String modern;
            int minArgs;
            int maxArgs;
            String expected;
            if (call.endsWith("ProjGradARB")) {
                modern = "textureProjGrad";
                minArgs = maxArgs = 4;
                expected = "the sampler, coordinate and two derivatives it takes";
            } else if (call.endsWith("GradARB")) {
                modern = "textureGrad";
                minArgs = maxArgs = 4;
                expected = "the sampler, coordinate and two derivatives it takes";
            } else if (call.endsWith("ProjLod")) {
                modern = "textureProjLod";
                minArgs = maxArgs = 3;
                expected = "the sampler, coordinate and lod it takes";
            } else if (call.endsWith("Lod")) {
                modern = "textureLod";
                minArgs = maxArgs = 3;
                expected = "the sampler, coordinate and lod it takes";
            } else if (call.contains("Rect")) {
                modern = call.endsWith("Proj") ? "textureProj" : "texture";
                minArgs = maxArgs = 2;
                expected = "the sampler and coordinate it takes";
            } else {
                modern = call.endsWith("Proj") ? "textureProj" : "texture";
                minArgs = 2;
                maxArgs = 3;
                expected = "the sampler, coordinate and optional bias it takes";
            }
            if (args.size() < minArgs || args.size() > maxArgs
                    || args.stream().anyMatch(String::isEmpty)) {
                throw new IllegalArgumentException("shadow sampling call " + call + " is not lowered: it has "
                        + args.size() + " argument(s), not " + expected);
            }
            out.append(s, copied, m.start());
            out.append("vec4(vec3(").append(modern).append('(');
            out.append(String.join(", ", args));
            out.append(")), 1.0)");
            copied = close + 1;
            if (!m.find(copied)) {
                break;
            }
        }
        out.append(s, copied, s.length());
        return out.toString();
    }

    /**
     * Lowers one stage's modern fetches on shadow samplers whose result the source treats as the
     * legacy four-component value. GLSL 1.20 heritage packs declare {@code sampler2DShadow} and call
     * {@code texture(s, c).z} (BSL's composite SampleShadow is the measured case): the 1.20 fetch
     * answered {@code vec4(c, c, c, 1)} with the comparison result {@code c}, where the modern fetch
     * returns {@code c} alone, so a component swizzle directly on the call is out of range for the
     * scalar. Such a call is wrapped exactly like the legacy lowering wraps {@code shadow2D}:
     * {@code vec4(vec3(texture(s, c)), 1.0)}, which reproduces every component ({@code .rgb} and
     * {@code .z} read {@code c}, {@code .a} reads 1). A fetch with no swizzle on it keeps the modern
     * scalar form - comparisons and explicit {@code vec4(...)} splats stay valid - and a fetch whose
     * first argument is not a declared shadow sampler is not this pass's business.
     */
    private static String lowerModernShadowFetches(String s, java.util.Set<String> shadowSamplers) {
        if (shadowSamplers.isEmpty()) {
            return s;
        }
        Matcher m = MODERN_TEXTURE_CALL_PATTERN.matcher(s);
        StringBuilder out = null;
        int copied = 0;
        while (m.find()) {
            int open = m.end() - 1;
            int close = matchingParen(s, open);
            if (close < 0) {
                continue;
            }
            List<String> args = new ArrayList<>();
            for (String arg : splitDeclarators(s.substring(open + 1, close))) {
                args.add(arg.strip());
            }
            if (args.isEmpty() || !shadowSamplers.contains(args.get(0))) {
                continue;
            }
            int after = close + 1;
            while (after < s.length() && (s.charAt(after) == ' ' || s.charAt(after) == '\t'
                    || s.charAt(after) == '\n' || s.charAt(after) == '\r')) {
                after++;
            }
            if (after >= s.length() || s.charAt(after) != '.' || after + 1 >= s.length()
                    || "xyzwrgbastpq".indexOf(s.charAt(after + 1)) < 0) {
                continue;
            }
            if (out == null) {
                out = new StringBuilder(s.length() + 64);
            }
            out.append(s, copied, m.start());
            out.append("vec4(vec3(").append(s, m.start(), close + 1).append("), 1.0)");
            copied = close + 1;
            m.region(copied, s.length());
        }
        if (out == null) {
            return s;
        }
        out.append(s, copied, s.length());
        return out.toString();
    }

    /**
     * The overload set a stage with at least one guarded call is prefixed with. The guard never calls
     * {@code pow} on a non-positive base: a positive base takes the call unchanged, and zero, a negative
     * or a NaN base answers 0 - the value {@code pow(0, e)} has for the positive fractional exponents
     * this pass rewrites, and the value the shader's own clamps intend where a negative leaked past
     * one (GLSL leaves {@code pow} of a negative base undefined). The vector forms select per
     * component, so a NaN one component computed is discarded by the select, not propagated by
     * arithmetic.
     */
    private static final String POW_GUARD_HELPERS = """
            float facet_pow_guard(float facet_base, float facet_exp) {
                if (facet_exp == 0.5) return sqrt(facet_base > 0.0 ? facet_base : 0.0);
                if (facet_exp == 0.25) return sqrt(sqrt(facet_base > 0.0 ? facet_base : 0.0));
                return facet_base > 0.0 ? pow(facet_base, facet_exp) : 0.0;
            }
            vec2 facet_pow_guard(vec2 facet_base, vec2 facet_exp) {
                if (facet_exp == vec2(0.5)) return sqrt(mix(vec2(0.0), facet_base, greaterThan(facet_base, vec2(0.0))));
                if (facet_exp == vec2(0.25)) return sqrt(sqrt(mix(vec2(0.0), facet_base, greaterThan(facet_base, vec2(0.0)))));
                return mix(vec2(0.0), pow(facet_base, facet_exp), greaterThan(facet_base, vec2(0.0)));
            }
            vec3 facet_pow_guard(vec3 facet_base, vec3 facet_exp) {
                if (facet_exp == vec3(0.5)) return sqrt(mix(vec3(0.0), facet_base, greaterThan(facet_base, vec3(0.0))));
                if (facet_exp == vec3(0.25)) return sqrt(sqrt(mix(vec3(0.0), facet_base, greaterThan(facet_base, vec3(0.0)))));
                return mix(vec3(0.0), pow(facet_base, facet_exp), greaterThan(facet_base, vec3(0.0)));
            }
            vec4 facet_pow_guard(vec4 facet_base, vec4 facet_exp) {
                if (facet_exp == vec4(0.5)) return sqrt(mix(vec4(0.0), facet_base, greaterThan(facet_base, vec4(0.0))));
                if (facet_exp == vec4(0.25)) return sqrt(sqrt(mix(vec4(0.0), facet_base, greaterThan(facet_base, vec4(0.0)))));
                return mix(vec4(0.0), pow(facet_base, facet_exp), greaterThan(facet_base, vec4(0.0)));
            }
            vec2 facet_pow_guard(vec2 facet_base, float facet_exp) {
                return facet_pow_guard(facet_base, vec2(facet_exp));
            }
            vec3 facet_pow_guard(vec3 facet_base, float facet_exp) {
                return facet_pow_guard(facet_base, vec3(facet_exp));
            }
            vec4 facet_pow_guard(vec4 facet_base, float facet_exp) {
                return facet_pow_guard(facet_base, vec4(facet_exp));
            }
            vec2 facet_pow_guard(float facet_base, vec2 facet_exp) {
                return facet_pow_guard(vec2(facet_base), facet_exp);
            }
            vec3 facet_pow_guard(float facet_base, vec3 facet_exp) {
                return facet_pow_guard(vec3(facet_base), facet_exp);
            }
            vec4 facet_pow_guard(float facet_base, vec4 facet_exp) {
                return facet_pow_guard(vec4(facet_base), facet_exp);
            }
            float facet_pow_guard_half(float facet_base, float facet_exp) {
                return sqrt(facet_base > 0.0 ? facet_base : 0.0);
            }
            vec2 facet_pow_guard_half(vec2 facet_base, vec2 facet_exp) {
                return sqrt(mix(vec2(0.0), facet_base, greaterThan(facet_base, vec2(0.0))));
            }
            vec3 facet_pow_guard_half(vec3 facet_base, vec3 facet_exp) {
                return sqrt(mix(vec3(0.0), facet_base, greaterThan(facet_base, vec3(0.0))));
            }
            vec4 facet_pow_guard_half(vec4 facet_base, vec4 facet_exp) {
                return sqrt(mix(vec4(0.0), facet_base, greaterThan(facet_base, vec4(0.0))));
            }
            vec2 facet_pow_guard_half(vec2 facet_base, float facet_exp) {
                return facet_pow_guard_half(facet_base, vec2(facet_exp));
            }
            vec3 facet_pow_guard_half(vec3 facet_base, float facet_exp) {
                return facet_pow_guard_half(facet_base, vec3(facet_exp));
            }
            vec4 facet_pow_guard_half(vec4 facet_base, float facet_exp) {
                return facet_pow_guard_half(facet_base, vec4(facet_exp));
            }
            vec2 facet_pow_guard_half(float facet_base, vec2 facet_exp) {
                return facet_pow_guard_half(vec2(facet_base), facet_exp);
            }
            vec3 facet_pow_guard_half(float facet_base, vec3 facet_exp) {
                return facet_pow_guard_half(vec3(facet_base), facet_exp);
            }
            vec4 facet_pow_guard_half(float facet_base, vec4 facet_exp) {
                return facet_pow_guard_half(vec4(facet_base), facet_exp);
            }
            float facet_pow_guard_quarter(float facet_base, float facet_exp) {
                return sqrt(sqrt(facet_base > 0.0 ? facet_base : 0.0));
            }
            vec2 facet_pow_guard_quarter(vec2 facet_base, vec2 facet_exp) {
                return sqrt(sqrt(mix(vec2(0.0), facet_base, greaterThan(facet_base, vec2(0.0)))));
            }
            vec3 facet_pow_guard_quarter(vec3 facet_base, vec3 facet_exp) {
                return sqrt(sqrt(mix(vec3(0.0), facet_base, greaterThan(facet_base, vec3(0.0)))));
            }
            vec4 facet_pow_guard_quarter(vec4 facet_base, vec4 facet_exp) {
                return sqrt(sqrt(mix(vec4(0.0), facet_base, greaterThan(facet_base, vec4(0.0)))));
            }
            vec2 facet_pow_guard_quarter(vec2 facet_base, float facet_exp) {
                return facet_pow_guard_quarter(facet_base, vec2(facet_exp));
            }
            vec3 facet_pow_guard_quarter(vec3 facet_base, float facet_exp) {
                return facet_pow_guard_quarter(facet_base, vec3(facet_exp));
            }
            vec4 facet_pow_guard_quarter(vec4 facet_base, float facet_exp) {
                return facet_pow_guard_quarter(facet_base, vec4(facet_exp));
            }
            vec2 facet_pow_guard_quarter(float facet_base, vec2 facet_exp) {
                return facet_pow_guard_quarter(vec2(facet_base), facet_exp);
            }
            vec3 facet_pow_guard_quarter(float facet_base, vec3 facet_exp) {
                return facet_pow_guard_quarter(vec3(facet_base), facet_exp);
            }
            vec4 facet_pow_guard_quarter(float facet_base, vec4 facet_exp) {
                return facet_pow_guard_quarter(vec4(facet_base), facet_exp);
            }
            """;

    /**
     * {@return whether the fractional-pow guard is switched on for this translation}. Read at every
     * translation rather than latched into a static: a program is translated when a mod links it, long
     * after the launch properties are set, and a per-call read leaves no initialization-order trap of
     * the kind a static latch on a property has.
     */
    private static boolean fractionalPowGuardEnabled() {
        return !asciiEqualsIgnoreCase("false",
                System.getProperty("facet.vulkan.fractionalPowGuard", "true"));
    }

    /**
     * ASCII case-insensitive comparison only: {@code String.equalsIgnoreCase}
     * also folds Unicode case, so a long-s spelling (fal\u017fe) disabled
     * the fractional-pow guard instead of reading as an unrecognised switch
     * value and staying enabled.
     */
    private static boolean asciiEqualsIgnoreCase(String expected, String value) {
        if (value == null || value.length() != expected.length()) {
            return false;
        }
        for (int i = 0; i < expected.length(); i++) {
            char a = expected.charAt(i);
            char b = value.charAt(i);
            if (a >= 'A' && a <= 'Z') {
                a = (char) (a + ('a' - 'A'));
            }
            if (b >= 'A' && b <= 'Z') {
                b = (char) (b + ('a' - 'A'));
            }
            if (a != b) {
                return false;
            }
        }
        return true;
    }

    /** {@return whether each stage with guarded pow rewrites logs its rewrite counts (default off)}. */
    private static boolean fractionalPowGuardCensusEnabled() {
        return org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.fractionalPowGuard.census");
    }

    private static final class PowRewriteStats {
        int total;
        int generalEmitted;
        int fastSqrtEmitted;
        int halfEligible;
        int quarterEligible;
    }

    /**
     * Rewrites {@code pow(base, exp)} to {@code facet_pow_guard(base, exp)} wherever {@code exp} is,
     * as written, a constant with a positive fractional value (see
     * {@link #isPositiveFractionalConstant}), and prefixes the overload set when the stage gained a
     * rewrite. Behind {@code -Dfacet.vulkan.fractionalPowGuard} (default on since the item-684
     * verification leg; {@code =false} opts out): with the switch off the source is returned
     * untouched, and a stage with no rewritten call is untouched either way.
     * <p>
     * Why: measured on BSL's composite (wedge-16), a light-shafts value reaches
     * {@code pow(vl / 32.0, vec3(0.25))} as exactly 0 - its falloff clamp produces 0 - and the
     * reference result is 0, but the native execution on RADV/ACO wrote NaN over the whole anti-sun
     * cone, which the downstream chain turns into a black wedge. Whether the clamp is what the native
     * code drops or its {@code pow(0, 0.25)} itself returns NaN is not separable from the capture; the
     * guard covers both, because it never calls {@code pow} on a non-positive base at all. A
     * {@code max(base, 0.0)} clamp would cover only the first: the clamped 0 would still reach the
     * suspect {@code pow}.
     * <p>
     * The pass is conservative where the shadow lowering is strict: a hardening must not refuse a
     * program the translator otherwise accepts, so a call whose argument list does not close, does
     * not split, or whose exponent is not a constant this pass proves fractional is passed through
     * verbatim. Scanning and parsing run on the comment-blanked text ({@link #stripComments} keeps
     * every offset), so a {@code pow(} inside a comment - balanced or not - is neither rewritten nor
     * able to corrupt the parse of a real call; the argument texts are taken from that same blanked
     * text, in which a comment inside an argument list has already become spaces.
     */
    private static String guardFractionalPow(String s) {
        if (!fractionalPowGuardEnabled()) {
            return s;
        }
        boolean census = fractionalPowGuardCensusEnabled();
        PowRewriteStats stats = new PowRewriteStats();
        String rewritten = rewritePowCalls(s, true, census, stats);
        if (stats.total == 0) {
            return s;
        }
        if (census) {
            System.out.println("[Facet] FACET_POW_GUARD_CENSUS total=" + stats.total
                    + " halfEligible=" + stats.halfEligible
                    + " quarterEligible=" + stats.quarterEligible
                    + " generalEmitted=" + stats.generalEmitted
                    + " fastSqrtEmitted=" + stats.fastSqrtEmitted
                    + " fastSqrt=true");
        }
        return POW_GUARD_HELPERS + rewritten;
    }

    /**
     * {@return {@code s} with every provably-fractional-constant {@code pow} call guarded},
     * recursing into argument lists so a nested call is rewritten inside its outer call whether or
     * not the outer one qualifies. A call that does not qualify - and whose arguments no rewrite
     * touched - is copied out verbatim, comments and spacing included.
     */
    private static String rewritePowCalls(String s, boolean fastSqrt, boolean census, PowRewriteStats stats) {
        String scan = stripComments(s);
        Matcher m = POW_CALL_PATTERN.matcher(scan);
        StringBuilder out = null;
        int copied = 0;
        while (m.find()) {
            int open = m.end() - 1;
            int close = matchingParen(scan, open);
            if (close < 0) {
                continue;
            }
            List<String> rawArgs = new ArrayList<>();
            for (String arg : splitDeclarators(scan.substring(open + 1, close))) {
                rawArgs.add(arg.strip());
            }
            List<String> args = new ArrayList<>(rawArgs.size());
            boolean argsChanged = false;
            for (String arg : rawArgs) {
                String rewrittenArg = rewritePowCalls(arg, fastSqrt, census, stats);
                argsChanged |= !rewrittenArg.equals(arg);
                args.add(rewrittenArg);
            }
            boolean guard = rawArgs.size() == 2 && isPositiveFractionalConstant(rawArgs.get(1));
            if (!guard && !argsChanged) {
                continue;
            }
            if (out == null) {
                out = new StringBuilder(s.length() + 64);
            }
            out.append(s, copied, m.start());
            if (guard) {
                stats.total++;
                String callPrefix = "facet_pow_guard(";
                if (fastSqrt || census) {
                    if (isUniformConstantValue(rawArgs.get(1), 0.5)) {
                        stats.halfEligible++;
                        if (fastSqrt) {
                            callPrefix = "facet_pow_guard_half(";
                            stats.fastSqrtEmitted++;
                        } else {
                            stats.generalEmitted++;
                        }
                    } else if (isUniformConstantValue(rawArgs.get(1), 0.25)) {
                        stats.quarterEligible++;
                        if (fastSqrt) {
                            callPrefix = "facet_pow_guard_quarter(";
                            stats.fastSqrtEmitted++;
                        } else {
                            stats.generalEmitted++;
                        }
                    } else {
                        stats.generalEmitted++;
                    }
                } else {
                    stats.generalEmitted++;
                }
                out.append(callPrefix);
            } else {
                out.append("pow(");
            }
            out.append(String.join(", ", args));
            out.append(')');
            copied = close + 1;
            m.region(copied, scan.length());
        }
        if (out == null) {
            return s;
        }
        out.append(s, copied, s.length());
        return out.toString();
    }

    /**
     * {@return whether {@code exponent} is a bare literal or {@code vecN} constructor whose
     * component literals all equal {@code target}} (used for exact binary powers of two such as
     * {@code 0.5} and {@code 0.25}).
     */
    private static boolean isUniformConstantValue(String exponent, double target) {
        String t = exponent.strip();
        Matcher ctor = EXPONENT_CONSTRUCTOR.matcher(t);
        if (ctor.matches()) {
            for (String part : splitDeclarators(ctor.group(2))) {
                if (!isExactLiteralValue(part.strip(), target)) {
                    return false;
                }
            }
            return true;
        }
        return isExactLiteralValue(t, target);
    }

    private static boolean isExactLiteralValue(String text, double target) {
        if (!NUMBER_LITERAL.matcher(text).matches()) {
            return false;
        }
        try {
            return Double.parseDouble(FLOAT_LITERAL_SUFFIX.matcher(text).replaceAll("")) == target;
        } catch (NumberFormatException notDecimal) {
            return false;
        }
    }

    /**
     * {@return whether an exponent as written is a constant with a positive fractional value}: a bare
     * numeric literal, a {@code vecN} splat of one, or a {@code vecN} constructor whose components
     * are all such literals. Anything else - a name, an expression (even a constant one like
     * {@code 1.0 / 2.2}), an integer-valued, zero or negative literal - is not rewritten: the pass
     * rewrites only what it can prove, and integer exponents are left alone because a negative base
     * raised to them is the behaviour programs in the wild already get from this pipeline.
     */
    private static boolean isPositiveFractionalConstant(String exponent) {
        String t = exponent.strip();
        Matcher ctor = EXPONENT_CONSTRUCTOR.matcher(t);
        if (ctor.matches()) {
            for (String part : splitDeclarators(ctor.group(2))) {
                if (!isPositiveFractionalLiteral(part.strip())) {
                    return false;
                }
            }
            return true;
        }
        return isPositiveFractionalLiteral(t);
    }

    /** {@return whether {@code text} is one numeric literal whose value is positive and not an integer}. */
    private static boolean isPositiveFractionalLiteral(String text) {
        if (!NUMBER_LITERAL.matcher(text).matches()) {
            return false;
        }
        double value;
        try {
            value = Double.parseDouble(FLOAT_LITERAL_SUFFIX.matcher(text).replaceAll(""));
        } catch (NumberFormatException notDecimal) {
            // A hex literal: an integer by construction, never a fractional exponent this pass rewrites.
            return false;
        }
        return value > 0.0 && Double.isFinite(value) && value != Math.floor(value);
    }

    /** {@return the index of the close parenthesis matching the one at {@code open}, or -1 when it never closes}. */
    private static int matchingParen(String s, int open) {
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    /**
     * The legacy texture calls renamed to their modern spellings, exactly
     * as the 25 {@code \b<name>\s*\(} replaceAll scans ruled, in one
     * candidate pass over the {@code texture} occurrences instead of a
     * whole-source regex scan per name in every family a stage mentions
     * (a stage sampling with {@code texture2D} paid ten scans and nine
     * intermediate copies). A candidate renames exactly when it spells
     * one of the 25 names followed by optional whitespace and {@code (},
     * with no ASCII word character before it, which is the patterns'
     * word-boundary ruling, so longer identifiers, unlisted forms
     * ({@code texture2DRectLod}, {@code textureCubeProj}) and bare
     * mentions stay verbatim and a source with no renaming comes back as
     * the same instance. A candidate that would rename beside a
     * non-ASCII neighbour hands the whole source back to the original
     * patterns, whose combining-mark boundary ruling is not the ASCII
     * one.
     */
    // Package-private so the contract tests can pin it directly.
    static String lowerTextureCalls(String s) {
        int at = s.indexOf("texture");
        if (at < 0) {
            return s;
        }
        StringBuilder out = null;
        int copied = 0;
        while (at >= 0) {
            String replacement = null;
            int end = -1;
            int pos = at + 7;
            boolean cube = false;
            boolean rect = false;
            if (pos + 1 < s.length()
                    && (s.charAt(pos) == '1' || s.charAt(pos) == '2' || s.charAt(pos) == '3')
                    && s.charAt(pos + 1) == 'D') {
                rect = s.charAt(pos) == '2';
                pos += 2;
            } else if (s.startsWith("Cube", pos)) {
                cube = true;
                pos += 4;
            } else {
                pos = -1;
            }
            if (pos >= 0) {
                if (rect && s.startsWith("Rect", pos)) {
                    pos += 4;
                    if (s.startsWith("ProjGradARB", pos)) {
                        replacement = "textureProjGrad(";
                        pos += 11;
                    } else if (s.startsWith("GradARB", pos)) {
                        replacement = "textureGrad(";
                        pos += 7;
                    } else if (s.startsWith("Proj", pos)) {
                        replacement = "textureProj(";
                        pos += 4;
                    } else {
                        replacement = "texture(";
                    }
                } else if (!cube && s.startsWith("ProjLod", pos)) {
                    replacement = "textureProjLod(";
                    pos += 7;
                } else if (!cube && s.startsWith("ProjGradARB", pos)) {
                    replacement = "textureProjGrad(";
                    pos += 11;
                } else if (s.startsWith("GradARB", pos)) {
                    replacement = "textureGrad(";
                    pos += 7;
                } else if (!cube && s.startsWith("Proj", pos)) {
                    replacement = "textureProj(";
                    pos += 4;
                } else if (s.startsWith("Lod", pos)) {
                    replacement = "textureLod(";
                    pos += 3;
                } else {
                    replacement = "texture(";
                }
                int tail = pos;
                while (tail < s.length()) {
                    char c = s.charAt(tail);
                    if (c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r') {
                        tail++;
                    } else {
                        break;
                    }
                }
                if (tail < s.length() && s.charAt(tail) == '(') {
                    end = tail + 1;
                } else {
                    replacement = null;
                }
            }
            if (replacement != null && at > 0 && s.charAt(at - 1) > 127) {
                return lowerTextureCallsByPattern(s);
            }
            if (replacement != null && at > 0 && isAsciiWordChar(s.charAt(at - 1))) {
                replacement = null;
            }
            if (replacement != null) {
                if (out == null) {
                    out = new StringBuilder(s.length() + 16);
                }
                out.append(s, copied, at).append(replacement);
                copied = end;
                at = s.indexOf("texture", end);
            } else {
                at = s.indexOf("texture", at + 7);
            }
        }
        if (out == null) {
            return s;
        }
        return out.append(s, copied, s.length()).toString();
    }

    /** The original per-name regex cascade, kept for the non-ASCII flank ruling above. */
    private static String lowerTextureCallsByPattern(String s) {
        if (s.contains("texture1D")) {
            s = TEX1D_PROJ_LOD_PATTERN.matcher(s).replaceAll("textureProjLod(");
            s = TEX1D_LOD_PATTERN.matcher(s).replaceAll("textureLod(");
            s = TEX1D_PROJ_GRAD_ARB_PATTERN.matcher(s).replaceAll("textureProjGrad(");
            s = TEX1D_GRAD_ARB_PATTERN.matcher(s).replaceAll("textureGrad(");
            s = TEX1D_PROJ_PATTERN.matcher(s).replaceAll("textureProj(");
            s = TEX1D_PATTERN.matcher(s).replaceAll("texture(");
        }
        if (s.contains("texture2D")) {
            s = TEX2D_PROJ_LOD_PATTERN.matcher(s).replaceAll("textureProjLod(");
            s = TEX2D_PROJ_GRAD_ARB_PATTERN.matcher(s).replaceAll("textureProjGrad(");
            s = TEX2D_PROJ_PATTERN.matcher(s).replaceAll("textureProj(");
            s = TEX2D_LOD_PATTERN.matcher(s).replaceAll("textureLod(");
            s = TEX2D_GRAD_ARB_PATTERN.matcher(s).replaceAll("textureGrad(");
            s = TEX2D_RECT_PROJ_GRAD_ARB_PATTERN.matcher(s).replaceAll("textureProjGrad(");
            s = TEX2D_RECT_GRAD_ARB_PATTERN.matcher(s).replaceAll("textureGrad(");
            s = TEX2D_RECT_PROJ_PATTERN.matcher(s).replaceAll("textureProj(");
            s = TEX2D_RECT_PATTERN.matcher(s).replaceAll("texture(");
            s = TEX2D_PATTERN.matcher(s).replaceAll("texture(");
        }
        if (s.contains("texture3D")) {
            s = TEX3D_PROJ_LOD_PATTERN.matcher(s).replaceAll("textureProjLod(");
            s = TEX3D_LOD_PATTERN.matcher(s).replaceAll("textureLod(");
            s = TEX3D_PROJ_GRAD_ARB_PATTERN.matcher(s).replaceAll("textureProjGrad(");
            s = TEX3D_GRAD_ARB_PATTERN.matcher(s).replaceAll("textureGrad(");
            s = TEX3D_PROJ_PATTERN.matcher(s).replaceAll("textureProj(");
            s = TEX3D_PATTERN.matcher(s).replaceAll("texture(");
        }
        if (s.contains("textureCube")) {
            s = TEXCUBE_LOD_PATTERN.matcher(s).replaceAll("textureLod(");
            s = TEXCUBE_GRAD_ARB_PATTERN.matcher(s).replaceAll("textureGrad(");
            s = TEXCUBE_PATTERN.matcher(s).replaceAll("texture(");
        }
        return s;
    }

    /**
     * {@return the qualifier run as re-emitted ahead of an {@code in} or {@code out} declaration}. Vulkan GLSL
     * allows {@code invariant} on an output only - shaderc refuses {@code invariant in} outright - where the
     * desktop source spells it on both sides of the interface, so the input side drops that one token: the
     * invariance is the producer's property, and the cross-stage check has already seen both declarations
     * agree on it. Every other qualifier in the run is spelled on both sides as declared.
     */
    private static String interpolationPrefix(Declaration d, boolean output) {
        String run = output ? d.interpolation
                : (" " + d.interpolation + " ").replace(" invariant ", " ").strip();
        return run.isEmpty() ? "" : run + " ";
    }

    /**
     * {@return the qualifier run a declaration effectively carries, for the cross-stage comparison}: an
     * unqualified varying is {@code smooth}, and an explicit {@code smooth} is that same default, so it does
     * not make two declarations disagree.
     */
    private static String effectiveInterpolation(Declaration d) {
        String run = (" " + d.interpolation + " ").replace(" smooth ", " ").strip();
        return run.isEmpty() ? "smooth" : run;
    }

    /** The qualifier-run vocabulary in the canonical order the run is stored and re-emitted in. */
    private static final List<String> QUALIFIER_ORDER = List.of(
            "invariant", "precise", "flat", "smooth", "noperspective", "centroid", "sample");

    /** The whitespace between the qualifiers of one run, split once instead of recompiling per declaration. */
    private static final Pattern QUALIFIER_WHITESPACE = Pattern.compile("\\s+");

    /**
     * Normalises one captured qualifier run: the reserved-word rename has already rewritten {@code precise}
     * and {@code sample} to their {@code facet_r_} spellings, so those are restored, and the tokens are put in
     * {@link #QUALIFIER_ORDER} so the same set written in a different order in the other stage still matches.
     * A combination GLSL does not allow - a repeated qualifier, two interpolation qualifiers, {@code centroid}
     * with {@code sample}, or either of those with {@code flat} - is a refusal naming the declaration, not a
     * run re-emitted for shaderc to reject after this lowering reported success.
     */
    private static String qualifierRun(String captured, String declaration) {
        return qualifierRun(captured, declaration, false);
    }

    private static String qualifierRun(String captured, String declaration, boolean dedupe) {
        if (captured == null || captured.isBlank()) {
            return "";
        }
        java.util.Set<String> tokens = new java.util.LinkedHashSet<>();
        for (String token : QUALIFIER_WHITESPACE.split(captured.strip())) {
            String word = token.replace("facet_r_", "");
            if (!tokens.add(word) && !dedupe) {
                throw new IllegalArgumentException("declaration " + declaration + " repeats the " + word
                        + " qualifier, which is not lowered");
            }
        }
        long interpolation = tokens.stream()
                .filter(t -> t.equals("flat") || t.equals("smooth") || t.equals("noperspective")).count();
        if (interpolation > 1 || (tokens.contains("centroid") && tokens.contains("sample"))
                || (tokens.contains("flat") && (tokens.contains("centroid") || tokens.contains("sample")))) {
            throw new IllegalArgumentException("declaration " + declaration + " combines qualifiers "
                    + String.join(" ", tokens) + ", which is not lowered");
        }
        return QUALIFIER_ORDER.stream().filter(tokens::contains)
                .collect(java.util.stream.Collectors.joining(" "));
    }

    /**
     * The run a flattened interface-block member carries: the block head's run and the member's own, merged.
     * The same qualifier spelled at both seats is one qualifier, not a repetition.
     */
    private static String mergeQualifierRuns(String block, String member, String declaration) {
        return qualifierRun(block + " " + member, declaration, true);
    }

    /**
     * Refuses an {@code invariant}/{@code precise}/{@code sample} qualifier on a declaration whose re-emission
     * has no seat for it (an attribute or a uniform): carrying the declaration without the qualifier would
     * silently drop what the source declared, and leaving the token in the body is the stray-token failure
     * this run capture exists to end.
     */
    private static void refuseUncarriedQualifiers(String run, String storage, String declaration) {
        for (String word : List.of("invariant", "precise", "sample")) {
            if ((" " + run + " ").contains(" " + word + " ")) {
                throw new IllegalArgumentException("declaration " + declaration + " carries the " + word
                        + " qualifier on a " + storage + ", which is not lowered");
            }
        }
    }

    /**
     * Splits a declarator list on its top-level commas. A constructor initializer's argument commas sit inside
     * parentheses and belong to one declarator, so a plain {@code split(",")} would shred
     * {@code vec4 a = vec4(1, 2, 3, 4), b} into pieces no declarator pattern can read.
     */
    private static List<String> splitDeclarators(String text) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '[') {
                depth++;
            } else if (c == ')' || c == ']') {
                depth--;
            } else if (c == ',' && depth == 0) {
                parts.add(text.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(text.substring(start));
        return parts;
    }

    /**
     * {@return the value of a uniform's constant initializer}, one float per scalar component in the order
     * {@code packUniforms} consumes them (element, then matrix column, then component). The forms evaluated are
     * the ones a generated shader writes: a bare literal, a constructor of literals (a single argument splats,
     * a matrix's single argument is its diagonal, as GLSL defines), and an array constructor of literals over a
     * scalar element type. Anything else - an expression, a reference, a nested constructor - is a refusal
     * naming the uniform: the declaration is part of the interface now, so guessing a value (or zero) would be
     * a silent wrong answer where the pre-fix behaviour at least kept the initializer in the emitted shader.
     */
    /**
     * S1 / P2-1: evaluates a loose uniform's constant initializer during single-pass
     * uniform harvesting without running a full {@link #translatePack} pass. Returns
     * {@code null} when the initializer is absent or non-constant (the compile pass
     * surfaces any non-constant initializer refusal when lowering).
     */
    public static float[] tryEvaluateUniformInitializer(String type, String name,
                                                        int arrayLength, String initializer) {
        if (initializer == null || initializer.isBlank()) {
            return null;
        }
        try {
            return constantInitializer(new Declaration("uniform", type, name, arrayLength,
                    -1, "", initializer, ""));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static float[] constantInitializer(Declaration d) {
        String init = d.initializer.strip();
        int components = scalarComponents(d.type);
        Matcher ctor = CONSTRUCTOR_INITIALIZER.matcher(init);
        if (ctor.matches()) {
            String ctorType = ctor.group(1);
            List<String> args = new ArrayList<>();
            for (String arg : splitDeclarators(ctor.group(3))) {
                if (!arg.isBlank()) {
                    args.add(arg.strip());
                }
            }
            if (d.arrayLength > 0) {
                // An array constructor: float[2](1.0, 2.0), or the unsized float[](...) whose length the
                // declaration itself fixes - the argument count is then the size check, and it is already
                // required to equal the declared length below. Only a scalar element type is evaluated - a
                // vector element's own constructor would nest, which the refusal below names.
                String ctorSize = ctor.group(2);
                if (!ctorType.equals(d.type)
                        || ctorSize == null
                        || (!ctorSize.isEmpty() && Integer.parseInt(ctorSize) != d.arrayLength)
                        || components != 1
                        || args.size() != d.arrayLength) {
                    throw notConstant(d, init);
                }
                float[] values = new float[d.arrayLength];
                for (int i = 0; i < values.length; i++) {
                    values[i] = literal(d, args.get(i));
                }
                return values;
            }
            if (!ctorType.equals(d.type)) {
                throw notConstant(d, init);
            }
            if (isMatrixType(d.type)) {
                // A matrix constructor's arguments fill column by column; one scalar is the
                // diagonal. A non-square matrix carries columns x rows components, and its
                // diagonal runs to the shorter of the two.
                int columns = matrixColumns(d.type);
                int rows = matrixRows(d.type);
                if (args.size() == 1) {
                    float[] values = new float[columns * rows];
                    float v = literal(d, args.get(0));
                    for (int c = 0; c < Math.min(columns, rows); c++) {
                        values[c * rows + c] = v;
                    }
                    return values;
                }
                if (args.size() != columns * rows) {
                    throw notConstant(d, init);
                }
                float[] values = new float[args.size()];
                for (int i = 0; i < values.length; i++) {
                    values[i] = literal(d, args.get(i));
                }
                return values;
            }
            if (args.size() == 1 && components > 1) {
                float[] values = new float[components];
                java.util.Arrays.fill(values, literal(d, args.get(0)));
                return values;
            }
            if (args.size() != components) {
                throw notConstant(d, init);
            }
            float[] values = new float[components];
            for (int i = 0; i < components; i++) {
                values[i] = literal(d, args.get(i));
            }
            return values;
        }
        if (d.arrayLength == 0 && components == 1) {
            return new float[] {literal(d, init)};
        }
        throw notConstant(d, init);
    }

    private static IllegalArgumentException notConstant(Declaration d, String init) {
        return new IllegalArgumentException("uniform " + d.name + " has an initializer this lowering does not "
                + "evaluate (" + init + "): only a constant literal or a constructor of literals is carried");
    }

    /** {@return one initializer literal as a float} ({@code true}/{@code false} are 1/0), or refuses. */
    private static float literal(Declaration d, String text) {
        if ("true".equals(text)) {
            return 1.0f;
        }
        if ("false".equals(text)) {
            return 0.0f;
        }
        if (!NUMBER_LITERAL.matcher(text).matches()) {
            throw notConstant(d, text);
        }
        try {
            if (text.startsWith("0x") || text.startsWith("0X")
                    || text.startsWith("+0x") || text.startsWith("+0X")
                    || text.startsWith("-0x") || text.startsWith("-0X")) {
                boolean negative = text.startsWith("-");
                int xPos = text.indexOf('x');
                if (xPos < 0) {
                    xPos = text.indexOf('X');
                }
                String hex = text.substring(xPos + 1);
                if (hex.endsWith("u") || hex.endsWith("U")) {
                    hex = hex.substring(0, hex.length() - 1);
                }
                long v = Long.parseLong(hex, 16);
                return (float) (negative ? -v : v);
            }
            // A pure leading-zero digit string is a GLSL octal integer
            // (010 is 8), as conditionNumber already reads it; bare
            // Double.parseDouble would carry its decimal spelling (10),
            // and the invalid octal spellings 08/019 as 8/19. Float
            // forms (01.0, 0.5, exponents, the f suffix) are not pure
            // digit strings and keep the decimal read below. The
            // unsigned suffix comes off first, so 010u takes the same
            // octal read (and 08u/019u refuse) instead of missing the
            // pure-digit check and carrying its decimal spelling.
            String body = text.startsWith("+") || text.startsWith("-")
                    ? text.substring(1) : text;
            if (body.endsWith("u") || body.endsWith("U")) {
                body = body.substring(0, body.length() - 1);
            }
            if (body.length() > 1 && body.startsWith("0") && CONDITION_DECIMAL_DIGITS.matcher(body).matches()) {
                long v = Long.parseLong(body, 8);
                return (float) (text.startsWith("-") ? -v : v);
            }
            // The double suffix is two characters: stripping only its
            // f would leave 1.0l for the decimal read below.
            String digits = text.endsWith("lf") || text.endsWith("LF")
                    ? text.substring(0, text.length() - 2)
                    : text.endsWith("f") || text.endsWith("F")
                            || text.endsWith("u") || text.endsWith("U")
                            ? text.substring(0, text.length() - 1) : text;
            return (float) Double.parseDouble(digits);
        } catch (NumberFormatException bad) {
            throw notConstant(d, text);
        }
    }

    /** {@return the scalar components of one element of a uniform type} (a matrix counts its columns' scalars). */
    private static int scalarComponents(String type) {
        if (isMatrixType(type)) {
            return matrixColumns(type);
        }
        return switch (type) {
            case "vec2", "ivec2", "uvec2", "bvec2", "dvec2" -> 2;
            case "vec3", "ivec3", "uvec3", "bvec3", "dvec3" -> 3;
            case "vec4", "ivec4", "uvec4", "bvec4", "dvec4" -> 4;
            default -> 1;
        };
    }

    /** Whether a GLSL type is a matrix type (single or double precision, square or not). */
    private static boolean isMatrixType(String type) {
        return type.startsWith("mat") || type.startsWith("dmat");
    }

    /** {@return the column count of a matrix type} ({@code matCxR} has C columns; {@code matN} is N). */
    private static int matrixColumns(String type) {
        // Perf seat 485 under #1822: read the dimension from bounds in the
        // type name instead of copying the body (and the column run) out.
        int start = type.startsWith("dmat") ? 4 : 3;
        if (start > type.length()) {
            return type.substring(start).length();
        }
        int x = type.indexOf('x', start);
        return parseIntBounds(type, start, x < 0 ? type.length() : x, 10);
    }

    /** {@return the row count of a matrix type} ({@code matCxR} has R rows; {@code matN} is N). */
    private static int matrixRows(String type) {
        int start = type.startsWith("dmat") ? 4 : 3;
        if (start > type.length()) {
            return type.substring(start).length();
        }
        int x = type.indexOf('x', start);
        return parseIntBounds(type, x < 0 ? start : x + 1, type.length(), 10);
    }

    /**
     * Claims {@code width} consecutive locations in {@code used}: the source's own number when it declared one
     * (a second claim on any of those slots is a refusal naming the declaration), otherwise the first free run.
     */
    private static int claimLocation(java.util.BitSet used, int explicit, int width, String what) {
        if (explicit >= 0) {
            if (!used.get(explicit, explicit + width).isEmpty()) {
                throw new IllegalArgumentException(what + " declares location " + explicit
                        + ", which another declaration already uses");
            }
            used.set(explicit, explicit + width);
            return explicit;
        }
        int location = 0;
        while (!used.get(location, location + width).isEmpty()) {
            location++;
        }
        used.set(location, location + width);
        return location;
    }

    private static int locationsFor(String type) {
        // GLSL location consumption: a matrix takes one location per column (matCxR takes C),
        // and a double-precision vector of three or four components takes two; every other
        // type in the declaration vocabulary takes one. Counting a non-square matrix or a
        // dvec3/dvec4 as one seated the next declaration on a location it already occupies.
        return switch (type) {
            case "mat2", "mat2x2", "mat2x3", "mat2x4" -> 2;
            case "mat3", "mat3x2", "mat3x3", "mat3x4" -> 3;
            case "mat4", "mat4x2", "mat4x3", "mat4x4" -> 4;
            case "dvec3", "dvec4" -> 2;
            default -> 1;
        };
    }

    /**
     * {@return {alignment, size}} of a std140 member. An array's base alignment is its
     * element's base alignment rounded up to 16 (the vec4 base alignment), and its size
     * is its stride, the element size rounded up to that alignment, times the length.
     * Public for the pack-state layout walk.
     */
    public static int[] std140(String type, int arrayLength) {
        return std140(type, arrayLength, Map.of());
    }

    /**
     * As {@link #std140(String, int)}, with the struct types the direct route extracted:
     * a type naming one of them takes the struct's own geometry (see {@link #structLayout}),
     * and an array of it strides by the struct size. With no structs - every route but the
     * direct one - a struct type refuses in the switch below, as it always has.
     */
    private static int[] std140(String type, int arrayLength, Map<String, StructDef> structs) {
        return std140(type, arrayLength, structs, new java.util.HashSet<>());
    }

    private static int[] std140(String type, int arrayLength, Map<String, StructDef> structs,
                                java.util.Set<String> visiting) {
        if (structs.containsKey(type)) {
            StructLayout layout = structLayout(type, structs, visiting);
            if (arrayLength > 0) {
                int stride = align(Math.max(layout.size(), 16), 16);
                return new int[] {layout.align(), stride * arrayLength};
            }
            return new int[] {layout.align(), layout.size()};
        }
        int baseAlign;
        int size;
        switch (type) {
            case "float", "int", "uint", "bool" -> { baseAlign = 4; size = 4; }
            case "vec2", "ivec2", "uvec2", "bvec2" -> { baseAlign = 8; size = 8; }
            case "vec3", "ivec3", "uvec3", "bvec3" -> { baseAlign = 16; size = 12; }
            case "vec4", "ivec4", "uvec4", "bvec4" -> { baseAlign = 16; size = 16; }
            case "mat2", "mat2x2" -> { baseAlign = 16; size = 32; }
            case "mat3", "mat3x3" -> { baseAlign = 16; size = 48; }
            case "mat4", "mat4x4" -> { baseAlign = 16; size = 64; }
            case "double" -> { baseAlign = 8; size = 8; }
            case "dvec2" -> { baseAlign = 16; size = 16; }
            case "dvec3" -> { baseAlign = 32; size = 24; }
            case "dvec4" -> { baseAlign = 32; size = 32; }
            case "mat2x3", "mat2x4" -> { baseAlign = 16; size = 32; }
            case "mat3x2", "mat3x4" -> { baseAlign = 16; size = 48; }
            case "mat4x2", "mat4x3" -> { baseAlign = 16; size = 64; }
            case "dmat2", "dmat2x2" -> { baseAlign = 16; size = 32; }
            case "dmat3", "dmat3x3" -> { baseAlign = 32; size = 96; }
            case "dmat4", "dmat4x4" -> { baseAlign = 32; size = 128; }
            case "dmat2x3", "dmat2x4" -> { baseAlign = 32; size = 64; }
            case "dmat3x2" -> { baseAlign = 16; size = 48; }
            case "dmat3x4" -> { baseAlign = 32; size = 96; }
            case "dmat4x2" -> { baseAlign = 16; size = 64; }
            case "dmat4x3" -> { baseAlign = 32; size = 128; }
            default -> throw new IllegalArgumentException("uniform type " + type + " is not lowered");
        }
        if (arrayLength > 0) {
            int arrayAlign = Math.max(baseAlign, 16);
            int stride = align(size, arrayAlign);
            return new int[] {arrayAlign, stride * arrayLength};
        }
        return new int[] {baseAlign, size};
    }

    private static int align(int value, int alignment) {
        return (value + alignment - 1) / alignment * alignment;
    }

    /**
     * The plan field type carrying a GLSL uniform type: the same category
     * table the pack compiler's harvest builds extras with (signed and
     * unsigned integer vectors share the plan's IVEC fields, as they share
     * the std140 geometry; bool lowers onto INT).
     */
    private static PackUniformLayout.UniformType uniformTypeOf(String glslType) {
        return switch (glslType) {
            case "float" -> PackUniformLayout.UniformType.FLOAT;
            case "int", "bool" -> PackUniformLayout.UniformType.INT;
            case "uint" -> PackUniformLayout.UniformType.UINT;
            case "vec2" -> PackUniformLayout.UniformType.VEC2;
            case "vec3" -> PackUniformLayout.UniformType.VEC3;
            case "vec4" -> PackUniformLayout.UniformType.VEC4;
            case "ivec2", "uvec2", "bvec2" -> PackUniformLayout.UniformType.IVEC2;
            case "ivec3", "uvec3", "bvec3" -> PackUniformLayout.UniformType.IVEC3;
            case "ivec4", "uvec4", "bvec4" -> PackUniformLayout.UniformType.IVEC4;
            case "mat2", "mat2x2" -> PackUniformLayout.UniformType.MAT2;
            case "mat3", "mat3x3" -> PackUniformLayout.UniformType.MAT3;
            case "mat4", "mat4x4" -> PackUniformLayout.UniformType.MAT4;
            case "double" -> PackUniformLayout.UniformType.DOUBLE;
            case "dvec2" -> PackUniformLayout.UniformType.DVEC2;
            case "dvec3" -> PackUniformLayout.UniformType.DVEC3;
            case "dvec4" -> PackUniformLayout.UniformType.DVEC4;
            case "mat2x3" -> PackUniformLayout.UniformType.MAT2X3;
            case "mat2x4" -> PackUniformLayout.UniformType.MAT2X4;
            case "mat3x2" -> PackUniformLayout.UniformType.MAT3X2;
            case "mat3x4" -> PackUniformLayout.UniformType.MAT3X4;
            case "mat4x2" -> PackUniformLayout.UniformType.MAT4X2;
            case "mat4x3" -> PackUniformLayout.UniformType.MAT4X3;
            case "dmat2", "dmat2x2" -> PackUniformLayout.UniformType.DMAT2;
            case "dmat3", "dmat3x3" -> PackUniformLayout.UniformType.DMAT3;
            case "dmat4", "dmat4x4" -> PackUniformLayout.UniformType.DMAT4;
            case "dmat2x3" -> PackUniformLayout.UniformType.DMAT2X3;
            case "dmat2x4" -> PackUniformLayout.UniformType.DMAT2X4;
            case "dmat3x2" -> PackUniformLayout.UniformType.DMAT3X2;
            case "dmat3x4" -> PackUniformLayout.UniformType.DMAT3X4;
            case "dmat4x2" -> PackUniformLayout.UniformType.DMAT4X2;
            case "dmat4x3" -> PackUniformLayout.UniformType.DMAT4X3;
            default -> throw new IllegalArgumentException(
                    "no plan field type for GLSL uniform type " + glslType);
        };
    }
}
