package org.soutalab.facet.shader;

import org.joml.Vector2f;
import org.joml.Vector3f;
import org.joml.Vector3i;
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
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * GLSL angle/trigonometry vector forms. The scalar forms and
 * {@code atan(vecN, vecN)} resolved, but {@code sin(sunVec)} and
 * friends over a declared vecN failed to resolve and dropped the
 * custom uniform, unlike {@code sign}/{@code fract}/{@code round}
 * which have vec forms. These pins resolve and evaluate the vec
 * forms through the real parser + resolver over declared
 * variables, including the scalar neighbours; ivec input stays
 * refused.
 */
class IrisFunctionsTrigVectorContractTest {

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

    private static void assertVec3Close(Vector3f expected, Object actual) {
        Vector3f v = (Vector3f) actual;
        assertEquals(expected.x, v.x, 1e-6f);
        assertEquals(expected.y, v.y, 1e-6f);
        assertEquals(expected.z, v.z, 1e-6f);
    }

    @Test
    void sinCosVec3() throws Exception {
        Vector3f angles = new Vector3f(0.0f, (float) (Math.PI / 2), (float) Math.PI);
        Map<String, ConstantExpression> variables = Map.of(
                "angles", constant(VectorType.VEC3, angles));
        Object sin = evaluate(VectorType.VEC3, "sin(angles)", variables).objectReturn;
        assertVec3Close(new Vector3f(0.0f, 1.0f, 0.0f), sin);
        assertNotSame(angles, sin);
        assertVec3Close(new Vector3f(1.0f, 0.0f, -1.0f),
                evaluate(VectorType.VEC3, "cos(angles)", variables).objectReturn);
    }

    @Test
    void radiansDegreesVec2Vec4() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "pair", constant(VectorType.VEC2, new Vector2f(180.0f, 90.0f)),
                "quad", constant(VectorType.VEC4,
                        new Vector4f(0.0f, (float) Math.PI, (float) (Math.PI / 2), (float) (2 * Math.PI))));
        Vector2f rad = (Vector2f) evaluate(VectorType.VEC2, "radians(pair)", variables).objectReturn;
        assertEquals((float) Math.PI, rad.x, 1e-6f);
        assertEquals((float) (Math.PI / 2), rad.y, 1e-6f);
        Vector4f deg = (Vector4f) evaluate(VectorType.VEC4, "degrees(quad)", variables).objectReturn;
        assertEquals(0.0f, deg.x, 1e-4f);
        assertEquals(180.0f, deg.y, 1e-4f);
        assertEquals(90.0f, deg.z, 1e-4f);
        assertEquals(360.0f, deg.w, 1e-4f);
    }

    @Test
    void inverseAndHyperbolicVec3() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "unit", constant(VectorType.VEC3, new Vector3f(0.0f, 0.5f, 1.0f)),
                "small", constant(VectorType.VEC3, new Vector3f(0.0f, 0.5f, -0.5f)));
        assertVec3Close(new Vector3f(0.0f, (float) (Math.PI / 6), (float) (Math.PI / 2)),
                evaluate(VectorType.VEC3, "asin(unit)", variables).objectReturn);
        assertVec3Close(new Vector3f((float) (Math.PI / 2), (float) (Math.PI / 3), 0.0f),
                evaluate(VectorType.VEC3, "acos(unit)", variables).objectReturn);
        assertVec3Close(new Vector3f(0.0f, (float) Math.tanh(0.5), (float) Math.tanh(-0.5)),
                evaluate(VectorType.VEC3, "tanh(small)", variables).objectReturn);
        assertVec3Close(new Vector3f(0.0f, (float) Math.sinh(0.5), (float) Math.sinh(-0.5)),
                evaluate(VectorType.VEC3, "sinh(small)", variables).objectReturn);
    }

    @Test
    void existingNeighboursUnchanged() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "halfPi", constant(Type.Float, (float) (Math.PI / 2)),
                "angles", constant(VectorType.VEC3, new Vector3f(0.0f, 1.0f, -1.0f)),
                "other", constant(VectorType.VEC3, new Vector3f(1.0f, 1.0f, 1.0f)));
        assertEquals(1.0f, evaluate(Type.Float, "sin(halfPi)", variables).floatReturn, 1e-6f);
        assertVec3Close(new Vector3f(0.0f, (float) (Math.PI / 4), (float) (-Math.PI / 4)),
                evaluate(VectorType.VEC3, "atan(angles, other)", variables).objectReturn);
    }

    @Test
    void ivecInputStaysRefused() {
        Map<String, ConstantExpression> variables = Map.of(
                "cellVec", constant(VectorType.I_VEC3, new Vector3i(0, 1, 2)));
        assertThrows(Exception.class, () -> evaluate(VectorType.VEC3,
                "sin(cellVec)", variables));
    }
}
