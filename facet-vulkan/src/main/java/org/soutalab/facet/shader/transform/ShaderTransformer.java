/*
 * Derived from Iris / Angelica shader pack interpreter (LGPL-3.0).
 * Adapted natively for Facet Vulkan 1.3: GLSM-free, Celeritas-free, DH-free,
 * directly targeting FacetTerrainTransformer (16 B PackedAxisQuad / 64 B GeneralQuad + mc_Entity).
 */
package org.soutalab.facet.shader.transform;

import com.google.common.base.Stopwatch;
import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;
import org.soutalab.facet.shader.model.ShaderType;
import org.soutalab.facet.shader.transform.parameter.AttributeParameters;
import org.soutalab.facet.shader.transform.parameter.Parameters;
import org.taumc.glsl.ShaderParser;
import org.taumc.glsl.Transformer;
import org.taumc.glsl.grammar.GLSLLexer;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

public class ShaderTransformer {
    private static final float MID_TEX_SCALE = 1.0f;

    private static final Set<String> loggedNegotiations = new HashSet<>();

    private record VersionRequirement(String keyword, int minVersion, Predicate<PackCompilerCapabilities> supported) {}

    private static final VersionRequirement[] VERSION_REQUIREMENTS = {
            new VersionRequirement("std430", 430, caps -> caps.supportsSSBO()),
            new VersionRequirement("iimage", 420, caps -> caps.supportsImageLoadStore()),
            new VersionRequirement("uimage", 420, caps -> caps.supportsImageLoadStore()),
            new VersionRequirement("imageLoad", 420, caps -> caps.supportsImageLoadStore()),
            new VersionRequirement("imageStore", 420, caps -> caps.supportsImageLoadStore()),
            new VersionRequirement("uint", 130, caps -> caps.maxGlslVersion() >= 130),
            new VersionRequirement("uvec2", 130, caps -> caps.maxGlslVersion() >= 130),
            new VersionRequirement("uvec3", 130, caps -> caps.maxGlslVersion() >= 130),
            new VersionRequirement("uvec4", 130, caps -> caps.maxGlslVersion() >= 130),
            new VersionRequirement("flat", 130, caps -> caps.maxGlslVersion() >= 130),
    };

    record NegotiationResult(int targetVersion, String profile, String error) {
        static NegotiationResult error(String message) {
            return new NegotiationResult(-1, "", message);
        }

        static NegotiationResult noop(int version, String profile) {
            return new NegotiationResult(version, profile, null);
        }

        boolean isError() {
            return error != null;
        }
    }

    private static int getStageMinimumVersion(PatchShaderType stage) {
        return switch (stage) {
            case COMPUTE -> 430;
            case TESS_CONTROL, TESS_EVAL -> 400;
            case GEOMETRY -> 330;
            default -> 330;
        };
    }

    static NegotiationResult negotiateVersion(int effectiveVersion, PatchShaderType stage) {
        int maxGlsl = PackCompilerCapabilities.active().maxGlslVersion();
        if (effectiveVersion <= maxGlsl) {
            return NegotiationResult.noop(effectiveVersion, effectiveVersion >= 150 ? "core" : "");
        }
        int stageMin = getStageMinimumVersion(stage);
        if (maxGlsl < stageMin) {
            return NegotiationResult.error(
                    "Hardware GLSL " + maxGlsl + " below stage minimum " + stageMin + " for " + stage.name());
        }
        return NegotiationResult.error(
                "Shader requires GLSL " + effectiveVersion + " but hardware max is " + maxGlsl);
    }

    // The hoist tables are a pure function of the capabilities of the compile in
    // progress (BH20-C1: they used to be frozen from whichever capabilities were
    // active when this class happened to initialise, so a later compile under
    // different caps reused the first compile's hoist rules). They are rebuilt
    // whenever the active capabilities change; under a single set of caps the
    // derived tables are exactly the ones the old class-init derivation built.
    private static volatile PackCompilerCapabilities hoistCaps;
    private static volatile VersionRequirement[] hoistRequirements;
    private static volatile int maxSupportedHoistVersion;

    private static void ensureHoistState() {
        PackCompilerCapabilities caps = PackCompilerCapabilities.active();
        if (caps.equals(hoistCaps)) {
            return;
        }
        synchronized (ShaderTransformer.class) {
            if (caps.equals(hoistCaps)) {
                return;
            }
            buildHoistState(caps);
        }
    }

