package org.soutalab.facet.shader.stareval.function;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.stareval.expression.Expression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A registered function's parameter entries are refused by name when
 * null, but its return type was not: a null {@code returnType} froze
 * into the signature silently and only blew up unnamed when
 * {@code TypedFunction.format}/{@code toString} or the resolver walked
 * it. Refuse it by name in both constructors, and name a null
 * parameter-type array instead of dying on its length. A null
 * parameter table itself stays legal, as the first constructor and
 * accessor already handle it explicitly.
 */
class AbstractTypedFunctionReturnTypeContractTest {

    private static AbstractTypedFunction function(Type returnType,
                                                  TypedFunction.Parameter[] parameters) {
        return new AbstractTypedFunction(returnType, parameters, 3, false) {
            @Override
            public void evaluateTo(Expression[] params, FunctionContext context,
                                   FunctionReturn functionReturn) {
            }
        };
    }

    private static AbstractTypedFunction function(Type returnType, Type[] parameterType) {
        return new AbstractTypedFunction(returnType, parameterType) {
            @Override
            public void evaluateTo(Expression[] params, FunctionContext context,
                                   FunctionReturn functionReturn) {
            }
        };
    }

    @Test
    void nullReturnTypeRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> function(null, new TypedFunction.Parameter[]{
                        new TypedFunction.Parameter(Type.Float)}));
        assertEquals("returnType", e.getMessage());
    }

    @Test
    void nullReturnTypeRefusedByNameInTypeArrayConstructor() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> function(null, new Type[]{Type.Float}));
        assertEquals("returnType", e.getMessage());
    }

    @Test
    void nullParameterTypeArrayRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> function(Type.Float, (Type[]) null));
        assertEquals("parameterType", e.getMessage());
    }

    @Test
    void ordinarySignatureUnchanged() {
        AbstractTypedFunction fn = function(Type.Float, new Type[]{Type.Int, Type.Boolean});
        assertEquals(Type.Float, fn.getReturnType());
        assertEquals(2, fn.getParameters().length);
        assertEquals(Type.Int, fn.getParameters()[0].type());
        assertTrue(fn.toString().contains("unknown"));
        assertNull(function(Type.Boolean, (TypedFunction.Parameter[]) null).getParameters());
    }
}
