package org.soutalab.facet.shader;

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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Component-wise {@code if(bvecN, xvecN, xvecN)}. Scalar-bool
 * {@code if()} resolved for primitives and every vector type,
 * and {@code mix(vecN, vecN, bvecN)} selects per component,
 * but the bvec-mask form (a source TODO in IrisFunctions)
 * failed to resolve, so a custom uniform written
 * {@code if(mask, vecA, vecB)} was dropped. These pins resolve
 * and evaluate the vec/ivec/bvec forms through the real
 * parser + resolver over declared variables, including the
 * scalar-bool neighbour; mismatched mask/value sizes stay
 * refused.
 */
class IrisFunctionsIfBvecSelectorContractTest {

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
    void bvecMaskSelectsVecComponents() throws Exception {
        Vector3f a = new Vector3f(1.0f, 2.0f, 3.0f);
        Map<String, ConstantExpression> variables = Map.of(
                "mask", constant(VectorType.B_VEC3, new boolean[]{true, false, true}),
                "vecA", constant(VectorType.VEC3, a),
                "vecB", constant(VectorType.VEC3, new Vector3f(10.0f, 20.0f, 30.0f)));
        Object result = evaluate(VectorType.VEC3,
                "if(mask, vecA, vecB)", variables).objectReturn;
        assertEquals(new Vector3f(1.0f, 20.0f, 3.0f), result);
        assertNotSame(a, result);
    }

    @Test
    void bvecMaskSelectsIvecComponents() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "mask", constant(VectorType.B_VEC3, new boolean[]{false, true, false}),
                "cellA", constant(VectorType.I_VEC3, new Vector3i(1, 2, 3)),
                "cellB", constant(VectorType.I_VEC3, new Vector3i(10, 20, 30)));
        assertEquals(new Vector3i(10, 2, 30), evaluate(VectorType.I_VEC3,
                "if(mask, cellA, cellB)", variables).objectReturn);
    }

    @Test
    void bvecMaskSelectsBvecComponents() throws Exception {
        boolean[] flagsA = {true, false, true};
        Map<String, ConstantExpression> variables = Map.of(
                "mask", constant(VectorType.B_VEC3, new boolean[]{true, true, false}),
                "flagsA", constant(VectorType.B_VEC3, flagsA),
                "flagsB", constant(VectorType.B_VEC3, new boolean[]{false, true, false}));
        Object result = evaluate(VectorType.B_VEC3,
                "if(mask, flagsA, flagsB)", variables).objectReturn;
        assertArrayEquals(new boolean[]{true, false, false}, (boolean[]) result);
        assertNotSame(flagsA, result);
    }

    @Test
    void scalarBoolNeighbourUnchanged() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "flag", constant(Type.Boolean, false),
                "vecA", constant(VectorType.VEC3, new Vector3f(1.0f, 2.0f, 3.0f)),
                "vecB", constant(VectorType.VEC3, new Vector3f(10.0f, 20.0f, 30.0f)));
        assertEquals(new Vector3f(10.0f, 20.0f, 30.0f), evaluate(VectorType.VEC3,
                "if(flag, vecA, vecB)", variables).objectReturn);
    }

    @Test
    void mismatchedMaskRefuses() {
        Map<String, ConstantExpression> variables = Map.of(
                "pairMask", constant(VectorType.B_VEC2, new boolean[]{true, false}),
                "vecA", constant(VectorType.VEC3, new Vector3f(1.0f, 2.0f, 3.0f)),
                "vecB", constant(VectorType.VEC3, new Vector3f(10.0f, 20.0f, 30.0f)),
                "pairA", constant(VectorType.I_VEC2, new Vector2i(1, 2)));
        assertThrows(Exception.class, () -> evaluate(VectorType.VEC3,
                "if(pairMask, vecA, vecB)", variables));
        assertThrows(Exception.class, () -> evaluate(VectorType.I_VEC2,
                "if(pairMask, pairA, vecB)", variables));
    }
}
