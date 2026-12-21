package org.soutalab.facet.shader;

import org.joml.Vector2f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.joml.Vector2i;
import org.joml.Vector3i;
import org.joml.Vector4i;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.parsing.IrisFunctions;
import org.soutalab.facet.shader.parsing.IrisOptions;
import org.soutalab.facet.shader.parsing.VectorType;
import org.soutalab.facet.shader.stareval.element.ExpressionElement;
import org.soutalab.facet.shader.stareval.expression.ConstantExpression;
import org.soutalab.facet.shader.stareval.expression.Expression;
import org.soutalab.facet.shader.stareval.function.FunctionContext;
import org.soutalab.facet.shader.stareval.function.FunctionReturn;
import org.soutalab.facet.shader.stareval.function.Type;
import org.soutalab.facet.shader.stareval.parser.Parser;
import org.soutalab.facet.shader.stareval.resolver.ExpressionResolver;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The GLSL relational functions
 * ({@code lessThan}/{@code greaterThan}/{@code lessThanEqual}/
 * {@code greaterThanEqual}) register scalar-scalar and
 * vec-vec/ivec-ivec forms returning bvec, but no scalar
 * broadcast mirror, so {@code lessThan(sunVec, 0.5)},
 * {@code lessThan(0.5, sunVec)} and the ivec/int mirrors
 * {@code lessThan(cell, 240)} / {@code lessThan(0, cell)}
 * failed to resolve and dropped the custom uniform, unlike
 * the step/min/max scalar broadcasts. These pins resolve and
 * evaluate the broadcast forms through the real parser +
 * resolver over declared variables, including the same-shape
 * neighbours; mismatched sizes stay refused. The scalar
 * broadcasts to every component.
 */
class IrisFunctionsRelationalScalarBroadcastContractTest {

    private static ConstantExpression constant(Type type, Object value) {
        FunctionReturn holder = new FunctionReturn();
        holder.objectReturn = value;
        if (value instanceof Integer i) {
            holder.intReturn = i;
        }
        if (value instanceof Float f) {
            holder.floatReturn = f;
        }
        if (value instanceof Boolean b) {
            holder.booleanReturn = b;
        }
        return type.createConstant(holder);
    }

    private static FunctionReturn evaluate(Type target, String source,
                                           Map<String, ConstantExpression> variables) throws Exception {
        ExpressionElement element = Parser.parse(source, IrisOptions.options);
        ExpressionResolver resolver = new ExpressionResolver(IrisFunctions.functions,
                name -> {
                    ConstantExpression variable = variables.get(name);
                    return variable == null ? null : variable.getType();
                }, true);
        Expression expression = resolver.resolveExpression(target, element);
        FunctionContext context = new FunctionContext() {
            @Override
            public Expression getVariable(String name) {
                return variables.get(name);
            }

            @Override
            public boolean hasVariable(String name) {
                return variables.containsKey(name);
            }
        };
        FunctionReturn functionReturn = new FunctionReturn();
        expression.evaluateTo(context, functionReturn);
        return functionReturn;
    }

    private static Map<String, ConstantExpression> variables() {
        return Map.of(
                "gain", constant(Type.Float, 0.5f),
                "limit", constant(Type.Int, 240),
                "sunVec", constant(VectorType.VEC3, new Vector3f(0.25f, 0.5f, 0.75f)),
                "cell", constant(VectorType.I_VEC3, new Vector3i(0, 240, 241)));
    }

    @Test
    void vecScalarAndScalarVecResolve() throws Exception {
        Map<String, ConstantExpression> variables = variables();
        assertArrayEquals(new boolean[]{true, false, false},
                (boolean[]) evaluate(VectorType.B_VEC3, "lessThan(sunVec, gain)", variables).objectReturn);
        assertArrayEquals(new boolean[]{false, false, true},
                (boolean[]) evaluate(VectorType.B_VEC3, "lessThan(gain, sunVec)", variables).objectReturn);
        assertArrayEquals(new boolean[]{false, false, true},
                (boolean[]) evaluate(VectorType.B_VEC3, "greaterThan(sunVec, 0.5)", variables).objectReturn);
        assertArrayEquals(new boolean[]{true, false, false},
                (boolean[]) evaluate(VectorType.B_VEC3, "greaterThan(0.5, sunVec)", variables).objectReturn);
        assertArrayEquals(new boolean[]{true, true, false},
                (boolean[]) evaluate(VectorType.B_VEC3, "lessThanEqual(sunVec, gain)", variables).objectReturn);
        assertArrayEquals(new boolean[]{false, true, true},
                (boolean[]) evaluate(VectorType.B_VEC3, "greaterThanEqual(sunVec, gain)", variables).objectReturn);
    }

