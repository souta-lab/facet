/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.shader.compiler;

import org.jetbrains.annotations.Nullable;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.PackExecutionPlan.PackUniformLayout;
import org.soutalab.facet.core.shader.ShaderStage;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.vulkan.shader.ModGlslTranslator;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Compiles transformed GLSL sources into Vulkan SPIR-V {@link SpirvModuleBundle}s and derives
 * their {@link DescriptorBindingPlan}.
 */
public interface PackSpirvCompiler {

    /**
     * Runs the independent stage compiles of one program concurrently (see the compileLowered
     * implementation): a pack's startup used to compile every stage of every program strictly
     * serially on the calling thread, so the wall clock was the <em>sum</em> of all shaderc times
     * (ComplementaryReimagined's cold startup exceeded 300 s on an RX 6400,
     * G4REMEASURE-2026-12-07). The pool is sized to {@code ModShaderCompiler}'s in-flight limit:
     * one program submits at most four stage compiles (vertex / fragment / geometry / depth-prepass
     * fragment), and pack compilation itself is driven serially, so the pool can saturate the
     * limiter for its own program but not crowd out unrelated compiles by more than that.
     * Daemon threads: a stuck pool can never keep the process alive.
     */
    java.util.concurrent.ExecutorService STAGE_COMPILE_POOL =
            java.util.concurrent.Executors.newFixedThreadPool(4, runnable -> {
                Thread thread = new Thread(runnable, "facet-pack-stage-compile");
                thread.setDaemon(true);
                return thread;
            });

    record CompiledProgram(SpirvModuleBundle spirv, DescriptorBindingPlan bindings,
                           java.util.List<NamedDescriptorBinding> namedBindings,
                           @Nullable int[] depthPrepassFragmentWords,
                           @Nullable int[] depthPrepassVertexWords,
                           @Nullable int[] stateVariantBaseFragmentWords,
                           @Nullable String stateVariantLoweredFragment) {
        public CompiledProgram {
            Objects.requireNonNull(spirv, "spirv");
            Objects.requireNonNull(bindings, "bindings");
            namedBindings = namedBindings == null ? java.util.List.of() : java.util.List.copyOf(namedBindings);
            depthPrepassFragmentWords = depthPrepassFragmentWords == null ? null : depthPrepassFragmentWords.clone();
            depthPrepassVertexWords = depthPrepassVertexWords == null ? null : depthPrepassVertexWords.clone();
            stateVariantBaseFragmentWords = stateVariantBaseFragmentWords == null
                    ? null : stateVariantBaseFragmentWords.clone();
        }

        public CompiledProgram(SpirvModuleBundle spirv, DescriptorBindingPlan bindings,
                               java.util.List<NamedDescriptorBinding> namedBindings,
                               @Nullable int[] depthPrepassFragmentWords,
                               @Nullable int[] depthPrepassVertexWords) {
            this(spirv, bindings, namedBindings, depthPrepassFragmentWords,
                    depthPrepassVertexWords, null, null);
        }

        public CompiledProgram(SpirvModuleBundle spirv, DescriptorBindingPlan bindings,
                               java.util.List<NamedDescriptorBinding> namedBindings,
                               @Nullable int[] depthPrepassFragmentWords) {
            this(spirv, bindings, namedBindings, depthPrepassFragmentWords, null, null, null);
        }

        public CompiledProgram(SpirvModuleBundle spirv, DescriptorBindingPlan bindings,
                               java.util.List<NamedDescriptorBinding> namedBindings) {
            this(spirv, bindings, namedBindings, null, null, null, null);
        }

        public CompiledProgram(SpirvModuleBundle spirv, DescriptorBindingPlan bindings) {
            this(spirv, bindings, java.util.List.of(), null, null, null, null);
        }

        @Override
        public @Nullable int[] depthPrepassFragmentWords() {
            return depthPrepassFragmentWords == null ? null : depthPrepassFragmentWords.clone();
        }

        @Override
        public @Nullable int[] depthPrepassVertexWords() {
            return depthPrepassVertexWords == null ? null : depthPrepassVertexWords.clone();
        }

        /**
         * The unfolded (base) fragment words the state-bucket variants are
         * folded from (q-facet-v040-0487): non-null only when the compiler
         * ran with probe {@code facet.pack.stateSpec} on, in which case the
         * bundle's fragment words are these same base words (the fold no
         * longer happens at compile time - the executor selects the folded
         * variant per frame bucket). {@link #stateVariantLoweredFragment()}
         * is the lowered fragment source {@link SpirvStateFoldPass} resolves
         * its fold target from. Both stay null with the probe off, and the
         * compiled output is then exactly the pre-wiring shape.
         */
        @Override
        public @Nullable int[] stateVariantBaseFragmentWords() {
            return stateVariantBaseFragmentWords == null
                    ? null : stateVariantBaseFragmentWords.clone();
        }
    }

    java.util.regex.Pattern FRAG_LAYOUT_OUT_LOC_PATTERN = java.util.regex.Pattern.compile(
            "layout\\s*\\([^)]*\\blocation\\s*=\\s*(\\d+)[^)]*\\)\\s*out\\s+");

    /**
     * Converts only the fragment stage {@code layout(location = N) out ...} declarations whose
     * location is in {@code deadOutputLocations} into plain local globals so {@code shaderc -O}
     * dead-code-eliminates all ALU and texture fetches feeding provably unread MRT attachments
     * while preserving every live output, every {@code discard}, and every image store.
     *
     * <p>Returns {@code null} when {@code deadOutputLocations} is empty or no matching output
     * declaration is stripped. Dual-source {@code index = ...} outputs and interface blocks are
     * left untouched conservatively.
     */
    static @Nullable String stripDeadFragOutputs(
            String loweredFragment, java.util.Set<Integer> deadOutputLocations) {
        if (loweredFragment == null || loweredFragment.isEmpty()
                || deadOutputLocations == null || deadOutputLocations.isEmpty()
                || !loweredFragment.contains("layout")) {
            // Every declaration the pattern can match starts with the
            // literal layout, so a source without it strips nothing and
            // returns null without the whole-source regex scan.
            return null;
        }
        java.util.regex.Matcher m = FRAG_LAYOUT_OUT_LOC_PATTERN.matcher(loweredFragment);
        // The builder (and its source-length backing array) is only built
        // at the first output actually stripped: a source whose dead
        // locations match nothing returns null below and never pays for
        // a copy buffer it would only throw away.
        StringBuilder out = null;
        int lastEnd = 0;
        while (m.find()) {
            int loc = Integer.parseInt(m.group(1));
            if (!deadOutputLocations.contains(loc)) {
                continue;
            }
            String matched = m.group(0);
            if (matched.contains("index")) {
                continue; // Dual-source blending output: keep conservatively.
            }
            int semi = loweredFragment.indexOf(';', m.end());
            int brace = loweredFragment.indexOf('{', m.end());
            if (brace >= 0 && (semi < 0 || brace < semi)) {
                continue; // Output interface block: keep conservatively.
            }
            int bracket = loweredFragment.indexOf('[', m.end());
            if (bracket >= 0 && (semi < 0 || bracket < semi)) {
                continue; // Array fragment output spans multiple locations: keep conservatively.
            }
            if (out == null) {
                out = new StringBuilder(loweredFragment.length());
            }
            out.append(loweredFragment, lastEnd, m.start());
            lastEnd = m.end();
        }
        if (out == null) {
            return null;
        }
        out.append(loweredFragment, lastEnd, loweredFragment.length());
        return out.toString();
    }

    /**
     * Matches vertex stage {@code layout(location = N) ... out <type>} declarations (with optional
     * interpolation qualifiers before or after {@code layout(...)}). Group 1 is the integer location;
     * group 2 is the first token after {@code out} (the type name, or block name if followed by '{').
     */
    java.util.regex.Pattern VERT_LAYOUT_OUT_PATTERN = java.util.regex.Pattern.compile(
            "(?:(?:flat|noperspective|smooth|centroid|sample|invariant|precise)\\s+)*"
                    + "layout\\s*\\([^)]*\\blocation\\s*=\\s*(\\d+)[^)]*\\)\\s*"
                    + "(?:(?:flat|noperspective|smooth|centroid|sample|invariant|precise)\\s+)*"
                    + "out\\s+([A-Za-z_]\\w*)");

    java.util.regex.Pattern VERT_OUT_BLOCK_PATTERN = java.util.regex.Pattern.compile(
            "\\blayout\\s*\\([^)]*\\blocation\\s*=\\s*\\d+[^)]*\\)[^;{}]*\\bout\\s+[A-Za-z_]\\w*\\s*\\{");

    /**
     * Converts unreferenced vertex stage {@code layout(location = N) out ...} varying declarations
     * in lowered Vulkan GLSL 450 source into plain module-scope globals so {@code shaderc -O}
     * dead-code-eliminates normals, tangents, lightmaps, fog, shadow coordinates, and other
     * shading-only varyings during {@code DEPTH_PREPASS} while preserving {@code gl_Position},
     * built-ins, and every location in {@code requiredOutputLocations}.
     *
     * <p>Returns {@code null} if the source declares a location-qualified output interface block
     * or if no output declaration is stripped.
     */
    static @Nullable String stripVertOutputsForDepthPrepass(
            String loweredVertex, java.util.Set<Integer> requiredOutputLocations) {
        if (loweredVertex == null || loweredVertex.isEmpty()
                || !loweredVertex.contains("layout")) {
            // Both patterns below require the literal layout, so a source
            // without it strips nothing and returns null without either
            // whole-source regex scan.
            return null;
        }
        if (VERT_OUT_BLOCK_PATTERN.matcher(loweredVertex).find()) {
            return null;
        }
        java.util.Set<Integer> required = requiredOutputLocations == null
                ? java.util.Set.of() : requiredOutputLocations;
        java.util.regex.Matcher m = VERT_LAYOUT_OUT_PATTERN.matcher(loweredVertex);
        // Lazy for the same reason as stripDeadFragOutputs: a source with
        // nothing to strip returns null and must not first allocate a
        // source-length copy buffer.
        StringBuilder out = null;
        int lastEnd = 0;
        while (m.find()) {
            int loc = Integer.parseInt(m.group(1));
            String typeToken = m.group(2);
            boolean keep = required.contains(loc);
            if (!keep && !required.isEmpty()) {
                int semi = loweredVertex.indexOf(';', m.end());
                int bracket = loweredVertex.indexOf('[', m.end());
                if (bracket >= 0 && (semi < 0 || bracket < semi)) {
                    // Array varyings occupy multiple consecutive locations; keep conservatively.
                    keep = true;
                }
            }
            if (!keep && !required.isEmpty() && typeToken.startsWith("mat")) {
                // Matrices occupy up to 4 consecutive locations; keep conservatively if any overlaps.
                for (int offset = 1; offset <= 3; offset++) {
                    if (required.contains(loc + offset)) {
                        keep = true;
                        break;
                    }
                }
            }
            if (!keep) {
                if (out == null) {
                    out = new StringBuilder(loweredVertex.length());
                }
                out.append(loweredVertex, lastEnd, m.start());
                out.append(typeToken);
                lastEnd = m.end();
            }
        }
        if (out == null) {
            return null;
        }
        out.append(loweredVertex, lastEnd, loweredVertex.length());
        return out.toString();
    }

    /**
     * Declares {@code invariant gl_Position} in a lowered vertex source.
     *
     * <p>Opaque pack terrain is drawn twice, depth first and then colour with an
     * {@code EQUAL} depth test, through two vertex modules (the depth one drops the
     * varyings) and always through two pipelines. Without the qualifier a driver may
     * round the same position expression differently in each, and every pixel whose
     * depths differ loses its colour: BSL showed sky-coloured stripes across logs,
     * grass and leaves.
     */
    static String declareInvariantPosition(String loweredVertex) {
        // Two candidate passes instead of the two whole-source regex scans
        // this used to run on every lowered vertex shader: an unanchored
        // invariant-declaration pattern retried at every character, then a
        // multiline directive pattern doing the same to find where the
        // declaration lands. Each pass only parses where its literal
        // already matched (indexOf), with exactly the patterns' rulings.
        if (invariantPositionDeclared(loweredVertex)) {
            return loweredVertex;
        }
        int insertAt = lastVersionOrExtensionDirectiveEnd(loweredVertex);
        return loweredVertex.substring(0, insertAt) + "invariant gl_Position;\n"
                + loweredVertex.substring(insertAt);
    }

