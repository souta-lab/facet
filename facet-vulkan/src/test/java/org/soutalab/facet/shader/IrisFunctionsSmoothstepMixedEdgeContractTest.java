package org.soutalab.facet.shader;

import org.joml.Vector2f;
import org.joml.Vector3f;
import org.joml.Vector4f;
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
 * {@code smoothstep} registers scalar, scalar-scalar-vec and
 * vec-vec-vec forms, but no mixed-edge mirror, so
 * {@code smoothstep(lowVec, 1.0, sunVec)} and
 * {@code smoothstep(0.0, highVec, sunVec)} failed to resolve
 * and dropped the custom uniform, unlike the clamp
 * mixed-bound mirrors. These pins resolve and evaluate the
 * mixed-edge smoothstep forms through the real parser +
 * resolver over declared variables, including neighbours
 * and the equal-edge step boundary; mismatched sizes stay
 * refused.
 */
class IrisFunctionsSmoothstepMixedEdgeContractTest {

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
    void smoothstepVecScalarVecResolves() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "sunVec", constant(VectorType.VEC3, new Vector3f(0.5f, 1.0f, 0.5f)),
                "lowVec", constant(VectorType.VEC3, new Vector3f(0.0f, 0.0f, 0.5f)),
                "cap", constant(Type.Float, 1.0f));
        assertEquals(new Vector3f(0.5f, 1.0f, 0.0f),
                evaluate(VectorType.VEC3, "smoothstep(lowVec, cap, sunVec)", variables).objectReturn);
    }

    @Test
    void smoothstepScalarVecVecResolves() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "sunVec", constant(VectorType.VEC3, new Vector3f(0.5f, 1.0f, 0.5f)),
                "floor", constant(Type.Float, 0.0f),
                "highVec", constant(VectorType.VEC3, new Vector3f(1.0f, 2.0f, 0.5f)));
        assertEquals(new Vector3f(0.5f, 0.5f, 1.0f),
                evaluate(VectorType.VEC3, "smoothstep(floor, highVec, sunVec)", variables).objectReturn);
    }

    @Test
    void smoothstepMixedEdgeVec2AndVec4Resolve() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "pos", constant(VectorType.VEC2, new Vector2f(0.625f, 1.0f)),
                "posLow", constant(VectorType.VEC2, new Vector2f(0.25f, 1.0f)),
                "quad", constant(VectorType.VEC4, new Vector4f(0.5f, 1.0f, 1.0f, 0.25f)),
                "quadHigh", constant(VectorType.VEC4, new Vector4f(1.0f, 2.0f, 4.0f, 0.5f)));
        assertEquals(new Vector2f(0.5f, 1.0f),
                evaluate(VectorType.VEC2, "smoothstep(posLow, 1.0, pos)", variables).objectReturn);
        assertEquals(new Vector4f(0.5f, 0.5f, 0.15625f, 0.5f),
                evaluate(VectorType.VEC4, "smoothstep(0.0, quadHigh, quad)", variables).objectReturn);
    }

    @Test
    void neighboursUnchanged() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "sunVec", constant(VectorType.VEC3, new Vector3f(0.5f, 1.0f, 0.5f)),
                "lowVec", constant(VectorType.VEC3, new Vector3f(0.0f, 0.0f, 0.5f)),
                "highVec", constant(VectorType.VEC3, new Vector3f(1.0f, 2.0f, 0.5f)),
                "phase", constant(Type.Float, 0.5f));
        assertEquals(0.5f, evaluate(Type.Float, "smoothstep(0.0, 1.0, phase)", variables).floatReturn);
        assertEquals(new Vector3f(0.5f, 1.0f, 0.5f),
                evaluate(VectorType.VEC3, "smoothstep(0.0, 1.0, sunVec)", variables).objectReturn);
        assertEquals(new Vector3f(0.5f, 0.5f, 1.0f),
                evaluate(VectorType.VEC3, "smoothstep(lowVec, highVec, sunVec)", variables).objectReturn);
    }

    @Test
    void mismatchedSizesStayRefused() {
        Map<String, ConstantExpression> variables = Map.of(
                "sunVec", constant(VectorType.VEC3, new Vector3f(0.5f, 1.0f, 0.5f)),
                "pos", constant(VectorType.VEC2, new Vector2f(0.0f, 1.0f)),
                "flag", constant(Type.Boolean, true));
        assertThrows(Exception.class,
                () -> evaluate(VectorType.VEC3, "smoothstep(pos, 1.0, sunVec)", variables));
        assertThrows(Exception.class,
                () -> evaluate(VectorType.VEC3, "smoothstep(flag, 1.0, sunVec)", variables));
    }
}