    @Test
    void ivecScalarAndScalarIvecResolve() throws Exception {
        Map<String, ConstantExpression> variables = variables();
        assertArrayEquals(new boolean[]{true, false, false},
                (boolean[]) evaluate(VectorType.B_VEC3, "lessThan(cell, limit)", variables).objectReturn);
        assertArrayEquals(new boolean[]{false, true, true},
                (boolean[]) evaluate(VectorType.B_VEC3, "lessThan(0, cell)", variables).objectReturn);
        assertArrayEquals(new boolean[]{false, false, true},
                (boolean[]) evaluate(VectorType.B_VEC3, "greaterThan(cell, limit)", variables).objectReturn);
        assertArrayEquals(new boolean[]{true, true, false},
                (boolean[]) evaluate(VectorType.B_VEC3, "lessThanEqual(cell, limit)", variables).objectReturn);
        assertArrayEquals(new boolean[]{false, true, true},
                (boolean[]) evaluate(VectorType.B_VEC3, "greaterThanEqual(cell, limit)", variables).objectReturn);
    }

    @Test
    void vec2Vec4AndIvecSizesResolve() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "pair", constant(VectorType.VEC2, new Vector2f(1.0f, -1.0f)),
                "quad", constant(VectorType.VEC4, new Vector4f(1.0f, 2.0f, 3.0f, 4.0f)),
                "pairCell", constant(VectorType.I_VEC2, new Vector2i(3, 4)),
                "quadCell", constant(VectorType.I_VEC4, new Vector4i(1, 2, 3, 4)));
        assertArrayEquals(new boolean[]{false, true},
                (boolean[]) evaluate(VectorType.B_VEC2, "lessThan(pair, 0.0)", variables).objectReturn);
        assertArrayEquals(new boolean[]{false, true, true, true},
                (boolean[]) evaluate(VectorType.B_VEC4, "greaterThan(quad, 1.0)", variables).objectReturn);
        assertArrayEquals(new boolean[]{true, false},
                (boolean[]) evaluate(VectorType.B_VEC2, "lessThan(pairCell, 4)", variables).objectReturn);
        assertArrayEquals(new boolean[]{false, false, true, true},
                (boolean[]) evaluate(VectorType.B_VEC4, "greaterThanEqual(quadCell, 3)", variables).objectReturn);
    }

    @Test
    void sameShapeNeighboursUnchanged() throws Exception {
        Map<String, ConstantExpression> variables = variables();
        assertEquals(true, evaluate(Type.Boolean, "lessThan(gain, 1.0)", variables).booleanReturn);
        assertArrayEquals(new boolean[]{false, false, false},
                (boolean[]) evaluate(VectorType.B_VEC3, "lessThan(sunVec, sunVec)", variables).objectReturn);
        assertArrayEquals(new boolean[]{true, true, true},
                (boolean[]) evaluate(VectorType.B_VEC3, "lessThanEqual(cell, cell)", variables).objectReturn);
    }

    @Test
    void mismatchedSizesStayRefused() {
        Map<String, ConstantExpression> variables = Map.of(
                "sunVec", constant(VectorType.VEC3, new Vector3f(1.0f, 2.0f, 3.0f)),
                "pair", constant(VectorType.VEC2, new Vector2f(1.0f, -1.0f)));
        assertThrows(Exception.class,
                () -> evaluate(VectorType.B_VEC3, "lessThan(sunVec, pair)", variables));
        assertThrows(Exception.class,
                () -> evaluate(VectorType.B_VEC2, "lessThan(pair, sunVec)", variables));
    }
}