    private static void buildHoistState(PackCompilerCapabilities caps) {
        VersionRequirement[] supported = new VersionRequirement[VERSION_REQUIREMENTS.length];
        int supportedCount = 0;
        int maxVersion = 0;

        for (VersionRequirement req : VERSION_REQUIREMENTS) {
            if (req.supported.test(caps)) {
                supported[supportedCount++] = req;
                maxVersion = Math.max(maxVersion, req.minVersion);
            }
        }
        // Highest requirement first, so the scan below can stop at the
        // first entry that cannot raise the version already required.
        java.util.Arrays.sort(supported, 0, supportedCount,
                java.util.Comparator.comparingInt(VersionRequirement::minVersion).reversed());

        hoistRequirements = supportedCount == 0 ? null
                : java.util.Arrays.copyOf(supported, supportedCount);
        maxSupportedHoistVersion = maxVersion;
        hoistCaps = caps;
    }

    static void clearSessionState() {
        synchronized (loggedNegotiations) {
            loggedNegotiations.clear();
        }
    }

    // Package-private for the contract test; the scan itself is unchanged
    // in what it decides, only in how a match is found.
    static int getRequiredVersion(String shaderSource, int declaredVersion) {
        ensureHoistState();
        VersionRequirement[] requirements = hoistRequirements;
        if (requirements == null || declaredVersion >= maxSupportedHoistVersion) {
            return declaredVersion;
        }

        // Second-round perf fix for seat 430 under #1822: find each
        // keyword with the intrinsic indexOf instead of scanning the
        // whole source with the keyword-alternation regex, whose
        // backtracking matcher paid per character of shader whether or
        // not any keyword was present. Requirements are sorted highest
        // first, so the first entry at or below the version already
        // required ends the scan, and a keyword that cannot raise the
        // version is never searched for. The rulings are the regex's:
        // a keyword needs a word boundary on the left (the start of the
        // source or a non-word character, word characters being the
        // regex \w set [a-zA-Z0-9_]), an image keyword matches by
        // prefix (iimage2D counts as iimage, the \w* tail), and every
        // other keyword needs the boundary on the right too, so
        // lookalikes (uintx, xuint, std4300) do not hoist.
        int required = declaredVersion;
        for (VersionRequirement req : requirements) {
            if (req.minVersion <= required) {
                break;
            }
            String keyword = req.keyword;
            boolean image = keyword.endsWith("image");
            int from = 0;
            while (true) {
                int at = shaderSource.indexOf(keyword, from);
                if (at < 0) {
                    break;
                }
                int end = at + keyword.length();
                boolean left = at == 0 || !isKeywordWordChar(shaderSource.charAt(at - 1));
                boolean right = image || end >= shaderSource.length()
                        || !isKeywordWordChar(shaderSource.charAt(end));
                if (left && right) {
                    required = req.minVersion;
                    break;
                }
                from = at + 1;
            }
            if (required >= maxSupportedHoistVersion) {
                break;
            }
        }
        return required;
    }

    /** Whether {@code c} is in the regex {@code \w} set the old scan's boundaries used. */
    private static boolean isKeywordWordChar(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_';
    }

    public static <P extends Parameters> Map<PatchShaderType, String> transform(
            String vertex, String geometry, String tessControl, String tessEval, String fragment, P parameters) {
        if (vertex == null && geometry == null && tessControl == null && tessEval == null && fragment == null) {
            return null;
        }

        EnumMap<PatchShaderType, String> inputs = new EnumMap<>(PatchShaderType.class);
        inputs.put(PatchShaderType.VERTEX, vertex);
        inputs.put(PatchShaderType.GEOMETRY, geometry);
        inputs.put(PatchShaderType.TESS_CONTROL, tessControl);
        inputs.put(PatchShaderType.TESS_EVAL, tessEval);
        inputs.put(PatchShaderType.FRAGMENT, fragment);
        try {
            return transformInternal(inputs, parameters.patch, parameters);
        } finally {
            parameters.type = null;
        }
    }

    public static <P extends Parameters> Map<PatchShaderType, String> transformCompute(String compute, P parameters) {
        if (compute == null) {
            return null;
        }
        try {
            return transformComputeInternal(compute, parameters.patch, parameters);
        } finally {
            parameters.type = null;
        }
    }

