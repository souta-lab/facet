package org.soutalab.facet.shader;

import org.joml.Vector2f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.parsing.IrisFunctions;
import org.soutalab.facet.shader.parsing.IrisOptions;
import org.soutalab.facet.shader.parsing.VectorType;
import org.soutalab.facet.shader.stareval.element.ExpressionElement;
import org.soutalab.facet.shader.stareval.expression.Expression;
import org.soutalab.facet.shader.stareval.function.FunctionContext;
import org.soutalab.facet.shader.stareval.function.FunctionReturn;
import org.soutalab.facet.shader.stareval.function.Type;
import org.soutalab.facet.shader.stareval.parser.Parser;
import org.soutalab.facet.shader.stareval.resolver.ExpressionResolver;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Issue #443: the vector/scalar mixed forms of the common functions.
 * Before this ride IrisFunctions only registered same-type operands, so
 * the GLSL shapes packs actually write - min(vec, float),
 * clamp(vec, float, float), mix(vec, vec, float), step(float, vec) and
 * smoothstep(float, float, vec) - failed to resolve, and the OptiFine
 * vararg if(c1, v1, c2, v2, ..., default) existed only for primitive
 * values. These pins resolve and evaluate each form through the real
 * parser + resolver, including the edge0 == edge1 boundary, where GLSL
 * leaves smoothstep undefined and Facet defines step(edge0, x).
 */
class IrisFunctionsVectorFormsContractTest {

    private static final FunctionContext NO_VARIABLES = new FunctionContext() {
        @Override
        public Expression getVariable(String name) {
            return null;
        }

        @Override
        public boolean hasVariable(String name) {
            return false;
        }
    };

    private static FunctionReturn evaluate(Type targetType, String source) throws Exception {
        ExpressionElement element = Parser.parse(source, IrisOptions.options);
        ExpressionResolver resolver = new ExpressionResolver(IrisFunctions.functions, name -> null, true);
        Expression expression = resolver.resolveExpression(targetType, element);
        FunctionReturn functionReturn = new FunctionReturn();
        expression.evaluateTo(NO_VARIABLES, functionReturn);
        return functionReturn;
    }

    private static float evalFloat(String source) throws Exception {
        return evaluate(Type.Float, source).floatReturn;
    }

    @Test
    void minMaxWithVectorAndScalar() throws Exception {
        Vector3f min = (Vector3f) evaluate(VectorType.VEC3, "min(vec3(4.0, 2.0, 9.0), 3.0)").objectReturn;
        assertEquals(3.0f, min.x, 1e-6f);
        assertEquals(2.0f, min.y, 1e-6f);
        assertEquals(3.0f, min.z, 1e-6f);

        Vector2f max = (Vector2f) evaluate(VectorType.VEC2, "max(vec2(1.0, 5.0), 2.5)").objectReturn;
        assertEquals(2.5f, max.x, 1e-6f);
        assertEquals(5.0f, max.y, 1e-6f);

        Vector4f max4 = (Vector4f) evaluate(VectorType.VEC4,
                "max(vec4(-1.0, 0.0, 1.0, 2.0), 0.5)").objectReturn;
        assertEquals(0.5f, max4.x, 1e-6f);
        assertEquals(0.5f, max4.y, 1e-6f);
        assertEquals(1.0f, max4.z, 1e-6f);
        assertEquals(2.0f, max4.w, 1e-6f);
    }

    @Test
    void clampWithVectorAndScalarBounds() throws Exception {
        Vector3f clamped = (Vector3f) evaluate(VectorType.VEC3,
                "clamp(vec3(-1.0, 0.5, 2.0), 0.0, 1.0)").objectReturn;
        assertEquals(0.0f, clamped.x, 1e-6f);
        assertEquals(0.5f, clamped.y, 1e-6f);
        assertEquals(1.0f, clamped.z, 1e-6f);
    }

    @Test
    void mixWithVectorOperands() throws Exception {
        Vector2f scalarA = (Vector2f) evaluate(VectorType.VEC2,
                "mix(vec2(0.0, 10.0), vec2(10.0, 20.0), 0.5)").objectReturn;
        assertEquals(5.0f, scalarA.x, 1e-6f);
        assertEquals(15.0f, scalarA.y, 1e-6f);

        Vector2f vectorA = (Vector2f) evaluate(VectorType.VEC2,
                "mix(vec2(0.0, 10.0), vec2(10.0, 20.0), vec2(0.0, 1.0))").objectReturn;
        assertEquals(0.0f, vectorA.x, 1e-6f);
        assertEquals(20.0f, vectorA.y, 1e-6f);

        // Boundary interpolation factors return the endpoints exactly.
        Vector3f atZero = (Vector3f) evaluate(VectorType.VEC3,
                "mix(vec3(1.0, 2.0, 3.0), vec3(4.0, 5.0, 6.0), 0.0)").objectReturn;
        assertEquals(1.0f, atZero.x, 1e-6f);
        assertEquals(3.0f, atZero.z, 1e-6f);
        Vector3f atOne = (Vector3f) evaluate(VectorType.VEC3,
                "mix(vec3(1.0, 2.0, 3.0), vec3(4.0, 5.0, 6.0), 1.0)").objectReturn;
        assertEquals(4.0f, atOne.x, 1e-6f);
        assertEquals(6.0f, atOne.z, 1e-6f);
    }

