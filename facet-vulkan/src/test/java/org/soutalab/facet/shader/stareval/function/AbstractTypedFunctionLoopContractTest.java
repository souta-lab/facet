package org.soutalab.facet.shader.stareval.function;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.stareval.expression.Expression;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The {@code Type[]}-constructor of {@link AbstractTypedFunction} built its
 * parameter table with a stream pipeline on every function registration at
 * pack load. A plain presized loop builds the same table: same order, same
 * non-constant parameters. A null array still throws, and a null element
 * is refused by name instead of becoming a parameter wrapping null.
 */
class AbstractTypedFunctionLoopContractTest {

    private static AbstractTypedFunction function(Type[] parameterTypes) {
        return new AbstractTypedFunction(Type.Float, parameterTypes) {
            @Override
            public void evaluateTo(Expression[] params, FunctionContext context,
                                   FunctionReturn functionReturn) {
            }
        };
    }

    @Test
    void buildsTheSameTableInOrder() {
        AbstractTypedFunction fn = function(new Type[]{Type.Float, Type.Int, Type.Boolean, Type.Float});

        assertArrayEquals(new TypedFunction.Parameter[]{
                        new TypedFunction.Parameter(Type.Float),
                        new TypedFunction.Parameter(Type.Int),
                        new TypedFunction.Parameter(Type.Boolean),
                        new TypedFunction.Parameter(Type.Float)},
                fn.getParameters());
        for (TypedFunction.Parameter parameter : fn.getParameters()) {
            assertFalse(parameter.constant());
        }
        assertEquals(0, fn.priority());
        assertEquals(true, fn.isPure());
    }

    @Test
    void emptyAndNullShapesMatchTheStream() {
        assertEquals(0, function(new Type[0]).getParameters().length);
        assertThrows(NullPointerException.class, () -> function(null));

        NullPointerException refused = assertThrows(NullPointerException.class,
                () -> function(new Type[]{Type.Int, null}));
        assertEquals("type", refused.getMessage());
    }

    @Test
    void producerMutationDoesNotMoveTheInstalledSignature() {
        Type[] handed = {Type.Float, Type.Int};
        AbstractTypedFunction fn = function(handed);

        handed[0] = Type.Boolean;
        handed[1] = Type.Boolean;

        assertArrayEquals(new TypedFunction.Parameter[]{
                        new TypedFunction.Parameter(Type.Float),
                        new TypedFunction.Parameter(Type.Int)},
                fn.getParameters());
    }

    @Test
    void matchesTheOriginalStreamOverRandomizedSignatures() {
        Type[] pool = {Type.Boolean, Type.Int, Type.Float};
        Random random = new Random(0xFAC37L);
        for (int trial = 0; trial < 500; trial++) {
            Type[] signature = new Type[random.nextInt(9)];
            for (int i = 0; i < signature.length; i++) {
                signature[i] = pool[random.nextInt(pool.length)];
            }
            TypedFunction.Parameter[] expected = Arrays.stream(signature)
                    .map(TypedFunction.Parameter::new)
                    .toArray(TypedFunction.Parameter[]::new);
            assertArrayEquals(expected, function(signature).getParameters());
        }
    }
}
