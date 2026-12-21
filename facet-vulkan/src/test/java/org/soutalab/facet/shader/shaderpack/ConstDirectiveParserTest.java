package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.shaderpack.ConstDirectiveParser.ConstDirective;
import org.soutalab.facet.shader.shaderpack.ConstDirectiveParser.Type;

/**
 * A line may carry more than one const directive ({@code const int a = 1; const int b = 2;}):
 * every directive on the line is found, in order, exactly as if each stood on its own line.
 * Content that is not a directive at the start of the line still hides what follows it, so a
 * directive spelled inside a trailing comment is not picked up.
 */
class ConstDirectiveParserTest {

    private static List<String> keys(String source) {
        return ConstDirectiveParser.findDirectives(source).stream().map(ConstDirective::getKey).toList();
    }

    @Test
    void secondDirectiveOnALineIsFound() {
        List<ConstDirective> directives = ConstDirectiveParser.findDirectives(
                "const int shadowMapResolution = 1024; const float shadowDistance = 128.0;\n");
        assertEquals(2, directives.size());
        assertEquals(Type.INT, directives.get(0).getType());
        assertEquals("shadowMapResolution", directives.get(0).getKey());
        assertEquals("1024", directives.get(0).getValue());
        assertEquals(Type.FLOAT, directives.get(1).getType());
        assertEquals("shadowDistance", directives.get(1).getKey());
        assertEquals("128.0", directives.get(1).getValue());
    }

    @Test
    void everyDirectiveOnALineIsFoundInOrder() {
        assertEquals(List.of("a", "b", "c"), keys(
                "  const int a = 1;const bool b = true;\tconst vec4 c = vec4(1.0);\n"));
        assertEquals(List.of("a", "b", "c"), keys(
                "const int a = 1;\nconst int b = 2; const int c = 3;\n"));
        assertEquals(List.of("a", "b"), keys("const int a = 1;; const int b = 2;\n"));
    }

    @Test
    void directiveAfterANonDirectiveConstOnTheLineIsFound() {
        assertEquals(List.of("shadowMapResolution"), keys(
                "const vec3 sunColor = vec3(1.0); const int shadowMapResolution = 1024;\n"));
    }

    @Test
    void nonDirectiveContentStillHidesWhatFollowsIt() {
        assertEquals(List.of("a"), keys("const int a = 1; // const int b = 2;\n"));
        assertEquals(List.of(), keys("// const int a = 1;\n"));
        assertEquals(List.of(), keys("float x = 1.0; const int a = 1;\n"));
        assertEquals(List.of("a"), keys("const int a = 1; float x = 1.0; const int b = 2;\n"));
    }

    @Test
    void singleDirectiveLinesAreUnchanged() {
        assertEquals(List.of("a", "b"), keys("const int a = 1;\nconst bool b = false; // trailing\n"));
        assertEquals(List.of(), keys("const int a = 1\n"));
        assertEquals(List.of(), keys("void main() { }\n"));
    }
}
