package org.soutalab.facet.glcompat;

/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.antlr.v4.runtime.BailErrorStrategy;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonToken;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.Parser;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.WritableToken;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.taumc.glsl.grammar.GLSLLexer;
import org.taumc.glsl.grammar.GLSLParser;
import org.taumc.glsl.grammar.GLSLPreParser;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class GlslTransformUtils {
    private static final String RENAMED_PREFIX = "glsm_renamed_";

    public static final Map<String, String> TEXTURE_RENAMES = Map.ofEntries(
        Map.entry("texture2D", "texture"),
        Map.entry("texture3D", "texture"),
        Map.entry("texture2DLod", "textureLod"),
        Map.entry("texture3DLod", "textureLod"),
        Map.entry("texture1DLod", "textureLod"),
        Map.entry("textureCubeLod", "textureLod"),
        Map.entry("texture1DArrayLod", "textureLod"),
        Map.entry("texture2DArrayLod", "textureLod"),
        Map.entry("texture2DProj", "textureProj"),
        Map.entry("texture3DProj", "textureProj"),
        Map.entry("texture1DProj", "textureProj"),
        Map.entry("texture2DRectProj", "textureProj"),
        Map.entry("texture2DGrad", "textureGrad"),
        Map.entry("texture2DGradARB", "textureGrad"),
        Map.entry("texture3DGrad", "textureGrad"),
        Map.entry("texelFetch2D", "texelFetch"),
        Map.entry("texelFetch3D", "texelFetch"),
        Map.entry("textureSize2D", "textureSize")
    );

    private static final Pattern TEXTURE_PATTERN = Pattern.compile("\\btexture\\s*\\(|(\\btexture\\b)");

    /**
     * GLSL 4.00 added {@code sample} to the keyword list; {@code sampler} follows from the same
     * version on. Below it both are ordinary identifiers, so the names can be written back.
     */
    private static final int RESERVED_FROM_VERSION = 400;

    /**
     * Initialises the ANTLR grammar classes during early startup, so their static tables are built
     * before the late tweaker installs its transformer and the first shader transform runs.
     */
    public static void warmupGrammar() {
        final GLSLLexer lexer = new GLSLLexer(CharStreams.fromString(""));
        new GLSLPreParser(new CommonTokenStream(lexer));
        new GLSLParser(new CommonTokenStream(new GLSLLexer(CharStreams.fromString(""))));
    }

    public static String replaceTexture(String input) {
        // One indexOf scan over the literal occurrences instead of a
        // contains guard plus the regex scan that followed it whenever the
        // literal was present. The ruling is exactly the pattern's
        // (\btexture\s*\(|(\btexture\b)): an occurrence flanked by an
        // ASCII word character is not standalone, an occurrence followed
        // by regex whitespace and an opening paren is a call kept as
        // written (consumed through the paren, as the matcher consumed
        // it), and any other standalone occurrence is the bare word that
        // renames. A non-ASCII flank hands the whole source back to the
        // pattern, whose word-boundary ruling for combining marks is not
        // the ASCII one. Only a bare texture word renames; the output is
        // built lazily at the first rename, so a source whose matches are
        // all calls (the common case) is returned untouched instead of
        // copied through a builder.
        StringBuilder builder = null;
        int copied = 0;
        int from = 0;
        while (true) {
            final int at = input.indexOf("texture", from);
            if (at < 0) {
                break;
            }
            final int end = at + "texture".length();
            if ((at > 0 && input.charAt(at - 1) > 127)
                    || (end < input.length() && input.charAt(end) > 127)) {
                return replaceTextureWithPattern(input);
            }
            if (at > 0 && isAsciiWordChar(input.charAt(at - 1))) {
                from = at + 1;
                continue;
            }
            int i = end;
            while (i < input.length() && isRegexWhitespace(input.charAt(i))) {
                i++;
            }
            if (i < input.length() && input.charAt(i) == '(') {
                from = i + 1;
                continue;
            }
            if (end < input.length() && isAsciiWordChar(input.charAt(end))) {
                from = at + 1;
                continue;
            }
            if (builder == null) {
                builder = new StringBuilder(input.length());
            }
            builder.append(input, copied, at).append(RENAMED_PREFIX).append("texture");
            copied = end;
            from = end;
        }
        if (builder == null) {
            return input;
        }
        return builder.append(input, copied, input.length()).toString();
    }

    private static boolean isRegexWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == 0x0B || c == '\f' || c == '\r';
    }

    // The original pattern scan, kept for sources where a non-ASCII
    // character flanks a texture occurrence.
    private static String replaceTextureWithPattern(String input) {
        Matcher matcher = TEXTURE_PATTERN.matcher(input);
        StringBuilder builder = null;
        int copied = 0;
        while (matcher.find()) {
            if (matcher.group(1) != null) {
                if (builder == null) {
                    builder = new StringBuilder(input.length());
                }
                builder.append(input, copied, matcher.start(1))
                        .append(RENAMED_PREFIX).append("texture");
                copied = matcher.end(1);
            }
        }
        if (builder == null) {
            return input;
        }
        return builder.append(input, copied, input.length()).toString();
    }

    /**
     * Rename the legacy texture builtins the grammar lexes as keyword tokens but never accepts
     * in function-call position ({@code texture1D}, {@code textureCube}, {@code texture2DRect},
     * {@code texture1DArray}, {@code texture2DArray} and {@code textureCubeArray}), so ANTLR
     * would silently recover and the transformer would emit broken GLSL. All of them map to the
     * core {@code texture} builtin; their Proj/Lod variants parse fine and are handled by
     * {@link #TEXTURE_RENAMES} instead. Must run after {@link #replaceTexture} so the
     * {@code texture} calls introduced here are not mistaken for texture-as-variable usage.
     */
    public static String renameParseBreakingTextureFunctions(String source) {
        // All six names share the texture prefix, so one candidate pass
        // over its occurrences replaces the six whole-source scans this
        // used to run, one per name. The character after the prefix
        // dispatches to the names that can follow it, longer suffix
        // first so textureCubeArray is not read as textureCube plus a
        // glued Array. The ruling is exactly the six whole-word scans':
        // a name between ASCII word boundaries renames (a non-ASCII
        // letter beside it is a boundary, a letter, digit or underscore
        // is not), occurrences are consumed left to right without
        // rescanning the replacement, and a source with no whole-word
        // occurrence is returned untouched. A refused occurrence
        // advances by one, so a name starting inside it is still found.
        StringBuilder out = null;
        int copied = 0;
        int from = 0;
        while (true) {
            final int at = source.indexOf("texture", from);
            if (at < 0) {
                break;
            }
            final int after = at + "texture".length();
            int end = -1;
            if ((at == 0 || !isAsciiWordChar(source.charAt(at - 1)))
                    && after < source.length()) {
                switch (source.charAt(after)) {
                    case '1' -> {
                        if (source.startsWith("1DArray", after)) {
                            end = after + "1DArray".length();
                        } else if (source.startsWith("1D", after)) {
                            end = after + "1D".length();
                        }
                    }
                    case 'C' -> {
                        if (source.startsWith("CubeArray", after)) {
                            end = after + "CubeArray".length();
                        } else if (source.startsWith("Cube", after)) {
                            end = after + "Cube".length();
                        }
                    }
                    case '2' -> {
                        if (source.startsWith("2DRect", after)) {
                            end = after + "2DRect".length();
                        } else if (source.startsWith("2DArray", after)) {
                            end = after + "2DArray".length();
                        }
                    }
                    default -> {
                    }
                }
                if (end >= 0 && end < source.length()
                        && isAsciiWordChar(source.charAt(end))) {
                    end = -1;
                }
            }
            if (end < 0) {
                from = at + 1;
                continue;
            }
            if (out == null) {
                out = new StringBuilder(source.length());
            }
            out.append(source, copied, at).append("texture");
            copied = end;
            from = end;
        }
        if (out == null) {
            return source;
        }
        return out.append(source, copied, source.length()).toString();
    }

    public static String renameReservedWords(String source, int targetVersion) {
        // One merged pass instead of a whole-source scan per word (sample,
        // new, and sampler from GLSL 4.00), each copying the shader again
        // when its word renamed. sample and sampler share one indexOf
        // stream -- a sampler occurrence is a sample occurrence followed
        // by r -- and new keeps its own; the two streams' next whole-word
        // matches are emitted in source order into one builder. The ruling
        // is exactly the per-word scans': a word renames only between
        // ASCII word boundaries (a non-ASCII letter beside it is a
        // boundary, a letter, digit or underscore is not, which also
        // covers the sampler pattern's trailing digit lookahead), a
        // refused occurrence advances by one, and a source with no
        // whole-word occurrence is returned untouched. Judging boundaries
        // on the original source matches judging them on each
        // intermediate: whole-word tokens are separated by a non-word
        // character that no rename touches, and no replacement carries a
        // needle as a whole word (each sits behind the renamed prefix's
        // underscore), so replacements are never rescanned either way.
        final boolean renameSampler = targetVersion >= RESERVED_FROM_VERSION;
        long sampleMatch = nextSampleMatch(source, 0, renameSampler);
        int sampleAt = sampleMatch < 0 ? -1 : (int) (sampleMatch >> 3);
        int sampleLength = (int) (sampleMatch & 7);
        int newAt = nextNewMatch(source, 0);
        if (sampleAt < 0 && newAt < 0) {
            return source;
        }
        StringBuilder out = new StringBuilder(source.length() + 32);
        int copied = 0;
        while (sampleAt >= 0 || newAt >= 0) {
            if (newAt < 0 || (sampleAt >= 0 && sampleAt < newAt)) {
                out.append(source, copied, sampleAt).append(RENAMED_PREFIX)
                        .append(source, sampleAt, sampleAt + sampleLength);
                copied = sampleAt + sampleLength;
                sampleMatch = nextSampleMatch(source, copied, renameSampler);
                sampleAt = sampleMatch < 0 ? -1 : (int) (sampleMatch >> 3);
                sampleLength = (int) (sampleMatch & 7);
            } else {
                out.append(source, copied, newAt).append(RENAMED_PREFIX).append("new");
                copied = newAt + "new".length();
                newAt = nextNewMatch(source, copied);
            }
        }
        return out.append(source, copied, source.length()).toString();
    }

    // Next whole-word sample (or, when renameSampler, sampler) occurrence
    // at or after from, packed as (start << 3) | length, or -1. The
    // sampler form is tried first at each occurrence: sample followed by
    // r is not a whole word either way unless the r ends the word.
    private static long nextSampleMatch(String source, int from, boolean renameSampler) {
        while (true) {
            final int at = source.indexOf("sample", from);
            if (at < 0) {
                return -1;
            }
            final int end = at + "sample".length();
            if (at == 0 || !isAsciiWordChar(source.charAt(at - 1))) {
                if (renameSampler && end < source.length() && source.charAt(end) == 'r'
                        && (end + 1 == source.length()
                                || !isAsciiWordChar(source.charAt(end + 1)))) {
                    return ((long) at << 3) | 7;
                }
                if (end == source.length() || !isAsciiWordChar(source.charAt(end))) {
                    return ((long) at << 3) | 6;
                }
            }
            from = at + 1;
        }
    }

    private static int nextNewMatch(String source, int from) {
        while (true) {
            final int at = source.indexOf("new", from);
            if (at < 0) {
                return -1;
            }
            final int end = at + "new".length();
            if ((at == 0 || !isAsciiWordChar(source.charAt(at - 1)))
                    && (end == source.length() || !isAsciiWordChar(source.charAt(end)))) {
                return at;
            }
            from = at + 1;
        }
    }

    private static boolean isAsciiWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
    }

    /**
     * Undo {@link #renameReservedWords} for the identifiers the emitted shader can carry again.
     *
     * <p>A word the target version reserves must keep its renamed form: restoring it makes the
     * shader declare a name its own {@code #version} directive forbids, and the compiler rejects the
     * whole shader. Vanilla's {@code blur.fsh} names a local {@code sample}, which is legal at 330
     * but a keyword from 400 on.
     */
    public static String restoreReservedWords(String source, int targetVersion) {
        // Every restore target starts with the renamed prefix, so a source
        // without it matched none of the replaces this used to run and only
        // paid for two to four full scans of the shader. One pass now finds
        // each prefix and restores the word after it, instead of rescanning
        // the whole shader once per word. "sampler" is tried before
        // "sample" because the latter is a prefix of it, and the doubled
        // prefix before "sampler" restores too: the old sampler pass turned
        // prefix+prefix+"sampler" into prefix+"sampler", which the sample
        // pass then matched as prefix+"sample" plus the trailing "r".
        // A prefix with no restorable word after it is left as written, and
        // a source with nothing to restore is returned untouched.
        int from = source.indexOf(RENAMED_PREFIX);
        if (from < 0) {
            return source;
        }
        final boolean restoreSample = targetVersion < RESERVED_FROM_VERSION;
        StringBuilder out = null;
        int copied = 0;
        while (true) {
            final int at = source.indexOf(RENAMED_PREFIX, from);
            if (at < 0) {
                break;
            }
            final int wordAt = at + RENAMED_PREFIX.length();
            String word = null;
            int consume = 0;
            if (source.startsWith("texture", wordAt)) {
                word = "texture";
                consume = RENAMED_PREFIX.length() + word.length();
            } else if (source.startsWith("new", wordAt)) {
                word = "new";
                consume = RENAMED_PREFIX.length() + word.length();
            } else if (restoreSample && source.startsWith("sampler", wordAt)) {
                word = "sampler";
                consume = RENAMED_PREFIX.length() + word.length();
            } else if (restoreSample && source.startsWith("sample", wordAt)) {
                word = "sample";
                consume = RENAMED_PREFIX.length() + word.length();
            } else if (restoreSample
                    && source.startsWith(RENAMED_PREFIX + "sampler", wordAt)) {
                word = "sampler";
                consume = 2 * RENAMED_PREFIX.length() + word.length();
            }
            if (word == null) {
                from = at + 1;
                continue;
            }
            if (out == null) {
                out = new StringBuilder(source.length());
            }
            out.append(source, copied, at).append(word);
            copied = at + consume;
            from = copied;
        }
        if (out == null) {
            return source;
        }
        return out.append(source, copied, source.length()).toString();
    }

    /** Restore renamed reserved words in place so the tree prints the original identifiers. */
    public static void restoreReservedWordsInTree(ParseTree tree) {
        if (tree instanceof TerminalNode terminal) {
            final Token token = terminal.getSymbol();
            final String text = token.getText();
            if (text != null && text.startsWith(RENAMED_PREFIX) && token instanceof WritableToken writable) {
                final String rest = text.substring(RENAMED_PREFIX.length());
                if (rest.startsWith("texture") || rest.startsWith("sampler")
                    || rest.startsWith("sample") || rest.startsWith("new")) {
                    writable.setText(rest);
                }
            }
            return;
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            restoreReservedWordsInTree(tree.getChild(i));
        }
    }

    public static GLSLParser.Translation_unitContext parseFullQuiet(String source) {
        return parseQuiet(new GLSLParser(new CommonTokenStream(quietLexer(source))), GLSLParser::translation_unit);
    }

    private static <P extends Parser, T> T parseQuiet(P parser, Function<P, T> rule) {
        parser.removeErrorListeners();
        parser.setErrorHandler(new BailErrorStrategy());
        parser.getInterpreter().setPredictionMode(PredictionMode.SLL);
        try {
            return rule.apply(parser);
        } catch (ParseCancellationException e) {
            // Rewinds the token stream, which keeps every token SLL already pulled from the lexer.
            parser.reset();
            parser.setErrorHandler(new DefaultErrorStrategy());
            parser.getInterpreter().setPredictionMode(PredictionMode.LL);
            return rule.apply(parser);
        }
    }

    public static GLSLLexer quietLexer(String source) {
        final GLSLLexer lexer = new GLSLLexer(CharStreams.fromString(source));
        lexer.removeErrorListeners();
        return lexer;
    }

    public static String getFormattedShader(ParseTree tree, String header) {
        final StringBuilder sb = new StringBuilder(header + "\n");
        final String[] tabHolder = {""};
        getFormattedShader(tree, sb, tabHolder, false);
        return sb.toString();
    }

    /**
     * Same as {@link #getFormattedShader} but also rewrites each terminal token's text and source
     * offsets to the emitted position, so a later stage can slice the printed body by the tree's
     * own start/stop indices. Reserved for the SDL GPU stage artifacts.
     */
    public static String getFormattedShaderRebased(ParseTree tree, String header) {
        final StringBuilder sb = new StringBuilder(header + "\n");
        final String[] tabHolder = {""};
        getFormattedShader(tree, sb, tabHolder, true);
        return sb.toString();
    }

    private static void getFormattedShader(ParseTree tree, StringBuilder builder, String[] tabHolder, boolean rebaseOffsets) {
        if (tree instanceof TerminalNode terminal) {
            final String text = terminal.getText();
            if ("<EOF>".equals(text)) {
                return;
            }
            if ("#".equals(text)) {
                builder.append("\n#");
                rebaseAt(terminal, builder.length() - 1, text, rebaseOffsets);
                return;
            }
            builder.append(text);
            if (!"}".equals(text)) {
                rebaseAt(terminal, builder.length() - text.length(), text, rebaseOffsets);
            }
            if ("{".equals(text)) {
                builder.append(" \n\t");
                tabHolder[0] = "\t";
            }
            if ("}".equals(text)) {
                if (builder.length() >= 2) {
                    builder.deleteCharAt(builder.length() - 2);
                }
                rebaseAt(terminal, builder.length() - 1, text, rebaseOffsets);
                tabHolder[0] = "";
                builder.append(" \n");
            } else {
                builder.append(";".equals(text) ? " \n" + tabHolder[0] : " ");
            }
            return;
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            getFormattedShader(tree.getChild(i), builder, tabHolder, rebaseOffsets);
        }
    }

    private static void rebaseAt(TerminalNode terminal, int startIndex, String text, boolean rebaseOffsets) {
        if (!rebaseOffsets) return;
        if (terminal.getSymbol() instanceof CommonToken common) {
            common.setText(text);
            common.setStartIndex(startIndex);
            common.setStopIndex(startIndex + text.length() - 1);
        }
    }
}