    // Exactly \\binvariant\\s+gl_Position\\s*;: the word boundary is the
    // ASCII one (a non-ASCII neighbour is a boundary, a letter, digit or
    // underscore is not), except that a non-spacing mark before the word
    // joins its base character - with a letter or digit base there is no
    // boundary (a letter, a combining mark, then the word never matched), while a mark on a space,
    // an underscore or nothing is a boundary. \\s is space, tab, newline,
    // vertical tab, form feed or carriage return - a non-breaking-space
    // gap never matched. A refused occurrence advances by one, so a
    // declaration starting inside it is still found.
    private static boolean invariantPositionDeclared(String source) {
        for (int at = source.indexOf("invariant"); at >= 0;
                at = source.indexOf("invariant", at + 1)) {
            if (!isWordBoundaryBefore(source, at)) {
                continue;
            }
            int i = at + "invariant".length();
            if (i >= source.length() || !isRegexWhitespace(source.charAt(i))) {
                continue;
            }
            while (i < source.length() && isRegexWhitespace(source.charAt(i))) {
                i++;
            }
            if (!source.startsWith("gl_Position", i)) {
                continue;
            }
            int j = i + "gl_Position".length();
            while (j < source.length() && isRegexWhitespace(source.charAt(j))) {
                j++;
            }
            if (j < source.length() && source.charAt(j) == ';') {
                return true;
            }
        }
        return false;
    }

    // Exactly the end of the last (?m)^[ \\t]*#[ \\t]*(?:version|extension)
    // \\b[^\\n]*\\n match, or 0 when none matches. A candidate word only
    // counts when walking back from it crosses nothing but spaces and tabs,
    // then the '#', then nothing but spaces and tabs to the start of the
    // source or a line terminator (newline, carriage return, NEL, LS or
    // PS - the multiline anchor's set); a glued word (versionx) fails the
    // ASCII boundary after it (a non-spacing mark glued to it also fails
    // the boundary, as it joins the word's last letter), and a directive
    // line with no newline after it never matched. A candidate inside an
    // earlier match's line ends
    // at that same newline, so taking the last candidate end lands where
    // the matcher's last match ended.
    private static int lastVersionOrExtensionDirectiveEnd(String source) {
        int insertAt = 0;
        int versionAt = source.indexOf("version");
        int extensionAt = source.indexOf("extension");
        while (versionAt >= 0 || extensionAt >= 0) {
            int at;
            int wordLength;
            if (extensionAt < 0 || (versionAt >= 0 && versionAt < extensionAt)) {
                at = versionAt;
                wordLength = "version".length();
                versionAt = source.indexOf("version", at + 1);
            } else {
                at = extensionAt;
                wordLength = "extension".length();
                extensionAt = source.indexOf("extension", at + 1);
            }
            int after = at + wordLength;
            if (after < source.length() && (isAsciiWord(source.charAt(after))
                    || Character.getType(source.codePointAt(after))
                            == Character.NON_SPACING_MARK)) {
                continue;
            }
            // Validate the line anchor before scanning for the newline, so
            // a single line full of version/extension tokens stays linear
            // instead of rescanning to the line end per token.
            int i = at - 1;
            while (i >= 0 && (source.charAt(i) == ' ' || source.charAt(i) == '\t')) {
                i--;
            }
            if (i < 0 || source.charAt(i) != '#') {
                continue;
            }
            i--;
            while (i >= 0 && (source.charAt(i) == ' ' || source.charAt(i) == '\t')) {
                i--;
            }
            if (i >= 0 && !isLineTerminator(source.charAt(i))) {
                continue;
            }
            int newline = source.indexOf('\n', after);
            if (newline < 0) {
                break;
            }
            insertAt = newline + 1;
        }
        return insertAt;
    }

    // The boundary before a word starting at at, mirroring the regex
    // engine's: an ASCII word character before it means no boundary, and
    // so does a run of non-spacing marks whose base character is a letter
    // or digit; anything else (including a mark run on a space, an
    // underscore or the start of the source) is a boundary.
    private static boolean isWordBoundaryBefore(String source, int at) {
        if (at == 0) {
            return true;
        }
        char before = source.charAt(at - 1);
        if (isAsciiWord(before)) {
            return false;
        }
        if (Character.getType(before) != Character.NON_SPACING_MARK) {
            return true;
        }
        int i = at - 1;
        while (i >= 0 && Character.getType(source.charAt(i))
                == Character.NON_SPACING_MARK) {
            i--;
        }
        return i < 0 || !Character.isLetterOrDigit(source.charAt(i));
    }

    private static boolean isAsciiWord(char c) {
        return c == '_' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9');
    }