    private static <P extends Parameters> Map<PatchShaderType, String> transformComputeInternal(
            String compute, Patch patchType, P parameters) {
        EnumMap<PatchShaderType, String> result = new EnumMap<>(PatchShaderType.class);
        Stopwatch watch = Stopwatch.createStarted();
        parameters.type = ShaderType.COMPUTE;

        int[] version = findVersionDirective(compute);
        if (version == null) {
            throw new IllegalArgumentException("No #version directive found in compute shader source code!");
        }

        int versionInt = Integer.parseInt(compute.substring(version[2], version[3]));
        int requiredVersion = getRequiredVersion(compute, versionInt);
        if (requiredVersion > versionInt) {
            versionInt = requiredVersion;
        }
        if (versionInt < 430) {
            versionInt = 430;
        }

        NegotiationResult negotiation = negotiateVersion(versionInt, PatchShaderType.COMPUTE);
        if (negotiation.isError()) {
            throw new RuntimeException("Compute shader version negotiation failed: " + negotiation.error());
        }
        versionInt = negotiation.targetVersion();
        int restoreVersion = versionInt;
        String profileString = "#version " + versionInt + " core\n";

        String input = GlslTransformHelpers.replaceTexture(compute);
        input = GlslTransformHelpers.renameReservedWords(input, versionInt);

        var parsedShader = ShaderParser.parseShader(input);
        var transformer = new Transformer(parsedShader.full());

        doTransform(transformer, patchType, parameters, versionInt);
        // Same alias folding as the graphics route (diagnosis T0-5b/5d), over the
        // single compute tree.
        SamplerAliasDeduplicator.transformGrouped(
                java.util.Map.of(PatchShaderType.COMPUTE, transformer), parameters);

        String extensions = extensionsWithoutVersion(
                GlslTransformHelpers.getFormattedShader(parsedShader.pre(), ""));
        String finalHeader = profileString + (extensions.isEmpty() ? "" : "\n" + extensions);
        StringBuilder formattedShaderBuilder = new StringBuilder();

        transformer.mutateTree(tree -> {
            GlslTransformHelpers.restoreReservedWordsInTree(tree, restoreVersion);
            formattedShaderBuilder.append(GlslTransformHelpers.getFormattedShader(tree, finalHeader));
        });

        String formattedShader = hoistTransformedVersion(formattedShaderBuilder.toString(), parameters.type);
        result.put(PatchShaderType.COMPUTE, formattedShader);

        watch.stop();
        ShaderLogger.LOGGER.debug("Transformed compute shader for {} in {}", patchType.name(), watch);
        return result;
    }

