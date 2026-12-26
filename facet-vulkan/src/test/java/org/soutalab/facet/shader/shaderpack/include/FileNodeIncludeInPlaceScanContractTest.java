package org.soutalab.facet.shader.shaderpack.include;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.google.common.collect.ImmutableList;

/**
 * Contract for the in-place #include scan: {@link FileNode} used to
 * ASCII-trim a copy out of every line of every shader file, then cut
 * the target and any trailing comment out of that copy with further
 * substrings, only to compare and resolve them. The directive, target
 * and trailing bounds are now scanned in the line as read and only
 * the resolved target is materialised. Every ruling is unchanged:
 * spaced and no-space directives parse, lookalikes such as
 * {@code #included} are not includes, control/Unicode padding after
 * the name or around the target is malformed, a lone directive, an
 * empty target or a one-sided quote is counted and dropped, trailing
 * line/block comments after a quoted target are allowed while other
 * trailing text is malformed, and directives inside or after leading
 * block comments keep their live/commented ruling. The oracle below
 * is the pre-change copying dispatch; generated spellings must agree
 * with it exactly, includes and malformed count alike.
 */
class FileNodeIncludeInPlaceScanContractTest {

    private static final AbsolutePackPath FILE =
            AbsolutePackPath.fromAbsolutePath("/shaders/program/main.glsl");

    private static FileNode node(List<String> lines) {
        return new FileNode(FILE, ImmutableList.copyOf(lines));
    }

    @Test
    void quotedAndBareTargetsResolveAsBefore() {
        FileNode node = node(List.of(
                "#include \"lib.glsl\"",
                "  # include\t\"../common.glsl\"  ",
                "#include\"tight.glsl\" // trailing",
                "#include bare.glsl"));
        assertEquals("/shaders/program/lib.glsl", node.getIncludes().get(0).getPathString());
        assertEquals("/shaders/common.glsl", node.getIncludes().get(1).getPathString());
        assertEquals("/shaders/program/tight.glsl", node.getIncludes().get(2).getPathString());
        assertEquals("/shaders/program/bare.glsl", node.getIncludes().get(3).getPathString());
        assertEquals(0, node.getMalformedIncludeLines());
    }

    @Test
    void malformedSpellingsAreCountedNotResolved() {
        FileNode node = node(List.of(
                "#include",
                "#include \"\"",
                "#include \"open.glsl",
                "#include close.glsl\"",
                "#include \"lib.glsl\" junk",
                "#include\u0001\"lib.glsl\"",
                "#included \"lib.glsl\"",
                "code(); #include \"lib.glsl\""));
        assertEquals(Map.of(), node.getIncludes());
        assertEquals(6, node.getMalformedIncludeLines());
    }

    @Test
    void leadingAndMultiLineBlockCommentsKeepTheirRuling() {
        FileNode node = node(List.of(
                "/* note */ #include \"a.glsl\"",
                "/* open",
                "#include \"hidden.glsl\"",
                "close */ #include \"b.glsl\"",
                "/*x*//*y*/\t#include \"c.glsl\"",
                "// #include \"d.glsl\""));
        assertEquals("/shaders/program/a.glsl", node.getIncludes().get(0).getPathString());
        assertEquals("/shaders/program/b.glsl", node.getIncludes().get(3).getPathString());
        assertEquals("/shaders/program/c.glsl", node.getIncludes().get(4).getPathString());
        assertEquals(3, node.getIncludes().size());
        assertEquals(0, node.getMalformedIncludeLines());
    }

    @Test
    void generatedSpellingsMatchTheCopyingOracle() {
        String[] prefixes = {"", " ", "\t", "  \t ", "/*x*/ ", "/*x*/", "/*x*/ /*y*/\t",
                "/* unclosed ", "// ", "code(); ", "/*", "/ ", "\u000B", "\f "};
        String[] directives = {"#include", "# include", "#\tinclude", "#include ", "#included",
                "#includeX", "#includ", "#", "#define", "# include\t"};
        String[] targets = {"\"lib.glsl\"", "\"lib.glsl\" // note", "\"lib.glsl\" /*x*/",
                "\"lib.glsl\" junk", "\"lib.glsl\"/", "\"lib.glsl\"/*", "lib.glsl", "\"lib.glsl",
                "lib.glsl\"", "\"\"", "", " ", "\"../lib/common.glsl\"", "\"lib/*x.glsl\"",
                "'lib.glsl'", "\"lib.glsl\"  \t", "\u00a0\"lib.glsl\"", "\"lib.glsl\"\u00a0",
                "\"lib.glsl\"\u0001", "\"a b.glsl\"", "/abs.glsl", "\"/abs.glsl\""};
        String[] suffixes = {"", " ", "\t", "  \r"};
        int checked = 0;
        for (String prefix : prefixes) {
            for (String directive : directives) {
                for (String target : targets) {
                    for (String suffix : suffixes) {
                        String separator = target.isEmpty() || directive.endsWith(" ")
                                || directive.endsWith("\t") ? "" : " ";
                        List<String> lines = List.of(prefix + directive + separator + target + suffix);
                        assertMatchesOracle(lines);
                        checked++;
                    }
                }
            }
        }
        assertEquals(prefixes.length * directives.length * targets.length * suffixes.length,
                checked);
    }

