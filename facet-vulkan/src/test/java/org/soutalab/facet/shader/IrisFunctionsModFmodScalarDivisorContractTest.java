package org.soutalab.facet.shader;

import org.joml.Vector2f;
import org.joml.Vector2i;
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
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Scalar-divisor {@code mod}/{@code fmod} forms. {@code mod}
 * registered {@code mod(vecN, float)} but no
 * {@code mod(ivecN, int)}, and {@code fmod} registered only the
 * scalar and vec-vec/ivec-ivec forms, so a custom uniform
 * written {@code mod(eyeBrightness, 16)},
 * {@code fmod(sunVec, 2.0)} or {@code fmod(cell, 4)} failed to
 * resolve and the whole uniform was dropped. These pins resolve
 * and evaluate the missing forms through the real parser +
 * resolver over declared ivec/vec/int/float variables,
 * including the vec-scalar {@code mod} and ivec-ivec neighbours;
 * mismatched divisor sizes stay refused.
 */
class IrisFunctionsModFmodScalarDivisorContractTest {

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
    void modIvecScalarDivisor() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "cell", constant(VectorType.I_VEC3, new Vector3i(-1, 17, 32)),
                "divisor", constant(Type.Int, 16),
                "zero", constant(Type.Int, 0));
        assertEquals(new Vector3i(15, 1, 0), evaluate(VectorType.I_VEC3,
                "mod(cell, divisor)", variables).objectReturn);
        // A zero int divisor reads as 0, like the ivec-ivec form.
        assertEquals(new Vector3i(0, 0, 0), evaluate(VectorType.I_VEC3,
                "mod(cell, zero)", variables).objectReturn);
    }

    @Test
    void fmodVecScalarDivisor() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "sunVec", constant(VectorType.VEC3, new Vector3f(-1.5f, 2.25f, 3.0f)),
                "period", constant(Type.Float, 2.0f));
        assertEquals(new Vector3f(0.5f, 0.25f, 1.0f), evaluate(VectorType.VEC3,
                "fmod(sunVec, period)", variables).objectReturn);
    }

    @Test
    void fmodIvecScalarDivisor() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "cell", constant(VectorType.I_VEC3, new Vector3i(-1, 17, 32)),
                "divisor", constant(Type.Int, 16),
                "zero", constant(Type.Int, 0));
        assertEquals(new Vector3i(15, 1, 0), evaluate(VectorType.I_VEC3,
                "fmod(cell, divisor)", variables).objectReturn);
        assertEquals(new Vector3i(0, 0, 0), evaluate(VectorType.I_VEC3,
                "fmod(cell, zero)", variables).objectReturn);
    }

    @Test
    void neighboursUnchanged() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "sunVec", constant(VectorType.VEC3, new Vector3f(-1.5f, 2.25f, 3.0f)),
                "periods", constant(VectorType.VEC3, new Vector3f(2.0f, 1.0f, 2.0f)),
                "period", constant(Type.Float, 2.0f),
                "cell", constant(VectorType.I_VEC3, new Vector3i(-1, 17, 32)),
                "divisors", constant(VectorType.I_VEC3, new Vector3i(16, 16, 16)),
                "phase", constant(Type.Float, -1.5f));
        assertEquals(new Vector3f(0.5f, 0.25f, 1.0f), evaluate(VectorType.VEC3,
                "mod(sunVec, period)", variables).objectReturn);
        assertEquals(new Vector3i(15, 1, 0), evaluate(VectorType.I_VEC3,
                "mod(cell, divisors)", variables).objectReturn);
        assertEquals(new Vector3i(15, 1, 0), evaluate(VectorType.I_VEC3,
                "fmod(cell, divisors)", variables).objectReturn);
        assertEquals(new Vector3f(0.5f, 0.25f, 1.0f), evaluate(VectorType.VEC3,
                "fmod(sunVec, periods)", variables).objectReturn);
        assertEquals(0.5f, evaluate(Type.Float,
                "fmod(phase, period)", variables).floatReturn);
    }

    @Test
    void mismatchedDivisorsRefuse() {
        Map<String, ConstantExpression> variables = Map.of(
                "cell", constant(VectorType.I_VEC3, new Vector3i(-1, 17, 32)),
                "divisor2", constant(VectorType.I_VEC2, new Vector2i(16, 16)),
                "sunVec", constant(VectorType.VEC3, new Vector3f(-1.5f, 2.25f, 3.0f)),
                "period2", constant(VectorType.VEC2, new Vector2f(2.0f, 2.0f)));
        assertThrows(Exception.class, () -> evaluate(VectorType.I_VEC3,
                "mod(cell, divisor2)", variables));
        assertThrows(Exception.class, () -> evaluate(VectorType.VEC3,
                "fmod(sunVec, period2)", variables));
        assertThrows(Exception.class, () -> evaluate(VectorType.I_VEC3,
                "fmod(cell, divisor2)", variables));
    }
}