    private static <P extends Parameters> Map<PatchShaderType, String> transformInternal(
            EnumMap<PatchShaderType, String> inputs, Patch patchType, P parameters) {
        EnumMap<PatchShaderType, String> result = new EnumMap<>(PatchShaderType.class);
        EnumMap<PatchShaderType, Transformer> types = new EnumMap<>(PatchShaderType.class);
        EnumMap<PatchShaderType, String> prepatched = new EnumMap<>(PatchShaderType.class);
        EnumMap<PatchShaderType, Integer> versions = new EnumMap<>(PatchShaderType.class);

        Stopwatch watch = Stopwatch.createStarted();

        for (PatchShaderType type : PatchShaderType.VALUES) {
            parameters.type = type.glShaderType;
            if (inputs.get(type) == null) {
                continue;
            }

            String input = inputs.get(type);
            int[] version = findVersionDirective(input);
            if (version == null) {
                throw new IllegalArgumentException("No #version directive found in source code!");
            }

            int versionInt = Integer.parseInt(input.substring(version[2], version[3]));
            String scanSource = (patchType == Patch.FACET_TERRAIN && type == PatchShaderType.VERTEX)
                    ? input + FacetTerrainTransformer.terrainVertexHeader(parameters)
                    : input;
            int requiredVersion = getRequiredVersion(scanSource, versionInt);
            if (requiredVersion > versionInt) {
                versionInt = requiredVersion;
            }

            int stageMin = getStageMinimumVersion(type);
            if (versionInt < stageMin) {
                versionInt = stageMin;
            }

            NegotiationResult negotiation = negotiateVersion(versionInt, type);
            if (negotiation.isError()) {
                throw new RuntimeException("Shader version negotiation failed for " + type.name() + ": " + negotiation.error());
            }

            String profileString = "#version " + versionInt + " core\n";
            versions.put(type, versionInt);

            input = GlslTransformHelpers.replaceTexture(input);
            input = GlslTransformHelpers.renameReservedWords(input, versionInt);
            input = GlslTransformHelpers.fixupQualifiers(input, parameters.type == ShaderType.FRAGMENT);
            if (patchType == Patch.COMPOSITE && parameters.type == ShaderType.FRAGMENT) {
                input = CompatibilityTransformer.patchCaveSkyholeClouds(input);
                input = CompatibilityTransformer.patchVolumetricCloudReferenceDistance(input);
            }
            if (parameters.type == ShaderType.FRAGMENT) {
                input = CompatibilityTransformer.patchCloudMovementTime(input);
            }

            var parsedShader = ShaderParser.parseShader(input);
            var transformer = new Transformer(parsedShader.full());

            doTransform(transformer, patchType, parameters, versionInt);

            String extensions = extensionsWithoutVersion(
                    GlslTransformHelpers.getFormattedShader(parsedShader.pre(), ""));

            types.put(type, transformer);
            prepatched.put(type, profileString + (extensions.isEmpty() ? "" : "\n" + extensions));
        }

        // Linked stages share one identifier namespace, so reserved words are
        // restored against one program-wide version: the highest version any
        // stage emits. Restoring each stage at its own version would let a
        // higher stage keep facet_resv_sample while a lower stage restores
        // sample, breaking varying/uniform linkage across the program.
        int restoreVersion = versions.values().stream()
                .mapToInt(Integer::intValue)
                .max()
                .orElse(130);

        CompatibilityTransformer.transformGrouped(types, parameters);
        // Fold sampler alias spellings into their canonical names across the whole
        // program group (diagnosis T0-5b/5d): until this call existed the
        // deduplicator was dead code and every alias spelling reached the lowering
        // as its own sampler, most of them unresolvable at bind time.
        SamplerAliasDeduplicator.transformGrouped(types, parameters);

        for (var entry : types.entrySet()) {
            PatchShaderType shaderType = entry.getKey();
            Transformer transformer = entry.getValue();
            String header = prepatched.get(shaderType);

            boolean isFacetTerrainVertex = patchType == Patch.FACET_TERRAIN && shaderType == PatchShaderType.VERTEX;
            StringBuilder formattedShaderBuilder = new StringBuilder();

            if (isFacetTerrainVertex) {
                String baseHeader = header;
                transformer.mutateTree(tree -> {
                    GlslTransformHelpers.restoreReservedWordsInTree(tree, restoreVersion);
                    String bodyOnly = GlslTransformHelpers.getFormattedShader(tree, "");
                    FacetTerrainFetch.FetchUsage usage = FacetTerrainFetch.detectUsage(
                            bodyOnly, FacetTerrainTransformer.shadowPass(parameters));
                    String fullHeader = baseHeader + "\n"
                            + FacetTerrainTransformer.terrainVertexHeader(parameters, usage);
                    formattedShaderBuilder.append(GlslTransformHelpers.getFormattedShader(tree, fullHeader));
                });
            } else {
                String finalHeader = header;
                transformer.mutateTree(tree -> {
                    GlslTransformHelpers.restoreReservedWordsInTree(tree, restoreVersion);
                    formattedShaderBuilder.append(GlslTransformHelpers.getFormattedShader(tree, finalHeader));
                });
            }

            String formattedShader = hoistTransformedVersion(formattedShaderBuilder.toString(), shaderType.glShaderType);
            result.put(shaderType, formattedShader);
        }

        watch.stop();
        ShaderLogger.LOGGER.debug("Transformed shader for {} in {}", patchType.name(), watch);
        return result;
    }

