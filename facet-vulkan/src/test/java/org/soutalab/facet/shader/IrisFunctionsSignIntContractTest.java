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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * GLSL {@code sign(genIType)} returns -1, 0 or 1 as an int /
 * ivec, but {@code sign} was registered only for float/vec
 * (beside OptiFine {@code signum}), so
 * {@code sign(eyeBrightness)} over a declared ivec2 dropped
 * the custom uniform, unlike {@code abs} which has int/ivec
 * forms. These pins resolve and evaluate the int forms
 * through the real parser + resolver over declared
 * variables, including the float/vec neighbours; a bool
 * input stays refused.
 */
class IrisFunctionsSignIntContractTest {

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
    void intSignResolves() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "neg", constant(Type.Int, -240),
                "zero", constant(Type.Int, 0),
                "pos", constant(Type.Int, 16777217));
        assertEquals(-1, evaluate(Type.Int, "sign(neg)", variables).intReturn);
        assertEquals(0, evaluate(Type.Int, "sign(zero)", variables).intReturn);
        assertEquals(1, evaluate(Type.Int, "sign(pos)", variables).intReturn);
    }

    @Test
    void ivecSignResolves() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "eyeBrightness", constant(VectorType.I_VEC2, new Vector2i(0, 240)),
                "cell", constant(VectorType.I_VEC3, new Vector3i(-3, 0, 7)));
        assertEquals(new Vector2i(0, 1),
                evaluate(VectorType.I_VEC2, "sign(eyeBrightness)", variables).objectReturn);
        assertEquals(new Vector3i(-1, 0, 1),
                evaluate(VectorType.I_VEC3, "sign(cell)", variables).objectReturn);
    }

    @Test
    void ivecConstructorSignResolves() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "level", constant(Type.Int, -5));
        assertEquals(new Vector2i(-1, 1),
                evaluate(VectorType.I_VEC2, "sign(ivec2(level, 3))", variables).objectReturn);
    }

    @Test
    void floatAndVecNeighboursUnchanged() throws Exception {
        Map<String, ConstantExpression> variables = Map.of(
                "level", constant(Type.Float, -1.5f),
                "sunVec", constant(VectorType.VEC3, new Vector3f(-1.0f, 0.0f, 2.0f)));
        assertEquals(-1.0f, evaluate(Type.Float, "sign(level)", variables).floatReturn);
        assertEquals(new Vector3f(-1.0f, 0.0f, 1.0f),
                evaluate(VectorType.VEC3, "sign(sunVec)", variables).objectReturn);
        assertEquals(-1.0f, evaluate(Type.Float, "signum(level)", variables).floatReturn);
    }

    @Test
    void boolInputStaysRefused() {
        Map<String, ConstantExpression> variables = Map.of(
                "flag", constant(Type.Boolean, true));
        assertThrows(Exception.class,
                () -> evaluate(Type.Int, "sign(flag)", variables));
    }
}
