package org.soutalab.facet.shader.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * {@code resolveTarget} scans the {@code FacetModUniforms} block body
 * in place instead of copying it out and splitting, trimming and
 * regex-stripping a fresh string per declaration at every program
 * compile. The rulings are unchanged: {@code ;} separates
 * declarations, an ASCII-blank segment takes no member index, one
 * trailing {@code [...]} group comes off the name, and the name is
 * the ASCII-trimmed text after the last plain space, so
 * multi-dimension, nested, unterminated and non-trailing brackets and
 * control/em-space pads keep missing exactly as they did.
 */
class SpirvStateFoldPassInPlaceScanContractTest {

    private static String block(String declarations) {
        return "layout(binding = 3, std140) uniform FacetModUniforms { " + declarations + " };";
    }

    @Test
    void pinnedDeclarationsResolveAsBefore() {
        SpirvStateFoldPass.FoldTarget target = SpirvStateFoldPass.resolveTarget(
                block("float rainStrength; float wetness[2]; float thunderStrength[];"
                        + " float nightVision[ 2 + 1 ];"),
                Set.of("wetness", "thunderStrength", "nightVision"));
        assertEquals(3, target.binding());
        assertEquals(Set.of(1, 2, 3), target.memberIndices());

        // Blank segments take no index; a tab is not the plain space
        // the name is cut after, so the tabbed form still resolves
        // through the ASCII trim of the text after that space.
        target = SpirvStateFoldPass.resolveTarget(
                block(" ;\t; float \twetness ; float rainStrength;"),
                Set.of("wetness", "rainStrength"));
        assertEquals(Set.of(0, 1), target.memberIndices());

        assertNull(SpirvStateFoldPass.resolveTarget(
                block("float wetness[2][3];"), Set.of("wetness")));
        assertNull(SpirvStateFoldPass.resolveTarget(
                block("float wetness[[2]];"), Set.of("wetness")));
        assertNull(SpirvStateFoldPass.resolveTarget(
                block("float wetness[2;"), Set.of("wetness")));
        assertNull(SpirvStateFoldPass.resolveTarget(
                block("float wetness[2]x;"), Set.of("wetness")));
        assertNull(SpirvStateFoldPass.resolveTarget(
                block("float wetness];"), Set.of("wetness")));
        assertNull(SpirvStateFoldPass.resolveTarget(
                block("float wetness [2];"), Set.of("wetness")));
        assertNull(SpirvStateFoldPass.resolveTarget(
                block("float wetness\u001c;"), Set.of("wetness")));
        assertNull(SpirvStateFoldPass.resolveTarget(
                block("float wetness\u2003;"), Set.of("wetness")));
    }

    @Test
    void generatedBodiesMatchCopyingOracle() {
        String[] declarations = {
                "float wetness",
                "float wetness[2]",
                "float wetness[]",
                "float wetness[ 2 + 1 ]",
                "float wetness[2][3]",
                "float wetness[[2]]",
                "float wetness[a[b]",
                "float wetness[2]y[3]",
                "float wetness[2",
                "float wetness[2]x",
                "float wetness]",
                "float wetness [2]",
                "float  wetness",
                "float\twetness",
                "\tfloat wetness\t",
                "wetness",
                "float rainStrength",
                "int isEyeInWater[4]",
                "",
                " ",
                "\t",
                "\u001c",
                "float wetness\u001c",
                "float wetness\u2003",
                "float \u001cwetness",
                "float wetness [ 2 ]",
                "vec3 wetness[2] ",
                "float wetness[2]\t",
        };
        Set<String> fields = Set.of("wetness", "rainStrength", "isEyeInWater");
        int checked = 0;
        for (String first : declarations) {
            for (String second : declarations) {
                String body = first + ";" + second + ";";
                assertEquals(oracle(body, fields),
                        SpirvStateFoldPass.resolveTarget(block(body), fields), body);
                checked++;
            }
        }
        for (int i = 0; i < declarations.length; i++) {
            for (int j = 0; j < declarations.length; j += 3) {
                String body = declarations[i] + ";" + declarations[j] + ";"
                        + declarations[(i + j) % declarations.length];
                assertEquals(oracle(body, fields),
                        SpirvStateFoldPass.resolveTarget(block(body), fields), body);
                checked++;
            }
        }
        assertEquals(28 * 28 + 28 * 10, checked);
    }

    // The pre-change implementation: copy the block body out, split
    // it, ASCII-trim each declaration, regex-strip one trailing [...]
    // group, and take the ASCII-trimmed text after the last space.
    private static final Pattern ARRAY_SUFFIX = Pattern.compile("\\[[^]]*\\]\\s*$");

    private static SpirvStateFoldPass.FoldTarget oracle(String body, Set<String> fieldNames) {
        Set<Integer> members = new HashSet<>();
        String[] declarations = body.split(";");
        int index = -1;
        for (String rawDeclaration : declarations) {
            String declaration = asciiTrim(rawDeclaration);
            if (declaration.isEmpty()) {
                continue;
            }
            index++;
            String name = declaration.indexOf('[') < 0
                    ? declaration
                    : ARRAY_SUFFIX.matcher(declaration).replaceAll("");
            int lastSpace = name.lastIndexOf(' ');
            name = asciiTrim(lastSpace >= 0 ? name.substring(lastSpace + 1) : name);
            if (fieldNames.contains(name)) {
                members.add(index);
            }
        }
        return members.isEmpty() ? null
                : new SpirvStateFoldPass.FoldTarget(3, Set.copyOf(members));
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
}
