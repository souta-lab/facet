package org.soutalab.facet.shader;

import org.joml.Vector2f;
import org.joml.Vector3f;
import org.joml.Vector3i;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Scalar-broadcast {@code step} mirrors. {@code step(float, vecN)},
 * {@code step(vecN, vecN)}, {@code step(int, int)} and
 * {@code step(ivecN, ivecN)} resolved, but
 * {@code step(edgeVec, 0.5)}, {@code step(cellVec, 240)} and
 * {@code step(0, cellVec)} failed to resolve and dropped the
 * custom uniform, unlike {@code min}/{@code max} which broadcast
 * a scalar on either side. These pins resolve and evaluate the
 * broadcast forms through the real parser + resolver over
 * declared variables, including the existing neighbours;
 * mismatched vector sizes stay refused.
 */
class IrisFunctionsStepScalarBroadcastContractTest {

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

    private static FunctionReturn evaluate(Type targetType, String source,
                                           Map<String, ConstantExpression> variables) throws Exception {
        ExpressionElement element = Parser.parse(source, IrisOptions.options);
        ExpressionResolver resolver = new ExpressionResolver(IrisFunctions.functions,
                name -> {
                    ConstantExpression variable = variables.get(name);
                    return variable == null ? null : variable.getType();
                }, true);
        Expression expression = resolver.resolveExpression(targetType, element);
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

    @Test
    void vecEdgeScalarX() throws Exception {
        Vector3f edgeVec = new Vector3f(0.0f, 0.5f, 1.0f);
        Map<String, ConstantExpression> variables = Map.of(
                "half", constant(Type.Float, 0.5f),
                "edgeVec", constant(VectorType.VEC3, edgeVec));
        Object result = evaluate(VectorType.VEC3,
                "step(edgeVec, half)", variables).objectReturn;
        assertEquals(new Vector3f(1.0f, 1.0f, 0.0f), result);
        assertNotSame(edgeVec, result);
    }

    @Test
    void ivecEdgeScalarX() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "hi", constant(Type.Int, 240),
                "cellVec", constant(VectorType.I_VEC3, new Vector3i(-5, 100, 300)));
        assertEquals(new Vector3i(1, 1, 0), evaluate(VectorType.I_VEC3,
                "step(cellVec, hi)", variables).objectReturn);
    }

    @Test
    void scalarEdgeIvecX() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "lo", constant(Type.Int, 0),
                "cellVec", constant(VectorType.I_VEC3, new Vector3i(-5, 100, 300)));
        assertEquals(new Vector3i(0, 1, 1), evaluate(VectorType.I_VEC3,
                "step(lo, cellVec)", variables).objectReturn);
    }

    @Test
    void existingNeighboursUnchanged() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "half", constant(Type.Float, 0.5f),
                "sunVec", constant(VectorType.VEC3, new Vector3f(-1.0f, 0.5f, 2.0f)),
                "edgeVec", constant(VectorType.VEC3, new Vector3f(0.0f, 0.5f, 1.0f)),
                "cellVec", constant(VectorType.I_VEC3, new Vector3i(-5, 100, 300)),
                "otherCell", constant(VectorType.I_VEC3, new Vector3i(0, 100, 200)));
        assertEquals(new Vector3f(0.0f, 1.0f, 1.0f), evaluate(VectorType.VEC3,
                "step(half, sunVec)", variables).objectReturn);
        assertEquals(new Vector3f(0.0f, 1.0f, 1.0f), evaluate(VectorType.VEC3,
                "step(edgeVec, sunVec)", variables).objectReturn);
        assertEquals(new Vector3i(0, 1, 1), evaluate(VectorType.I_VEC3,
                "step(otherCell, cellVec)", variables).objectReturn);
    }

    @Test
    void mismatchedVectorSizesStayRefused() {
        Map<String, ConstantExpression> variables = Map.of(
                "sunVec", constant(VectorType.VEC3, new Vector3f(1.0f, 2.0f, 3.0f)),
                "pair", constant(VectorType.VEC2, new Vector2f(1.0f, 2.0f)));
        assertThrows(Exception.class, () -> evaluate(VectorType.VEC3,
                "step(pair, sunVec)", variables));
    }
}