    @Test
    void generatedMultiLineCommentSequencesMatchTheCopyingOracle() {
        String[] openers = {"/* open", "code(); /* open", "/* a */ /* b", "\"/*\"", "// /*"};
        String[] middles = {"#include \"hidden.glsl\"", "still comment", "*/ #include \"live.glsl\"",
                "x */", "*/ /* again"};
        String[] closers = {"#include \"last.glsl\"", "*/ #include \"last.glsl\"", "plain();"};
        for (String opener : openers) {
            for (String middle : middles) {
                for (String closer : closers) {
                    assertMatchesOracle(List.of(opener, middle, closer));
                }
            }
        }
    }

    private static void assertMatchesOracle(List<String> lines) {
        FileNode node = node(lines);
        Oracle oracle = oracle(lines);
        Map<Integer, String> actual = new LinkedHashMap<>();
        node.getIncludes().forEach((index, path) -> actual.put(index, path.getPathString()));
        assertEquals(oracle.includes, actual, () -> "includes for " + lines);
        assertEquals(oracle.malformed, node.getMalformedIncludeLines(),
                () -> "malformed for " + lines);
    }

    private record Oracle(Map<Integer, String> includes, int malformed) {}

    /** The pre-change copying dispatch, kept as the spelling oracle. */
    private static Oracle oracle(List<String> lines) {
        AbsolutePackPath currentDirectory = FILE.parent().orElseThrow();
        Map<Integer, String> found = new LinkedHashMap<>();
        int malformed = 0;
        boolean inBlockComment = false;
        for (int i = 0; i < lines.size(); i++) {
            boolean lineStartsInBlockComment = inBlockComment;
            inBlockComment = blockCommentStateAfter(lines.get(i), inBlockComment);
            String line = directiveLine(lines.get(i), lineStartsInBlockComment);
            if (line == null || !line.startsWith("#")) {
                continue;
            }
            int nameStart = 1;
            while (nameStart < line.length() && isAsciiWhitespace(line.charAt(nameStart))) {
                nameStart++;
            }
            if (!line.startsWith("include", nameStart)) {
                continue;
            }
            int afterName = nameStart + "include".length();
            if (line.length() > afterName) {
                char next = line.charAt(afterName);
                if (!isAsciiWhitespace(next) && next != '"') {
                    if (isNonAsciiPadding(next)) {
                        malformed++;
                    }
                    continue;
                }
            }
            String target = asciiTrim(line.substring(afterName));
            if (target.isEmpty()) {
                malformed++;
                continue;
            }
            if (isNonAsciiPadding(target.charAt(0))
                    || isNonAsciiPadding(target.charAt(target.length() - 1))) {
                malformed++;
                continue;
            }
            if (target.startsWith("\"")) {
                int closeQuote = target.indexOf('"', 1);
                if (closeQuote < 0) {
                    malformed++;
                    continue;
                }
                String trailing = asciiTrim(target.substring(closeQuote + 1));
                if (!trailing.isEmpty() && !trailing.startsWith("//")
                        && !trailing.startsWith("/*")) {
                    malformed++;
                    continue;
                }
                target = target.substring(1, closeQuote);
            } else if (target.endsWith("\"")) {
                malformed++;
                continue;
            }
            if (target.isEmpty()) {
                malformed++;
                continue;
            }
            found.put(i, currentDirectory.resolve(target).getPathString());
        }
        return new Oracle(found, malformed);
    }

    private static boolean blockCommentStateAfter(String line, boolean inBlockComment) {
        int i = 0;
        while (i < line.length()) {
            if (inBlockComment) {
                if (line.startsWith("*/", i)) {
                    inBlockComment = false;
                    i += 2;
                } else {
                    i++;
                }
            } else if (line.startsWith("//", i)) {
                break;
            } else if (line.startsWith("/*", i)) {
                inBlockComment = true;
                i += 2;
            } else if (line.charAt(i) == '"') {
                int closeQuote = line.indexOf('"', i + 1);
                if (closeQuote < 0) {
                    break;
                }
                i = closeQuote + 1;
            } else {
                i++;
            }
        }
        return inBlockComment;
    }

    private static String directiveLine(String line, boolean startsInBlockComment) {
        String rest = line;
        if (startsInBlockComment) {
            int close = rest.indexOf("*/");
            if (close < 0) {
                return null;
            }
            rest = rest.substring(close + 2);
        }
        while (true) {
            rest = asciiTrim(rest);
            if (!rest.startsWith("/*")) {
                return rest;
            }
            int close = rest.indexOf("*/", 2);
            if (close < 0) {
                return null;
            }
            rest = rest.substring(close + 2);
        }
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\u000B' || c == '\f';
    }

    private static boolean isNonAsciiPadding(char c) {
        return c <= ' ' || Character.isWhitespace(c);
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

}
