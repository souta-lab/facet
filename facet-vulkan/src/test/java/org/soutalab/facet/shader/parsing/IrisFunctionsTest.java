package org.soutalab.facet.shader.parsing;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.stareval.expression.Expression;
import org.soutalab.facet.shader.stareval.expression.VariableExpression;
import org.soutalab.facet.shader.stareval.function.FunctionContext;
import org.soutalab.facet.shader.stareval.function.FunctionReturn;
import org.soutalab.facet.shader.stareval.function.Type;
import org.soutalab.facet.shader.stareval.function.TypedFunction;

import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Behavioral unit tests for {@link IrisFunctions} (R-320 / #452).
 */
class IrisFunctionsTest {

    private static final FunctionContext EMPTY_CTX = new FunctionContext() {
        @Override
        public boolean hasVariable(String name) {
            return false;
        }

        @Override
        public Expression getVariable(String name) {
            throw new IllegalArgumentException(name);
        }
    };

    private static Expression floatConst(float v) {
        return new Expression() {
            @Override
            public void evaluateTo(FunctionContext ctx, FunctionReturn ret) {
                ret.floatReturn = v;
            }

            @Override
            public void listVariables(Collection<? super VariableExpression> variables) {
            }
        };
    }

    private static Expression boolConst(boolean v) {
        return new Expression() {
            @Override
            public void evaluateTo(FunctionContext ctx, FunctionReturn ret) {
                ret.booleanReturn = v;
            }

            @Override
            public void listVariables(Collection<? super VariableExpression> variables) {
            }
        };
    }

    private static TypedFunction findByArity(String name, Type returnType, int arity) {
        List<? extends TypedFunction> candidates = IrisFunctions.functions.resolve(name, returnType);
        assertNotNull(candidates, "no functions registered for " + name);
        return candidates.stream()
                .filter(f -> f.getParameters().length == arity)
                .findFirst()
                .orElseThrow(() -> new AssertionError("no overload for " + name + "/" + arity));
    }

    private static float evalFloat(String name, float... args) {
        TypedFunction fn = findByArity(name, Type.Float, args.length);
        Expression[] exprs = new Expression[args.length];
        for (int i = 0; i < args.length; i++) {
            exprs[i] = floatConst(args[i]);
        }
        FunctionReturn ret = new FunctionReturn();
        fn.evaluateTo(exprs, EMPTY_CTX, ret);
        return ret.floatReturn;
    }

    @Test
    void stepClampMixSmoothstepAndTrigEvaluateAccurately() {
        assertEquals(0.0f, evalFloat("step", 0.5f, 0.25f), 1e-6f);
        assertEquals(1.0f, evalFloat("step", 0.5f, 0.5f), 1e-6f);
        assertEquals(1.0f, evalFloat("step", 0.5f, 0.9f), 1e-6f);

        assertEquals(0.0f, evalFloat("clamp", -2.0f, 0.0f, 1.0f), 1e-6f);
        assertEquals(0.5f, evalFloat("clamp", 0.5f, 0.0f, 1.0f), 1e-6f);
        assertEquals(1.0f, evalFloat("clamp", 3.0f, 0.0f, 1.0f), 1e-6f);

        assertEquals(15.0f, evalFloat("mix", 10.0f, 20.0f, 0.5f), 1e-6f);
        assertEquals(0.0f, evalFloat("smoothstep", 0.0f, 1.0f, -1.0f), 1e-6f);
        assertEquals(0.5f, evalFloat("smoothstep", 0.0f, 1.0f, 0.5f), 1e-6f);
        assertEquals(1.0f, evalFloat("smoothstep", 0.0f, 1.0f, 2.0f), 1e-6f);

        assertEquals(0.0f, evalFloat("sin", 0.0f), 1e-6f);
        assertEquals(1.0f, evalFloat("cos", 0.0f), 1e-6f);
        assertEquals(0.5f, evalFloat("inversesqrt", 4.0f), 1e-5f);
    }

    @Test
    void booleanFunctionsResolveAndEvaluate() {
        TypedFunction notFn = findByArity("not", Type.Boolean, 1);
        FunctionReturn ret = new FunctionReturn();
        notFn.evaluateTo(new Expression[]{boolConst(true)}, EMPTY_CTX, ret);
        assertFalse(ret.booleanReturn);
        notFn.evaluateTo(new Expression[]{boolConst(false)}, EMPTY_CTX, ret);
        assertTrue(ret.booleanReturn);
    }
}
