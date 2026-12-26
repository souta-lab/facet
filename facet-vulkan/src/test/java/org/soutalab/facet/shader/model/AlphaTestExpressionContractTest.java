package org.soutalab.facet.shader.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@link AlphaTest#toExpression(String, String, String)} concatenated
 * its arguments verbatim into generated GLSL, so a null accessor or
 * threshold produced {@code if (!(null < null))} and a blank one an
 * empty operand — both only failing later as a shader compile error
 * far from the bad argument. Each argument is now refused by name at
 * the call. An empty indentation stays legal (the pack compiler
 * passes one), and ALWAYS/NEVER output is unchanged.
 */
class AlphaTestExpressionContractTest {

    private static final AlphaTest GREATER = new AlphaTest(AlphaTestFunction.GREATER, 0.5f);

    @Test
    void nullOrBlankAccessorIsRefusedNamingTheArgument() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> GREATER.toExpression(null, "iris_currentAlphaTest", ""));
        assertEquals("alphaAccessor", e.getMessage());
        IllegalArgumentException blank = assertThrows(IllegalArgumentException.class,
                () -> GREATER.toExpression("  ", "iris_currentAlphaTest", ""));
        assertTrue(blank.getMessage().contains("alphaAccessor"), blank.getMessage());
    }

    @Test
    void nullOrBlankThresholdIsRefusedNamingTheArgument() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> GREATER.toExpression("iris_FragData0.a", null, ""));
        assertEquals("alphaThreshold", e.getMessage());
        IllegalArgumentException blank = assertThrows(IllegalArgumentException.class,
                () -> GREATER.toExpression("iris_FragData0.a", "", ""));
        assertTrue(blank.getMessage().contains("alphaThreshold"), blank.getMessage());
    }

    @Test
    void nullIndentationIsRefusedNamingTheArgument() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> GREATER.toExpression("iris_FragData0.a", "iris_currentAlphaTest", null));
        assertEquals("indentation", e.getMessage());
        assertThrows(NullPointerException.class, () -> GREATER.toExpression(null));
    }

    @Test
    void ordinaryOutputIsUnchanged() {
        assertEquals("if (!(iris_FragData0.a > iris_currentAlphaTest)) {\n"
                        + "    discard;\n}\n",
                GREATER.toExpression("iris_FragData0.a", "iris_currentAlphaTest", ""));
        assertEquals("    if (!(gl_FragData[0].a > iris_currentAlphaTest)) {\n"
                        + "        discard;\n    }\n",
                GREATER.toExpression("    "));
        assertEquals("// alpha test disabled\n",
                AlphaTest.ALWAYS.toExpression("iris_FragData0.a", "iris_currentAlphaTest", ""));
        assertEquals("discard;\n",
                new AlphaTest(AlphaTestFunction.NEVER, 0.0f)
                        .toExpression("iris_FragData0.a", "iris_currentAlphaTest", ""));
    }
}