    /**
     * The formatted pre-tree with its first {@code #version} directive
     * removed and the remainder trimmed, judged in place instead of a
     * regex {@code replaceFirst} copy feeding a {@code trim} copy on
     * every stage of every program. The scan keeps the pattern's
     * rulings exactly: {@code #version}, regex whitespace
     * ({@code [ \t\n\x0B\f\r]}), ASCII digits, and an optional
     * whitespace-plus-word profile - a profile group whose word never
     * starts is not consumed, a non-ASCII space or digit never matches,
     * and only the first matching directive is removed. Trimming keeps
     * {@link String#trim()}'s ruling (characters {@code <= ' '} at both
     * ends of the joined remainder), so a Unicode space pad survives.
     */
    // Package-private pure seat so the contract test judges the scan
    // against the pre-change regex-plus-trim ruling without a pack.
    static String extensionsWithoutVersion(String formatted) {
        int matchStart = -1;
        int matchEnd = -1;
        int from = 0;
        while (matchStart < 0) {
            int at = formatted.indexOf("#version", from);
            if (at < 0) {
                break;
            }
            int i = at + "#version".length();
            if (i < formatted.length() && isRegexWhitespace(formatted.charAt(i))) {
                while (i < formatted.length() && isRegexWhitespace(formatted.charAt(i))) {
                    i++;
                }
                int digitStart = i;
                while (i < formatted.length()
                        && formatted.charAt(i) >= '0' && formatted.charAt(i) <= '9') {
                    i++;
                }
                if (i > digitStart) {
                    matchStart = at;
                    matchEnd = i;
                    int j = i;
                    if (j < formatted.length() && isRegexWhitespace(formatted.charAt(j))) {
                        while (j < formatted.length() && isRegexWhitespace(formatted.charAt(j))) {
                            j++;
                        }
                        int wordStart = j;
                        while (j < formatted.length() && isRegexWord(formatted.charAt(j))) {
                            j++;
                        }
                        if (j > wordStart) {
                            matchEnd = j;
                        }
                    }
                }
            }
            from = at + 1;
        }
        if (matchStart < 0) {
            return trimBounds(formatted, 0, formatted.length());
        }
        // Trim bounds over the joined remainder (before-match plus
        // after-match) without building it first.
        int left = 0;
        while (left < matchStart && formatted.charAt(left) <= ' ') {
            left++;
        }
        int rightStart = matchEnd;
        if (left == matchStart) {
            while (rightStart < formatted.length() && formatted.charAt(rightStart) <= ' ') {
                rightStart++;
            }
        }
        int right = formatted.length();
        while (right > matchEnd && formatted.charAt(right - 1) <= ' ') {
            right--;
        }
        int leftEnd = matchStart;
        if (right == matchEnd) {
            while (leftEnd > left && formatted.charAt(leftEnd - 1) <= ' ') {
                leftEnd--;
            }
        }
        if (left == matchStart) {
            return rightStart >= right ? "" : formatted.substring(rightStart, right);
        }
        if (right == matchEnd) {
            return left >= leftEnd ? "" : formatted.substring(left, leftEnd);
        }
        return formatted.substring(left, leftEnd) + formatted.substring(rightStart, right);
    }

    private static String trimBounds(String text, int start, int end) {
        while (start < end && text.charAt(start) <= ' ') {
            start++;
        }
        while (end > start && text.charAt(end - 1) <= ' ') {
            end--;
        }
        return start >= end ? "" : text.substring(start, end);
    }

