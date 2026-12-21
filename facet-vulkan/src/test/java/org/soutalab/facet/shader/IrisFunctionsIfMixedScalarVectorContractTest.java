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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@code if} registers same-shape value forms
 * ({@code if(bool, vecN, vecN)}, {@code if(bool, float, float)}),
 * but no mixed scalar/vector mirror, so
 * {@code if(isDay, sunVec, 0.0)}, {@code if(isDay, 0.0, sunVec)}
 * and the ivec/int mirrors {@code if(flag, cell, 0)} /
 * {@code if(flag, 0, cell)} failed to resolve and dropped the
 * custom uniform. These pins resolve and evaluate the mixed
 * forms through the real parser + resolver over declared
 * variables, including the same-shape neighbours; mismatched
 * sizes stay refused. The scalar branch splats to every
 * component, like the vecN(float) constructor.
 */
class IrisFunctionsIfMixedScalarVectorContractTest {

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
                "isDay", constant(Type.Boolean, true),
                "isNight", constant(Type.Boolean, false),
                "gain", constant(Type.Float, 2.0f),
                "zero", constant(Type.Int, 0),
                "sunVec", constant(VectorType.VEC3, new Vector3f(1.0f, 2.0f, 3.0f)),
                "cell", constant(VectorType.I_VEC3, new Vector3i(4, 5, 6)));
    }

    @Test
    void vecScalarAndScalarVecResolve() throws Exception {
        Map<String, ConstantExpression> variables = variables();
        assertEquals(new Vector3f(1.0f, 2.0f, 3.0f),
                evaluate(VectorType.VEC3, "if(isDay, sunVec, 0.0)", variables).objectReturn);
        assertEquals(new Vector3f(0.0f, 0.0f, 0.0f),
                evaluate(VectorType.VEC3, "if(isNight, sunVec, 0.0)", variables).objectReturn);
        assertEquals(new Vector3f(2.0f, 2.0f, 2.0f),
                evaluate(VectorType.VEC3, "if(isDay, gain, sunVec)", variables).objectReturn);
        assertEquals(new Vector3f(1.0f, 2.0f, 3.0f),
                evaluate(VectorType.VEC3, "if(isNight, gain, sunVec)", variables).objectReturn);
    }

    @Test
    void ivecScalarAndScalarIvecResolve() throws Exception {
        Map<String, ConstantExpression> variables = variables();
        assertEquals(new Vector3i(4, 5, 6),
                evaluate(VectorType.I_VEC3, "if(isDay, cell, zero)", variables).objectReturn);
        assertEquals(new Vector3i(0, 0, 0),
                evaluate(VectorType.I_VEC3, "if(isNight, cell, zero)", variables).objectReturn);
        assertEquals(new Vector3i(7, 7, 7),
                evaluate(VectorType.I_VEC3, "if(isDay, 7, cell)", variables).objectReturn);
        assertEquals(new Vector3i(4, 5, 6),
                evaluate(VectorType.I_VEC3, "if(isNight, 7, cell)", variables).objectReturn);
    }

    @Test
    void vec2Vec4AndIvecSizesResolve() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "isDay", constant(Type.Boolean, true),
                "pair", constant(VectorType.VEC2, new Vector2f(1.0f, -1.0f)),
                "quad", constant(VectorType.VEC4, new Vector4f(1.0f, 2.0f, 3.0f, 4.0f)),
                "pairCell", constant(VectorType.I_VEC2, new Vector2i(3, 4)),
                "quadCell", constant(VectorType.I_VEC4, new Vector4i(1, 2, 3, 4)));
        assertEquals(new Vector2f(1.0f, -1.0f),
                evaluate(VectorType.VEC2, "if(isDay, pair, 0.5)", variables).objectReturn);
        assertEquals(new Vector4f(0.5f, 0.5f, 0.5f, 0.5f),
                evaluate(VectorType.VEC4, "if(isDay, 0.5, quad)", variables).objectReturn);
        assertEquals(new Vector2i(3, 4),
                evaluate(VectorType.I_VEC2, "if(isDay, pairCell, 9)", variables).objectReturn);
        assertEquals(new Vector4i(9, 9, 9, 9),
                evaluate(VectorType.I_VEC4, "if(isDay, 9, quadCell)", variables).objectReturn);
    }

    @Test
    void sameShapeNeighboursUnchanged() throws Exception {
        Map<String, ConstantExpression> variables = variables();
        assertEquals(2.0f, evaluate(Type.Float, "if(isDay, gain, 0.0)", variables).floatReturn);
        assertEquals(new Vector3f(1.0f, 2.0f, 3.0f),
                evaluate(VectorType.VEC3, "if(isDay, sunVec, sunVec)", variables).objectReturn);
    }

    @Test
    void mismatchedSizesStayRefused() {
        Map<String, ConstantExpression> variables = Map.of(
                "isDay", constant(Type.Boolean, true),
                "sunVec", constant(VectorType.VEC3, new Vector3f(1.0f, 2.0f, 3.0f)),
                "pair", constant(VectorType.VEC2, new Vector2f(1.0f, -1.0f)));
        assertThrows(Exception.class,
                () -> evaluate(VectorType.VEC3, "if(isDay, sunVec, pair)", variables));
        assertThrows(Exception.class,
                () -> evaluate(VectorType.VEC2, "if(isDay, pair, sunVec)", variables));
    }
}
