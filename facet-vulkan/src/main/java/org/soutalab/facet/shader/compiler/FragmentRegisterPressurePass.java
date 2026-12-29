package org.soutalab.facet.shader.compiler;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Semantic-preserving GLSL 450 structural pass for high-register-pressure fragment shaders.
 *
 * <p>Large shaderpack fragment shaders (such as Complementary {@code gbuffers_water}) commonly
 * declare 100+ mutable top-level globals initialized from uniforms and math expressions.
 * {@code glslang} lowers those initializers into the entry block of {@code main()}, keeping
 * dozens of derived scalars/vectors live across the entire shader body and exhausting GRF
 * registers on narrow-register GPUs (e.g., Intel UHD 630 ANV SIMD8 128 GRF).
 *
 * <p>When a fragment shader exceeds the structural global-initializer pressure threshold
 * ({@link #DEFAULT_MIN_RO_GLOBALS}), this pass applies two pack-agnostic, semantic-preserving
 * transformations:
 * <ol>
 *   <li><b>Read-only initialized global sinking</b>: top-level mutable globals that are never
 *       reassigned, never passed to {@code out}/{@code inout} parameters, have pure
 *       control-flow-independent initializers (no texture/derivative/image/atomic ops and no
 *       dependency on any mutated global), and are not shadowed by parameters or locals are
 *       rewritten into zero-argument helper functions {@code facet_rg_<name>()} evaluated at
 *       each use site instead of hoisted to {@code main()} entry.</li>
 *   <li><b>Branch-nested texture-loop unroll guard</b>: {@code for}/{@code while} loops nested
 *       inside conditional branches whose bodies contain texture fetches are annotated with
 *       {@code [[dont_unroll]]} ({@code GL_EXT_control_flow_attributes}) to prevent NIR from
 *       unrolling cold multi-sample loops and amplifying peak live registers across the main
 *       shader body.</li>
 * </ol>
 */
public final class FragmentRegisterPressurePass {

    /** Minimum count of eligible read-only initialized globals required to activate the pass. */
    public static final int DEFAULT_MIN_RO_GLOBALS = 64;

    /**
     * Upper bound on transitive helper-inlining expansion weight for a single sunk global.
     * Without this cap, chained read-only globals (e.g. Complementary {@code gbuffers_water}
     * atmospheric/lighting DAGs where each global references 2-4 earlier globals) expand
     * exponentially ($2^N$) during {@code shaderc -O} function inlining, spiking compile time
     * past 30 s and native RSS past 5 GB (OOM exit 137). Leaving any node whose transitive
     * weight would exceed this cap as a plain global breaks the DAG into bounded trees while
     * still sinking leaf and shallow globals.
     */
    static final int MAX_EXPANSION_WEIGHT = 8;

    private static final int MIN_BRANCH_LOOP_BODY_LINES = 5;
    private static final String CFA_EXTENSION = "#extension GL_EXT_control_flow_attributes : enable";
    private static final String HELPER_PREFIX = "facet_rg_";

    private static final Set<String> SUPPORTED_TYPES = Set.of(
            "float", "int", "uint", "bool",
            "vec2", "vec3", "vec4",
            "ivec2", "ivec3", "ivec4",
            "uvec2", "uvec3", "uvec4",
            "bvec2", "bvec3", "bvec4",
            "mat2", "mat3", "mat4",
            "mat2x2", "mat2x3", "mat2x4",
            "mat3x2", "mat3x3", "mat3x4",
            "mat4x2", "mat4x3", "mat4x4"
    );

    private static final Pattern TOP_LEVEL_INIT_DECL = Pattern.compile(
            "^((?:highp|mediump|lowp)\\s+)?([A-Za-z_]\\w*)\\s+([A-Za-z_]\\w*)\\s*=\\s*(.+);$");

    private static final Pattern TOP_LEVEL_ANY_DECL = Pattern.compile(
            "^((?:highp|mediump|lowp)\\s+)?([A-Za-z_]\\w*)\\s+([A-Za-z_]\\w*)\\b.*$");

    private static final Pattern IMPURE_EXPR = Pattern.compile(
            "\\b(dFdx|dFdy|dFdxCoarse|dFdyCoarse|dFdxFine|dFdyFine|fwidth|fwidthCoarse|fwidthFine"
                    + "|texture|textureLod|textureGrad|textureProj|textureProjLod|textureProjGrad"
                    + "|textureOffset|textureLodOffset|textureGradOffset|textureGather|texture2D"
                    + "|texelFetch|texelFetchOffset|imageLoad|imageStore|imageAtomic\\w*"
                    + "|atomic\\w*|discard|barrier|memoryBarrier\\w*)\\s*\\(");

    private static final Pattern TEXTURE_CALL = Pattern.compile(
            "\\b(texture|textureLod|textureGrad|textureProj|textureOffset|texelFetch|texture2D)\\s*\\(");

    private static final Pattern FUNC_HEADER = Pattern.compile(
            "^\\s*(?:(?:highp|mediump|lowp)\\s+)?[A-Za-z_]\\w*\\s+([A-Za-z_]\\w*)\\s*\\(([^)]*)\\)\\s*\\{?");

    private static final Pattern LOOP_START = Pattern.compile("^([ \\t]*)(for|while)\\s*\\(");

    private static final List<String> SKIP_PREFIXES = List.of(
            "#", "//", "/*", "const ", "uniform ", "in ", "out ", "inout ", "layout",
            "struct ", "flat ", "noperspective ", "smooth ", "centroid ", "sample ",
            "invariant ", "precise ", "patch ", "buffer ", "shared ", "return ", "else ");

    private FragmentRegisterPressurePass() {
    }

    /**
     * Applies the register-pressure structural pass to Vulkan GLSL 450 fragment shader source
     * using {@link #DEFAULT_MIN_RO_GLOBALS}.
     */
    public static String apply(String fragmentGlsl) {
        return apply(fragmentGlsl, DEFAULT_MIN_RO_GLOBALS);
    }

    /**
     * Applies the register-pressure structural pass with a caller-specified threshold on the
     * number of eligible read-only initialized globals.
     */
    public static String apply(String fragmentGlsl, int minRoGlobalsThreshold) {
        if (fragmentGlsl == null || fragmentGlsl.isEmpty()) {
            return fragmentGlsl;
        }
        String[] lines = splitLines(fragmentGlsl);
        String[] codeLines = stripCommentsPerLine(lines);

        // 1. Discover top-level mutable globals and out/inout function parameters.
        Set<String> outInoutFuncs = findFunctionsWithOutOrInoutParams(codeLines);
        Map<String, Integer> topLevelGlobalDeclLine = new HashMap<>();
        List<CandidateGlobal> rawCandidates = new ArrayList<>();

        int depth = 0;
        for (int i = 0; i < lines.length; i++) {
            String trimmed = asciiTrim(codeLines[i]);
            if (depth == 0 && !trimmed.isEmpty() && !startsWithAny(trimmed, SKIP_PREFIXES)) {
                if (trimmed.endsWith(";") && !trimmed.contains("{") && !trimmed.contains("}")) {
                    Matcher anyM = TOP_LEVEL_ANY_DECL.matcher(trimmed);
                    if (anyM.matches() && SUPPORTED_TYPES.contains(anyM.group(2))) {
                        String body = trimmed.substring(0, trimmed.length() - 1);
                        List<String> parts = splitTopLevelCommas(body);
                        if (parts.size() > 1) {
                            // Record all names from multi-declarator as top-level globals (not candidates).
                            for (int p = 0; p < parts.size(); p++) {
                                String part = asciiTrim(parts.get(p));
                                String nm = p == 0 ? anyM.group(3) : leadingIdentifier(part);
                                if (nm != null) {
                                    topLevelGlobalDeclLine.putIfAbsent(nm, i);
                                }
                            }
                        } else {
                            topLevelGlobalDeclLine.putIfAbsent(anyM.group(3), i);
                            Matcher initM = TOP_LEVEL_INIT_DECL.matcher(trimmed);
                            if (initM.matches()) {
                                String qual = initM.group(1) != null ? initM.group(1) : "";
                                String type = initM.group(2);
                                String name = initM.group(3);
                                String expr = asciiTrim(initM.group(4));
                                if (SUPPORTED_TYPES.contains(type) && !expr.isEmpty()) {
                                    rawCandidates.add(new CandidateGlobal(i, qual + type, name, expr));
                                }
                            }
                        }
                    }
                }
            }
            depth += braceDelta(codeLines[i]);
        }

        if (rawCandidates.isEmpty()) {
            return fragmentGlsl;
        }

        // 2. Identify which top-level mutable globals are mutated anywhere in the shader.
        Set<String> mutatedGlobals = new HashSet<>();
        for (Map.Entry<String, Integer> entry : topLevelGlobalDeclLine.entrySet()) {
            if (isMutatedAnywhere(codeLines, entry.getKey(), entry.getValue(), outInoutFuncs)) {
                mutatedGlobals.add(entry.getKey());
            }
        }

        // 3. Filter candidates with strict semantic-preservation guards.
        Map<Integer, CandidateGlobal> eligibleByLine = new LinkedHashMap<>();
        for (CandidateGlobal cand : rawCandidates) {
            if (mutatedGlobals.contains(cand.name)) {
                continue;
            }
            if (IMPURE_EXPR.matcher(cand.expr).find()) {
                continue;
            }
            if (referencesAny(cand.expr, mutatedGlobals)) {
                continue;
            }
            if (isUsedBeforeLine(codeLines, cand.name, cand.lineIndex)) {
                continue;
            }
            if (isShadowedOrFunctionName(codeLines, cand.name, cand.lineIndex)) {
                continue;
            }
            // Step 2 already ruled mutation for every recorded top-level
            // global, and the mutatedGlobals check above skips a mutated
            // candidate, so re-running isMutatedAnywhere here only repeats
            // a full line scan plus a fresh name-pattern compile per
            // surviving candidate (100+ in the large packs this pass
            // targets) to re-derive the same false. The recheck stays
            // only when this candidate's declaration line is not the line
            // step 2 recorded for its name (a duplicate declaration),
            // where the two calls would skip different lines.
            Integer recordedDeclLine = topLevelGlobalDeclLine.get(cand.name);
            if ((recordedDeclLine == null || recordedDeclLine != cand.lineIndex)
                    && isMutatedAnywhere(codeLines, cand.name, cand.lineIndex, outInoutFuncs)) {
                continue;
            }
            eligibleByLine.put(cand.lineIndex, cand);
        }

        if (eligibleByLine.size() < minRoGlobalsThreshold) {
            return fragmentGlsl;
        }

        // 4. Rewrite eligible read-only globals into 0-arg helper functions, capping
        //    transitive expansion weight to prevent exponential shaderc -O inlining blowup.
        String[] rewrittenLines = new String[lines.length];
        Map<String, String> activeReplacements = new HashMap<>();
        Map<String, Integer> sunkWeights = new HashMap<>();
        for (int i = 0; i < lines.length; i++) {
            CandidateGlobal cand = eligibleByLine.get(i);
            if (cand != null) {
                int weight = computeExpansionWeight(cand.expr, sunkWeights);
                if (weight <= MAX_EXPANSION_WEIGHT) {
                    String expr = replaceIdentifiersInCode(cand.expr, activeReplacements);
                    rewrittenLines[i] = cand.fullType + " " + HELPER_PREFIX + cand.name
                            + "() { return " + expr + "; }";
                    activeReplacements.put(cand.name, HELPER_PREFIX + cand.name + "()");
                    sunkWeights.put(cand.name, weight);
                } else if (!activeReplacements.isEmpty()) {
                    // Keep as a plain global to break exponential DAG fan-out; still rewrite
                    // references to earlier sunk helpers in its initializer.
                    rewrittenLines[i] = replaceIdentifiersPreservingComments(lines[i], activeReplacements);
                } else {
                    rewrittenLines[i] = lines[i];
                }
            } else if (!activeReplacements.isEmpty()) {
                rewrittenLines[i] = replaceIdentifiersPreservingComments(lines[i], activeReplacements);
            } else {
                rewrittenLines[i] = lines[i];
            }
        }

        // 5. Annotate branch-nested texture-fetching loops with [[dont_unroll]].
        // Hand the rewritten lines straight over: joining them only for
        // annotate to re-split the same text was a full extra pass.
        return annotateBranchTextureLoops(rewrittenLines);
    }

    /**
     * Adds {@code [[dont_unroll]]} to {@code for}/{@code while} loops nested inside a conditional
     * branch (brace depth &gt;= 2) whose body spans at least {@link #MIN_BRANCH_LOOP_BODY_LINES}
     * lines and performs a texture fetch.
     */
    static String annotateBranchTextureLoops(String glsl) {
        return annotateBranchTextureLoops(splitLines(glsl), glsl);
    }

    static String annotateBranchTextureLoops(String[] lines) {
        return annotateBranchTextureLoops(lines, null);
    }

    private static String annotateBranchTextureLoops(String[] lines, String original) {
        String[] codeLines = stripCommentsPerLine(lines);
        List<Integer> markedIndices = new ArrayList<>();

        int depth = 0;
        for (int i = 0; i < lines.length; i++) {
            String trimmed = asciiTrim(codeLines[i]);
            if (depth >= 2 && LOOP_START.matcher(codeLines[i]).find()
                    && !trimmed.contains("dont_unroll") && !trimmed.contains("unroll")) {
                int bdepth = 0;
                boolean foundOpen = false;
                StringBuilder body = new StringBuilder();
                int bodyLines = 0;
                for (int j = i; j < Math.min(lines.length, i + 120); j++) {
                    body.append(codeLines[j]).append('\n');
                    bodyLines++;
                    if (codeLines[j].indexOf('{') >= 0) {
                        foundOpen = true;
                    }
                    bdepth += braceDelta(codeLines[j]);
                    if (foundOpen && bdepth == 0) {
                        break;
                    }
                }
                if (foundOpen && bdepth == 0
                        && bodyLines >= MIN_BRANCH_LOOP_BODY_LINES
                        && TEXTURE_CALL.matcher(body).find()) {
                    markedIndices.add(i);
                }
            }
            depth += braceDelta(codeLines[i]);
        }

        if (markedIndices.isEmpty()) {
            // The String form keeps returning its input identity; the array
            // form (from apply) has no input string, so it joins once here.
            return original != null ? original : String.join("\n", lines);
        }

        for (int idx : markedIndices) {
            lines[idx] = annotateLoopStart(lines[idx]);
        }
        return ensureCfaExtension(lines);
    }

    /**
     * Splices {@code [[dont_unroll]]} into a marked loop line in place,
     * exactly as {@code LOOP_START.matcher(line).replaceFirst(
     * "$1[[dont_unroll]] $2 (")} did, without allocating a matcher and
     * its replacement buffer per marked loop. The pattern is anchored
     * and its parts are disjoint (space/tab indent, {@code for} or
     * {@code while}, ASCII-whitespace gap, {@code (}), so the scan
     * lands on the same match the regex would, including no match: a
     * line marked from its comment-stripped form whose original text
     * starts with a comment (or anything else before the keyword)
     * still returns unchanged, and a keyword with no following
     * {@code (} after ASCII whitespace is left alone. The gap the
     * pattern's {@code \s} consumed is replaced by the single space
     * before {@code (}, as the replacement string did.
     */
    static String annotateLoopStart(String line) {
        int length = line.length();
        int indentEnd = 0;
        while (indentEnd < length
                && (line.charAt(indentEnd) == ' ' || line.charAt(indentEnd) == '\t')) {
            indentEnd++;
        }
        int keywordEnd;
        if (line.startsWith("for", indentEnd)) {
            keywordEnd = indentEnd + 3;
        } else if (line.startsWith("while", indentEnd)) {
            keywordEnd = indentEnd + 5;
        } else {
            return line;
        }
        int paren = keywordEnd;
        while (paren < length && isAsciiWhitespace(line.charAt(paren))) {
            paren++;
        }
        if (paren >= length || line.charAt(paren) != '(') {
            return line;
        }
        return line.substring(0, indentEnd) + "[[dont_unroll]] "
                + line.substring(indentEnd, keywordEnd) + " ("
                + line.substring(paren + 1);
    }

    private static String ensureCfaExtension(String[] lines) {
        for (String line : lines) {
            if (line.contains("GL_EXT_control_flow_attributes")) {
                return String.join("\n", lines);
            }
        }
        StringBuilder sb = new StringBuilder();
        boolean inserted = false;
        for (int i = 0; i < lines.length; i++) {
            sb.append(lines[i]);
            if (i + 1 < lines.length) {
                sb.append('\n');
            }
            if (!inserted && asciiTrim(lines[i]).startsWith("#version")) {
                sb.append(CFA_EXTENSION).append('\n');
                inserted = true;
            }
        }
        return sb.toString();
    }

    private static Set<String> findFunctionsWithOutOrInoutParams(String[] codeLines) {
        Set<String> result = new HashSet<>();
        int depth = 0;
        for (String line : codeLines) {
            if (depth == 0) {
                Matcher m = FUNC_HEADER.matcher(line);
                if (m.find()) {
                    String params = m.group(2);
                    if (params.contains("out ") || params.contains("inout ")) {
                        result.add(m.group(1));
                    }
                }
            }
            depth += braceDelta(line);
        }
        return result;
    }

    private static boolean isMutatedAnywhere(
            String[] codeLines, String name, int declLine, Set<String> outInoutFuncs) {
        // The mutation pattern is compiled lazily on the first line that
        // contains the name: a global mentioned on no other line (the
        // contains check below already skips every such line, and neither
        // the pattern nor the out/inout check can fire without the name)
        // used to pay a full Pattern.compile of this text per recorded
        // top-level global in the sweep. When a line does contain the
        // name, the pattern text and the ruling are exactly as before.
        Pattern mutPat = null;
        for (int i = 0; i < codeLines.length; i++) {
            if (i == declLine) {
                continue;
            }
            String line = codeLines[i];
            if (!line.contains(name)) {
                continue;
            }
            if (mutPat == null) {
                String quoted = Pattern.quote(name);
                // Assignment (including compound and swizzle/index target) or ++/--
                mutPat = Pattern.compile(
                        "(?<!\\.)\\b" + quoted + "(?:\\.[xyzwrgba]+|\\[[^\\]]*\\])?\\s*(?:[+\\-*/%&|^]?=(?!=)|<<=|>>=|\\+\\+|--)"
                                + "|(?:\\+\\+|--)\\s*\\b" + quoted + "\\b");
            }
            if (mutPat.matcher(line).find()) {
                return true;
            }
            // Conservatively reject if passed to any function that has an out/inout parameter.
            for (String fn : outInoutFuncs) {
                if (line.contains(fn + "(") && isIdentifierPresentOutsideDot(line, name)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isUsedBeforeLine(String[] codeLines, String name, int declLine) {
        for (int i = 0; i < declLine; i++) {
            if (isIdentifierPresentOutsideDot(codeLines[i], name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isShadowedOrFunctionName(String[] codeLines, String name, int declLine) {
        // Both patterns compile lazily on the first line containing the
        // name, as in isMutatedAnywhere: a candidate mentioned nowhere
        // else paid two Pattern.compiles for scans the contains check
        // already proved cannot match. Pattern texts and rulings are
        // unchanged when a line does contain the name.
        Pattern shadowDecl = null;
        Pattern funcCallOrDef = null;
        for (int i = 0; i < codeLines.length; i++) {
            if (i == declLine) {
                continue;
            }
            String line = codeLines[i];
            if (!line.contains(name)) {
                continue;
            }
            if (shadowDecl == null) {
                String quoted = Pattern.quote(name);
                shadowDecl = Pattern.compile(
                        "\\b(?:float|int|uint|bool|vec[234]|ivec[234]|uvec[234]|bvec[234]|mat[234](?:x[234])?|struct\\s+\\w+)\\s+"
                                + quoted + "\\b");
                funcCallOrDef = Pattern.compile("(?<!\\.)\\b" + quoted + "\\s*\\(");
            }
            if (shadowDecl.matcher(line).find() || funcCallOrDef.matcher(line).find()) {
                return true;
            }
        }
        return false;
    }

    private static int computeExpansionWeight(String expr, Map<String, Integer> sunkWeights) {
        if (sunkWeights.isEmpty()) {
            return 1;
        }
        int weight = 1;
        int[] span = new int[2];
        int from = 0;
        int next;
        while ((next = scanIdentifier(expr, from, span)) >= 0) {
            from = next;
            int start = span[0];
            if (start > 0 && expr.charAt(start - 1) == '.') {
                continue;
            }
            Integer depWeight = sunkWeights.get(expr.substring(start, span[1]));
            if (depWeight != null) {
                weight += depWeight;
                if (weight > MAX_EXPANSION_WEIGHT) {
                    return weight;
                }
            }
        }
        return weight;
    }

    private static boolean referencesAny(String expr, Set<String> names) {
        if (names.isEmpty()) {
            return false;
        }
        int[] span = new int[2];
        int from = 0;
        int next;
        while ((next = scanIdentifier(expr, from, span)) >= 0) {
            from = next;
            int start = span[0];
            if (start > 0 && expr.charAt(start - 1) == '.') {
                continue;
            }
            if (names.contains(expr.substring(start, span[1]))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isIdentifierPresentOutsideDot(String line, String name) {
        if (!line.contains(name)) {
            return false;
        }
        int[] span = new int[2];
        int from = 0;
        int next;
        while ((next = scanIdentifier(line, from, span)) >= 0) {
            from = next;
            int start = span[0];
            if (span[1] - start == name.length()
                    && line.regionMatches(start, name, 0, name.length())
                    && (start == 0 || line.charAt(start - 1) != '.')) {
                return true;
            }
        }
        return false;
    }

    private static String replaceIdentifiersInCode(String code, Map<String, String> replacements) {
        if (replacements.isEmpty() || code.isEmpty()) {
            return code;
        }
        int[] span = new int[2];
        int from = 0;
        int scanNext;
        StringBuilder sb = null;
        int last = 0;
        while ((scanNext = scanIdentifier(code, from, span)) >= 0) {
            from = scanNext;
            int start = span[0];
            int end = span[1];
            String rep = replacements.get(code.substring(start, end));
            if (rep == null) {
                continue;
            }
            if (start > 0 && code.charAt(start - 1) == '.') {
                continue;
            }
            // Do not replace if immediately followed by '(' (function call/declaration)
            int next = end;
            while (next < code.length() && (code.charAt(next) == ' ' || code.charAt(next) == '\t')) {
                next++;
            }
            if (next < code.length() && code.charAt(next) == '(') {
                continue;
            }
            if (sb == null) {
                sb = new StringBuilder(code.length() + 32);
            }
            sb.append(code, last, start).append(rep);
            last = end;
        }
        if (sb == null) {
            return code;
        }
        sb.append(code, last, code.length());
        return sb.toString();
    }

    private static String replaceIdentifiersPreservingComments(String line, Map<String, String> replacements) {
        String trimmed = asciiTrim(line);
        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) {
            return line;
        }
        int lineComment = line.indexOf("//");
        if (lineComment >= 0) {
            String codePart = line.substring(0, lineComment);
            String commentPart = line.substring(lineComment);
            return replaceIdentifiersInCode(codePart, replacements) + commentPart;
        }
        return replaceIdentifiersInCode(line, replacements);
    }

    private static String[] stripCommentsPerLine(String[] lines) {
        String[] out = new String[lines.length];
        boolean inBlock = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            // A line outside a block comment with no comment opener
            // strips to itself: the scan below would append every
            // character (a lone '/' or a stray "*/" included) and copy
            // the result, so most lines of a large fragment shader paid
            // a builder plus a copy for an identical string, in both
            // apply() and annotateBranchTextureLoops(). Lines with an
            // opener, and every line inside a block comment, take the
            // scan exactly as before.
            if (!inBlock && line.indexOf("//") < 0 && line.indexOf("/*") < 0) {
                out[i] = line;
                continue;
            }
            StringBuilder sb = new StringBuilder(line.length());
            int j = 0;
            while (j < line.length()) {
                if (inBlock) {
                    int end = line.indexOf("*/", j);
                    if (end < 0) {
                        break;
                    }
                    inBlock = false;
                    j = end + 2;
                } else if (j + 1 < line.length() && line.charAt(j) == '/' && line.charAt(j + 1) == '/') {
                    break;
                } else if (j + 1 < line.length() && line.charAt(j) == '/' && line.charAt(j + 1) == '*') {
                    inBlock = true;
                    j += 2;
                } else {
                    sb.append(line.charAt(j));
                    j++;
                }
            }
            out[i] = sb.toString();
        }
        return out;
    }

    static List<String> splitTopLevelCommas(String s) {
        // Scan in place and cut substrings only at a top-level comma:
        // this runs for every top-level global declaration in the
        // shader, and the common single-declarator body used to pay a
        // builder, a per-character append of the whole body, and a
        // copy of it as the sole part, which the caller then discards
        // after the size check. Split points are exactly as before,
        // unbalanced closers included (depth simply goes negative).
        List<String> parts = null;
        int depth = 0;
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                depth--;
            } else if (c == ',' && depth == 0) {
                if (parts == null) {
                    parts = new ArrayList<>();
                }
                parts.add(s.substring(start, i));
                start = i + 1;
            }
        }
        if (parts == null) {
            return List.of(s);
        }
        parts.add(s.substring(start));
        return parts;
    }

    /**
     * Splits on {@code '\n'} exactly as {@code split("\n", -1)} did, trailing
     * empty lines included. Batch benchmarking (seats 376-425) showed a
     * count-then-cut charAt scan slower than the old split, whose single-char
     * form takes a JDK fast path; this single indexOf pass rides the same
     * vectorized search, presizing from an estimated line length and growing
     * by doubling, so it beats the old split on normal shaders and on many
     * tiny lines. Every other character, {@code '\r'} included, stays in its
     * line exactly as before.
     */
    static String[] splitLines(String s) {
        String[] lines = new String[Math.max(1, s.length() / 32)];
        int count = 0;
        int start = 0;
        while (true) {
            int at = s.indexOf('\n', start);
            if (count == lines.length) {
                lines = Arrays.copyOf(lines, lines.length * 2);
            }
            if (at < 0) {
                lines[count++] = s.substring(start);
                break;
            }
            lines[count++] = s.substring(start, at);
            start = at + 1;
        }
        return count == lines.length ? lines : Arrays.copyOf(lines, count);
    }

    private static String leadingIdentifier(String s) {
        int[] span = new int[2];
        return scanIdentifier(s, 0, span) >= 0 && span[0] == 0
                ? s.substring(span[0], span[1]) : null;
    }

    /**
     * Finds the next identifier token at or after {@code from}, exactly as
     * the {@code \b[A-Za-z_]\w*\b} pattern this replaced ruled, without
     * allocating a matcher per expression or line scanned. A token is a
     * maximal letter/underscore-led ASCII word run whose ends are word
     * boundaries: a digit or word character glued before it refuses the
     * whole run (no shorter token inside it can start at a boundary), and
     * so does a non-spacing mark before it whose base is a letter or digit
     * or a non-spacing mark glued after a letter/digit ending, because the
     * mark joins that base for the regex boundary; a run ending in an
     * underscore before a mark still ends at a boundary. On a match the
     * span bounds are written to {@code span} and the index just past the
     * token is returned for the next call; -1 when no token remains.
     * Package-private for the contract test.
     */
    static int scanIdentifier(String text, int from, int[] span) {
        int length = text.length();
        int i = from;
        while (i < length) {
            if (!isIdentifierStart(text.charAt(i))) {
                i++;
                continue;
            }
            int end = i + 1;
            while (end < length && isIdentifierPart(text.charAt(end))) {
                end++;
            }
            boolean afterOk = end >= length || text.charAt(end - 1) == '_'
                    || Character.getType(text.codePointAt(end))
                            != Character.NON_SPACING_MARK;
            if (afterOk && isWordBoundaryBefore(text, i)) {
                span[0] = i;
                span[1] = end;
                return end;
            }
            i = end;
        }
        return -1;
    }

    // The boundary before a token starting at at, mirroring the regex
    // engine's: an ASCII word character before it means no boundary, and
    // so does a run of non-spacing marks whose base character is a letter
    // or digit; anything else (including a mark run on a space, an
    // underscore or the start of the text) is a boundary.
    private static boolean isWordBoundaryBefore(String text, int at) {
        if (at == 0) {
            return true;
        }
        char before = text.charAt(at - 1);
        if (isIdentifierPart(before)) {
            return false;
        }
        if (Character.getType(before) != Character.NON_SPACING_MARK) {
            return true;
        }
        int i = at - 1;
        while (i >= 0 && Character.getType(text.charAt(i))
                == Character.NON_SPACING_MARK) {
            i--;
        }
        return i < 0 || !Character.isLetterOrDigit(text.charAt(i));
    }

    private static boolean isIdentifierStart(char c) {
        return c == '_' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isIdentifierPart(char c) {
        return isIdentifierStart(c) || (c >= '0' && c <= '9');
    }

    /** Trims ASCII whitespace only; control pads stay, so a padded line misses like an em-space pad. */
    private static String asciiTrim(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && isAsciiWhitespace(s.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(start, end);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000b' || c == '\f';
    }

    private static boolean startsWithAny(String s, List<String> prefixes) {
        for (String p : prefixes) {
            if (s.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    private static int braceDelta(String line) {
        int d = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '{') {
                d++;
            } else if (c == '}') {
                d--;
            }
        }
        return d;
    }

    private record CandidateGlobal(int lineIndex, String fullType, String name, String expr) {
    }
}