    private static boolean isRegexWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == 0x0B || c == '\f' || c == '\r';
    }

    private static boolean isRegexWord(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_';
    }

    // Package-private for the contract test. Find the first #version
    // directive with one indexOf candidate pass instead of the regex
    // scan (#version\s+(\d+)(?:\s+(\w+))?) that retried at every
    // character of every stage source, three times per transform. The
    // ruling is exactly the pattern's: regex whitespace (space, tab,
    // newline, vertical tab, form feed, carriage return) between the
    // literal and ASCII digits, then an optional profile group of regex
    // whitespace plus ASCII word characters - whitespace with no word
    // after it is not part of the match, and a non-ASCII space opens
    // neither slot. A failed spelling does not hide a later directive.
    // Returns {matchStart, matchEnd, digitsStart, digitsEnd}, or null
    // when no directive matches; the caller parses the digits exactly
    // as it parsed the pattern's first group.
    static int[] findVersionDirective(String source) {
        int from = 0;
        int length = source.length();
        while (true) {
            int at = source.indexOf("#version", from);
            if (at < 0) {
                return null;
            }
            int i = at + "#version".length();
            if (i < length && isRegexWhitespace(source.charAt(i))) {
                while (i < length && isRegexWhitespace(source.charAt(i))) {
                    i++;
                }
                int digitsStart = i;
                while (i < length && source.charAt(i) >= '0' && source.charAt(i) <= '9') {
                    i++;
                }
                if (i > digitsStart) {
                    int end = i;
                    if (i < length && isRegexWhitespace(source.charAt(i))) {
                        int j = i;
                        while (j < length && isRegexWhitespace(source.charAt(j))) {
                            j++;
                        }
                        int wordStart = j;
                        while (j < length && isRegexWord(source.charAt(j))) {
                            j++;
                        }
                        if (j > wordStart) {
                            end = j;
                        }
                    }
                    return new int[] {at, end, digitsStart, i};
                }
            }
            from = at + 1;
        }
    }

    private static String hoistTransformedVersion(String source, ShaderType stage) {
        int[] version = findVersionDirective(source);
        if (version == null) {
            throw new IllegalArgumentException("Transformed shader has no version directive");
        }
        int declared = Integer.parseInt(source.substring(version[2], version[3]));
        int required = getRequiredVersion(source, declared);
        if (required <= declared) {
            return source;
        }
        NegotiationResult negotiation = negotiateVersion(required, PatchShaderType.fromGlShaderType(stage)[0]);
        if (negotiation.isError()) {
            throw new IllegalStateException(negotiation.error());
        }
        return replaceVersionDirective(source, version[0], version[1], required);
    }

    // Package-private for the contract test. The caller already found the
    // first #version match, so splice the hoisted directive in at its
    // bounds instead of Matcher.replaceFirst rescanning the source from
    // the start and re-running the regex engine per hoisted stage. The
    // replacement is the same literal text replaceFirst inserted (it
    // holds no group references or escapes for appendReplacement to
    // interpret), the profile word the pattern consumed is replaced
    // with it, and everything outside the match is copied once.
    static String replaceVersionDirective(String source, int matchStart, int matchEnd, int required) {
        return new StringBuilder(source.length() + 16)
                .append(source, 0, matchStart)
                .append("#version ").append(required).append(" core")
                .append(source, matchEnd, source.length())
                .toString();
    }

    private static void doTransform(Transformer transformer, Patch patchType, Parameters parameters, int versionInt) {
        switch (patchType) {
            case FACET_TERRAIN -> {
                FacetTerrainTransformer.transform(transformer, parameters, versionInt);
                patchMultiTexCoord3(transformer, parameters);
                replaceMidTexCoord(transformer, parameters, MID_TEX_SCALE);
                replaceMCEntity(transformer, parameters);
                replaceTangent(transformer, parameters);
                replaceMidBlock(transformer, parameters);
                applyIntelHd4000Workaround(transformer);
            }
            case COMPOSITE -> CompositeDepthTransformer.transform(transformer, parameters, versionInt);
            case ATTRIBUTES -> AttributeTransformer.transform(transformer, (AttributeParameters) parameters, versionInt);
            case COMPUTE -> ComputeTransformer.transform(transformer, parameters, versionInt);
        }
        TextureTransformer.transform(transformer, parameters);
        CompatibilityTransformer.transformEach(transformer, parameters);
    }

    public static void applyIntelHd4000Workaround(Transformer transformer) {
        transformer.renameFunctionCall("ftransform", "iris_ftransform");
    }

    public static void patchMultiTexCoord3(Transformer transformer, Parameters parameters) {
        // gl_MultiTexCoord3 is normally used undeclared (it is a builtin), so the
        // seat has to trigger on the use, not only on hasVariable's declaration
        // scan.
        if (parameters.type != ShaderType.VERTEX
                || (!transformer.hasVariable("gl_MultiTexCoord3")
                        && !transformer.containsCall("gl_MultiTexCoord3"))) {
            return;
        }
        if (transformer.hasVariable("gl_MultiTexCoord3")) {
            transformer.removeVariable("gl_MultiTexCoord3");
        }
        // Fold uses straight into the mid-texcoord fetch rather than renaming to
        // mc_midTexCoord first: replaceExpression resolves its target through a
        // context cache keyed by the text held when the cache was built, so an
        // identifier freshly created by rename() is invisible to a later
        // replaceExpression and would survive into the emitted source.
        transformer.replaceExpression("gl_MultiTexCoord3", "iris_MidTex()");
        // When the pack declared mc_midTexCoord itself, replaceMidTexCoord folds
        // its uses and injects iris_MidTex at the pack's type; otherwise this
        // seat supplies the vec4 builtin shape.
        if (!transformer.hasVariable("mc_midTexCoord")) {
            transformer.injectFunction(
                    "vec4 iris_MidTex() { return vec4(facet_fetchMidRaw().xy * " + MID_TEX_SCALE + ", 0.0, 1.0); }");
        }
    }

    public static void replaceMidTexCoord(Transformer transformer, Parameters parameters, float textureScale) {
        // The fetch the replacement calls (facet_fetchMidRaw) is declared by the terrain
        // fetch header, which only the vertex stage carries; in a fragment or geometry
        // tree the rewrite would strip the declaration and leave calls to an undeclared
        // function, refusing the whole terrain program. The sibling replacements
        // (replaceMCEntity, replaceTangent) guard on the same premise.
        if (parameters.type != ShaderType.VERTEX) {
            return;
        }
        int type = transformer.findType("mc_midTexCoord");
        if (type != 0) {
            transformer.removeVariable("mc_midTexCoord");
        }
        // Method A (diagnosis T0-2): the value is pulled from the mid-texcoord column of
        // the auxiliary slab by the fetch header's facet_fetchMidRaw(), evaluated at
        // each use - there is no location-5 vertex attribute to read it from, because no
        // Lane 1 draw binds a vertex buffer.
        transformer.replaceExpression("mc_midTexCoord", "iris_MidTex()");
        switch (type) {
            case 0, GLSLLexer.BOOL -> {
                return;
            }
            case GLSLLexer.FLOAT -> transformer.injectFunction(
                    "float iris_MidTex() { return facet_fetchMidRaw().x * " + textureScale + "; }");
            case GLSLLexer.VEC2 -> transformer.injectFunction(
                    "vec2 iris_MidTex() { return (facet_fetchMidRaw().xy * " + textureScale + ").xy; }");
            case GLSLLexer.VEC3 -> transformer.injectFunction(
                    "vec3 iris_MidTex() { return vec3(facet_fetchMidRaw().xy * " + textureScale + ", 0.0); }");
            case GLSLLexer.VEC4 -> transformer.injectFunction(
                    "vec4 iris_MidTex() { return vec4(facet_fetchMidRaw().xy * " + textureScale + ", 0.0, 1.0); }");
            default -> {
            }
        }
    }

    /**
     * Replaces shader-declared mc_Entity with unpacking from Facet's +2 B auxiliary column
     * (the packed form {@code ((blockId + 1) << 1) | (renderType & 1)} the mesher writes).
     * Method A (diagnosis T0-2): the column is read from the auxiliary slab by the fetch
     * header's {@code facet_fetchEntityRaw()}, evaluated at each use - there is no
     * location-6 vertex attribute, because no Lane 1 draw binds a vertex buffer.
     */
    public static void replaceMCEntity(Transformer transformer, Parameters parameters) {
        if (parameters.type != ShaderType.VERTEX) {
            return;
        }
        int type = transformer.findType("mc_Entity");
        if (type != 0) {
            transformer.removeVariable("mc_Entity");
        }
        transformer.replaceExpression("mc_Entity", "iris_Entity()");
        switch (type) {
            case 0, GLSLLexer.BOOL -> {
                return;
            }
            case GLSLLexer.FLOAT -> transformer.injectFunction(
                    "float iris_Entity() { return float(int(facet_fetchEntityRaw() >> 1u) - 1); }");
            case GLSLLexer.VEC2 -> transformer.injectFunction(
                    "vec2 iris_Entity() { return vec2(int(facet_fetchEntityRaw() >> 1u) - 1, facet_fetchEntityRaw() & 1u); }");
            case GLSLLexer.VEC3 -> transformer.injectFunction(
                    "vec3 iris_Entity() { return vec3(int(facet_fetchEntityRaw() >> 1u) - 1, facet_fetchEntityRaw() & 1u, 0.0); }");
            case GLSLLexer.VEC4 -> transformer.injectFunction(
                    "vec4 iris_Entity() { return vec4(int(facet_fetchEntityRaw() >> 1u) - 1, facet_fetchEntityRaw() & 1u, 0.0, 1.0); }");
            case GLSLLexer.UINT -> transformer.injectFunction(
                    "uint iris_Entity() { return uint(int(facet_fetchEntityRaw() >> 1u) - 1); }");
            case GLSLLexer.INT -> transformer.injectFunction(
                    "int iris_Entity() { return int(facet_fetchEntityRaw() >> 1u) - 1; }");
            case GLSLLexer.IVEC2 -> transformer.injectFunction(
                    "ivec2 iris_Entity() { return ivec2(int(facet_fetchEntityRaw() >> 1u) - 1, facet_fetchEntityRaw() & 1u); }");
            case GLSLLexer.IVEC3 -> transformer.injectFunction(
                    "ivec3 iris_Entity() { return ivec3(int(facet_fetchEntityRaw() >> 1u) - 1, facet_fetchEntityRaw() & 1u, 0); }");
            case GLSLLexer.IVEC4 -> transformer.injectFunction(
                    "ivec4 iris_Entity() { return ivec4(int(facet_fetchEntityRaw() >> 1u) - 1, facet_fetchEntityRaw() & 1u, 0, 1); }");
            default -> throw new IllegalStateException(
                    "Invalid format for mc_Entity (type token " + type + ").");
        }
    }

    /**
     * Replaces shader-declared at_tangent with the fetch header's in-shader derivation
     * (Neon at_tangent ruling, Wave 3). Lane 1 carries no tangent column and binds no
     * vertex buffer, so leaving the declaration in place would leave a live location-13
     * vertex input no draw feeds (VUID-vkCmdDraw-None-04007 on every water frame, and
     * a zero tangent collapsing the packs' TBN). The value is derived per vertex by
     * {@code facet_fetchTangent()} - the axis stream from the packed quad's
     * {@code (axis, negativeFacing)} closed form, the general stream from the quad
     * record's own corners - and evaluated at each use. A shader that never declares
     * at_tangent gets nothing injected and pays nothing.
     */
    public static void replaceTangent(Transformer transformer, Parameters parameters) {
        if (parameters.type != ShaderType.VERTEX) {
            return;
        }
        int type = transformer.findType("at_tangent");
        if (type == 0) {
            return;
        }
        transformer.removeVariable("at_tangent");
        transformer.replaceExpression("at_tangent", "iris_Tangent()");
        switch (type) {
            case GLSLLexer.BOOL -> {
                return;
            }
            case GLSLLexer.FLOAT -> transformer.injectFunction(
                    "float iris_Tangent() { return facet_fetchTangent().x; }");
            case GLSLLexer.VEC2 -> transformer.injectFunction(
                    "vec2 iris_Tangent() { return facet_fetchTangent().xy; }");
            case GLSLLexer.VEC3 -> transformer.injectFunction(
                    "vec3 iris_Tangent() { return facet_fetchTangent().xyz; }");
            case GLSLLexer.VEC4 -> transformer.injectFunction(
                    "vec4 iris_Tangent() { return facet_fetchTangent(); }");
            default -> throw new IllegalStateException(
                    "Invalid format for at_tangent (type token " + type + ").");
        }
    }

    /**
     * Replaces shader-declared at_midBlock with the fetch header's mid-block column read.
     * Lane 1 binds no vertex buffer, so leaving the declaration in place would leave a
     * live vertex input no draw feeds; the value is pulled per corner from the auxiliary
     * slab by {@code facet_fetchMidBlock()} - the mesher-baked block-centre offset in
     * 1/64-block units (xyz) and the block's light emission (w) - and evaluated at each
     * use. A shader that never declares at_midBlock gets nothing injected and pays
     * nothing. This supply is what {@code IRIS_FEATURE_BLOCK_EMISSION_ATTRIBUTE}
     * advertises; the yardstick packs declare it as {@code vec3} (shadow voxelization),
     * other packs as {@code vec4} (the emission in w).
     */
    public static void replaceMidBlock(Transformer transformer, Parameters parameters) {
        if (parameters.type != ShaderType.VERTEX) {
            return;
        }
        int type = transformer.findType("at_midBlock");
        if (type == 0) {
            return;
        }
        transformer.removeVariable("at_midBlock");
        transformer.replaceExpression("at_midBlock", "iris_MidBlock()");
        switch (type) {
            case GLSLLexer.BOOL -> {
                return;
            }
            case GLSLLexer.FLOAT -> transformer.injectFunction(
                    "float iris_MidBlock() { return facet_fetchMidBlock().x; }");
            case GLSLLexer.VEC2 -> transformer.injectFunction(
                    "vec2 iris_MidBlock() { return facet_fetchMidBlock().xy; }");
            case GLSLLexer.VEC3 -> transformer.injectFunction(
                    "vec3 iris_MidBlock() { return facet_fetchMidBlock().xyz; }");
            case GLSLLexer.VEC4 -> transformer.injectFunction(
                    "vec4 iris_MidBlock() { return facet_fetchMidBlock(); }");
            default -> throw new IllegalStateException(
                    "Invalid format for at_midBlock (type token " + type + ").");
        }
    }

    public static void addIfNotExists(Transformer transformer, String name, String code) {
        if (!transformer.hasVariable(name)) {
            transformer.injectVariable(code);
        }
    }
}
