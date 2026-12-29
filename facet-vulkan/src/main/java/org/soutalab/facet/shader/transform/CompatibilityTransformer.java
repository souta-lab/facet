package org.soutalab.facet.shader.transform;

import org.soutalab.facet.shader.model.ShaderType;
import org.soutalab.facet.shader.transform.parameter.Parameters;
import org.antlr.v4.runtime.tree.ParseTree;
import org.taumc.glsl.ShaderPrinter;
import org.taumc.glsl.Transformer;
import org.taumc.glsl.grammar.GLSLLexer;
import org.taumc.glsl.grammar.GLSLParser;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class CompatibilityTransformer {

    private static final ShaderType[] pipeline = {ShaderType.VERTEX, ShaderType.GEOMETRY, ShaderType.FRAGMENT};

    private static final Pattern CLOUD_RGB_SKYHOLE = Pattern.compile(
        "VolumetricClouds\\.rgb\\s*\\*=\\s*1\\.0\\s*-\\s*skyhole\\s*;"
    );
    private static final Pattern CLOUD_ALPHA_SKYHOLE = Pattern.compile(
        "VolumetricClouds\\.a\\s*=\\s*mix\\s*\\(\\s*VolumetricClouds\\.a\\s*,\\s*1\\.0\\s*,\\s*skyhole\\s*\\)\\s*;"
    );
    private static final Pattern SKY_COLOR_SKYHOLE = Pattern.compile(
        "isSky\\s*\\?\\s*skyhole\\s*\\*\\s*caveDetection\\s*\\*\\s*caveFactor\\s*:\\s*0\\.0"
    );
    private static final Pattern VLC_REFERENCE_DISTANCE = Pattern.compile(
        "float\\s+lViewPosM\\s*=\\s*length\\s*\\(\\s*(viewPos|FragPosition)\\s*\\)\\s*<\\s*maxdist"
            + "\\s*\\?\\s*length\\s*\\(\\s*(?:viewPos|FragPosition)\\s*\\)\\s*-\\s*1\\.0\\s*:\\s*100000000\\.0\\s*;"
    );
    private static final Pattern DEPTHTEX0_DECLARATION = Pattern.compile(
        "uniform\\s+sampler2D\\s+depthtex0"
    );
    private static final Pattern DEPTHTEX1_DECLARATION = Pattern.compile(
        "uniform\\s+sampler2D\\s+depthtex1"
    );
    private static final Pattern DEPTHTEX1_USAGE = Pattern.compile(
        "texelFetch(?:2D)?\\s*\\(\\s*depthtex1"
    );
    private static final Pattern DH_DEPTHTEX_DECLARATION = Pattern.compile(
        "uniform\\s+sampler2D\\s+dhDepthTex"
    );
    private static final Pattern DH_DEPTHTEX_USAGE = Pattern.compile(
        "texelFetch(?:2D)?\\s*\\(\\s*(?:dhVoxyDepthTex|dhDepthTex)"
    );
    private static final Pattern DH_DEPTHTEX1_DECLARATION = Pattern.compile(
        "uniform\\s+sampler2D\\s+dhDepthTex1"
    );
    private static final Pattern DH_DEPTHTEX1_USAGE = Pattern.compile(
        "texelFetch(?:2D)?\\s*\\(\\s*(?:dhVoxyDepthTex1|dhDepthTex1)"
    );
    private static final Pattern VERSION_DIRECTIVE = Pattern.compile(
        "(?m)^\\s*#version\\s+\\d+(?:\\s+\\w+)?"
    );
    private static final Pattern CLOUD_MOVEMENT_TIME = Pattern.compile(
        "float\\s+cloud_movement\\s*=\\s*\\(\\s*(?:worldTime|worldTimeSmooth)"
            + "\\s*\\+\\s*mod\\s*\\(\\s*worldDay\\s*,\\s*100\\s*\\)\\s*\\*\\s*24000(?:\\.0)?"
            + "\\s*\\)\\s*/\\s*24(?:\\.0)?\\s*\\*\\s*Cloud_Speed\\s*;"
    );
    private static final String CLOUD_MOVEMENT_TIME_REPLACEMENT =
        "float cloud_movement = (iris_worldTimeSmooth + mod(worldDay,100)*24000.0) / 24.0 * Cloud_Speed;";

    // The caller already found the first match (and read its groups), so
    // splice the replacement in from that match onward instead of
    // Matcher.replaceAll resetting the matcher and rescanning the whole
    // fragment from the start to land on the same first match again.
    // Every later match gets the same replacement, exactly as the old
    // replaceAll applied it, and the replacement is inserted literally:
    // neither caller's replacement holds a group reference or escape for
    // appendReplacement to interpret (the reference-distance form already
    // used the literal function overload). Both patterns require literal
    // text, so no match is empty and the scan always advances. Text
    // outside the matches is copied once into one presized builder.
    private static String replaceFromFoundMatch(Matcher matcher, String source,
            String replacement) {
        StringBuilder patched = new StringBuilder(source.length() + replacement.length());
        int copied = 0;
        do {
            patched.append(source, copied, matcher.start()).append(replacement);
            copied = matcher.end();
        } while (matcher.find());
        return patched.append(source, copied, source.length()).toString();
    }

    static String patchCaveSkyholeClouds(String fragment) {
        // Every neutralization pattern requires the literal "skyhole", so its
        // absence proves none of the three scans can match; skip them (and the
        // copies replaceAll makes) on the common fragment that never mentions it.
        if (!fragment.contains("skyhole")) {
            return fragment;
        }
        // Neutralize each skyhole factor in turn: rgb scale, alpha mix, sky
        // color term. The cloud patterns both start with the literal
        // "VolumetricClouds" and the sky-color pattern starts with "isSky",
        // so no match can begin before that anchor's first occurrence: a
        // fragment mentioning skyhole without an anchor skips that regex
        // scan entirely, and with one the matcher only scans from the anchor
        // onward instead of replaceAll scanning and copying the whole
        // fragment even when nothing matches. The patterns hold no boundary
        // anchors or lookaround, so the region cannot change a ruling, and
        // a fragment no pattern matches comes back as the same instance.
        String patched = fragment;
        int cloudsAt = patched.indexOf("VolumetricClouds");
        if (cloudsAt >= 0) {
            Matcher rgbMatcher = CLOUD_RGB_SKYHOLE.matcher(patched);
            rgbMatcher.region(cloudsAt, patched.length());
            if (rgbMatcher.find()) {
                patched = replaceFromFoundMatch(rgbMatcher, patched,
                    "VolumetricClouds.rgb *= 1.0;");
                cloudsAt = patched.indexOf("VolumetricClouds");
            }
            Matcher alphaMatcher = CLOUD_ALPHA_SKYHOLE.matcher(patched);
            alphaMatcher.region(cloudsAt, patched.length());
            if (alphaMatcher.find()) {
                patched = replaceFromFoundMatch(alphaMatcher, patched,
                    "VolumetricClouds.a = mix(VolumetricClouds.a, 1.0, 0.0);");
            }
        }
        int skyAt = patched.indexOf("isSky");
        if (skyAt >= 0) {
            Matcher skyMatcher = SKY_COLOR_SKYHOLE.matcher(patched);
            skyMatcher.region(skyAt, patched.length());
            if (skyMatcher.find()) {
                patched = replaceFromFoundMatch(skyMatcher, patched, "isSky ? 0.0 : 0.0");
            }
        }
        return patched;
    }

    static String patchVolumetricCloudReferenceDistance(String fragment) {
        // The reference-distance pattern requires the literal "lViewPosM", so
        // its absence proves the scan cannot match; skip it on the common
        // fragment that never mentions it.
        if (!fragment.contains("lViewPosM")) {
            return fragment;
        }
        Matcher referenceMatcher = VLC_REFERENCE_DISTANCE.matcher(fragment);
        if (!referenceMatcher.find()) {
            return fragment;
        }

        String position = referenceMatcher.group(1);
        String replacement;
        // The declaration pattern requires the literal "depthtex0", so its
        // absence proves the scan cannot match.
        if (fragment.contains("depthtex0")
                && DEPTHTEX0_DECLARATION.matcher(fragment).find()) {
            // Fold in every auxiliary depth sampler the fragment both
            // declares and fetches. Each declaration pattern requires the
            // sampler's own name as a literal, so a fragment that never
            // mentions that name skips both of its regex scans; when the
            // name is present the original patterns still decide, in the
            // original order.
            final StringBuilder depthSamples = new StringBuilder();
            appendAuxiliaryDepthSample(depthSamples, fragment,
                DEPTHTEX1_DECLARATION, DEPTHTEX1_USAGE, "depthtex1");
            appendAuxiliaryDepthSample(depthSamples, fragment,
                DH_DEPTHTEX_DECLARATION, DH_DEPTHTEX_USAGE, "dhDepthTex");
            appendAuxiliaryDepthSample(depthSamples, fragment,
                DH_DEPTHTEX1_DECLARATION, DH_DEPTHTEX1_USAGE, "dhDepthTex1");
            String depthReplacement = """
                float lViewPosM = length(%s) < maxdist ? length(%s) - 1.0 : 100000000.0;
                ivec2 _irisCloudTexel = ivec2(floor(gl_FragCoord.xy) * 2.0 + 0.5);
                float _irisCloudDepth = texelFetch(depthtex0, _irisCloudTexel, 0).x;
                """ + depthSamples + """
                if (_irisCloudDepth < 1.0 - 1e-5) {
                    lViewPosM = length(%s) - 1.0;
                } else if (length(%s) >= far - 1.0) {
                    lViewPosM = 100000000.0;
                }
                """;
            replacement = depthReplacement.formatted(position, position, position, position);
        } else {
            replacement = """
                float lViewPosM = length(%s) >= far - 1.0 ? 100000000.0
                    : length(%s) < maxdist ? length(%s) - 1.0 : 100000000.0;
                """.formatted(position, position, position);
        }
        return replaceFromFoundMatch(referenceMatcher, fragment, replacement);
    }

    private static void appendAuxiliaryDepthSample(StringBuilder depthSamples, String fragment,
            Pattern declaration, Pattern usage, String name) {
        if (fragment.contains(name)
                && declaration.matcher(fragment).find()
                && usage.matcher(fragment).find()) {
            depthSamples.append("_irisCloudDepth = min(_irisCloudDepth, texelFetch(")
                .append(name).append(", _irisCloudTexel, 0).x);\n");
        }
    }

    static String patchCloudMovementTime(String fragment) {
        // The cloud-movement pattern requires the literal "cloud_movement",
        // so its absence proves the scan cannot match; skip it on the common
        // fragment that never mentions it.
        if (!fragment.contains("cloud_movement")) {
            return fragment;
        }
        Matcher cloudMatcher = CLOUD_MOVEMENT_TIME.matcher(fragment);
        if (!cloudMatcher.find()) {
            return fragment;
        }

        String patched = replaceFromFoundMatch(cloudMatcher, fragment,
            CLOUD_MOVEMENT_TIME_REPLACEMENT);
        if (patched.contains("uniform float iris_worldTimeSmooth;")) {
            return patched;
        }

        Matcher versionMatcher = VERSION_DIRECTIVE.matcher(patched);
        if (versionMatcher.find()) {
            // BH20-C3: the uniform must land after the whole header block, not
            // immediately after #version. The re-parse in ShaderTransformer
            // reads the header (version + hoisted #extension lines) into pre();
            // a declaration in between ends the header scan there and the
            // extensions fall out of pre(), so shaders that need them fail to
            // compile - and with no per-program catch, the whole pack fails.
            int insertAt = headerBlockEnd(patched, versionMatcher.end());
            String prefix = patched.substring(0, insertAt);
            String rest = patched.substring(insertAt);
            if (prefix.endsWith("\n")) {
                return prefix + "uniform float iris_worldTimeSmooth;\n" + rest;
            }
            return prefix + "\nuniform float iris_worldTimeSmooth;" + rest;
        }

        return "uniform float iris_worldTimeSmooth;\n" + patched;
    }

    /**
     * The offset at which the leading header block ends: the #version line
     * plus any following blank lines, line comments and #extension directives
     * (the shape JCPP preprocessing emits - version first, hoisted extensions
     * directly below it). Returns the end of the last header line, or the
     * start of the first non-header line when that line directly follows
     * #version.
     */
    private static int headerBlockEnd(String source, int versionEnd) {
        int firstBreak = source.indexOf('\n', versionEnd);
        if (firstBreak < 0) {
            return source.length();
        }
        int insertAt = firstBreak + 1;
        int lineStart = insertAt;
        while (lineStart < source.length()) {
            int lineEnd = source.indexOf('\n', lineStart);
            if (lineEnd < 0) {
                lineEnd = source.length();
            }
            if (!isHeaderLine(source, lineStart, lineEnd)) {
                break;
            }
            insertAt = lineEnd;
            lineStart = lineEnd + 1;
        }
        return insertAt;
    }

    // A header line is blank, a line comment or an #extension directive
    // once ASCII whitespace is trimmed from both ends. GLSL whitespace is
    // ASCII: String.trim also strips every control at or below space,
    // which would let a control-padded #extension, comment or blank line
    // extend the header block as canonical while an em-space pad ends it.
    // The bounds are scanned in place in the source; no line copy is cut.
    private static boolean isHeaderLine(String source, int lineStart, int lineEnd) {
        int start = lineStart;
        int end = lineEnd;
        while (start < end && isAsciiWhitespace(source.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(source.charAt(end - 1))) {
            end--;
        }
        if (start >= end) {
            return true;
        }
        if (end - start >= 2 && source.charAt(start) == '/' && source.charAt(start + 1) == '/') {
            return true;
        }
        return end - start >= "#extension".length()
            && source.regionMatches(start, "#extension", 0, "#extension".length());
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0B || c == '\f';
    }

    public static void transformEach(Transformer transformer, Parameters parameters) {
        // Sildur's packs wave water through fract(worldpos.y + 0.001); the finer
        // step produces visible banding under Facet's pipeline, so widen it.
        // (Workaround carried over from the Iris lineage; the pack-side fix
        // belongs upstream, see IrisShaders/Iris#509.)
        if (parameters.type == ShaderType.VERTEX) {
            transformer.replaceExpression("fract(worldpos.y + 0.001)", "fract(worldpos.y + 0.01)");
        }

        // A const local cannot be initialized from a const parameter: parameters
        // are immutable, not constant expressions, and drivers disagree on
        // whether the initialization is legal. Strip the qualifier from such
        // declarations, and from later declarations that reuse the same names.
        transformer.removeUnusedFunctions();
        transformer.removeConstAssignment();
    }

    // Cross-stage pass: a varying read in a later stage whose previous stage
    // never declared the matching output gets the output synthesized (and
    // default-initialized) in the previous stage. Array-typed varyings only
    // occur as geometry inputs, whose vertex-side form is a scalar anyway, so
    // they are skipped here.
    public static void transformGrouped(Map<PatchShaderType, Transformer> trees, Parameters parameters) {
        ShaderType previousStage = null;
        for (ShaderType stage : pipeline) {
            PatchShaderType[] stagePatches = PatchShaderType.fromGlShaderType(stage);
            if (!anyPresent(trees, stagePatches)) {
                continue;
            }
            if (previousStage == null) {
                previousStage = stage;
                continue;
            }
            Transformer previousTree = trees.get(PatchShaderType.fromGlShaderType(previousStage)[0]);
            Map<String, GLSLParser.Single_declarationContext> outputs =
                previousTree.findQualifiers(GLSLLexer.OUT);
            for (PatchShaderType patch : stagePatches) {
                Transformer currentTree = trees.get(patch);
                if (currentTree != null) {
                    reconcileInputs(previousTree, currentTree, outputs);
                }
            }
            previousStage = stage;
        }
    }

    private static boolean anyPresent(Map<PatchShaderType, Transformer> trees, PatchShaderType[] patches) {
        for (PatchShaderType patch : patches) {
            if (trees.get(patch) != null) {
                return true;
            }
        }
        return false;
    }

    private static void reconcileInputs(Transformer previousTree, Transformer currentTree,
            Map<String, GLSLParser.Single_declarationContext> outputs) {
        Map<String, GLSLParser.Single_declarationContext> inputs = currentTree.findQualifiers(GLSLLexer.IN);
        for (Map.Entry<String, GLSLParser.Single_declarationContext> input : inputs.entrySet()) {
            String name = input.getKey();
            if (name.startsWith("gl_")) {
                continue;
            }
            GLSLParser.Single_declarationContext declaredOut = outputs.get(name);
            if (declaredOut == null) {
                synthesizeOutput(previousTree, currentTree, input.getValue(), name);
            } else if (!isArrayTyped(declaredOut) && sameBaseType(declaredOut, input.getValue())) {
                initializeIfUnassigned(previousTree, input.getValue(), name);
            }
        }
    }

    private static void synthesizeOutput(Transformer previousTree, Transformer currentTree,
            GLSLParser.Single_declarationContext inputDecl, String name) {
        if (!currentTree.containsCall(name)) {
            return;
        }
        String declaration = ShaderPrinter.getFormattedShader(inputDecl.fully_specified_type())
            + " " + name + ";";
        previousTree.injectVariable(inQualifierToOut(declaration));
        initializeIfUnassigned(previousTree, inputDecl, name);
    }

    /**
     * The synthesized declaration with its first standalone {@code in}
     * qualifier rewritten to {@code out}, exactly as
     * {@code replaceFirst("\\bin\\b", "out")} ruled, without recompiling
     * that regex for every synthesized output. A candidate {@code in}
     * flanked by ASCII word characters ({@code [A-Za-z0-9_]}) is not
     * standalone and the scan moves on; a non-ASCII neighbour hands the
     * whole declaration back to the regex, whose word-boundary ruling
     * for combining marks is not the ASCII one. Pure, so the contract
     * test judges it without a shader tree.
     */
    static String inQualifierToOut(String declaration) {
        for (int i = declaration.indexOf("in"); i >= 0; i = declaration.indexOf("in", i + 1)) {
            boolean beforeOk;
            if (i == 0) {
                beforeOk = true;
            } else {
                char before = declaration.charAt(i - 1);
                if (before >= 128) {
                    return declaration.replaceFirst("\\bin\\b", "out");
                }
                beforeOk = !isAsciiWord(before);
            }
            boolean afterOk;
            if (i + 2 == declaration.length()) {
                afterOk = true;
            } else {
                char after = declaration.charAt(i + 2);
                if (after >= 128) {
                    return declaration.replaceFirst("\\bin\\b", "out");
                }
                afterOk = !isAsciiWord(after);
            }
            if (beforeOk && afterOk) {
                return declaration.substring(0, i) + "out" + declaration.substring(i + 2);
            }
        }
        return declaration;
    }

    private static boolean isAsciiWord(char c) {
        return c == '_' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    private static void initializeIfUnassigned(Transformer tree,
            GLSLParser.Single_declarationContext decl, String name) {
        if (!tree.hasAssigment(name)) {
            tree.initialize(decl, name);
        }
    }

    private static boolean isArrayTyped(GLSLParser.Single_declarationContext decl) {
        return decl.fully_specified_type().type_specifier().array_specifier() != null;
    }

    private static boolean sameBaseType(GLSLParser.Single_declarationContext a,
            GLSLParser.Single_declarationContext b) {
        ParseTree aType = a.fully_specified_type().type_specifier().type_specifier_nonarray().children.get(0);
        ParseTree bType = b.fully_specified_type().type_specifier().type_specifier_nonarray().children.get(0);
        return aType.getText().equals(bType.getText());
    }
}