    private static boolean isRegexWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == 0x0B || c == '\f' || c == '\r';
    }

    private static boolean isLineTerminator(char c) {
        return c == '\n' || c == '\r' || c == 0x85 || c == 0x2028 || c == 0x2029;
    }

    private static boolean spirvHasDiscardOp(int[] words) {
        if (words == null || words.length < 5 || words[0] != SpirvModuleBundle.SPIRV_MAGIC) {
            return false;
        }
        int i = 5;
        while (i < words.length) {
            int header = words[i];
            int wordCount = header >>> 16;
            int opcode = header & 0xFFFF;
            if (wordCount <= 0 || i + wordCount > words.length) {
                break;
            }
            // OpKill (252), OpDemoteToHelperInvocation (238) or OpTerminateInvocation
            // (4416): the same set PackFrameExecutor.fragmentHasDiscard scans, so a
            // demote-only fragment also keeps the colour vertex for the prepass.
            if (opcode == 252 || opcode == 238 || opcode == 4416) {
                return true;
            }
            i += wordCount;
        }
        return false;
    }

    /**
     * The vertex-output locations a stripped depth-prepass vertex must keep, or
     * {@code null} when no stripped vertex may replace the colour vertex: the
     * colour pass tests depth with {@code EQUAL}, so a discard-carrying
     * fragment's prepass must produce bit-identical depth - a separately
     * compiled minimal vertex does not guarantee that for wind-displaced cutout
     * geometry (Dec 19, 2026 leaf sky holes). Discard-free (and MAIN_SOLID
     * depth-only) prepasses keep no varying at all.
     */
    static @Nullable java.util.Set<Integer> depthPrepassVertexLiveOutputs(boolean fragmentHasDiscard) {
        return fragmentHasDiscard ? null : java.util.Set.of();
    }

    /**
     * As {@link #compileGraphics(String, String, String, String, PackUniformLayout)}, also
     * compiling a stripped depth-prepass vertex module for opaque terrain passes
     * ({@code MAIN_SOLID} / {@code MAIN_CUTOUT}). The prepass fragment is not a separate
     * module: discard-carrying programs run the colour fragment in the prepass.
     */
    default CompiledProgram compileGraphicsOpaqueTerrain(
            String programName,
            String vertexGlsl,
            String fragmentGlsl,
            @Nullable String geometryGlsl,
            @Nullable PackUniformLayout uniformLayout) {
        return compileGraphics(programName, vertexGlsl, fragmentGlsl, geometryGlsl, uniformLayout);
    }

    CompiledProgram compileGraphics(
            String programName,
            String vertexGlsl,
            String fragmentGlsl,
            @Nullable String geometryGlsl);

    /**
     * As {@link #compileGraphics(String, String, String, String)}, with the pack
     * plan's uniform layout the lowered block must agree with (see
     * {@code ModGlslTranslator.translatePack} with a layout). Compilers that do not
     * lower through the translator ignore the layout.
     */
    default CompiledProgram compileGraphics(
            String programName,
            String vertexGlsl,
            String fragmentGlsl,
            @Nullable String geometryGlsl,
            @Nullable PackUniformLayout uniformLayout) {
        return compileGraphics(programName, vertexGlsl, fragmentGlsl, geometryGlsl);
    }

    /**
     * As {@link #compileGraphics(String, String, String, String, PackUniformLayout)}, for
     * the Lane 2 catalog programs only (pack conversion audit P0-4): the lowered
     * program carries the per-draw supply in its native form - the draw record
     * array declared in its binding plan at {@code PackDrawData.BINDING}, the
     * per-draw fields out of the frame block, the atlas sampler in the
     * material set. Compilers that do not lower through the translator compile
     * it as an ordinary graphics program.
     */
    default CompiledProgram compileGraphicsWindowSupply(
            String programName,
            String vertexGlsl,
            String fragmentGlsl,
            @Nullable String geometryGlsl,
            @Nullable PackUniformLayout uniformLayout) {
        return compileGraphics(programName, vertexGlsl, fragmentGlsl, geometryGlsl, uniformLayout);
    }

    /**
     * As {@link #compileGraphics(String, String, String, String, PackUniformLayout)}, for
     * the pack's FINAL pass only (P21): the one program that renders into the swapchain
     * image, whose fragment stage takes the branchless {@code facet_fragCoordY} injection
     * when it reads window coordinates. Compilers that do not lower through the translator
     * compile it as an ordinary graphics program.
     */
    default CompiledProgram compileGraphicsFinalPass(
            String programName,
            String vertexGlsl,
            String fragmentGlsl,
            @Nullable String geometryGlsl,
            @Nullable PackUniformLayout uniformLayout) {
        return compileGraphics(programName, vertexGlsl, fragmentGlsl, geometryGlsl, uniformLayout);
    }

    /**
     * As {@link #compileGraphics(String, String, String, String, PackUniformLayout)}, for a
     * RenderGraph-selected half-resolution fullscreen pass whose fragment stage reads
     * {@code gl_FragCoord}: injects the branchless 8-byte {@code facet_fragCoordScaleBias} push
     * constant at offset 0 so half-res execution maps {@code gl_FragCoord.xy} to full-res texels
     * ({@code (2.0, 0.5)}) while full-res execution stays bit-identical ({@code (1.0, 0.0)}).
     */
    default CompiledProgram compileGraphicsHalfResPass(
            String programName,
            String vertexGlsl,
            String fragmentGlsl,
            @Nullable String geometryGlsl,
            @Nullable PackUniformLayout uniformLayout) {
        return compileGraphics(programName, vertexGlsl, fragmentGlsl, geometryGlsl, uniformLayout);
    }

    /**
     * As {@link #compileGraphics(String, String, String, String, PackUniformLayout)}, demoting
     * the fragment output locations in {@code deadOutputLocations} (proven unread by
     * {@link org.soutalab.facet.core.shader.PackPlanOptimizer}) to local globals before
     * {@code shaderc -O} so all dead MRT ALU and texture fetches are eliminated.
     */
    default CompiledProgram compileGraphicsWithDeadOutputs(
            String programName,
            String vertexGlsl,
            String fragmentGlsl,
            @Nullable String geometryGlsl,
            @Nullable PackUniformLayout uniformLayout,
            java.util.Set<Integer> deadOutputLocations,
            boolean halfResFragCoord) {
        return halfResFragCoord
                ? compileGraphicsHalfResPass(programName, vertexGlsl, fragmentGlsl, geometryGlsl, uniformLayout)
                : compileGraphics(programName, vertexGlsl, fragmentGlsl, geometryGlsl, uniformLayout);
    }

    @Nullable
    default CompiledProgram compileCompute(String programName, String computeGlsl) {
        return null;
    }

    /**
     * As {@link #compileCompute(String, String)}, with the pack plan's uniform
     * layout: a compute source's loose (block-less) uniforms are the pack
     * uniforms, and lowering them into a block matching the layout is what
     * makes the source compilable as GLSL for Vulkan at all. Compilers that
     * do not lower ignore the layout.
     */
    @Nullable
    default CompiledProgram compileCompute(String programName, String computeGlsl,
                                           @Nullable PackUniformLayout uniformLayout) {
        return compileCompute(programName, computeGlsl);
    }

    /** One loose (block-less, non-opaque) uniform declaration of a shader source. */
    record LooseUniform(String name, String glslType, int arrayLength,
                        @Nullable float[] defaultValue) {
        LooseUniform(String name, String glslType, int arrayLength) {
            this(name, glslType, arrayLength, null);
        }
    }

    /** Strips C/GLSL line and block comments so commented-out uniform lines are never harvested. */
    private static String stripGlslComments(String glsl) {
        if (glsl == null || (!glsl.contains("//") && !glsl.contains("/*"))) {
            return glsl == null ? "" : glsl;
        }
        StringBuilder out = new StringBuilder(glsl.length());
        int n = glsl.length();
        for (int i = 0; i < n; i++) {
            char c = glsl.charAt(i);
            if (c == '/' && i + 1 < n && glsl.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && glsl.charAt(i) != '\n') {
                    i++;
                }
                if (i < n) {
                    out.append('\n');
                }
            } else if (c == '/' && i + 1 < n && glsl.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(glsl.charAt(i) == '*' && glsl.charAt(i + 1) == '/')) {
                    if (glsl.charAt(i) == '\n') {
                        out.append('\n');
                    }
                    i++;
                }
                i++;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /**
     * The loose uniform declarations of a source, in source order (S1 / P2-1 unified harvest).
     * Names are reported as the source's GL names: a reserved word the shader transform left
     * escaped as {@code facet_resv_} (or this lowering's {@code facet_r_}) maps back before
     * the harvest becomes a layout field.
     */
    static List<LooseUniform> scanLooseUniforms(String glsl) {
        if (glsl == null || glsl.isEmpty()) {
            return List.of();
        }
        String cleaned = ModGlslTranslator.normalizeReservedNames(stripGlslComments(glsl));
        List<LooseUniform> found = new ArrayList<>();
        // The symbolic-size defines are only consulted for a declarator whose
        // array size is a name, so the two whole-source scans that collect
        // them wait for the first such declarator: a source whose loose
        // uniforms are all scalar or numeric-sized (the common case) never
        // pays either scan, and a source that does need them collects the
        // same map from the same cleaned text, so resolution is unchanged.
        java.util.Map<String, Integer> sizeDefines = null;
        java.util.regex.Matcher matcher = LOOSE_UNIFORM_PATTERN.matcher(cleaned);
        while (matcher.find()) {
            String type = matcher.group(1);
            for (Declarator declarator : parseDeclarators(matcher.group(2))) {
                if (sizeDefines == null && hasSymbolicSize(declarator)) {
                    sizeDefines = scanSizeDefines(cleaned);
                }
                Integer arrayLength = resolveArrayLength(declarator, sizeDefines);
                if (arrayLength == null) {
                    continue;
                }
                String name = ModGlslTranslator.glName(declarator.name());
                float[] defaultValue = declarator.initializer() == null
                        ? null
                        : ModGlslTranslator.tryEvaluateUniformInitializer(
                                type, name, arrayLength, declarator.initializer());
                found.add(new LooseUniform(name, type, arrayLength, defaultValue));
            }
        }
        return List.copyOf(found);
    }

    /** One declarator of a uniform declaration: name, raw array-size token, raw text, optional initializer. */
    record Declarator(String name, @Nullable String sizeToken, String raw,
                      @Nullable String initializer) {
    }

    // The declarator-head and size-define patterns, compiled once:
    // parseDeclarators recompiled its pattern for every declarator and
    // scanSizeDefines recompiled both of its patterns on every loose-uniform
    // scan. The pattern texts are unchanged and Pattern is immutable, so the
    // shared patterns match identically; each call still gets its own
    // Matcher, so nothing here can drift or need sync.
    java.util.regex.Pattern DECLARATOR_HEAD_PATTERN =
            java.util.regex.Pattern.compile("^(\\w+)\\s*(?:\\[\\s*(\\d+|\\w+)\\s*\\])?$");

    java.util.regex.Pattern SIZE_DEFINE_PATTERN =
            java.util.regex.Pattern.compile("#define\\s+(\\w+)\\s+(\\d+)");

    java.util.regex.Pattern SIZE_CONST_INT_PATTERN =
            java.util.regex.Pattern.compile("const\\s+int\\s+(\\w+)\\s*=\\s*(\\d+)\\s*;");

    /**
     * Splits a declaration's declarator list on its top-level commas and
     * reads each declarator's name, array-size token, and optional constant initializer.
     */
    static List<Declarator> parseDeclarators(String listText) {
        List<Declarator> declarators = new ArrayList<>();
        int depth = 0;
        int partStart = 0;
        for (int i = 0; i <= listText.length(); i++) {
            char c = i < listText.length() ? listText.charAt(i) : ',';
            if (c == '(' || c == '[') {
                depth++;
            } else if (c == ')' || c == ']') {
                depth--;
            }
            if (c == ',' && depth == 0) {
                String part = asciiTrim(listText.substring(partStart, i));
                partStart = i + 1;
                if (part.isEmpty()) {
                    continue;
                }
                String head = part;
                String initializer = null;
                int equals = head.indexOf('=');
                if (equals >= 0) {
                    initializer = asciiTrim(head.substring(equals + 1));
                    head = asciiTrim(head.substring(0, equals));
                }
                java.util.regex.Matcher nameMatcher = DECLARATOR_HEAD_PATTERN.matcher(head);
                if (nameMatcher.matches()) {
                    declarators.add(new Declarator(
                            nameMatcher.group(1), nameMatcher.group(2), part, initializer));
                }
            }
        }
        return declarators;
    }

    /** Trims ASCII whitespace only; GLSL whitespace is ASCII, so a control pad stays attached. */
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
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\u000b' || c == '\f';
    }

    /** Integer array sizes a source spells symbolically: {@code #define} and {@code const int}. */
    private static java.util.Map<String, Integer> scanSizeDefines(String glsl) {
        java.util.Map<String, Integer> defines = new java.util.HashMap<>();
        java.util.regex.Matcher defineMatcher = SIZE_DEFINE_PATTERN.matcher(glsl);
        while (defineMatcher.find()) {
            defines.put(defineMatcher.group(1), Integer.valueOf(defineMatcher.group(2)));
        }
        java.util.regex.Matcher constMatcher = SIZE_CONST_INT_PATTERN.matcher(glsl);
        while (constMatcher.find()) {
            defines.put(constMatcher.group(1), Integer.valueOf(constMatcher.group(2)));
        }
        return defines;
    }

    /**
     * A declarator's array length in the layout's convention (0 = not an
     * array - the same convention the graphics translator's members and
     * the packer's extras carry, so a uniform harvested from a compute
     * source gets the same std140 geometry as the same uniform harvested
     * from a graphics source), or null when the size is symbolic and
     * unresolved.
     */
    private static Integer resolveArrayLength(Declarator declarator,
                                              java.util.Map<String, Integer> sizeDefines) {
        if (declarator.sizeToken() == null) {
            return 0;
        }
        String token = declarator.sizeToken();
        if (allDigits(token)) {
            return Integer.valueOf(token);
        }
        return sizeDefines == null ? null : sizeDefines.get(token);
    }

    /** Whether a declarator's array size is a name the size defines must resolve. */
    private static boolean hasSymbolicSize(Declarator declarator) {
        String token = declarator.sizeToken();
        return token != null && !allDigits(token);
    }

    // Every sized declarator judged its size token through a
    // chars().allMatch(Character::isDigit) stream pipeline twice on
    // pack compile (hasSymbolicSize, then resolveArrayLength). This
    // in-place scan judges the same UTF-16 code units with the same
    // Character.isDigit ruling - a Unicode digit still counts, a
    // superscript still does not, and the empty token still reads as
    // all-digits - without building a stream per judgement. ASCII
    // digits, the spelling packs actually use, skip the
    // Character.isDigit call.
    // Package-private for the contract test.
    static boolean allDigits(String token) {
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c >= '0' && c <= '9') {
                continue;
            }
            if (!Character.isDigit(c)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Loose uniform declarations: a built-in non-opaque type, an optional
     * precision qualifier, and a declarator list - several declarators may
     * share one declaration, and an array size may be a number or a
     * symbolic constant. Block declarations never match (their type is a
     * user identifier), and neither do opaque types (samplers, images,
     * textures). The type vocabulary is exactly the set the plan layout
     * carries a field type for - the single-precision family, the double
     * family, and the non-square matrices of both (R-261): a type with no
     * plan field type stays unmatched on purpose, because matching it here
     * would only move its refusal from the per-program skip to the whole
     * pack compile.
     */
    java.util.regex.Pattern LOOSE_UNIFORM_PATTERN = java.util.regex.Pattern.compile(
            "(?:layout\\s*\\([^)]*\\)\\s*)?uniform\\s+(?:(?:lowp|mediump|highp)\\s+)?"
                    + "(float|int|uint|bool|vec[234]|ivec[234]|uvec[234]|bvec[234]"
                    + "|mat[234](?:x[234])?|double|dvec[234]|dmat[234](?:x[234])?)"
                    + "\\s+([^;]+);");

    /** The compute module words of a program returned by {@link #compileCompute}. */
    static int[] computeWords(CompiledProgram compiled) {
        return compiled.spirv().vertexWords();
    }

    /**
     * Pack programs whose fragment modules are never lowered by {@link SpirvFloat16Pass},
     * by source name. An entry is admitted only with presented-frame evidence that the
     * FP16 lowering breaks that program's output while the FP32 module is correct.
     *
     * <p>{@code gbuffers_skybasic}: on RADV, the FP16 lowering of BSL's sky-gradient
     * program destroys the presented sky (the upper sky and the horizon band render
     * near-black; terrain, forest and water are unaffected). The module is 3,445 words,
     * below the Intel size gate's 5,000-word floor, so it is lowered only where no size
     * gate applies and the defect never appears on Intel. Evidence:
     * FP16-646-AB-2026-12-06.md (A/B presented frames) and
     * FP16-SKY-FIX-2026-12-06.md (program identification).
     *
     * <p>{@code deferred1}: excluding gbuffers_skybasic alone did not cure the sky
     * (LEG646-SKY-2026-12-06), and the single-program bisection on the same jar
     * (FP16-BISECT2-2026-12-06) isolated the seat here: with only deferred1 excluded
     * via the probe, the horizon-band dark-pixel rate fell from the defective 0.0785
     * (S0 baseline) to 0.0000, while excluding composite7 alone left it at 0.0754.
     */
    Set<String> FP16_EXCLUDED_PROGRAMS = Set.of("gbuffers_skybasic", "deferred1");

    /**
     * Whether {@code programName}'s fragment module is kept FP32: membership in the
     * static {@link #FP16_EXCLUDED_PROGRAMS} set, or naming by the diagnostic probe
     * {@code facet.pack.fp16Exclude} inside {@code -Dfacet.debug.probes} (a
     * '+'-separated list of additional program names; the probe list itself is
     * comma-separated, so the value cannot carry commas). The probe exists to
     * bisect a presented-frame FP16 defect across candidate programs on one jar
     * (LEG646-SKY-2026-12-06: the skybasic exclusion alone did not cure the sky,
     * so the seat is another program in the sky/composite chain); a program is
     * admitted to the static set only on the evidence that hunt produces.
     */
    /**
     * Whether the {@code facet.pack.noFp16} FP16 kill switch is on. The key is
     * registered in {@code FacetDebugFlags.REGISTERED_PROPERTIES} as a direct
     * property, but it was read only through {@code FacetDebugFlags.probeBool},
     * which searches the {@code facet.debug.probes} token list and never the
     * direct property - so {@code -Dfacet.pack.noFp16=true} was silently
     * ignored and FP16 lowering still ran. A non-blank direct value now wins,
     * an ASCII-blank direct value falls through to the probe token (the
     * shadow-cache {@code propertyOrProbe} precedent), and probe-only
     * configurations resolve exactly as before, through the same
     * {@code DebugProps.parse} grammar {@code probeBool} used. Pure and
     * package-visible so the contract test can drive it.
     */
    static boolean noFp16(String direct, String probe) {
        String selected = direct != null && !asciiTrim(direct).isEmpty() ? direct : probe;
        return org.soutalab.facet.core.DebugProps.parse(selected, false);
    }

    /**
     * Whether the {@code facet.pack.fp16TypeLevel} type-level FP16 rewrite
     * (#643) is selected. The key is registered in
     * {@code FacetDebugFlags.REGISTERED_PROPERTIES} as a direct property, but
     * it was read only through {@code FacetDebugFlags.probeBool}, which
     * searches the {@code facet.debug.probes} token list and never the direct
     * property - so {@code -Dfacet.pack.fp16TypeLevel=true} was silently
     * ignored and the value-level pass ran instead of the type-level rewrite
     * the leg asked for, with nothing distinguishing the two in the FP16
     * readout. A non-blank direct value now wins, an ASCII-blank direct value
     * falls through to the probe token (the {@link #noFp16} precedent), and
     * probe-only configurations resolve exactly as before, through the same
     * {@code DebugProps.parse} grammar {@code probeBool} used. Pure and
     * package-visible so the contract test can drive it.
     */
    static boolean fp16TypeLevel(String direct, String probe) {
        String selected = direct != null && !asciiTrim(direct).isEmpty() ? direct : probe;
        return org.soutalab.facet.core.DebugProps.parse(selected, false);
    }

    /**
     * Whether every FP16 form is suppressed for {@code programName}: membership
     * in the exclusion set, or the {@code facet.pack.noFp16} kill switch. This
     * is the one gate all FP16 forms answer to - the type-level and value-level
     * lowerings and the RelaxedPrecision decoration rewrite in
     * {@code compileLowered}, and the RADV fullscreen lowering
     * ({@link SpirvRadvFp16Pass}) applied by {@code FacetPackCompiler}. #3515
     * recorded the last two running outside the gate, so a program the
     * exclusion set protects (and a user who set the kill switch) still
     * received FP16 forms through them.
     */
    static boolean fp16LoweringSuppressed(String programName) {
        return isFp16Excluded(programName) || noFp16(System.getProperty("facet.pack.noFp16"),
                org.soutalab.facet.core.FacetDebugFlags.probeString("facet.pack.noFp16"));
    }

    private static boolean isFp16Excluded(String programName) {
        if (FP16_EXCLUDED_PROGRAMS.contains(programName)) {
            return true;
        }
        String extra = org.soutalab.facet.core.FacetDebugFlags.probeString("facet.pack.fp16Exclude");
        if (extra == null || extra.isBlank()) {
            return false;
        }
        for (String name : extra.split("\\+")) {
            if (asciiTrim(name).equals(programName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Default production compiler backed by Facet's {@link ModGlslTranslator} (Vulkan GLSL 450
     * lowering + fractional pow NaN guard + std140 UBO packing) and {@link ModShaderCompiler}
     * (LWJGL shaderc + SpirvDiskCache).
     */
    PackSpirvCompiler SHADERC = new PackSpirvCompiler() {
        @Override
        public CompiledProgram compileGraphics(
                String programName,
                String vertexGlsl,
                String fragmentGlsl,
                @Nullable String geometryGlsl) {
            return compileGraphics(programName, vertexGlsl, fragmentGlsl, geometryGlsl, null);
        }

        @Override
        public CompiledProgram compileGraphics(
                String programName,
                String vertexGlsl,
                String fragmentGlsl,
                @Nullable String geometryGlsl,
                @Nullable PackUniformLayout uniformLayout) {
            // translatePack, not translate: the descriptor plan below declares exactly the
            // samplers, the images and the one uniform block, and the pack executor writes
            // exactly those. The GLSM stage-1 extraction would add two more bindings to the
            // SPIR-V that neither side carries (PACK-DEVLOST-DIAGNOSIS-2026-11-30, F1).
            ModGlslTranslator.Result lowered = uniformLayout != null
                    ? ModGlslTranslator.translatePack(vertexGlsl, fragmentGlsl, geometryGlsl, uniformLayout)
                    : ModGlslTranslator.translatePack(vertexGlsl, fragmentGlsl, geometryGlsl);
            return compileLowered(programName, lowered, geometryGlsl, false, false);
        }

        @Override
        public CompiledProgram compileGraphicsOpaqueTerrain(
                String programName,
                String vertexGlsl,
                String fragmentGlsl,
                @Nullable String geometryGlsl,
                @Nullable PackUniformLayout uniformLayout) {
            ModGlslTranslator.Result lowered = uniformLayout != null
                    ? ModGlslTranslator.translatePack(vertexGlsl, fragmentGlsl, geometryGlsl, uniformLayout)
                    : ModGlslTranslator.translatePack(vertexGlsl, fragmentGlsl, geometryGlsl);
            return compileLowered(programName, lowered, geometryGlsl, false, true);
        }

        @Override
        public CompiledProgram compileGraphicsWindowSupply(
                String programName,
                String vertexGlsl,
                String fragmentGlsl,
                @Nullable String geometryGlsl,
                @Nullable PackUniformLayout uniformLayout) {
            // translatePackWindow, not translatePack: the catalog programs are
            // the window draws' programs, and their per-draw supply takes the
            // draw-record form (P0-4). The plan below declares the record
            // array beside the samplers, the images and the uniform block.
            ModGlslTranslator.Result lowered = ModGlslTranslator.translatePackWindow(
                    vertexGlsl, fragmentGlsl, geometryGlsl, uniformLayout);
            return compileLowered(programName, lowered, geometryGlsl, true, false);
        }

        @Override
        public CompiledProgram compileGraphicsFinalPass(
                String programName,
                String vertexGlsl,
                String fragmentGlsl,
                @Nullable String geometryGlsl,
                @Nullable PackUniformLayout uniformLayout) {
            // The final pass is the one pack program whose target can be the borrowed
            // present image: its lowering is the pack lowering plus the P21 flip injection
            // (the injection rides the pipeline layout's push range, not the uniform
            // layout, so it applies with or without one).
            ModGlslTranslator.Result lowered = ModGlslTranslator.translatePackFinalPass(
                    vertexGlsl, fragmentGlsl, geometryGlsl, uniformLayout);
            return compileLowered(programName, lowered, geometryGlsl, false, false);
        }

        @Override
        public CompiledProgram compileGraphicsHalfResPass(
                String programName,
                String vertexGlsl,
                String fragmentGlsl,
                @Nullable String geometryGlsl,
                @Nullable PackUniformLayout uniformLayout) {
            ModGlslTranslator.Result lowered = ModGlslTranslator.translatePackHalfResPass(
                    vertexGlsl, fragmentGlsl, geometryGlsl, uniformLayout);
            return compileLowered(programName, lowered, geometryGlsl, false, false);
        }

        @Override
        public CompiledProgram compileGraphicsWithDeadOutputs(
                String programName,
                String vertexGlsl,
                String fragmentGlsl,
                @Nullable String geometryGlsl,
                @Nullable PackUniformLayout uniformLayout,
                java.util.Set<Integer> deadOutputLocations,
                boolean halfResFragCoord) {
            ModGlslTranslator.Result lowered = halfResFragCoord
                    ? ModGlslTranslator.translatePackHalfResPass(vertexGlsl, fragmentGlsl, geometryGlsl, uniformLayout)
                    : (uniformLayout != null
                            ? ModGlslTranslator.translatePack(vertexGlsl, fragmentGlsl, geometryGlsl, uniformLayout)
                            : ModGlslTranslator.translatePack(vertexGlsl, fragmentGlsl, geometryGlsl));
            String strippedFrag = lowered.ok()
                    ? stripDeadFragOutputs(lowered.fragment(), deadOutputLocations)
                    : null;
            return compileLowered(programName, lowered, geometryGlsl, false, false, strippedFrag);
        }

        /** Unwraps one stage-compile future, keeping the serial form's exception shape. */
        private static byte[] awaitStage(java.util.concurrent.Future<byte[]> future) {
            try {
                return future.get();
            } catch (java.util.concurrent.ExecutionException failure) {
                Throwable cause = failure.getCause();
                throw cause instanceof RuntimeException runtime ? runtime
                        : new IllegalStateException("pack stage compile failed", cause);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while compiling a pack stage", interrupted);
            }
        }

        private CompiledProgram compileLowered(
                String programName, ModGlslTranslator.Result lowered,
                @Nullable String geometryGlsl, boolean windowSupply,
                boolean compileDepthPrepass) {
            return compileLowered(programName, lowered, geometryGlsl, windowSupply, compileDepthPrepass, null);
        }

        private CompiledProgram compileLowered(
                String programName, ModGlslTranslator.Result lowered,
                @Nullable String geometryGlsl, boolean windowSupply,
                boolean compileDepthPrepass,
                @Nullable String fragmentOverride) {
            if (!lowered.ok()) {
                throw new IllegalStateException(
                        "Failed to lower shader program '" + programName + "' to Vulkan GLSL 450: " + lowered.failure());
            }
            if (geometryGlsl != null && lowered.geometry() == null) {
                // The lowering succeeded but produced no geometry module for a
                // program that declares one: a compiler bug, refused here
                // instead of silently dropping the stage the pack asked for.
                throw new IllegalStateException("Failed to lower shader program '" + programName
                        + "' to Vulkan GLSL 450: the geometry stage was not lowered");
            }
            // The stage compiles of one program are independent - vertex, fragment,
            // geometry and the depth-prepass fragment all read only the lowered
            // sources - so they run concurrently on STAGE_COMPILE_POOL instead of
            // summing their shaderc times on the calling thread (the serial form
            // is what put ComplementaryReimagined's cold startup past 300 s,
            // G4REMEASURE-2026-12-07). Every future is awaited before any result
            // is used, and the first failure is rethrown in the original stage
            // order, so the observable behaviour matches the serial form apart
            // from the wall clock.
            String vertexSource = compileDepthPrepass && lowered.geometry() == null
                    ? declareInvariantPosition(lowered.vertex()) : lowered.vertex();
            java.util.concurrent.Future<byte[]> vertFuture =
                    STAGE_COMPILE_POOL.submit(() -> ModShaderCompiler.compile(vertexSource, true));
            String effectiveFragBase = fragmentOverride != null ? fragmentOverride : lowered.fragment();
            java.util.concurrent.Future<byte[]> fragFuture = STAGE_COMPILE_POOL.submit(() -> {
                String fragSource = FragmentRegisterPressurePass.apply(effectiveFragBase);
                if (fragSource != lowered.fragment()) {
                    try {
                        return ModShaderCompiler.compile(fragSource, false);
                    } catch (RuntimeException ignored) {
                        if (effectiveFragBase != lowered.fragment() && !fragSource.equals(effectiveFragBase)) {
                            try {
                                return ModShaderCompiler.compile(effectiveFragBase, false);
                            } catch (RuntimeException ignoredOverride) {
                                // Fall through to untransformed lowered fragment source.
                            }
                        }
                        // Defensive fallback: compile the untransformed lowered fragment source.
                        return ModShaderCompiler.compile(lowered.fragment(), false);
                    }
                }
                return ModShaderCompiler.compile(lowered.fragment(), false);
            });
            java.util.concurrent.Future<byte[]> geomFuture = lowered.geometry() == null ? null
                    : STAGE_COMPILE_POOL.submit(
                            () -> ModShaderCompiler.compileGeometry(lowered.geometry()));
            byte[] vertBytes = null;
            byte[] fragBytes = null;
            byte[] geomBytes = null;
            RuntimeException stageFailure = null;
            try {
                vertBytes = awaitStage(vertFuture);
            } catch (RuntimeException failure) {
                stageFailure = failure;
            }
            try {
                fragBytes = awaitStage(fragFuture);
            } catch (RuntimeException failure) {
                if (stageFailure == null) {
                    stageFailure = failure;
                }
            }
            if (geomFuture != null) {
                try {
                    geomBytes = awaitStage(geomFuture);
                } catch (RuntimeException failure) {
                    if (stageFailure == null) {
                        stageFailure = failure;
                    }
                }
            }
            if (stageFailure != null) {
                throw stageFailure;
            }
            boolean constPowDisabled = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.pack.noConstPow");
            int[] vertWords = constPowDisabled
                    ? bytesToWords(vertBytes)
                    : SpirvConstPowPass.rewrite(bytesToWords(vertBytes));
            int[] fragRaw = bytesToWords(fragBytes);
            // The FP16 gate is read before every pass that can introduce an FP16
            // form, the RelaxedPrecision decoration rewrite included: #3515
            // recorded that this rewrite ran ahead of the gate, so an excluded
            // program (and the facet.pack.noFp16 kill switch) still received
            // RelaxedPrecision decorations - the decoration form of the same
            // FP16 exposure the exclusion set exists to keep off the sky chain.
            boolean fp16Excluded = isFp16Excluded(programName);
            boolean fp16Disabled = noFp16(System.getProperty("facet.pack.noFp16"),
                    org.soutalab.facet.core.FacetDebugFlags.probeString("facet.pack.noFp16"));
            int[] fragPre = SpirvPhiWebSplitPass.rewrite(
                    constPowDisabled ? fragRaw : SpirvConstPowPass.rewrite(fragRaw));
            int[] fragWords = fp16Excluded || fp16Disabled
                    ? fragPre
                    : SpirvRelaxedPrecisionPass.rewrite(fragPre);
            java.util.List<NamedDescriptorBinding> named = namedBindings(lowered);
            org.soutalab.facet.shader.features.PackCompilerCapabilities fp16Caps =
                    org.soutalab.facet.shader.features.PackCompilerCapabilities.active();
            boolean fp16SizeEligible = !fp16Caps.isIntelGpu()
                    || org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.pack.fp16All")
                    || (fragWords.length >= 5_000 && fragWords.length <= 10_500);
            int fragWordsIn = fragWords.length;
            int fp16LoweredIds = -1;
            // FP16 lowering stack (#646 gating + #643 forms): the exclusion set
            // (incl. deferred1, the RADV sky seat) and the facet.pack.noFp16 kill
            // switch gate every lowering form. Inside the gate,
            // facet.pack.fp16TypeLevel on a shaderFloat16-enabled device selects
            // the type-level rewrite (SpirvFp16Convert, #643); otherwise the
            // value-level pass (SpirvFloat16Pass, #646) runs where the device
            // capability and the Intel size window allow, with the
            // RelaxedPrecision decoration pass (#643, ex-#599) as fallback form.
            // Depth-derived data flow stays protected inside all passes.
            if (!fp16Disabled && !fp16Excluded) {
                java.util.Set<Integer> depthBindings = new java.util.HashSet<>();
                for (NamedDescriptorBinding binding : named) {
                    if (binding.kind() == DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER
                            && (binding.name().startsWith("depthtex")
                            || binding.name().startsWith("shadowtex"))) {
                        depthBindings.add(binding.binding());
                    }
                }
                if (fp16TypeLevel(System.getProperty("facet.pack.fp16TypeLevel"),
                        org.soutalab.facet.core.FacetDebugFlags.probeString("facet.pack.fp16TypeLevel"))
                        && org.soutalab.facet.shader.features.Fp16DeviceCap.shaderFloat16Enabled()) {
                    fragWords = SpirvFp16Convert.convertFragment(fragWords, depthBindings).words();
                } else if (fp16Caps.shaderFloat16Supported() && fp16SizeEligible) {
                    SpirvFloat16Pass.Result lowered16 = SpirvFloat16Pass.lowerFragment(fragWords, depthBindings);
                    fragWords = lowered16.words();
                    fp16LoweredIds = lowered16.loweredIds();
                } else {
                    fragWords = SpirvRelaxedPrecision.relaxFragment(fragWords, depthBindings).words();
                }
            }
            if (fp16Caps.shaderFloat16Supported()) {
                // One line per program per pack compile: the presented-frame
                // FP16 defect hunt (LEG646-SKY-2026-12-06) could not separate
                // "the exclusion set is honoured" from "another program is the
                // seat" without per-program evidence of what was lowered.
                System.out.println("[Facet] FACET_FP16 program=" + programName
                        + " fragWords=" + fragWordsIn
                        + " sizeEligible=" + fp16SizeEligible
                        + " excluded=" + fp16Excluded
                        + " disabled=" + fp16Disabled
                        + " loweredIds=" + fp16LoweredIds);
            }
            // State-variant base capture (q-facet-v040-0487, SPEC-CONST-FULL
            // section 4 item 1): with probe facet.pack.stateSpec ON the fold
            // no longer happens here - the unfolded words stay the bundle's
            // fragment module and ride the CompiledProgram together with the
            // lowered source, so FacetPackCompiler can register them in the
            // pack's PackStateVariants and PackFrameExecutor can select the
            // per-bucket folded variant per frame. With the probe OFF this
            // seat is word-identical to the pre-wiring shape (applyStateFold
            // itself is probe-gated and returns its input).
            int[] stateVariantBaseWords = null;
            String stateVariantLowered = null;
            if (org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.pack.stateSpec", true)) {
                SpirvStateFoldPass.FoldTarget target =
                        SpirvStateFoldPass.resolveTarget(lowered.fragment(), STATE_FOLD_FIELDS);
                if (target != null) {
                    stateVariantBaseWords = fragWords;
                    stateVariantLowered = lowered.fragment();
                    System.out.println("[Facet] FACET_STATE_SPEC program=" + programName
                            + " binding=" + target.binding()
                            + " members=" + target.memberIndices().size()
                            + " variantBaseWords=" + fragWords.length
                            + " (executor bucket selection)");
                }
            } else {
                fragWords = applyStateFold(programName, fragWords, lowered.fragment());
            }
            int[] geomWords = geomBytes == null ? null : bytesToWords(geomBytes);

            // Inter-stage vertex output DCE: when no geometry stage sits between vertex and
            // fragment, any vertex layout(location = N) out not read by the compiled fragment
            // SPIR-V is dead. Demoting it to a local global lets shaderc -O eliminate unused
            // vertex ALU/attributes and reduces interpolator pressure with zero visual change.
            if (geomWords == null
                    && !org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.pack.noVertOutDce")) {
                int[] refFragWords = stateVariantBaseWords != null ? stateVariantBaseWords : fragWords;
                java.util.Set<Integer> liveFragInputs =
                        org.soutalab.facet.vulkan.pack.SpirvReflection.occupiedInputLocations(refFragWords);
                if (liveFragInputs != null) {
                    String strippedVert = stripVertOutputsForDepthPrepass(vertexSource, liveFragInputs);
                    if (strippedVert != null) {
                        try {
                            byte[] dceVertBytes = ModShaderCompiler.compile(strippedVert, true);
                            if (dceVertBytes != null && dceVertBytes.length >= 20) {
                                int[] candidate = constPowDisabled
                                        ? bytesToWords(dceVertBytes)
                                        : SpirvConstPowPass.rewrite(bytesToWords(dceVertBytes));
                                if (candidate.length < vertWords.length) {
                                    vertWords = candidate;
                                }
                            }
                        } catch (RuntimeException ignored) {
                            // Defensive fallback: retain the original vertex shader.
                        }
                    }
                }
            }

            int[] depthPrepassVertWords = null;
            if (compileDepthPrepass && geomWords == null) {
                // Only the vertex still compiles here: the fragment side of the
                // depth prepass no longer exists as a separate module - the
                // executor runs the colour fragment for discard-carrying
                // programs (the EQUAL colour depth test fails wherever the two
                // modules' discard sets differ) and a null fragment otherwise.
                java.util.Set<Integer> requiredVertOutputs = depthPrepassVertexLiveOutputs(
                        spirvHasDiscardOp(fragWords));
                if (requiredVertOutputs != null) {
                    String strippedVert = stripVertOutputsForDepthPrepass(vertexSource, requiredVertOutputs);
                    if (strippedVert != null) {
                        try {
                            byte[] prepassVertBytes = ModShaderCompiler.compile(strippedVert, true);
                            if (prepassVertBytes != null && prepassVertBytes.length >= 20) {
                                // The same rewrite as the colour vertex, or a constant
                                // pow in the position math would differ between the two.
                                int[] candidate = constPowDisabled
                                        ? bytesToWords(prepassVertBytes)
                                        : SpirvConstPowPass.rewrite(bytesToWords(prepassVertBytes));
                                if (candidate.length < vertWords.length) {
                                    depthPrepassVertWords = candidate;
                                }
                            }
                        } catch (RuntimeException ignored) {
                            // Defensive fallback: retain the full vertex shader for depth prepass.
                        }
                    }
                }
            }

            SpirvModuleBundle bundle = geomWords == null
                    ? SpirvModuleBundle.of(vertWords, fragWords)
                    : new SpirvModuleBundle(vertWords, fragWords, geomWords);
            DescriptorBindingPlan plan = buildDescriptorPlan(lowered, geometryGlsl != null,
                    windowSupply);
            return new CompiledProgram(bundle, plan, named, null, depthPrepassVertWords,
                    stateVariantBaseWords, stateVariantLowered);
        }

        /**
         * Pack uniform block members the clear-state profile pins to zero
         * (SPEC-CONST-SCOPE-2026-12-06 seat 1): the low-frequency frame state
         * that is zero in the overwhelming majority of frames - no rain, not
         * submerged, no night vision, no blindness, no darkness effect.
         * Folding is value-exact only while the live frame state equals the
         * profile, so the hook stays probe-gated
         * ({@code facet.pack.stateSpec}) until the executor selects module
         * variants per state bucket; with the probe off the compiled module
         * is word-identical to the pre-pass output.
         */
        private static final Set<String> STATE_FOLD_FIELDS = Set.of(
                "rainStrength", "wetness", "thunderStrength", "isEyeInWater",
                "nightVision", "blindness", "darknessFactor", "darknessLightFactor");

        /**
         * Applies {@link SpirvStateFoldPass} to a fragment module when the
         * probe enables it and the lowered source's pack uniform block
         * ({@code FacetModUniforms}, emitted by the translator in layout
         * order) carries any folded field. The block's member indices are
         * read from the lowered source itself, so the fold follows whatever
         * layout the translator produced for this program.
         */
        private static int[] applyStateFold(String programName, int[] fragWords, String loweredFragment) {
            if (!org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.pack.stateSpec", true)) {
                return fragWords;
            }
            SpirvStateFoldPass.FoldTarget target =
                    SpirvStateFoldPass.resolveTarget(loweredFragment, STATE_FOLD_FIELDS);
            if (target == null) {
                return fragWords;
            }
            SpirvStateFoldPass.Result result =
                    SpirvStateFoldPass.fold(fragWords, target.binding(), target.memberIndices());
            System.out.println("[Facet] FACET_STATE_SPEC program=" + programName
                    + " binding=" + target.binding()
                    + " members=" + target.memberIndices().size()
                    + " stateLoads=" + result.stateLoads()
                    + " foldedLoads=" + result.foldedLoads());
            return result.words();
        }

        @Override
        public CompiledProgram compileCompute(String programName, String computeGlsl) {
            return compileCompute(programName, computeGlsl, null);
        }

        @Override
        public CompiledProgram compileCompute(String programName, String computeGlsl,
                                              @Nullable PackUniformLayout uniformLayout) {
            String lowered = lowerComputeSource(computeGlsl, uniformLayout);
            byte[] bytes = ModShaderCompiler.compileCompute(lowered);
            int[] rawComp = bytesToWords(bytes);
            int[] words = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.pack.noConstPow")
                    ? rawComp : SpirvConstPowPass.rewrite(rawComp);
            if (words.length == 0 || words[0] != SpirvModuleBundle.SPIRV_MAGIC) {
                throw new IllegalStateException("compute compile of '" + programName
                        + "' did not produce SPIR-V");
            }
            // The graphics-shaped bundle cannot carry a compute module; the caller
            // (FacetPackCompiler) takes the module words from computeWords() instead.
            // The name table is scanned from the LOWERED source - the same
            // text the reflection describes: the lowering adds the folded
            // uniform block as a descriptor of its own, so scanning the
            // un-lowered source structurally miscounts whenever a fold
            // happened and drops the pairing to the per-kind fallback.
            // The lowering preserves declaration order (the block enters at
            // the first folded declaration's position), so the positional
            // pairing still reads names in binding order.
            return new CompiledProgram(
                    new SpirvModuleBundle(words, words, null),
                    DescriptorBindingPlan.empty(),
                    computeNamedBindings(lowered, words));
        }

        /** One descriptor declaration of a compute source, with the spans lowering rewrites. */
        private record DeclSpan(int start, int layoutClose, Integer explicitBinding) {
        }

        /** One text edit of the lowering: replace [start, end) with text. */
        private record Edit(int start, int end, String text) {
        }

        /** One loose uniform declaration's span, type and declarators. */
        private record LooseDecl(int start, int end, String type, List<Declarator> declarators) {
        }

        /**
         * How the fold rewrites the loose declarations it touches: the
         * first touched declaration's span is replaced by the uniform
         * block (plus its non-folded remainder declaration, when the
         * declaration mixes folded and unfolded declarators), and every
         * later touched declaration is rewritten by one of {@code edits}.
         * Placing the block at the first folded declaration - not at the
         * top of the file - keeps the lowered source's declaration order
         * equal to the binding assignment order, which is what the
         * reflection pairing in {@code computeNamedBindings} reads.
         */
        private record FoldPlan(int firstStart, int firstEnd,
                                @Nullable String firstRemainder, List<Edit> edits) {

            static final FoldPlan NONE = new FoldPlan(-1, -1, null, List.of());
        }

        /**
         * Lowers a patched compute source into the shape GLSL for Vulkan
         * accepts. The transform injects the environment uniforms (the fog
         * family) as loose declarations and leaves pack descriptors without
         * {@code layout(binding = ...)}; both are hard errors for glslang's
         * Vulkan rules, so before this lowering no compute source compiled
         * at all. The lowering is the compute counterpart of the graphics
         * translator's work:
         *
         * <ul>
         *   <li>every descriptor declaration takes an explicit binding -
         *       its own when the source wrote one, otherwise the next free
         *       number in declaration order;</li>
         *   <li>loose uniforms that are members of the pack layout are
         *       folded into one anonymous block declaring the layout's full
         *       field list in order, so the block's std140 offsets are the
         *       layout's own and the executor's pack-UBO write lands on the
         *       members the shader reads. The block takes the next free
         *       binding at the first folded uniform's position in the
         *       declaration stream.</li>
         * </ul>
         *
         * When the layout's packing cannot be reproduced from its field
         * types and array lengths (a field registered with a geometry its
         * type's std140 form does not produce), the fold does not happen:
         * shaderc then refuses the program and the caller skips it, instead
         * of the lowering inventing offsets or values.
         */
        private static String lowerComputeSource(String glsl,
                                                 @Nullable PackUniformLayout layout) {
            glsl = ModGlslTranslator.normalizeReservedNames(glsl);
            String shimmed = stripUnusedFogShim(glsl);
            if (shimmed != null) {
                glsl = shimmed;
            }
            List<DeclSpan> descriptors = scanDescriptorSpans(glsl);
            boolean allBound = descriptors.stream().allMatch(d -> d.explicitBinding() != null);
            List<LooseDecl> looseDecls = new ArrayList<>();
            java.util.regex.Matcher looseMatcher = LOOSE_UNIFORM_PATTERN.matcher(glsl);
            while (looseMatcher.find()) {
                looseDecls.add(new LooseDecl(looseMatcher.start(), looseMatcher.end(),
                        looseMatcher.group(1),
                        PackSpirvCompiler.parseDeclarators(looseMatcher.group(2))));
            }
            if (layout == null || layout.fields().isEmpty()) {
                // Without a layout there is nothing to fold uniforms into;
                // only the binding assignment can still apply.
                if (allBound) {
                    return glsl;
                }
                return assignDescriptorBindings(glsl, descriptors, null, FoldPlan.NONE);
            }
            java.util.Set<String> fieldNames = new java.util.HashSet<>();
            for (PackUniformLayout.UniformField field : layout.fields()) {
                fieldNames.add(field.name());
            }
            FoldPlan foldPlan = foldPlanOf(looseDecls, fieldNames);
            if (foldPlan == FoldPlan.NONE) {
                return allBound ? glsl : assignDescriptorBindings(glsl, descriptors, null, FoldPlan.NONE);
            }
            if (!layoutReproducible(layout)) {
                return glsl;
            }
            return assignDescriptorBindings(glsl, descriptors, layout, foldPlan,
                    spelledTypesOf(looseDecls));
        }

        /**
         * The GLSL type each loose declaration spells for its declarators,
         * by name (the first spelling wins; a name the source declares with
         * two types is the compiler's own error downstream). The folded
         * block declares a field the source itself declares with this
         * spelling when it lands in the field's plan category: the plan
         * type system is coarser than GLSL's (bool, bvec and uvec all ride
         * integer plan fields), and re-declaring such a field with the
         * plan category's type (bool as int) breaks every boolean-context
         * use in the source - the C4-02 type mismatch. The std140 geometry
         * of a category's spellings is identical (the translator's own
         * category table states the equivalence), so the spelling never
         * moves a field's offset.
         */
        private static java.util.Map<String, String> spelledTypesOf(List<LooseDecl> looseDecls) {
            java.util.Map<String, String> spelled = new java.util.LinkedHashMap<>();
            for (LooseDecl decl : looseDecls) {
                for (Declarator declarator : decl.declarators()) {
                    spelled.putIfAbsent(ModGlslTranslator.glName(declarator.name()), decl.type());
                }
            }
            return spelled;
        }

        /** The plan category a GLSL loose-uniform type rides, or null when it has none. */
        private static PackUniformLayout.UniformType categoryOf(String glslType) {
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
                default -> null;
            };
        }

        /**
         * The fold's rewrite plan over the loose declarations that carry at
         * least one layout member. A declaration whose declarators all fold
         * disappears; a mixed declaration keeps its unfolded declarators as
         * a remainder declaration (they stay loose, so the program is
         * refused downstream rather than silently misread - the same end
         * state as a uniform the layout does not carry at all).
         */
        private static FoldPlan foldPlanOf(List<LooseDecl> looseDecls,
                                           java.util.Set<String> fieldNames) {
            int firstStart = -1;
            int firstEnd = -1;
            String firstRemainder = null;
            List<Edit> edits = new ArrayList<>();
            for (LooseDecl decl : looseDecls) {
                List<Declarator> folded = new ArrayList<>();
                List<Declarator> kept = new ArrayList<>();
                for (Declarator declarator : decl.declarators()) {
                    (fieldNames.contains(ModGlslTranslator.glName(declarator.name()))
                            ? folded : kept).add(declarator);
                }
                if (folded.isEmpty()) {
                    continue;
                }
                String remainder = kept.isEmpty() ? null
                        : "uniform " + decl.type() + " "
                                + String.join(", ", kept.stream().map(Declarator::raw).toList())
                                + ";";
                if (firstStart < 0) {
                    firstStart = decl.start();
                    firstEnd = decl.end();
                    firstRemainder = remainder;
                } else {
                    edits.add(new Edit(decl.start(), decl.end(),
                            remainder == null ? "" : remainder));
                }
            }
            if (firstStart < 0) {
                return FoldPlan.NONE;
            }
            return new FoldPlan(firstStart, firstEnd, firstRemainder, List.copyOf(edits));
        }

        // The fog shim's three constant patterns, compiled once:
        // stripUnusedFogShim runs on every compute lowering and used to
        // recompile all three per call through String.replaceAll. The
        // pattern texts are unchanged and Pattern is immutable, so the
        // shared patterns strip identically; each call still gets its
        // own Matcher, so nothing here can drift or need sync.
        private static final java.util.regex.Pattern FOG_SHIM_UNIFORMS_PATTERN =
                java.util.regex.Pattern.compile(
                        "uniform\\s+(?:vec4\\s+iris_FogColor|float\\s+iris_Fog(?:End|Start|Density))\\s*;");
        private static final java.util.regex.Pattern FOG_SHIM_STRUCT_PATTERN =
                java.util.regex.Pattern.compile(
                        "struct\\s+iris_FogParameters\\s*\\{[^}]*\\};");
        private static final java.util.regex.Pattern FOG_SHIM_GLOBAL_PATTERN =
                java.util.regex.Pattern.compile(
                        "iris_FogParameters\\s+iris_Fog\\s*=\\s*iris_FogParameters\\([^;]*\\);");

        /**
         * The transform injects its fog environment into every source: four
         * loose uniforms, the {@code iris_FogParameters} struct and the
         * {@code iris_Fog} global built from them. In the graphics path the
         * translator maps that shim onto the layout's fog members; a compute
         * source that never references fog carries it as dead code, and dead
         * loose uniforms are still a hard error for GLSL for Vulkan - so an
         * unreferenced shim is removed here. A source that does reference
         * fog keeps the shim and stays unlowerable for now (null): its
         * compile is refused and the program skipped, rather than fog being
         * silently dropped or misread.
         */
        private static String stripUnusedFogShim(String glsl) {
            // Every pattern above requires the iris_Fog literal, so a
            // source without it strips to itself and returns null below;
            // the substring check rules that case without three regex
            // scans of the whole source.
            if (!glsl.contains("iris_Fog")) {
                return null;
            }
            String stripped = FOG_SHIM_UNIFORMS_PATTERN.matcher(glsl).replaceAll("");
            stripped = FOG_SHIM_STRUCT_PATTERN.matcher(stripped).replaceAll("");
            stripped = FOG_SHIM_GLOBAL_PATTERN.matcher(stripped).replaceAll("");
            if (stripped.equals(glsl)) {
                return null;
            }
            if (stripped.contains("iris_Fog")) {
                return null;
            }
            return stripped;
        }

        /**
         * Whether re-emitting the layout's fields as a std140 block in
         * order reproduces the layout's own offsets: simulate the packing
         * from the field types and compare every offset.
         */
        private static boolean layoutReproducible(PackUniformLayout layout) {
            int cursor = 0;
            for (PackUniformLayout.UniformField field : layout.fields()) {
                int[] geometry = ModGlslTranslator.std140(
                        glslTypeOf(field.type()), field.arrayLength());
                int offset = (cursor + geometry[0] - 1) / geometry[0] * geometry[0];
                if (offset != field.offsetBytes() || geometry[1] != field.sizeBytes()) {
                    return false;
                }
                cursor = offset + geometry[1];
            }
            return true;
        }

        private static String glslTypeOf(PackUniformLayout.UniformType type) {
            return switch (type) {
                case FLOAT -> "float";
                case INT -> "int";
                case UINT -> "uint";
                case VEC2 -> "vec2";
                case VEC3 -> "vec3";
                case VEC4 -> "vec4";
                case IVEC2 -> "ivec2";
                case IVEC3 -> "ivec3";
                case IVEC4 -> "ivec4";
                case MAT2 -> "mat2";
                case MAT3 -> "mat3";
                case MAT4 -> "mat4";
                case DOUBLE -> "double";
                case DVEC2 -> "dvec2";
                case DVEC3 -> "dvec3";
                case DVEC4 -> "dvec4";
                case MAT2X3 -> "mat2x3";
                case MAT2X4 -> "mat2x4";
                case MAT3X2 -> "mat3x2";
                case MAT3X4 -> "mat3x4";
                case MAT4X2 -> "mat4x2";
                case MAT4X3 -> "mat4x3";
                case DMAT2 -> "dmat2";
                case DMAT3 -> "dmat3";
                case DMAT4 -> "dmat4";
                case DMAT2X3 -> "dmat2x3";
                case DMAT2X4 -> "dmat2x4";
                case DMAT3X2 -> "dmat3x2";
                case DMAT3X4 -> "dmat3x4";
                case DMAT4X2 -> "dmat4x2";
                case DMAT4X3 -> "dmat4x3";
            };
        }

        /**
         * Applies the binding assignment and the uniform fold to a compute
         * source. {@code uboLayout} is null when no fold happens; otherwise
         * {@code foldable} holds the loose-uniform matches to remove.
         */
        private static String assignDescriptorBindings(
                String glsl, List<DeclSpan> descriptors,
                @Nullable PackUniformLayout uboLayout,
                FoldPlan foldPlan) {
            return assignDescriptorBindings(glsl, descriptors, uboLayout, foldPlan, java.util.Map.of());
        }

        private static String assignDescriptorBindings(
                String glsl, List<DeclSpan> descriptors,
                @Nullable PackUniformLayout uboLayout,
                FoldPlan foldPlan,
                java.util.Map<String, String> spelledTypes) {
            java.util.Set<Integer> used = new java.util.HashSet<>();
            for (DeclSpan descriptor : descriptors) {
                if (descriptor.explicitBinding() != null) {
                    used.add(descriptor.explicitBinding());
                }
            }
            // The assignment stream: descriptor declarations in source
            // order, with the uniform block entering at the first folded
            // uniform's position.
            List<int[]> stream = new ArrayList<>();
            for (int i = 0; i < descriptors.size(); i++) {
                stream.add(new int[]{descriptors.get(i).start(), i});
            }
            int uboStreamIndex = -1;
            if (uboLayout != null) {
                int uboPosition = foldPlan.firstStart();
                uboStreamIndex = 0;
                while (uboStreamIndex < stream.size()
                        && stream.get(uboStreamIndex)[0] < uboPosition) {
                    uboStreamIndex++;
                }
                stream.add(uboStreamIndex, new int[]{uboPosition, -1});
            }
            List<Edit> edits = new ArrayList<>(foldPlan.edits());
            int uboBinding = -1;
            int next = 0;
            for (int[] event : stream) {
                while (used.contains(next)) {
                    next++;
                }
                if (event[1] < 0) {
                    uboBinding = next;
                    used.add(next);
                    continue;
                }
                DeclSpan descriptor = descriptors.get(event[1]);
                if (descriptor.explicitBinding() != null) {
                    continue;
                }
                used.add(next);
                if (descriptor.layoutClose() >= 0) {
                    edits.add(new Edit(descriptor.layoutClose(), descriptor.layoutClose(),
                            ", binding = " + next));
                } else {
                    edits.add(new Edit(descriptor.start(), descriptor.start(),
                            "layout(set = 0, binding = " + next + ") "));
                }
            }
            if (uboLayout != null) {
                StringBuilder block = new StringBuilder();
                block.append("\nlayout(set = 0, binding = ").append(uboBinding)
                        .append(") uniform FacetPackUniforms {\n");
                for (PackUniformLayout.UniformField field : uboLayout.fields()) {
                    // A field this source declares keeps the source's own
                    // type spelling when it rides the field's plan category
                    // (bool on an INT field above all); a field the source
                    // never declares takes the plan type - the block text
                    // is its only declaration here, so nothing in the
                    // source can expect another type of it.
                    String spelled = spelledTypes.get(field.name());
                    block.append(spelled != null && categoryOf(spelled) == field.type()
                                    ? spelled : glslTypeOf(field.type()))
                            .append(' ')
                            .append(ModGlslTranslator.glslName(field.name()));
                    if (field.arrayLength() > 0) {
                        block.append('[').append(field.arrayLength()).append(']');
                    }
                    block.append(";\n");
                }
                block.append("};\n");
                if (foldPlan.firstRemainder() != null) {
                    block.append(foldPlan.firstRemainder()).append('\n');
                }
                edits.add(new Edit(foldPlan.firstStart(), foldPlan.firstEnd(), block.toString()));
            }
            edits.sort((a, b) -> Integer.compare(b.start(), a.start()));
            StringBuilder out = new StringBuilder(glsl);
            for (Edit edit : edits) {
                out.replace(edit.start(), edit.end(), edit.text());
            }
            return out.toString();
        }

        // The descriptor scans' constant patterns, compiled once:
        // scanDescriptorSpans runs on every compute lowering and
        // scanComputeDeclarations on every named-binding read, and each
        // used to recompile its large fixed patterns per call (declSpanOf
        // recompiled the binding-number pattern per descriptor span; that
        // one already existed below as BINDING_NUMBER_PATTERN). Pattern is
        // immutable and the compile inputs are fixed text, so the shared
        // patterns match identically; each call still gets its own
        // Matcher, so nothing here can drift or need sync.
        private static final java.util.regex.Pattern DESCRIPTOR_UNIFORM_PATTERN =
                java.util.regex.Pattern.compile(
                        "(?:(?:writeonly|readonly|coherent|volatile|restrict)\\s+)*"
                        + "(?:layout\\s*\\(([^)]*)\\)\\s*)?"
                        + "(?:(?:writeonly|readonly|coherent|volatile|restrict)\\s+)*"
                        + "uniform\\s+(?:(?:lowp|mediump|highp)\\s+)?"
                        + "(?:(?:writeonly|readonly|coherent|volatile|restrict)\\s+)*"
                        + "(?:[iu]?sampler\\w+|[iu]?texture\\w+|[iu]?image\\w+)\\s+\\w+"
                        + "\\s*(?:\\[\\s*(?:\\d+|\\w+)\\s*\\])?\\s*;");
        private static final java.util.regex.Pattern DESCRIPTOR_BUFFER_PATTERN =
                java.util.regex.Pattern.compile(
                        "(?:layout\\s*\\(([^)]*)\\)\\s*)?"
                        + "(?:(?:readonly|writeonly|coherent|volatile|restrict)\\s+)*"
                        + "buffer\\s+\\w+\\s*\\{[^}]*\\}\\s*(?:\\w+\\s*)?;");
        private static final java.util.regex.Pattern DESCRIPTOR_UNIFORM_BLOCK_PATTERN =
                java.util.regex.Pattern.compile(
                        "(?:layout\\s*\\(([^)]*)\\)\\s*)?uniform\\s+\\w+\\s*\\{[^}]*\\}\\s*(?:\\w+\\s*)?;");
        private static final java.util.regex.Pattern COMPUTE_DECLARATION_PATTERN =
                java.util.regex.Pattern.compile(
                        "(?:(?:writeonly|readonly|coherent|volatile|restrict)\\s+)*"
                        + "(?:layout\\s*\\([^)]*\\)\\s*)?"
                        + "(?:(?:writeonly|readonly|coherent|volatile|restrict)\\s+)*"
                        + "uniform\\s+(?:(?:lowp|mediump|highp)\\s+)?"
                        + "(?:(?:writeonly|readonly|coherent|volatile|restrict)\\s+)*"
                        + "(\\w+)\\s+(\\w+)\\s*(?:\\[\\s*(?:\\d+|\\w+)\\s*\\])?\\s*;"
                        + "|(?:layout\\s*\\([^)]*\\)\\s*)?uniform\\s+(\\w+)\\s*"
                        + "\\{[^}]*\\}\\s*(\\w+)?\\s*;"
                        + "|(?:(?:writeonly|readonly|coherent|volatile|restrict)\\s+)*"
                        + "(?:layout\\s*\\([^)]*\\)\\s*)?"
                        + "(?:(?:writeonly|readonly|coherent|volatile|restrict)\\s+)*"
                        + "buffer\\s+(\\w+)\\s*"
                        + "\\{[^}]*\\}\\s*(\\w+)?\\s*;");

        /** Descriptor declarations (samplers, images, buffers) with their layout spans. */
        private static List<DeclSpan> scanDescriptorSpans(String glsl) {
            List<DeclSpan> spans = new ArrayList<>();
            // Every pattern below spells its keyword literally
            // (uniform for the sampler/block scans, buffer for the
            // buffer scan), so a source without that word cannot match
            // and the whole-source regex scan is skipped: a compute
            // source with no descriptors, or with only one kind, no
            // longer pays for the other kind's scan. A word that only
            // appears inside a longer identifier (uniformValue) still
            // runs the scan and matches nothing, exactly as before.
            boolean hasUniform = glsl.contains("uniform");
            boolean hasBuffer = glsl.contains("buffer");
            // A uniform descriptor's span likewise starts at its first
            // memory qualifier when it spells one before the layout /
            // uniform keywords (GLSL 4.50 leaves the qualifier order
            // free): a span that started at the uniform keyword put the
            // inserted layout between the qualifier and the keyword -
            // `writeonly layout(...) uniform` - the same invalid form
            // C4-02 fixed for buffers below.
            if (hasUniform) {
                java.util.regex.Matcher uniformMatcher =
                        DESCRIPTOR_UNIFORM_PATTERN.matcher(glsl);
                while (uniformMatcher.find()) {
                    spans.add(declSpanOf(uniformMatcher));
                }
            }
            // A buffer block's span starts at its layout when it spells
            // one, else at its first memory qualifier, else at the buffer
            // keyword: a span that started at the keyword alone left a
            // spelled layout's binding unread (and unregistered, so the
            // assignment could hand the same number to another descriptor)
            // and dropped the inserted layout between the qualifier and
            // the keyword - `writeonly layout(...) buffer` - which is not
            // GLSL, so a qualified SSBO's program failed to compile and
            // was skipped whole (C4-02's qualified-buffer form).
            if (hasBuffer) {
                java.util.regex.Matcher bufferMatcher =
                        DESCRIPTOR_BUFFER_PATTERN.matcher(glsl);
                while (bufferMatcher.find()) {
                    spans.add(declSpanOf(bufferMatcher));
                }
            }
            // Pack-declared uniform blocks are descriptors too: unbound,
            // they are a hard error for GLSL for Vulkan like any other
            // descriptor declaration.
            if (hasUniform) {
                java.util.regex.Matcher uniformBlockMatcher =
                        DESCRIPTOR_UNIFORM_BLOCK_PATTERN.matcher(glsl);
                while (uniformBlockMatcher.find()) {
                    spans.add(declSpanOf(uniformBlockMatcher));
                }
            }
            spans.sort(java.util.Comparator.comparingInt(DeclSpan::start));
            return spans;
        }

        private static DeclSpan declSpanOf(java.util.regex.Matcher matcher) {
            String layout = matcher.group(1);
            if (layout == null) {
                return new DeclSpan(matcher.start(), -1, null);
            }
            Integer binding = null;
            java.util.regex.Matcher bindingMatcher =
                    BINDING_NUMBER_PATTERN.matcher(layout);
            if (bindingMatcher.find()) {
                binding = Integer.valueOf(bindingMatcher.group(1));
            }
            int layoutClose = matcher.start() + matcher.group(0).indexOf(')');
            return new DeclSpan(matcher.start(), layoutClose, binding);
        }

        /**
         * Names a compute module's descriptors from its own SPIR-V reflection.
         *
         * <p>The executor lays compute descriptors out by the reflected
         * {@code layout(binding = N)} numbers, so the name table must carry those
         * same numbers. The lowered source spells every descriptor's number
         * out ({@code assignDescriptorBindings}), so each reflected descriptor
         * is first named by the declaration that spells its own number. That
         * direct match is load-bearing, not an optimisation: the compiler's
         * optimizer deletes declared descriptors the shader never reads
         * (dead-variable elimination drops the two dozen unused pack samplers
         * ahead of {@code shadowcomp}'s 3D set), so any positional pairing
         * shifts every survivor onto an earlier declaration's name - the
         * VUID-07752/07753 seat, where binding 22's {@code usampler3D} took
         * {@code colortex0}'s 2D name and the dispatch bound a 2D view against
         * a 3D declaration. Only a reflected descriptor whose number no
         * declaration spells falls back to the positional pairing, against
         * the declarations the number pass did not take (source order when
         * the remainders agree in count, per-kind order otherwise), with the
         * census warning kept for that case alone.
         */
        private static java.util.List<NamedDescriptorBinding> computeNamedBindings(
                String glsl, int[] words) {
            List<DeclaredName> declared = scanComputeDeclarations(glsl);
            List<org.soutalab.facet.vulkan.pack.SpirvReflection.DescriptorVariable> reflected =
                    new ArrayList<>(org.soutalab.facet.vulkan.pack.SpirvReflection
                            .reflect(words).descriptors());
            reflected.sort(java.util.Comparator.comparingInt(
                    org.soutalab.facet.vulkan.pack.SpirvReflection.DescriptorVariable::binding));
            java.util.Map<Integer, Integer> declaredByBinding = new java.util.HashMap<>();
            for (int i = 0; i < declared.size(); i++) {
                Integer explicit = declared.get(i).explicitBinding();
                if (explicit != null) {
                    declaredByBinding.putIfAbsent(explicit, i);
                }
            }
            boolean[] consumed = new boolean[declared.size()];
            List<NamedDescriptorBinding> named = new ArrayList<>();
            List<org.soutalab.facet.vulkan.pack.SpirvReflection.DescriptorVariable> unresolved =
                    new ArrayList<>();
            for (var variable : reflected) {
                Integer index = declaredByBinding.get(variable.binding());
                if (index == null || consumed[index]) {
                    unresolved.add(variable);
                    continue;
                }
                consumed[index] = true;
                DeclaredName declaration = declared.get(index);
                named.add(new NamedDescriptorBinding(
                        declaration.name(), variable.binding(),
                        kindOf(variable.kind()), declaration.shadowSampler(),
                        declaration.type()));
            }
            if (unresolved.isEmpty()) {
                return List.copyOf(named);
            }
            org.soutalab.facet.shader.ShaderLogger.LOGGER.warn(
                    "Compute descriptor census mismatch: {} declarations in source,"
                            + " {} descriptors in reflection; pairing the unnumbered remainder",
                    declared.size(), reflected.size());
            List<DeclaredName> remaining = new ArrayList<>();
            for (int i = 0; i < declared.size(); i++) {
                if (!consumed[i]) {
                    remaining.add(declared.get(i));
                }
            }
            if (remaining.size() == unresolved.size()) {
                for (int i = 0; i < remaining.size(); i++) {
                    var variable = unresolved.get(i);
                    named.add(new NamedDescriptorBinding(
                            remaining.get(i).name(), variable.binding(),
                            kindOf(variable.kind()), remaining.get(i).shadowSampler(),
                            remaining.get(i).type()));
                }
            } else {
                java.util.Map<DescriptorBindingPlan.Kind, List<DeclaredName>> declaredByKind =
                        new java.util.EnumMap<>(DescriptorBindingPlan.Kind.class);
                for (DeclaredName declaration : remaining) {
                    declaredByKind.computeIfAbsent(declaration.kind(), kind -> new ArrayList<>())
                            .add(declaration);
                }
                java.util.Map<DescriptorBindingPlan.Kind, Integer> consumedByKind =
                        new java.util.EnumMap<>(DescriptorBindingPlan.Kind.class);
                for (var variable : unresolved) {
                    DescriptorBindingPlan.Kind kind = kindOf(variable.kind());
                    List<DeclaredName> candidates = declaredByKind.getOrDefault(kind, List.of());
                    int index = consumedByKind.getOrDefault(kind, 0);
                    if (index < candidates.size()) {
                        named.add(new NamedDescriptorBinding(
                                candidates.get(index).name(), variable.binding(), kind,
                                candidates.get(index).shadowSampler(),
                                candidates.get(index).type()));
                        consumedByKind.put(kind, index + 1);
                    }
                }
            }
            named.sort(java.util.Comparator.comparingInt(NamedDescriptorBinding::binding));
            return List.copyOf(named);
        }

        private static DescriptorBindingPlan.Kind kindOf(
                org.soutalab.facet.vulkan.pack.SpirvReflection.DescriptorKind kind) {
            return switch (kind) {
                case UNIFORM_BUFFER -> DescriptorBindingPlan.Kind.UNIFORM_BUFFER;
                case STORAGE_BUFFER -> DescriptorBindingPlan.Kind.STORAGE_BUFFER;
                case COMBINED_IMAGE_SAMPLER -> DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER;
                case SAMPLED_IMAGE -> DescriptorBindingPlan.Kind.SAMPLED_IMAGE;
                case STORAGE_IMAGE -> DescriptorBindingPlan.Kind.STORAGE_IMAGE;
                case SAMPLER -> DescriptorBindingPlan.Kind.SAMPLER;
            };
        }

        /**
         * One descriptor declaration of a compute source, in source order.
         * {@code explicitBinding} is the {@code binding = N} the declaration's
         * own layout qualifier spells - the lowered source always spells one
         * ({@code assignDescriptorBindings}) - or null when it spells none.
         */
        private record DeclaredName(String name, DescriptorBindingPlan.Kind kind,
                                    boolean shadowSampler, String type,
                                    @Nullable Integer explicitBinding) {
        }

        private static final java.util.regex.Pattern LAYOUT_QUALIFIER_PATTERN =
                java.util.regex.Pattern.compile("layout\\s*\\(([^)]*)\\)");
        private static final java.util.regex.Pattern BINDING_NUMBER_PATTERN =
                java.util.regex.Pattern.compile("binding\\s*=\\s*(\\d+)");

        /**
         * The explicit {@code binding = N} a declaration's layout qualifier
         * spells, or null when it spells none: the same extraction
         * {@link #declSpanOf} applies to the spans the lowering rewrites, run
         * over the declaration's own matched text (every scan branch's match
         * carries its layout qualifier).
         */
        private static Integer explicitBindingOf(String declarationText) {
            java.util.regex.Matcher layoutMatcher =
                    LAYOUT_QUALIFIER_PATTERN.matcher(declarationText);
            if (!layoutMatcher.find()) {
                return null;
            }
            java.util.regex.Matcher bindingMatcher =
                    BINDING_NUMBER_PATTERN.matcher(layoutMatcher.group(1));
            return bindingMatcher.find() ? Integer.valueOf(bindingMatcher.group(1)) : null;
        }

        /**
         * Scans a compute source's descriptor declarations in source order: plain
         * {@code uniform} samplers / images / blocks and {@code buffer} blocks.
         * The names, flavours and spelled binding numbers are kept; the
         * pairing against reflection is {@link #computeNamedBindings}.
         */
        private static List<DeclaredName> scanComputeDeclarations(String glsl) {
            // One pass in true source order over every descriptor
            // declaration form: the pairing in computeNamedBindings is
            // positional, so a buffer block declared between two samplers
            // must sit between them here too - collecting the forms in
            // separate passes would re-point every name after the first
            // interleaved buffer. Memory qualifiers (writeonly / readonly /
            // ...) ride on either side of the layout qualifier and the
            // uniform / buffer keyword in real pack sources (GLSL 4.50
            // leaves the order free), so every branch accepts a qualifier
            // run at each of those positions. The scan runs on the LOWERED source, so the
            // folded uniform block (an unnamed-instance block) and the
            // pack's own uniform blocks appear here as UNIFORM_BUFFER
            // entries named by instance when present, else by block name;
            // buffer blocks likewise may be unnamed.
            List<DeclaredName> declared = new ArrayList<>();
            // Every branch of the pattern spells uniform or buffer
            // literally, so a source with neither word declares no
            // descriptors and the whole-source scan is skipped (the
            // same guard scanDescriptorSpans applies per kind).
            if (!glsl.contains("uniform") && !glsl.contains("buffer")) {
                return declared;
            }
            java.util.regex.Matcher matcher =
                    COMPUTE_DECLARATION_PATTERN.matcher(glsl);
            while (matcher.find()) {
                Integer explicitBinding = explicitBindingOf(matcher.group(0));
                if (matcher.group(5) != null || matcher.group(6) != null) {
                    declared.add(new DeclaredName(
                            ModGlslTranslator.glName(matcher.group(6) != null
                                    ? matcher.group(6) : matcher.group(5)),
                            DescriptorBindingPlan.Kind.STORAGE_BUFFER, false, null,
                            explicitBinding));
                    continue;
                }
                if (matcher.group(3) != null || matcher.group(4) != null) {
                    declared.add(new DeclaredName(
                            ModGlslTranslator.glName(matcher.group(4) != null
                                    ? matcher.group(4) : matcher.group(3)),
                            DescriptorBindingPlan.Kind.UNIFORM_BUFFER, false, null,
                            explicitBinding));
                    continue;
                }
                String type = matcher.group(1);
                String name = ModGlslTranslator.glName(matcher.group(2));
                // The integer spellings (usampler*, uimage*, ...) carry their
                // family after the component prefix: without stripping it a
                // compute uimage declaration was not harvested at all, so its
                // binding paired with no name and no declared type.
                String family = type;
                for (String word : List.of("sampler", "texture", "image")) {
                    if (type.startsWith("u" + word) || type.startsWith("i" + word)) {
                        family = type.substring(1);
                        break;
                    }
                }
                if (family.startsWith("sampler") || family.startsWith("texture")) {
                    declared.add(new DeclaredName(name,
                            DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER,
                            type.contains("Shadow"), type, explicitBinding));
                } else if (family.startsWith("image")) {
                    declared.add(new DeclaredName(name,
                            DescriptorBindingPlan.Kind.STORAGE_IMAGE, false, type,
                            explicitBinding));
                }
            }
            return declared;
        }

        private static java.util.List<NamedDescriptorBinding> namedBindings(
                ModGlslTranslator.Result lowered) {
            java.util.List<NamedDescriptorBinding> named = new ArrayList<>();
            for (ModGlslTranslator.SamplerBinding sampler : lowered.samplers()) {
                named.add(new NamedDescriptorBinding(
                        sampler.name(), sampler.binding(),
                        DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER,
                        sampler.type().contains("Shadow"), sampler.type()));
            }
            for (ModGlslTranslator.ImageBinding image : lowered.images()) {
                named.add(new NamedDescriptorBinding(
                        image.name(), image.binding(),
                        DescriptorBindingPlan.Kind.STORAGE_IMAGE, false, image.type()));
            }
            return named;
        }

        private static int[] bytesToWords(byte[] bytes) {
            if (bytes == null || bytes.length == 0 || (bytes.length & 3) != 0) {
                throw new IllegalStateException("SPIR-V byte output has invalid length: "
                        + (bytes == null ? -1 : bytes.length));
            }
            int[] words = new int[bytes.length >>> 2];
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(words);
            return words;
        }

        private static DescriptorBindingPlan buildDescriptorPlan(
                ModGlslTranslator.Result lowered, boolean hasGeometry, boolean windowSupply) {
            List<DescriptorBindingPlan.Binding> bindings = new ArrayList<>();
            EnumSet<ShaderStage> graphicsStages = hasGeometry
                    ? EnumSet.of(ShaderStage.VERTEX, ShaderStage.GEOMETRY, ShaderStage.FRAGMENT)
                    : EnumSet.of(ShaderStage.VERTEX, ShaderStage.FRAGMENT);

            for (ModGlslTranslator.SamplerBinding sampler : lowered.samplers()) {
                bindings.add(new DescriptorBindingPlan.Binding(
                        sampler.binding(),
                        DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER,
                        graphicsStages,
                        1));
            }
            for (ModGlslTranslator.ImageBinding image : lowered.images()) {
                // The same stage set as the samplers: an image may be declared
                // in any graphics stage (the vertex and geometry stages
                // included), and the lowering's common header declares every
                // image in every stage's text, so the plan carries the full
                // graphics set rather than the fragment-only set the 2D-only
                // lowering assumed.
                bindings.add(new DescriptorBindingPlan.Binding(
                        image.binding(),
                        DescriptorBindingPlan.Kind.STORAGE_IMAGE,
                        graphicsStages,
                        1));
            }
            if (lowered.uniformsViaBuffer() || lowered.uniformBlockSize() > 0) {
                int uboBinding = lowered.samplers().size() + lowered.images().size();
                bindings.add(new DescriptorBindingPlan.Binding(
                        uboBinding,
                        DescriptorBindingPlan.Kind.UNIFORM_BUFFER,
                        graphicsStages,
                        1));
            }
            if (windowSupply) {
                // The draw record array (P0-4): a fixed seat beside the
                // plan's own arithmetic, exactly where the lowering declares
                // it - the executor's window resolution answers it with the
                // frame's draw ring, never with the pack's SSBO arena.
                bindings.add(new DescriptorBindingPlan.Binding(
                        org.soutalab.facet.core.shader.PackDrawData.BINDING,
                        DescriptorBindingPlan.Kind.STORAGE_BUFFER,
                        graphicsStages,
                        1));
            }
            return new DescriptorBindingPlan(bindings);
        }
    };
}
