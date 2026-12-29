package org.soutalab.facet.glcompat;

import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFormatElement.Usage;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.glcompat.shader.ShaderDiskCache;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.taumc.glsl.ShaderParser;
import org.taumc.glsl.grammar.GLSLParser;
import org.taumc.glsl.Transformer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;

/**
 * Rewrites legacy (compatibility-profile) mod shaders so they compile as
 * 330-core GLSL under Facet's Vulkan pipeline.
 *
 * <p>The pass covers the fixed-function surface such shaders rely on:
 * matrix and vertex-attribute builtins, the {@code gl_TexCoord[]} varying
 * array (split into per-index declarations), legacy texture entry points
 * (including the spellings the GLSL grammar refuses in call position),
 * fragment outputs, fog, {@code gl_FrontColor}, and the shadow-sampler
 * family. Sources below 330 are version-bumped, and words that became
 * reserved in core profile are renamed before parsing.
 */
public class CompatShaderTransformer {

    /**
     * Told about every successfully transformed shader so a backend can pre-build its own
     * representation from the already parsed tree.
     */
    public interface PostTransformListener {
        void onTransformed(String source, GLSLParser.Translation_unitContext tree, int headerLength, boolean fragment);
    }

    private static volatile PostTransformListener postTransformListener;

    public static void setPostTransformListener(PostTransformListener listener) {
        postTransformListener = listener;
    }

    private static final Logger LOGGER = LogManager.getLogger(CompatShaderTransformer.class);

    private static final Pattern GLES_IFDEF_PATTERN = Pattern.compile(
        "^[ \\t]*#[ \\t]*ifdef[ \\t]+GL_ES[ \\t]*(?://.*)?$"
    );
    private static final Pattern ENDIF_PATTERN = Pattern.compile("^[ \\t]*#[ \\t]*endif[ \\t]*(?://.*)?$");
    private static final Pattern PRECISION_DECLARATION_PATTERN = Pattern.compile(
        "^[ \\t]*precision[ \\t]+(?:lowp|mediump|highp)[ \\t]+(?:float|int)[ \\t]*;[ \\t]*(?://.*)?$"
    );
    private static final Pattern MAIN_VOID_PARAMETERS_PATTERN = Pattern.compile(
        "\\bmain[ \\t\\r\\n]*\\([ \\t\\r\\n]*void[ \\t\\r\\n]*\\)"
    );
    private static final Pattern DIRECTIVE_NAME_PATTERN = Pattern.compile("[ \\t]*([A-Za-z]+)");
    private static final Pattern MACRO_NAME_PATTERN = Pattern.compile("[ \\t]*(?:define|undef)[ \\t]+([A-Za-z_][A-Za-z0-9_]*)");

    /** Compat builtins that trigger AST transformation. */
    private static final Set<String> COMPAT_BUILTINS = Set.of(
        "gl_ModelView", "gl_Projection", "gl_NormalMatrix", "gl_TextureMatrix", "gl_FragColor",
        "gl_Fog", "gl_FrontColor", "gl_Color", "gl_Vertex", "gl_MultiTexCoord",
        "gl_TexCoord", "gl_Normal", "ftransform", "texture2D", "texture3D",
        "texelFetch2D", "texelFetch3D", "textureSize2D", "shadow2D", "texture1D",
        "textureCube", "shadow1D", "gl_FrontLightModelProduct", "gl_LightSource", "gl_FrontMaterial"
    );

    private static final Pattern NEEDS_TRANSFORM_PATTERN = Pattern.compile(
        String.join("|", COMPAT_BUILTINS) + "|\\b(?:attribute|varying)\\b"
    );

    /** Compat builtins grouped by first character, with each group's common prefix. */
    private static final String[][] COMPAT_BUILTINS_BY_FIRST_CHAR = new String[128][];
    private static final String[] COMPAT_BUILTIN_GROUP_PREFIX = new String[128];

    static {
        final int[] counts = new int[128];
        for (String builtin : COMPAT_BUILTINS) {
            counts[builtin.charAt(0)]++;
        }
        for (int c = 0; c < 128; c++) {
            if (counts[c] > 0) {
                COMPAT_BUILTINS_BY_FIRST_CHAR[c] = new String[counts[c]];
            }
        }
        final int[] filled = new int[128];
        for (String builtin : COMPAT_BUILTINS) {
            final int c = builtin.charAt(0);
            COMPAT_BUILTINS_BY_FIRST_CHAR[c][filled[c]++] = builtin;
        }
        for (int c = 0; c < 128; c++) {
            final String[] group = COMPAT_BUILTINS_BY_FIRST_CHAR[c];
            if (group == null) {
                continue;
            }
            String prefix = group[0];
            for (int i = 1; i < group.length && !prefix.isEmpty(); i++) {
                int common = 0;
                final int limit = Math.min(prefix.length(), group[i].length());
                while (common < limit && prefix.charAt(common) == group[i].charAt(common)) {
                    common++;
                }
                prefix = prefix.substring(0, common);
            }
            COMPAT_BUILTIN_GROUP_PREFIX[c] = prefix;
        }
    }

    private static final List<List<String>> SHADOW_RENAMES = List.of(
        List.of("shadow2D", "texture"), List.of("shadow2DLod", "textureLod"), List.of("shadow1D", "texture"),
        List.of("shadow1DProj", "textureProj"), List.of("shadow2DProj", "textureProj"), List.of("shadow1DLod", "textureLod")
    );

    private static final Map<String, String> MATRIX_RENAMES = Map.of(
        "gl_ModelViewMatrix", "glsm_ModelViewMatrix",
        "gl_ModelViewMatrixInverse", "glsm_ModelViewMatrixInverse",
        "gl_ProjectionMatrix", "glsm_ProjectionMatrix",
        "gl_ProjectionMatrixInverse", "glsm_ProjectionMatrixInverse",
        "gl_NormalMatrix", "glsm_NormalMatrix"
    );

    private static final Path DUMP_DIR;
    private static final AtomicInteger dumpCounter = new AtomicInteger(0);

    /**
     * The {@code angelica.dumpShaders} switch over its raw property value,
     * resolved through the tree's switch grammar ({@link DebugProps}) so
     * {@code =1} and a padded {@code " true "} dump shaders as asked
     * instead of raw {@code Boolean.parseBoolean} silently reading them
     * as off. Both dump sites (this class's {@code compat_shaders} and
     * {@code ShaderManager}'s {@code ffp_shaders}) resolve through the
     * same {@link DebugProps} grammar, so the two dumps cannot disagree.
     * {@code ShaderManager} calls {@code DebugProps} directly rather than
     * this seam, because loading this class requires its ANTLR-based
     * parser, which is absent on the forge122 test classpath.
     * Unset/unrecognised stays off.
     */
    public static boolean dumpShaders(String raw) {
        return DebugProps.parse(raw, false);
    }

    static {
        DUMP_DIR = dumpShaders(System.getProperty("angelica.dumpShaders")) ? Paths.get("compat_shaders") : null;
    }

