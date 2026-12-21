package org.soutalab.facet.shader;

import org.joml.Vector2f;
import org.joml.Vector2i;
import org.joml.Vector3f;
import org.joml.Vector3i;
import org.joml.Vector4f;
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
 * {@code floor} / {@code ceil} / {@code round} each have a
 * float-to-int scalar form beside the float/vec forms, so an
 * int custom uniform can take {@code floor(x)}, but no
 * vec-to-ivec mirror existed, so an ivec custom uniform fed
 * {@code floor(sunVec)} dropped, unlike
 * {@code floatBitsToInt} which has the vec-to-ivec form.
 * These pins resolve and evaluate the int-return vector
 * forms through the real parser + resolver over declared
 * variables, including the scalar/float neighbours; a bool
 * input stays refused.
 */
class IrisFunctionsRoundingIntVectorContractTest {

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

    @Test
    void floorVecToIvecResolves() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "sunVec", constant(VectorType.VEC3, new Vector3f(1.9f, -1.1f, 240.0f)),
                "pos", constant(VectorType.VEC2, new Vector2f(-0.5f, 3.5f)));
        assertEquals(new Vector3i(1, -2, 240),
                evaluate(VectorType.I_VEC3, "floor(sunVec)", variables).objectReturn);
        assertEquals(new Vector2i(-1, 3),
                evaluate(VectorType.I_VEC2, "floor(pos)", variables).objectReturn);
    }

    @Test
    void ceilVecToIvecResolves() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "sunVec", constant(VectorType.VEC3, new Vector3f(1.1f, -1.9f, 240.0f)));
        assertEquals(new Vector3i(2, -1, 240),
                evaluate(VectorType.I_VEC3, "ceil(sunVec)", variables).objectReturn);
        assertEquals(new Vector2i(0, 4),
                evaluate(VectorType.I_VEC2, "ceil(vec2(-0.5, 3.5))", variables).objectReturn);
    }

    @Test
    void roundVecToIvecResolves() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "angles", constant(VectorType.VEC4, new Vector4f(1.5f, 2.4f, -1.5f, -2.6f)));
        assertEquals(new Vector4i(2, 2, -1, -3),
                evaluate(VectorType.I_VEC4, "round(angles)", variables).objectReturn);
    }

    @Test
    void scalarAndFloatNeighboursUnchanged() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "level", constant(Type.Float, -1.5f),
                "sunVec", constant(VectorType.VEC3, new Vector3f(1.9f, -1.1f, 2.5f)));
        assertEquals(-2, evaluate(Type.Int, "floor(level)", variables).intReturn);
        assertEquals(-1, evaluate(Type.Int, "ceil(level)", variables).intReturn);
        assertEquals(-1, evaluate(Type.Int, "round(level)", variables).intReturn);
        assertEquals(-2.0f, evaluate(Type.Float, "floor(level)", variables).floatReturn);
        assertEquals(new Vector3f(1.0f, -2.0f, 2.0f),
                evaluate(VectorType.VEC3, "floor(sunVec)", variables).objectReturn);
        assertEquals(new Vector3f(2.0f, -1.0f, 3.0f),
                evaluate(VectorType.VEC3, "round(sunVec)", variables).objectReturn);
    }

    @Test
    void boolInputStaysRefused() {
        Map<String, ConstantExpression> variables = Map.of(
                "flag", constant(Type.Boolean, true));
        assertThrows(Exception.class,
                () -> evaluate(VectorType.I_VEC2, "floor(flag)", variables));
    }
}