    @Test
    void stepWithScalarEdgeAndVectorX() throws Exception {
        Vector3f stepped = (Vector3f) evaluate(VectorType.VEC3,
                "step(0.5, vec3(0.3, 0.5, 0.8))").objectReturn;
        assertEquals(0.0f, stepped.x, 1e-6f);
        assertEquals(1.0f, stepped.y, 1e-6f);
        assertEquals(1.0f, stepped.z, 1e-6f);

        Vector2f vecVec = (Vector2f) evaluate(VectorType.VEC2,
                "step(vec2(1.0, 2.0), vec2(2.0, 1.0))").objectReturn;
        assertEquals(1.0f, vecVec.x, 1e-6f);
        assertEquals(0.0f, vecVec.y, 1e-6f);
    }

    @Test
    void smoothstepVectorFormsAndDegenerateEdges() throws Exception {
        Vector3f smoothed = (Vector3f) evaluate(VectorType.VEC3,
                "smoothstep(0.0, 1.0, vec3(-1.0, 0.5, 2.0))").objectReturn;
        assertEquals(0.0f, smoothed.x, 1e-6f);
        assertEquals(0.5f, smoothed.y, 1e-6f);
        assertEquals(1.0f, smoothed.z, 1e-6f);

        Vector3f vecEdges = (Vector3f) evaluate(VectorType.VEC3,
                "smoothstep(vec3(0.0, 0.0, 0.0), vec3(1.0, 2.0, 4.0), vec3(0.5, 1.0, 2.0))").objectReturn;
        assertEquals(0.5f, vecEdges.x, 1e-6f);
        assertEquals(0.5f, vecEdges.y, 1e-6f);
        assertEquals(0.5f, vecEdges.z, 1e-6f);

        // edge0 == edge1: GLSL leaves this undefined; Facet defines it as
        // step(edge0, x), for the scalar and vector forms alike.
        assertEquals(0.0f, evalFloat("smoothstep(1.0, 1.0, 0.5)"), 1e-6f);
        assertEquals(1.0f, evalFloat("smoothstep(1.0, 1.0, 1.0)"), 1e-6f);
        assertEquals(1.0f, evalFloat("smoothstep(1.0, 1.0, 2.0)"), 1e-6f);
        Vector2f degenerate = (Vector2f) evaluate(VectorType.VEC2,
                "smoothstep(1.0, 1.0, vec2(0.5, 1.0))").objectReturn;
        assertEquals(0.0f, degenerate.x, 1e-6f);
        assertEquals(1.0f, degenerate.y, 1e-6f);
    }

    @Test
    void varargIfSelectsFirstMatchingBranchOrDefault() throws Exception {
        assertEquals(2.0f, evalFloat("if(1.0 > 2.0, 1.0, 2.0 < 3.0, 2.0, 3.0)"), 1e-6f);
        assertEquals(3.0f, evalFloat("if(1.0 > 2.0, 1.0, 2.0 > 3.0, 2.0, 3.0)"), 1e-6f);
        assertEquals(1.0f, evalFloat("if(1.0 < 2.0, 1.0, 2.0 < 3.0, 2.0, 3.0)"), 1e-6f);
        // Three condition pairs plus a default.
        assertEquals(30.0f, evalFloat(
                "if(1.0 > 2.0, 10.0, 2.0 > 3.0, 20.0, 3.0 < 4.0, 30.0, 40.0)"), 1e-6f);
        assertEquals(40.0f, evalFloat(
                "if(1.0 > 2.0, 10.0, 2.0 > 3.0, 20.0, 3.0 > 4.0, 30.0, 40.0)"), 1e-6f);
    }

    @Test
    void varargIfWithVectorValues() throws Exception {
        Vector2f picked = (Vector2f) evaluate(VectorType.VEC2,
                "if(1.0 > 2.0, vec2(1.0, 1.0), 2.0 < 3.0, vec2(2.0, 2.0), vec2(3.0, 3.0))").objectReturn;
        assertEquals(2.0f, picked.x, 1e-6f);
        assertEquals(2.0f, picked.y, 1e-6f);

        Vector2f fallback = (Vector2f) evaluate(VectorType.VEC2,
                "if(1.0 > 2.0, vec2(1.0, 1.0), 2.0 > 3.0, vec2(2.0, 2.0), vec2(3.0, 3.0))").objectReturn;
        assertEquals(3.0f, fallback.x, 1e-6f);
        assertEquals(3.0f, fallback.y, 1e-6f);
    }

    @Test
    void varargMinMaxStillResolveBesideTheNewForms() throws Exception {
        assertEquals(1.0f, evalFloat("min(5.0, 2.0, 8.0, 1.0)"), 1e-6f);
        assertEquals(8.0f, evalFloat("max(5.0, 2.0, 8.0, 1.0)"), 1e-6f);
    }
}