    private static final int CACHE_SIZE = 32;
    private record CacheKey(String source, boolean isFragment) {}
    private static final Map<CacheKey, String> cache = Collections.synchronizedMap(
        new LinkedHashMap<>(32, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<CacheKey, String> eldest) {
            return size() > CACHE_SIZE;
        }
    });

    public static void clearCache() {
        cache.clear();
    }

    /**
     * Transform a mod shader source for core profile compatibility.
     *
     * <p>The transformed 330-core GLSL is not re-emitted as GLSL ES 320 on GLES contexts
     * (a {@code toGLES(...)} path via shaderc + SPIRV-Cross). That path is not wired
     * here because the shaderc/spvc natives are not shipped; the
     * {@code GLES_IFDEF} handling below is a different, desktop-side concern (stripping ES
     * precision guard blocks so ES-style mod shaders parse as desktop GLSL). GLES output
     * re-emission remains a follow-up for the WP that ships the natives.
     */
    public static String transform(String source, boolean isFragment) {
        if (!needsTransformation(source)) {
            String result = fixupVersion(source);
            dumpShader(source, result, isFragment, false);
            return result;
        }
        String result = transformCached(source, isFragment);
        dumpShader(source, result, isFragment, true);
        return result;
    }

    private static String transformCached(String source, boolean isFragment) {
        final CacheKey key = new CacheKey(source, isFragment);
        final String cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        final ShaderDiskCache.Key dk = ShaderDiskCache.isEnabled() ? diskKey(source, isFragment) : null;
        final String disk = dk != null ? ShaderDiskCache.getString(dk) : null;
        if (disk != null) {
            cache.put(key, disk);
            return disk;
        }
        try {
            String result = transformInternal(source, isFragment);
            cache.put(key, result);
            if (dk != null) ShaderDiskCache.putString(dk, result);
            return result;
        } catch (Exception e) {
            LOGGER.warn("CompatShaderTransformer: AST transformation failed, falling back to version fixup only", e);
            return fixupVersion(source);
        }
    }

    private static int minGlslVersion() {
        return EXECUTOR != null ? EXECUTOR.getMinGLSLVersion() : 330;
    }

    static ShaderDiskCache.Key diskKey(String source, boolean isFragment) {
        // "compat2": the reserved-word restore is version-gated, so entries written by earlier
        // builds can hold sources that violate their own #version directive.
        return ShaderDiskCache.key("compat2").str(source).b(isFragment).i(minGlslVersion());
    }

    static boolean needsTransformation(String source) {
        // Shaders already at 330+ core don't need compat transformation
        final int[] version = versionDirective(source);
        if (version != null && declaredVersion(source, version) >= 330
                && hasCoreProfile(source, version)) {
            return false;
        }
        return hasCompatTrigger(source);
    }

    /**
     * The bounds of the first {@code #version} directive, exactly as
     * {@code #version[ \t]+(\d+)(?:[ \t]+(\w+))?} ruled, or null when
     * no spelling matches. The pattern is unanchored, so the regex engine
     * retries it at every character of the whole source; one
     * {@code indexOf("#version")} candidate pass instead only parses
     * where that literal already matched, and a failed spelling does not
     * hide a later directive. Only space and tab open either gap (a
     * newline gap never matched), the digits and the profile word are
     * ASCII ({@code \d}/{@code \w} without the Unicode flag), and
     * whitespace with no word after the digits stays outside the match,
     * as the optional group ruled. Returns
     * {@code {start, end, digitsStart, digitsEnd, profileStart,
     * profileEnd}} with the profile bounds -1 when absent.
     */
    static int[] versionDirective(String source) {
        for (int at = source.indexOf("#version"); at >= 0;
                at = source.indexOf("#version", at + 1)) {
            int i = at + "#version".length();
            int j = i;
            while (j < source.length() && isVersionGap(source.charAt(j))) {
                j++;
            }
            if (j == i) {
                continue;
            }
            final int digitsStart = j;
            while (j < source.length() && isAsciiDigit(source.charAt(j))) {
                j++;
            }
            if (j == digitsStart) {
                continue;
            }
            int end = j;
            int profileStart = -1;
            int profileEnd = -1;
            int k = j;
            while (k < source.length() && isVersionGap(source.charAt(k))) {
                k++;
            }
            if (k > j && k < source.length() && isVersionWord(source.charAt(k))) {
                profileStart = k;
                while (k < source.length() && isVersionWord(source.charAt(k))) {
                    k++;
                }
                profileEnd = k;
                end = k;
            }
            return new int[] {at, end, digitsStart, j, profileStart, profileEnd};
        }
        return null;
    }

    private static boolean isVersionGap(char c) {
        return c == ' ' || c == '\t';
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isVersionWord(char c) {
        return c == '_' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
            || (c >= '0' && c <= '9');
    }

    private static int declaredVersion(String source, int[] version) {
        // parseInt on the digit span keeps the old overflow ruling: a
        // version with too many digits still throws instead of wrapping.
        return Integer.parseInt(source.substring(version[2], version[3]));
    }

    private static boolean hasCoreProfile(String source, int[] version) {
        return version[4] >= 0 && version[5] - version[4] == "core".length()
            && source.regionMatches(version[4], "core", 0, "core".length());
    }

    /**
     * Whether the source mentions a compat builtin or a standalone
     * {@code attribute}/{@code varying} qualifier, which is exactly what
     * {@code NEEDS_TRANSFORM_PATTERN.find()} ruled. That pattern is a
     * 25-way alternation the regex engine retries at every character, so
     * a shader mentioning none of them paid a full scan at alternation
     * cost on every {@code transform} call. One pass dispatching on the
     * first character instead only compares names where their group's
     * common prefix already matches, and stops at the first trigger
     * exactly as {@code find()} did. A qualifier candidate with a
     * non-ASCII flank falls back to the pattern, whose word-boundary
     * ruling there (a trailing combining mark rejects) is not the ASCII
     * one.
     */
    private static boolean hasCompatTrigger(String source) {
        final int length = source.length();
        for (int i = 0; i < length; i++) {
            final char c = source.charAt(i);
            if (c >= 128) {
                continue;
            }
            final String[] group = COMPAT_BUILTINS_BY_FIRST_CHAR[c];
            if (group != null) {
                if (source.startsWith(COMPAT_BUILTIN_GROUP_PREFIX[c], i)) {
                    for (String builtin : group) {
                        if (source.startsWith(builtin, i)) {
                            return true;
                        }
                    }
                }
            }
            if (c == 'a' && source.startsWith("attribute", i)) {
                if (isStandaloneQualifier(source, i, 9)) {
                    return true;
                }
            } else if (c == 'v' && source.startsWith("varying", i)) {
                if (isStandaloneQualifier(source, i, 7)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isStandaloneQualifier(String source, int at, int nameLength) {
        final int end = at + nameLength;
        if ((at > 0 && source.charAt(at - 1) > 127)
                || (end < source.length() && source.charAt(end) > 127)) {
            return NEEDS_TRANSFORM_PATTERN.matcher(source).find();
        }
        return (at == 0 || !isQualifierWordChar(source.charAt(at - 1)))
            && (end == source.length() || !isQualifierWordChar(source.charAt(end)));
    }

    private static int declaredVersion(String source) {
        final int[] version = versionDirective(source);
        return version != null ? declaredVersion(source, version) : 110;
    }

    /**
     * Rewrites {@code main(void)} to {@code main()}. The pattern can only
     * match where a {@code void} is preceded, skipping only the whitespace
     * the pattern allows (space, tab, CR, LF), by {@code (} preceded the
     * same way by {@code main}; the common {@code void main()} spelling has
     * no such {@code void}, so the full-source regex scan and the copy
     * {@code replaceAll} makes are skipped there. When that shape is present
     * the original pattern still decides, so word-boundary and closing-paren
     * rulings stay exactly as before.
     */
    static String normalizeMainVoidParameters(String source) {
        for (int at = source.indexOf("void"); at >= 0; at = source.indexOf("void", at + 1)) {
            int i = at - 1;
            while (i >= 0 && isMainVoidWhitespace(source.charAt(i))) {
                i--;
            }
            if (i < 0 || source.charAt(i) != '(') {
                continue;
            }
            i--;
            while (i >= 0 && isMainVoidWhitespace(source.charAt(i))) {
                i--;
            }
            if (i >= 3 && source.regionMatches(i - 3, "main", 0, 4)) {
                return MAIN_VOID_PARAMETERS_PATTERN.matcher(source).replaceAll("main()");
            }
        }
        return source;
    }

    private static boolean isMainVoidWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n';
    }

    private static String transformInternal(String source, boolean isFragment) {
        final int targetVersion = Math.max(declaredVersion(source), minGlslVersion());

        source = stripGlesPrecisionGuards(source);
        final SeparatedSource separatedSource = separatePreprocessorPreamble(source, targetVersion);
        source = normalizeMainVoidParameters(separatedSource.shader());

        // Pre-parse reserved word renaming — prevents ANTLR parse failures
        source = GlslTransformUtils.replaceTexture(source);
        source = GlslTransformUtils.renameParseBreakingTextureFunctions(source);
        source = GlslTransformUtils.renameReservedWords(source, targetVersion);

        final ShaderParser.ParsedShader parsedShader = parseChecked(source);
        final Transformer transformer = new Transformer(parsedShader.full());

        injectMatrixUniforms(transformer);

        transformFog(transformer, isFragment, source);

        applyLegacyLightingUniforms(transformer, source);

        applyFrontColorChain(transformer, source, isFragment);

        // gl_TexCoord[N] varying array → per-index in/out declarations
        final Set<Integer> texCoordIndices = new HashSet<>();
        transformer.renameArray("gl_TexCoord", "glsm_TexCoord", texCoordIndices);
        for (Integer i : texCoordIndices) {
            final String qualifier = isFragment ? "in" : "out";
            transformer.injectVariable(qualifier + " vec4 glsm_TexCoord" + i + ";");
        }

        if (isFragment) {
            transformFragmentOutputs(transformer);
        }
        // A pack variable named "texture" shadows the builtin; move it aside.
        if (transformer.containsCall("texture") && transformer.hasVariable("texture")) {
            transformer.rename("texture", "gtexture");
        }
        renameIfDeclared(transformer, "glsm_renamed_texture", "gtexture");

        transformer.renameFunctionCall(GlslTransformUtils.TEXTURE_RENAMES);

        // Shadow-sampler family: legacy shadow* calls wrap onto the core texture* set.
        for (List<String> shadowRename : SHADOW_RENAMES) {
            transformer.renameAndWrapShadow(shadowRename.get(0), shadowRename.get(1));
        }

        return assembleOutput(transformer, separatedSource, targetVersion, isFragment);
    }


    /** Parse and reject a shader the ANTLR recovery would silently mangle. */
    private static ShaderParser.ParsedShader parseChecked(String source) {
        final ShaderParser.ParsedShader parsedShader = ShaderParser.parseShader(source);
        if (parsedShader.preParser().getNumberOfSyntaxErrors() > 0
                || parsedShader.parser().getNumberOfSyntaxErrors() > 0) {
            // ANTLR recovers from syntax errors silently; transforming the recovered tree emits
            // broken GLSL that the driver then rejects. Fail fast so transform() falls back to
            // version fixup instead.
            throw new IllegalStateException("GLSL parse failed (shader: "
                    + parsedShader.parser().getNumberOfSyntaxErrors() + " syntax errors, preprocessor: "
                    + parsedShader.preParser().getNumberOfSyntaxErrors() + ")");
        }
        return parsedShader;
    }

    /** Legacy fixed-function lighting builtins, expressed as Facet-owned uniforms. */
    private static void applyLegacyLightingUniforms(Transformer transformer, String source) {
        // gl_FrontLightModelProduct.sceneColor → glsm_SceneColor uniform
        if (source.contains("gl_FrontLightModelProduct")) {
            transformer.injectVariable("uniform vec4 glsm_SceneColor;");
            transformer.replaceExpression("gl_FrontLightModelProduct.sceneColor", "glsm_SceneColor");
        }

        // Legacy lighting builtins become a struct type plus a uniform of that type
        // (both via injectFunction so the struct lands before the uniform).
        injectStructUniform(transformer, source, "gl_LightSource", "glsm_LightSource",
                "struct glsm_LightSourceParameters {"
                    + "vec4 ambient;vec4 diffuse;vec4 specular;vec4 position;vec4 halfVector;"
                    + "vec3 spotDirection;float spotExponent;float spotCutoff;float spotCosCutoff;"
                    + "float constantAttenuation;float linearAttenuation;float quadraticAttenuation;"
                    + "};",
                "uniform glsm_LightSourceParameters glsm_LightSource[2];");
        injectStructUniform(transformer, source, "gl_FrontMaterial", "glsm_FrontMaterial",
                "struct glsm_MaterialParameters {"
                    + "vec4 emission;vec4 ambient;vec4 diffuse;vec4 specular;float shininess;"
                    + "};",
                "uniform glsm_MaterialParameters glsm_FrontMaterial;");
    }

    /**
     * The gl_FrontColor (vertex) to gl_Color (fragment) varying chain. The vertex side is
     * unconditional: a fragment shader may read gl_Color without the vertex side writing
     * gl_FrontColor. The glsm_ prefix avoids colliding with user-declared varyings.
     */
    private static void applyFrontColorChain(Transformer transformer, String source, boolean isFragment) {
        // gl_FrontColor (vertex) → gl_Color (fragment) varying chain
        // Vertex side is unconditional: fragment may read gl_Color without vertex writing gl_FrontColor.
        // Uses facet_ prefix to avoid colliding with user-declared varyings (e.g. "v_Color").
        if (!isFragment) {
            transformer.injectVariable("out vec4 glsm_FrontColor;");
            transformer.rename("gl_FrontColor", "glsm_FrontColor");
            transformer.prependMain("glsm_FrontColor = vec4(1.0);");

            // Vertex attributes — replaces removed FFP vertex inputs with explicit in declarations
            transformVertexAttributes(transformer, source);
        } else {
            if (source.contains("gl_Color")) {
                transformer.injectVariable("in vec4 glsm_FrontColor;");
                transformer.rename("gl_Color", "glsm_FrontColor");
            }
        }
    }

    /** Emit the transformed tree under the version directive and relocated preamble. */
    private static String assembleOutput(
            Transformer transformer, SeparatedSource separatedSource, int targetVersion, boolean isFragment) {
        final String versionDirective = "#version " + targetVersion + " core\n";
        final String preprocessor = separatedSource.preprocessor().trim();
        final String header = versionDirective + (preprocessor.isEmpty() ? "" : "\n" + preprocessor + "\n");
        final StringBuilder result = new StringBuilder();
        final GLSLParser.Translation_unitContext[] treeRef = new GLSLParser.Translation_unitContext[1];
        transformer.mutateTree(tree -> {
            treeRef[0] = tree;
            result.append(GlslTransformUtils.getFormattedShader(tree, header));
        });

        // Restore pre-parse renames, except where the emitted version reserves the original word
        String output = GlslTransformUtils.restoreReservedWords(result.toString(), targetVersion);

        // Core profile: attribute → in, varying → out (vertex) / in (fragment)
        output = fixupQualifiers(output, isFragment);

        final PostTransformListener listener = postTransformListener;
        if (listener != null && treeRef[0] != null) {
            listener.onTransformed(output, treeRef[0], header.length(), isFragment);
        }

        return output;
    }

    // Package-private pure seat so the contract test judges the split ruling
    // (every Unicode line break, CRLF as one break, trailing empty line kept)
    // without a shader. Every transformed shader is line-split two or three
    // times, so the breaks are scanned in place (count, then fill an exact
    // array) instead of running the compiled \R pattern's Matcher and
    // segment list per call. The ruling is the pattern's exactly: \R is
    // CRLF as one break or any of LF, VT, FF, CR, NEL, LS, PS.
    static String[] splitLines(String source) {
        int breaks = 0;
        for (int i = 0; i < source.length(); i++) {
            final char c = source.charAt(i);
            if (isLineBreak(c)) {
                breaks++;
                if (c == '\r' && i + 1 < source.length() && source.charAt(i + 1) == '\n') {
                    i++;
                }
            }
        }
        final String[] lines = new String[breaks + 1];
        int line = 0;
        int start = 0;
        for (int i = 0; i < source.length(); i++) {
            final char c = source.charAt(i);
            if (isLineBreak(c)) {
                lines[line++] = source.substring(start, i);
                if (c == '\r' && i + 1 < source.length() && source.charAt(i + 1) == '\n') {
                    i++;
                }
                start = i + 1;
            }
        }
        lines[line] = source.substring(start);
        return lines;
    }

    private static boolean isLineBreak(char c) {
        return c == '\n' || c == '\r' || c == '\u000b' || c == '\u000c'
            || c == '\u0085' || c == '\u2028' || c == '\u2029';
    }

    /**
     * Remove OpenGL ES default precision blocks that are invalid and unnecessary in desktop core shaders.
     * Other {@code GL_ES} conditionals are preserved because they can contain declarations with desktop alternatives.
     */
    // Package-private pure seat so the contract test judges it without a shader.
    static String stripGlesPrecisionGuards(String source) {
        final String[] lines = splitLines(source);
        final StringBuilder result = new StringBuilder(source.length());

        for (int lineIndex = 0; lineIndex < lines.length; lineIndex++) {
            if (GLES_IFDEF_PATTERN.matcher(lines[lineIndex]).matches()) {
                final int endIndex = precisionOnlyBlockEnd(lines, lineIndex);
                if (endIndex >= 0) {
                    lineIndex = endIndex;
                    continue;
                }
            }

            result.append(lines[lineIndex]);
            if (lineIndex < lines.length - 1) {
                result.append('\n');
            }
        }

        return result.toString();
    }

    /**
     * End index of the {@code #ifdef GL_ES} block starting at {@code start} when the block
     * holds nothing but precision declarations, blank lines and comments; -1 otherwise
     * (including an unterminated block).
     */
    private static int precisionOnlyBlockEnd(String[] lines, int start) {
        boolean foundPrecision = false;
        int index = start + 1;
        while (index < lines.length && !ENDIF_PATTERN.matcher(lines[index]).matches()) {
            final String line = lines[index];
            if (PRECISION_DECLARATION_PATTERN.matcher(line).matches()) {
                foundPrecision = true;
            } else {
                // GLSL whitespace is ASCII: String.isBlank/stripLeading also
                // read Unicode whitespace and the FS-GS-RS-US controls as
                // blank/leading, so a Unicode-whitespace-only line counted
                // as blank (and a Unicode-padded comment as a comment) and
                // the whole block was stripped, silently dropping that
                // line, instead of the block being kept like any junk line.
                final String trimmed = asciiTrim(line);
                if (!trimmed.isEmpty() && !trimmed.startsWith("//")) {
                    return -1;
                }
            }
            index++;
        }
        return foundPrecision && index < lines.length ? index : -1;
    }

    /**
     * Keep a leading directive-only preamble out of the GLSL AST parser. Moving directives after shader tokens, or
     * moving shader tokens out of a conditional block, would change preprocessing semantics and is therefore rejected.
     */
    private static SeparatedSource separatePreprocessorPreamble(String source, int targetVersion) {
        try {
            return separatePreprocessorPreambleStrict(source);
        } catch (IllegalArgumentException e) {
            // Mid-body conditional blocks that select between GLSL token groups (a common pattern in
            // multi-backend mod shaders) are resolvable by evaluating the conditionals up front; every
            // other unsafe layout keeps its original failure.
            if (!e.getMessage().contains("conditional directive controls GLSL tokens")
                    && !e.getMessage().contains("directive appears after GLSL tokens")) {
                throw e;
            }
            return separatePreprocessorWithEvaluatedConditionals(source, targetVersion);
        }
    }


    /**
     * Output plumbing for preprocessor separation: the shader body, the relocated directive
     * preamble, and the comments collected before the first shader token. Leading comments
     * move in front of the body because the GLSL transformer library fails to place injected
     * declarations on an AST whose only leading nodes are comments.
     */
    private static final class PreambleBuffers {
        final StringBuilder shader;
        final StringBuilder preprocessor = new StringBuilder();
        final StringBuilder leadingComments = new StringBuilder();
        boolean shaderStarted;

        PreambleBuffers(int capacity) {
            shader = new StringBuilder(capacity);
        }

        void beginBody() {
            if (!shaderStarted) {
                preprocessor.append(leadingComments);
                leadingComments.setLength(0);
                shaderStarted = true;
            }
        }

        void bodyLine(String line) {
            if (shaderStarted) {
                shader.append(line);
            } else {
                leadingComments.append(line);
            }
        }

        void directiveLine(String line) {
            preprocessor.append(line).append('\n');
        }

        void endOfLine(boolean moreLines) {
            if (moreLines) {
                if (shaderStarted) {
                    shader.append('\n');
                } else {
                    leadingComments.append('\n');
                }
            }
        }

        SeparatedSource finish() {
            preprocessor.append(leadingComments);
            return new SeparatedSource(shader.toString(), preprocessor.toString());
        }
    }

    private static SeparatedSource separatePreprocessorPreambleStrict(String source) {
        final String[] lines = splitLines(source);
        final PreambleBuffers buffers = new PreambleBuffers(source.length());
        boolean continuation = false;
        boolean inBlockComment = false;
        boolean macroDirectiveSeen = false;
        int conditionalDepth = 0;

        for (int lineIndex = 0; lineIndex < lines.length; lineIndex++) {
            final String line = lines[lineIndex];
            final LineClassification classification = classifyLine(line, inBlockComment);
            inBlockComment = classification.inBlockComment();

            if (continuation) {
                buffers.directiveLine(line);
                continuation = classification.trailingBackslash();
            } else if (classification.directive()) {
                final String directiveName = directiveName(line, classification.directiveOffset());
                if (buffers.shaderStarted && !canRelocateLateMacro(
                    line,
                    classification.directiveOffset(),
                    directiveName,
                    buffers.shader,
                    macroDirectiveSeen
                )) {
                    throw unsafePreprocessorLayout(lineIndex, "directive appears after GLSL tokens");
                }
                if ("line".equals(directiveName)) {
                    throw unsafePreprocessorLayout(lineIndex, "#line cannot be relocated without changing line semantics");
                }
                if ("version".equals(directiveName)) {
                    if (conditionalDepth != 0) {
                        throw unsafePreprocessorLayout(lineIndex, "#version appears inside a conditional block");
                    }
                } else {
                    buffers.directiveLine(line);
                }

                conditionalDepth = updateConditionalDepth(directiveName, conditionalDepth, lineIndex);
                macroDirectiveSeen |= isMacroDirective(directiveName);
                continuation = classification.trailingBackslash();
            } else {
                if (classification.shaderToken()) {
                    if (conditionalDepth != 0) {
                        throw unsafePreprocessorLayout(lineIndex, "conditional directive controls GLSL tokens");
                    }
                    buffers.beginBody();
                }
                buffers.bodyLine(line);
            }

            buffers.endOfLine(lineIndex < lines.length - 1);
        }

        if (continuation) {
            throw unsafePreprocessorLayout(lines.length - 1, "unterminated directive continuation");
        }
        if (conditionalDepth != 0) {
            throw unsafePreprocessorLayout(lines.length - 1, "unterminated conditional directive");
        }

        return buffers.finish();
    }

    private static final class ConditionalState {
        boolean active;
        boolean taken;

        ConditionalState(boolean active, boolean taken) {
            this.active = active;
            this.taken = taken;
        }
    }

    /**
     * Preprocessor separation for shaders whose conditional blocks contain GLSL tokens (e.g. a
     * {@code #if BP_NATIVE_ES / #else / #endif} pair selecting between a GLES and a desktop body).
     * The strict scan rejects those because the AST parser cannot represent the untaken branch, so
     * here the conditionals are evaluated up front against the macros defined so far (plus
     * {@code __VERSION__}) and only the taken branches reach the output. C preprocessing rules
     * apply: undefined identifiers are 0 in {@code #if} expressions and a branch whose expression
     * cannot be evaluated fails the transform (falling back to version fixup, as before).
     */
    private static SeparatedSource separatePreprocessorWithEvaluatedConditionals(String source, int targetVersion) {
        final String[] lines = splitLines(source);
        final PreambleBuffers buffers = new PreambleBuffers(source.length());
        boolean inBlockComment = false;
        boolean macroDirectiveSeen = false;
        final Deque<ConditionalState> conditionals = new ArrayDeque<>();
        final Map<String, String> macros = new HashMap<>();

        for (int lineIndex = 0; lineIndex < lines.length; lineIndex++) {
            final String line = lines[lineIndex];
            final LineClassification classification = classifyLine(line, inBlockComment);
            inBlockComment = classification.inBlockComment();

            if (classification.trailingBackslash()) {
                throw unsafePreprocessorLayout(lineIndex, "unterminated directive continuation");
            }

            final boolean live = conditionals.isEmpty() || conditionals.peek().active;

            if (classification.directive()) {
                final String directiveName = directiveName(line, classification.directiveOffset());
                switch (directiveName) {
                    case "if", "ifdef", "ifndef" -> {
                        if (live) {
                            final boolean active = evaluateConditionalDirective(
                                    line, directiveName, classification.directiveOffset(), macros, targetVersion);
                            conditionals.push(new ConditionalState(active, active));
                        } else {
                            conditionals.push(new ConditionalState(false, true));
                        }
                    }
                    case "elif" -> {
                        final ConditionalState state = requireConditionalState(conditionals, lineIndex);
                        if (state.taken) {
                            state.active = false;
                        } else {
                            state.active = evaluateConditionalDirective(
                                    line, directiveName, classification.directiveOffset(), macros, targetVersion);
                            state.taken = state.active;
                        }
                    }
                    case "else" -> {
                        final ConditionalState state = requireConditionalState(conditionals, lineIndex);
                        state.active = !state.taken;
                        state.taken = true;
                    }
                    case "endif" -> conditionals.pop();
                    case "line" -> throw unsafePreprocessorLayout(
                            lineIndex, "#line cannot be relocated without changing line semantics");
                    case "version" -> {
                        if (!conditionals.isEmpty()) {
                            throw unsafePreprocessorLayout(lineIndex, "#version appears inside a conditional block");
                        }
                        // Emitted by the transformer itself.
                    }
                    case "define", "undef" -> {
                        if (live) {
                            applyMacroDirective(line, classification.directiveOffset(), directiveName, macros);
                            if (buffers.shaderStarted && !canRelocateLateMacro(
                                    line, classification.directiveOffset(), directiveName, buffers.shader, macroDirectiveSeen)) {
                                throw unsafePreprocessorLayout(lineIndex, "directive appears after GLSL tokens");
                            }
                            buffers.directiveLine(line);
                            macroDirectiveSeen = true;
                        }
                    }
                    default -> {
                        if (live) {
                            if (buffers.shaderStarted) {
                                throw unsafePreprocessorLayout(lineIndex, "directive appears after GLSL tokens");
                            }
                            buffers.directiveLine(line);
                        }
                    }
                }
            } else if (live) {
                if (classification.shaderToken()) {
                    buffers.beginBody();
                }
                buffers.bodyLine(line);
            }
            // Lines of dead branches are dropped entirely.

            buffers.endOfLine(lineIndex < lines.length - 1);
        }

        if (!conditionals.isEmpty()) {
            throw unsafePreprocessorLayout(lines.length - 1, "unterminated conditional directive");
        }

        return buffers.finish();
    }

    private static ConditionalState requireConditionalState(Deque<ConditionalState> conditionals, int lineIndex) {
        final ConditionalState state = conditionals.peek();
        if (state == null) {
            throw unsafePreprocessorLayout(lineIndex, "conditional branch has no opening directive");
        }
        return state;
    }

    // Package-private seam so the contract test can judge conditional
    // directive rulings without a shader.
    static boolean evaluateConditionalDirective(
            String line,
            String directiveName,
            int directiveOffset,
            Map<String, String> macros,
            int targetVersion
    ) {
        final String expression = switch (directiveName) {
            case "ifdef" -> "defined(" + macroOperand(line, directiveOffset) + ")";
            case "ifndef" -> "!defined(" + macroOperand(line, directiveOffset) + ")";
            default -> line.substring(directiveBodyStart(line, directiveOffset));
        };
        return conditionalExpressionValue(expression, macros, targetVersion) != 0;
    }

    /**
     * Index just past the directive name on {@code line}, pad included: a
     * spaced {@code # if} body starts after {@code if}, not at a fixed
     * offset from the {@code '#'} that would leave {@code f} in the
     * expression. Falls back to just after the {@code '#'} when no name
     * matches, as the fixed offset did for a nameless directive.
     */
    private static int directiveBodyStart(String line, int directiveOffset) {
        final Matcher matcher = directiveMatcher(DIRECTIVE_NAME_PATTERN, line, directiveOffset);
        return matcher.lookingAt() ? matcher.end() : directiveOffset + 1;
    }

    /** Pure seam so the contract test can judge {@code #if} literal values without a shader. */
    static long conditionalExpressionValue(String expression, Map<String, String> macros, int targetVersion) {
        return new GlslConditionalExpression(expression, macros, targetVersion).evaluate();
    }

    // The directive name is part of the pattern, as in MACRO_NAME_PATTERN:
    // without it the operand group captured "ifdef" itself, so every
    // evaluated #ifdef tested defined(ifdef) and every #ifndef tested
    // !defined(ifndef), whatever macro the shader named. Case-insensitive
    // because directiveName lower-cases, so #IFDEF reaches here too; the
    // operand group keeps its own case.
    private static final Pattern MACRO_OPERAND_PATTERN =
            Pattern.compile("[ \\t]*(?i:ifdef|ifndef)[ \\t]+([A-Za-z_][A-Za-z0-9_]*)");

    private static String macroOperand(String line, int directiveOffset) {
        final Matcher matcher = directiveMatcher(MACRO_OPERAND_PATTERN, line, directiveOffset);
        if (!matcher.lookingAt()) {
            throw new IllegalArgumentException("Malformed macro operand in directive: " + line.trim());
        }
        return matcher.group(1);
    }

    private static void applyMacroDirective(
            String line,
            int directiveOffset,
            String directiveName,
            Map<String, String> macros
    ) {
        final Matcher matcher = directiveMatcher(MACRO_NAME_PATTERN, line, directiveOffset);
        if (!matcher.lookingAt()) {
            return;
        }
        if ("undef".equals(directiveName)) {
            macros.remove(matcher.group(1));
            return;
        }
        final String body = line.substring(matcher.end());
        // Value-less macros exist for defined()/ifdef only; function-like macros stay opaque (their
        // use inside an #if expression will then fail evaluation and fall back, as before).
        final String trimmed = macroBody(body);
        if (trimmed.startsWith("(")) {
            return;
        }
        macros.put(matcher.group(1), trimmed.isEmpty() ? null : trimmed);
    }

    /**
     * {@return a {@code #define} body with its token whitespace removed}.
     * Token whitespace is ASCII: {@code String.trim} would also strip
     * control pads, landing a control-padded value as canonical and
     * skipping a control-padded function-like body as function-like,
     * even though an em-space pad already keeps its pad in both cases.
     * Pure, so the contract test judges it without a shader.
     */
    static String macroBody(String body) {
        return asciiTrim(body);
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

    /**
     * Integer evaluator for the subset of C preprocessor expression syntax mod shaders use:
     * {@code defined(X)}, macro references (recursively expanded, undefined = 0),
     * {@code __VERSION__}, integer literals with suffixes, parentheses, {@code ! - + * / %},
     * {@code + -}, comparisons and {@code && ||}.
     */
    private static final class GlslConditionalExpression {
        private final String source;
        private final Map<String, String> macros;
        private final int targetVersion;
        private int pos;

        GlslConditionalExpression(String source, Map<String, String> macros, int targetVersion) {
            this.source = source;
            this.macros = macros;
            this.targetVersion = targetVersion;
        }

        long evaluate() {
            final long value = parseOr();
            skipWhitespace();
            if (pos != source.length()) {
                throw new IllegalArgumentException("Trailing tokens in #if expression: " + source.substring(pos));
            }
            return value;
        }

        // Precedence chain, loosest binding first: each level folds its own
        // operators left-associatively over the next tighter level.
        private long parseOr() {
            long value = parseAnd();
            while (true) {
                skipWhitespace();
                if (!match("||")) {
                    return value;
                }
                final long right = parseAnd();
                value = (value != 0 || right != 0) ? 1 : 0;
            }
        }

        private long parseAnd() {
            long value = parseEquality();
            while (true) {
                skipWhitespace();
                if (!match("&&")) {
                    return value;
                }
                final long right = parseEquality();
                value = (value != 0 && right != 0) ? 1 : 0;
            }
        }

        private long parseEquality() {
            long value = parseRelational();
            while (true) {
                skipWhitespace();
                if (match("==")) {
                    value = value == parseRelational() ? 1 : 0;
                } else if (match("!=")) {
                    value = value != parseRelational() ? 1 : 0;
                } else {
                    return value;
                }
            }
        }

        private long parseRelational() {
            long value = parseAdditive();
            while (true) {
                skipWhitespace();
                // Two-character spellings are tried before their one-character prefixes.
                if (match(">=")) {
                    value = value >= parseAdditive() ? 1 : 0;
                } else if (match("<=")) {
                    value = value <= parseAdditive() ? 1 : 0;
                } else if (match(">")) {
                    value = value > parseAdditive() ? 1 : 0;
                } else if (match("<")) {
                    value = value < parseAdditive() ? 1 : 0;
                } else {
                    return value;
                }
            }
        }

        private long parseAdditive() {
            long value = parseTerm();
            while (true) {
                skipWhitespace();
                if (match("+")) {
                    value += parseTerm();
                } else if (match("-")) {
                    value -= parseTerm();
                } else {
                    return value;
                }
            }
        }

        private long parseTerm() {
            long value = parseUnary();
            while (true) {
                skipWhitespace();
                if (match("*")) {
                    value *= parseUnary();
                } else if (match("/")) {
                    final long right = parseUnary();
                    if (right == 0) {
                        throw new IllegalArgumentException("Division by zero in #if expression");
                    }
                    value /= right;
                } else if (match("%")) {
                    final long right = parseUnary();
                    if (right == 0) {
                        throw new IllegalArgumentException("Modulo by zero in #if expression");
                    }
                    value %= right;
                } else {
                    return value;
                }
            }
        }

        private long parseUnary() {
            skipWhitespace();
            if (match("!")) {
                return parseUnary() == 0 ? 1 : 0;
            }
            if (match("-")) {
                return -parseUnary();
            }
            if (match("+")) {
                return parseUnary();
            }
            return parsePrimary();
        }

        private long parsePrimary() {
            skipWhitespace();
            if (match("(")) {
                final long value = parseOr();
                skipWhitespace();
                if (!match(")")) {
                    throw new IllegalArgumentException("Missing closing parenthesis in #if expression");
                }
                return value;
            }
            if (tryMatch("defined")) {
                skipWhitespace();
                final boolean parenthesized = match("(");
                final String name = parseIdentifier();
                if (name.isEmpty()) {
                    throw new IllegalArgumentException("defined() without identifier in #if expression");
                }
                if (parenthesized) {
                    skipWhitespace();
                    if (!match(")")) {
                        throw new IllegalArgumentException("Missing closing parenthesis after defined(" + name + ")");
                    }
                }
                return macros.containsKey(name) ? 1 : 0;
            }
            // Integer literals before identifiers: parseIdentifier accepts digits, so a literal
            // like 130 would otherwise be treated as an (undefined) macro name and evaluate to 0.
            final Long number = parseIntegerLiteral();
            if (number != null) {
                return number;
            }
            final String identifier = parseIdentifier();
            if (!identifier.isEmpty()) {
                return expandIdentifier(identifier);
            }
            throw new IllegalArgumentException("Unexpected token in #if expression at: " + source.substring(pos));
        }

        private long expandIdentifier(String name) {
            if ("__VERSION__".equals(name)) {
                return targetVersion;
            }
            final String body = macros.get(name);
            if (body == null) {
                return 0; // C rule: undefined identifiers evaluate to 0 in #if
            }
            if (body.isBlank()) {
                throw new IllegalArgumentException("Value-less macro '" + name + "' used in #if expression");
            }
            final GlslConditionalExpression nested = new GlslConditionalExpression(body, macros, targetVersion);
            return nested.evaluate();
        }

        private String parseIdentifier() {
            final int start = pos;
            while (pos < source.length()
                    && (Character.isLetterOrDigit(source.charAt(pos)) || source.charAt(pos) == '_')) {
                pos++;
            }
            return source.substring(start, pos);
        }

        private Long parseIntegerLiteral() {
            final int start = pos;
            // ASCII token characters only, like the macro-name patterns
            // above: Character.isLetterOrDigit also scans Unicode digits,
            // and Long.parseLong reads them via Character.digit, so a
            // Unicode-digit literal (Arabic-Indic, fullwidth) evaluated
            // as its canonical value instead of refusing as malformed.
            while (pos < source.length() && isAsciiLiteralChar(source.charAt(pos))) {
                pos++;
            }
            if (pos == start) {
                if (pos < source.length() && Character.isDigit(source.charAt(pos))) {
                    throw new IllegalArgumentException(
                            "Malformed integer literal '" + source.charAt(pos) + "' in #if expression");
                }
                pos = start;
                return null;
            }
            if (source.charAt(start) < '0' || source.charAt(start) > '9') {
                pos = start;
                return null;
            }
            // The suffix run, digit separators and radix prefix are
            // bounds in place and the magnitude accumulates in the
            // scan below, instead of copying the token, the digit
            // string and the magnitude for Long.parseLong to rescan.
            // The order is the old reading's exactly -- the trailing
            // suffix run goes first, so a quote after the suffix (1u')
            // leaves the suffix in the digit string and still refuses,
            // while 1'000u reads as 1000; separators come out before
            // the radix is read, so 0'x1 is hex. The token starts with
            // a digit, so the suffix scan never empties it. The token
            // is copied only on refusal, for the message.
            int end = pos;
            while (end > start && isIntegerSuffix(source.charAt(end - 1))) {
                end--;
            }
            // The value is the radix value, not the digit string: the
            // caller used to re-parse the returned string in decimal, so
            // a hex literal (0x10) threw out of the whole transform and
            // an octal literal (010) silently evaluated as decimal 10.
            int radix = 10;
            int prefix = 0;
            if (source.charAt(start) == '0') {
                int second = start + 1;
                while (second < end && source.charAt(second) == '\'') {
                    second++;
                }
                if (second < end && (source.charAt(second) == 'x' || source.charAt(second) == 'X')) {
                    radix = 16;
                    prefix = 2;
                } else if (second < end) {
                    radix = 8;
                    prefix = 1;
                }
            }
            long value = 0;
            final long limit = Long.MAX_VALUE / radix;
            final int remainder = (int) (Long.MAX_VALUE % radix);
            int logical = 0;
            int magnitudeDigits = 0;
            for (int i = start; i < end; i++) {
                final char c = source.charAt(i);
                if (c == '\'') {
                    continue;
                }
                if (logical++ < prefix) {
                    continue;
                }
                final int digit = c >= '0' && c <= '9' ? c - '0'
                        : c >= 'a' && c <= 'z' ? c - 'a' + 10
                        : c >= 'A' && c <= 'Z' ? c - 'A' + 10 : -1;
                if (digit < 0 || digit >= radix
                        || value > limit || value == limit && digit > remainder) {
                    throw new IllegalArgumentException("Malformed integer literal '"
                            + source.substring(start, pos) + "' in #if expression");
                }
                value = value * radix + digit;
                magnitudeDigits++;
            }
            if (magnitudeDigits == 0) {
                throw new IllegalArgumentException("Malformed integer literal '"
                        + source.substring(start, pos) + "' in #if expression");
            }
            return value;
        }

        private static boolean isAsciiLiteralChar(char c) {
            return c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '\'';
        }

        private static boolean isIntegerSuffix(char c) {
            return c == 'u' || c == 'U' || c == 'l' || c == 'L';
        }

        private boolean match(String token) {
            if (source.startsWith(token, pos)) {
                pos += token.length();
                return true;
            }
            return false;
        }

        private boolean tryMatch(String token) {
            final int start = pos;
            if (match(token)
                    && (pos >= source.length()
                        || !Character.isLetterOrDigit(source.charAt(pos)) && source.charAt(pos) != '_')) {
                return true;
            }
            pos = start;
            return false;
        }

        private void skipWhitespace() {
            while (pos < source.length() && Character.isWhitespace(source.charAt(pos))) {
                pos++;
            }
        }
    }

    private static int updateConditionalDepth(String directiveName, int depth, int lineIndex) {
        if ("if".equals(directiveName) || "ifdef".equals(directiveName) || "ifndef".equals(directiveName)) {
            return depth + 1;
        }
        if ("else".equals(directiveName) || "elif".equals(directiveName)) {
            if (depth == 0) {
                throw unsafePreprocessorLayout(lineIndex, "conditional branch has no opening directive");
            }
            return depth;
        }
        if ("endif".equals(directiveName)) {
            if (depth == 0) {
                throw unsafePreprocessorLayout(lineIndex, "#endif has no opening directive");
            }
            return depth - 1;
        }
        return depth;
    }

    // Package-private seam so the contract test can judge directive-name
    // rulings without a shader.
    static String directiveName(String line, int directiveOffset) {
        final Matcher matcher = directiveMatcher(DIRECTIVE_NAME_PATTERN, line, directiveOffset);
        return matcher.lookingAt() ? matcher.group(1).toLowerCase(Locale.ROOT) : "";
    }

    /**
     * A matcher anchored just after the {@code '#'} at {@code directiveOffset},
     * ruling exactly as matching {@code line.substring(directiveOffset + 1)}
     * did: every directive pattern here is {@code lookingAt}-anchored with no
     * boundary or lookbehind that could read before its start, so setting the
     * region start there decides identically without copying the rest of the
     * line (a long {@code #define} body included) on every directive line at
     * pack load. Match indices are then absolute in {@code line}.
     */
    private static Matcher directiveMatcher(Pattern pattern, String line, int directiveOffset) {
        return pattern.matcher(line).region(directiveOffset + 1, line.length());
    }

    private static boolean canRelocateLateMacro(
        String line,
        int directiveOffset,
        String directiveName,
        StringBuilder precedingShader,
        boolean macroDirectiveSeen
    ) {
        if (macroDirectiveSeen || !isMacroDirective(directiveName)) {
            return false;
        }

        final Matcher matcher = directiveMatcher(MACRO_NAME_PATTERN, line, directiveOffset);
        if (!matcher.lookingAt()) {
            return false;
        }

        return !containsWordUse(precedingShader, matcher.group(1));
    }

    /**
     * Whether {@code text} contains {@code word} as a whole word, ruling
     * exactly as the {@code \b<word>\b} regex this replaces: Java's
     * default word characters are {@code [A-Za-z0-9_]}, and a macro name
     * from {@link #MACRO_NAME_PATTERN} starts and ends with one, so a
     * match is an occurrence with a non-word character (or the text edge)
     * on both sides. Scanning with {@code indexOf} avoids compiling a
     * fresh pattern and regex-scanning the whole preceding shader for
     * every late macro directive.
     */
    private static boolean containsWordUse(StringBuilder text, String word) {
        int from = 0;
        while (true) {
            int at = text.indexOf(word, from);
            if (at < 0) {
                return false;
            }
            int end = at + word.length();
            boolean beforeOk = at == 0 || !isWordChar(text.charAt(at - 1));
            boolean afterOk = end == text.length() || !isWordChar(text.charAt(end));
            if (beforeOk && afterOk) {
                return true;
            }
            from = at + 1;
        }
    }

    private static boolean isWordChar(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_';
    }

    private static boolean isMacroDirective(String directiveName) {
        return "define".equals(directiveName) || "undef".equals(directiveName);
    }

    private static IllegalArgumentException unsafePreprocessorLayout(int lineIndex, String reason) {
        return new IllegalArgumentException("Unsafe shader preprocessor layout at line " + (lineIndex + 1) + ": " + reason);
    }

    private static LineClassification classifyLine(String line, boolean startsInBlockComment) {
        return new LineScanner(line, startsInBlockComment).scan();
    }

    /**
     * Single-line lexical scan for the preprocessor separation passes. Walks the line once,
     * tracking block comments and string literals, and reports whether the line carries a
     * preprocessor directive (and where its '#' sits), whether it carries GLSL tokens outside
     * comments and strings, whether it ends inside a block comment, and whether its last
     * code character is a directive-continuation backslash.
     */
    private static final class LineScanner {
        private final String line;
        private boolean inBlockComment;
        private boolean inString;
        private char quote;
        private boolean escaped;
        private int directiveOffset = -1;
        private int lastOutsideComment = -1;
        private boolean shaderToken;

        LineScanner(String line, boolean startsInBlockComment) {
            this.line = line;
            this.inBlockComment = startsInBlockComment;
        }

        LineClassification scan() {
            int index = 0;
            while (index < line.length()) {
                final char current = line.charAt(index);
                final char next = index + 1 < line.length() ? line.charAt(index + 1) : 0;
                if (inBlockComment) {
                    if (current == '*' && next == '/') {
                        inBlockComment = false;
                        index++;
                    }
                } else if (inString) {
                    if (escaped) {
                        escaped = false;
                    } else if (current == '\\') {
                        escaped = true;
                    } else if (current == quote) {
                        inString = false;
                    }
                } else if (current == '/' && next == '/') {
                    break;
                } else if (current == '/' && next == '*') {
                    inBlockComment = true;
                    index++;
                } else if (current == '"' || current == '\'') {
                    inString = true;
                    quote = current;
                } else if (!isAsciiWhitespace(current)) {
                    noteCodeCharacter(index, current);
                }
                index++;
            }

            final int lastNonWhitespace = lastNonWhitespace(line);
            final boolean trailingBackslash = lastNonWhitespace >= 0
                && lastNonWhitespace == lastOutsideComment
                && line.charAt(lastNonWhitespace) == '\\';
            return new LineClassification(
                    directiveOffset >= 0, shaderToken, inBlockComment, trailingBackslash, directiveOffset);
        }

        private void noteCodeCharacter(int index, char current) {
            lastOutsideComment = index;
            if (directiveOffset < 0 && !shaderToken) {
                if (current == '#') {
                    directiveOffset = index;
                } else {
                    shaderToken = true;
                }
            }
        }
    }

    private static int lastNonWhitespace(String line) {
        for (int index = line.length() - 1; index >= 0; index--) {
            if (!isAsciiWhitespace(line.charAt(index))) {
                return index;
            }
        }
        return -1;
    }

    // GLSL whitespace is ASCII: Character.isWhitespace also accepts Unicode
    // spaces and the FS-GS-RS-US controls, so an em/FS-padded directive line
    // was relocated into the emitted header as canonical (pad verbatim) and
    // a backslash followed only by an em space counted as a continuation,
    // while a SOH-padded directive already was not relocated.
    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\u000b' || c == '\f';
    }

    private record SeparatedSource(String shader, String preprocessor) {}

    private record LineClassification(
        boolean directive,
        boolean shaderToken,
        boolean inBlockComment,
        boolean trailingBackslash,
        int directiveOffset
    ) {}

    /** Declares the matrix uniforms and rewrites the matrix/attribute builtins onto them. */
    // ---- cleanroom helpers (q-1337): table-driven families, own expression ----

    private static void renameIfDeclared(Transformer transformer, String from, String to) {
        if (transformer.hasVariable(from)) {
            transformer.rename(from, to);
        }
    }

    private static void injectStructUniform(Transformer transformer, String source,
            String builtin, String renamed, String structDecl, String uniformDecl) {
        if (!source.contains(builtin)) {
            return;
        }
        transformer.injectFunction(structDecl);
        transformer.injectFunction(uniformDecl);
        transformer.rename(builtin, renamed);
    }

    private static void injectAll(Transformer transformer, String... declarations) {
        for (String declaration : declarations) {
            transformer.injectVariable(declaration);
        }
    }

    private static void injectMatrixUniforms(Transformer transformer) {
        injectAll(transformer,
                "uniform mat4 glsm_ModelViewMatrix;",
                "uniform mat4 glsm_ModelViewMatrixInverse;",
                "uniform mat4 glsm_ProjectionMatrix;",
                "uniform mat4 glsm_ProjectionMatrixInverse;",
                "uniform mat3 glsm_NormalMatrix;",
                "uniform mat4 glsm_LightmapTextureMatrix;");

        transformer.rename(MATRIX_RENAMES);

        // Derived matrix expressions, most specific spelling first.
        String[][] derived = {
            {"gl_ModelViewProjectionMatrix", "(glsm_ProjectionMatrix * glsm_ModelViewMatrix)"},
            {"gl_TextureMatrix[0]", "mat4(1.0)"},
            {"gl_TextureMatrix[1]", "glsm_LightmapTextureMatrix"},
            {"gl_TextureMatrix",
                "mat4[8](mat4(1.0), glsm_LightmapTextureMatrix, mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0), mat4(1.0))"},
        };
        for (String[] pair : derived) {
            transformer.replaceExpression(pair[0], pair[1]);
        }
    }

    /** Splits gl_FragData into per-index core outputs and restores the alpha-test discard. */
    private static void transformFragmentOutputs(Transformer transformer) {
        // gl_FragColor is sugar for the first entry of the legacy output array.
        if (transformer.containsCall("gl_FragColor")) {
            transformer.replaceExpression("gl_FragColor", "gl_FragData[0]");
        }
        final Set<Integer> found = new HashSet<>();
        transformer.renameArray("gl_FragData", "glsm_FragData", found);

        for (Integer i : found) {
            transformer.injectVariable("layout (location = " + i + ") out vec4 glsm_FragData" + i + ";");
        }

        // Core profile: GL_ALPHA_TEST is removed - inject runtime discard using GLSM-tracked alpha reference (uploaded by CompatUniformManager).
        if (found.contains(0)) {
            transformer.injectVariable("uniform float glsm_currentAlphaTest;");
            transformer.appendMain("if (glsm_FragData0.a <= glsm_currentAlphaTest) discard;");
        }
    }

    private static void transformFog(Transformer transformer, boolean isFragment, String source) {
        transformFogCoordinate(transformer, isFragment, source);
        injectFogParameters(transformer);
    }

    /** The fog coordinate varying: written unconditionally on the vertex side, read on demand. */
    private static void transformFogCoordinate(Transformer transformer, boolean isFragment, String source) {
        // Vertex side is unconditional: fragment may read gl_FogFragCoord without vertex writing it
        transformer.rename("gl_FogFragCoord", "glsm_FogFragCoord");
        if (!isFragment) {
            transformer.injectVariable("out float glsm_FogFragCoord;");
            // Eye-space |z|, the same form the passthrough vertex generator emits.
            // glsm_Vertex only exists when the source positions through gl_Vertex
            // or ftransform() (transformVertexAttributes binds it on mention), so
            // sources with neither keep the constant - there is no position to name.
            if (source.contains("gl_Vertex") || source.contains("ftransform")) {
                transformer.prependMain("glsm_FogFragCoord = abs((glsm_ModelViewMatrix * glsm_Vertex).z);");
            } else {
                transformer.prependMain("glsm_FogFragCoord = 0.0;");
            }
        } else {
            if (source.contains("gl_FogFragCoord")) {
                transformer.injectVariable("in float glsm_FogFragCoord;");
            }
        }
    }

    /** The gl_Fog parameter block, rebuilt from scalar uniforms plus the derived scale. */
    private static void injectFogParameters(Transformer transformer) {
        transformer.rename("gl_Fog", "glsm_Fog");
        injectAll(transformer,
                "uniform float glsm_FogDensity;",
                "uniform float glsm_FogStart;",
                "uniform float glsm_FogEnd;",
                "uniform vec4 glsm_FogColor;");
        transformer.injectFunction("struct glsm_FogParameters {vec4 color;float density;float start;float end;float scale;};");
        // Same degenerate-span guard as the pack path's iris_Fog initializer: a
        // host reporting fog start == fog end (fog-disabled states) made the
        // unguarded division +INF, and a reversed span NaN. A zero scale is the
        // defined no-gradient value.
        transformer.injectFunction("glsm_FogParameters glsm_Fog = glsm_FogParameters("
                + "glsm_FogColor, glsm_FogDensity, glsm_FogStart, glsm_FogEnd, "
                + "glsm_FogEnd > glsm_FogStart ? 1.0 / (glsm_FogEnd - glsm_FogStart) : 0.0);");
    }

    /** Gives each used legacy vertex attribute an explicit {@code in} declaration at its fixed location. */
    private static void transformVertexAttributes(Transformer transformer, String source) {
        // Each legacy attribute, when mentioned, gets an explicit in declaration at its
        // fixed-function location and is renamed onto it. gl_Vertex is also pulled in by
        // ftransform(), whose expansion reads it; gl_Color here is the per-vertex color
        // attribute, distinct from the fragment gl_Color handled by the caller.
        record Attribute(String[] triggers, String declaration, String builtin, String renamed) {}
        Attribute[] attributes = {
            new Attribute(new String[] {"gl_Vertex", "ftransform"},
                    "layout(location = 0) in vec4 glsm_Vertex;", "gl_Vertex", "glsm_Vertex"),
            new Attribute(new String[] {"gl_Color"},
                    "layout(location = 1) in vec4 glsm_Color;", "gl_Color", "glsm_Color"),
            new Attribute(new String[] {"gl_MultiTexCoord0"},
                    "layout(location = 2) in vec4 glsm_MultiTexCoord0;", "gl_MultiTexCoord0", "glsm_MultiTexCoord0"),
            new Attribute(new String[] {"gl_MultiTexCoord1"},
                    "layout(location = 3) in vec4 glsm_MultiTexCoord1;", "gl_MultiTexCoord1", "glsm_MultiTexCoord1"),
            new Attribute(new String[] {"gl_Normal"},
                    "layout(location = 4) in vec3 glsm_Normal;", "gl_Normal", "glsm_Normal"),
        };
        for (Attribute attribute : attributes) {
            boolean mentioned = false;
            for (String trigger : attribute.triggers()) {
                mentioned |= source.contains(trigger);
            }
            if (mentioned) {
                transformer.injectVariable(attribute.declaration());
                transformer.rename(attribute.builtin(), attribute.renamed());
            }
        }
        if (source.contains("ftransform")) {
            transformer.replaceExpression("ftransform()", "(glsm_ProjectionMatrix * glsm_ModelViewMatrix * glsm_Vertex)");
        }
    }

    private static void dumpShader(String original, String transformed, boolean isFragment, boolean wasTransformed) {
        if (DUMP_DIR == null) return;
        final int id = dumpCounter.getAndIncrement();
        final String suffix = isFragment ? ".frag.glsl" : ".vert.glsl";
        try {
            Files.createDirectories(DUMP_DIR);
            final String header = new StringBuilder()
                .append("// Compat shader dump #").append(id)
                .append(" (").append(isFragment ? "fragment" : "vertex").append(")\n")
                .append("// Transformed: ").append(wasTransformed).append("\n")
                .append("// Caller: ").append(identifyCaller()).append("\n\n")
                .toString();
            Files.writeString(DUMP_DIR.resolve(id + "_original" + suffix), header + original, StandardCharsets.UTF_8);
            Files.writeString(DUMP_DIR.resolve(id + "_transformed" + suffix), header + transformed, StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("Failed to dump compat shader: {}", e.getMessage());
        }
    }

    private static String identifyCaller() {
        return java.util.Arrays.stream(Thread.currentThread().getStackTrace())
            .filter(frame -> {
                String cls = frame.getClassName();
                return !cls.startsWith("org.soutalab.facet.glcompat.")
                    && !cls.startsWith("java.")
                    && !cls.equals("org.lwjgl.opengl.GL20");
            })
            .findFirst()
            .map(frame -> frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber())
            .orElse("unknown");
    }

    private static final Pattern ATTRIBUTE_PATTERN = Pattern.compile("\\battribute\\b");
    private static final Pattern VARYING_PATTERN = Pattern.compile("\\bvarying\\b");

    /** Maps the removed {@code attribute}/{@code varying} qualifiers onto in/out. Only run on AST-serialized output (comment-free). */
    public static String fixupQualifiers(String source, boolean isFragment) {
        // Each pattern requires its literal qualifier name, so its absence
        // proves that scan cannot match; the two literal probes keep the
        // common serialized shader that uses neither at the same cost as
        // before. When a literal is present, one in-place pass over the
        // candidate occurrences replaces both regex replaceAll scans and
        // the intermediate copy between them: a candidate maps exactly
        // when its ASCII flanks are not word characters, which is the
        // patterns' word-boundary ruling, so longer identifiers
        // containing a qualifier stay untouched. A non-ASCII flank falls
        // back to the original patterns, whose combining-mark boundary
        // ruling is not the ASCII one.
        int nextAttribute = source.indexOf("attribute");
        int nextVarying = source.indexOf("varying");
        if (nextAttribute < 0 && nextVarying < 0) {
            return source;
        }
        StringBuilder out = null;
        int copied = 0;
        while (nextAttribute >= 0 || nextVarying >= 0) {
            boolean attribute = nextVarying < 0
                    || (nextAttribute >= 0 && nextAttribute < nextVarying);
            int at = attribute ? nextAttribute : nextVarying;
            int end = at + (attribute ? 9 : 7);
            if ((at > 0 && source.charAt(at - 1) > 127)
                    || (end < source.length() && source.charAt(end) > 127)) {
                String fixed = ATTRIBUTE_PATTERN.matcher(source).replaceAll("in");
                return VARYING_PATTERN.matcher(fixed)
                        .replaceAll(isFragment ? "in" : "out");
            }
            boolean standalone = (at == 0 || !isQualifierWordChar(source.charAt(at - 1)))
                    && (end == source.length()
                            || !isQualifierWordChar(source.charAt(end)));
            if (standalone) {
                if (out == null) {
                    out = new StringBuilder(source.length());
                }
                out.append(source, copied, at)
                        .append(attribute || isFragment ? "in" : "out");
                copied = end;
            }
            if (attribute) {
                nextAttribute = source.indexOf("attribute", at + 1);
            } else {
                nextVarying = source.indexOf("varying", at + 1);
            }
        }
        if (out == null) {
            return source;
        }
        return out.append(source, copied, source.length()).toString();
    }

    private static boolean isQualifierWordChar(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z'
                || c >= '0' && c <= '9' || c == '_';
    }

    // Patterns for parsing fragment shader in declarations to generate passthrough vertex shaders
    private static final Pattern FRAG_IN_COLOR = Pattern.compile("\\bin\\s+vec4\\s+glsm_FrontColor\\b");
    private static final Pattern FRAG_IN_TEXCOORD = Pattern.compile("\\bin\\s+vec4\\s+glsm_TexCoord(\\d+)\\b");
    private static final Pattern FRAG_IN_FOGCOORD = Pattern.compile("\\bin\\s+float\\s+glsm_FogFragCoord\\b");

    /** Builds the matching vertex stage for a fragment-only program, forwarding the varyings it reads. */
    public static String generatePassthroughVertexShader(String fragmentSource) {
        final StringBuilder sb = new StringBuilder(512);
        // Version, position attribute, and the matrix uniforms for the position transform.
        for (String line : new String[] {
                "#version 330 core\n\n",
                "layout(location = 0) in vec4 a_Position;\n",
                "uniform mat4 glsm_ModelViewMatrix;\n",
                "uniform mat4 glsm_ProjectionMatrix;\n"}) {
            sb.append(line);
        }

        final StringBuilder varyings = new StringBuilder();
        final StringBuilder assignments = new StringBuilder();
        // Each pattern below requires its glsm_* literal, so its absence
        // proves that scan cannot match; skip the full-source regex scan on
        // fragment shaders that never mention it. When the literal is
        // present the original pattern still decides, so longer identifiers
        // or non-in declarations stay untouched exactly as before.
        if (fragmentSource.contains("glsm_FrontColor")
                && FRAG_IN_COLOR.matcher(fragmentSource).find()) {
            sb.append("layout(location = 1) in vec4 a_Color;\n");
            varyings.append("out vec4 glsm_FrontColor;\n");
            assignments.append("  glsm_FrontColor = a_Color;\n");
        }

        final Set<Integer> texCoordIndices = new HashSet<>();
        if (fragmentSource.contains("glsm_TexCoord")) {
            final Matcher texCoordMatcher = FRAG_IN_TEXCOORD.matcher(fragmentSource);
            while (texCoordMatcher.find()) {
                texCoordIndices.add(Integer.parseInt(texCoordMatcher.group(1)));
            }
        }
        for (int i : texCoordIndices) {
            // Each texcoord index is a legacy texture unit; map it to its own attribute slot
            // (0→2, 1→3, 2→5, 3→6) so multiple UV sets never collide (issue #175).
            final int location = Usage.uvAttributeLocation(i);
            if (location < 0) {
                // Units beyond 3 have no attribute slot in the fixed-function pipeline, so the data
                // cannot be sourced at all. Skipping is deliberate and loud: the fragment stage's
                // glsm_TexCoord<i> input is left without a matching output, so the program fails
                // to link instead of silently sampling a constant texel (issue #175's failure mode).
                LOGGER.warn(
                    "Passthrough vertex shader requested glsm_TexCoord{} but only legacy texture units 0..3 have a UV attribute slot; skipping it, so the program will fail to link rather than sample wrong coordinates",
                    i);
                continue;
            }
            sb.append("layout(location = ").append(location).append(") in vec4 a_TexCoord").append(i).append(";\n");
            varyings.append("out vec4 glsm_TexCoord").append(i).append(";\n");
            assignments.append("  glsm_TexCoord").append(i).append(" = a_TexCoord").append(i).append(";\n");
        }

        if (fragmentSource.contains("glsm_FogFragCoord")
                && FRAG_IN_FOGCOORD.matcher(fragmentSource).find()) {
            varyings.append("out float glsm_FogFragCoord;\n");
            assignments.append("  glsm_FogFragCoord = abs((glsm_ModelViewMatrix * a_Position).z);\n");
        }

        sb.append(varyings);
        sb.append("\nvoid main() {\n");
        sb.append("  gl_Position = glsm_ProjectionMatrix * glsm_ModelViewMatrix * a_Position;\n");
        sb.append(assignments);
        sb.append("}\n");

        return sb.toString();
    }

    /** Raises a #version directive to at least 330 core, dropping the 'compatibility' profile. */
    private static String fixupVersion(String source) {
        final int[] directive = versionDirective(source);
        if (directive == null) {
            return "#version 330 core\n" + source;
        }
        final int version = declaredVersion(source, directive);
        if (version >= 330 && hasCoreProfile(source, directive)) {
            return source;
        }
        final int targetVersion = Math.max(version, 330);
        // Splice at the match bounds, as replaceFirst did; the replacement
        // holds no group reference or escape for it to interpret.
        return source.substring(0, directive[0]) + "#version " + targetVersion + " core"
            + source.substring(directive[1]);
    }
}
