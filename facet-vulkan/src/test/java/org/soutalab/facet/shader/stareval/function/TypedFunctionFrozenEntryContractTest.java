package org.soutalab.facet.shader.stareval.function;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.stareval.expression.Expression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A registered function's parameter table is frozen at construction, but
 * its entries were not checked: a null {@link TypedFunction.Parameter}
 * type, or a null entry in the table, was installed silently and only
 * blew up unnamed when {@code TypedFunction.format} or the resolver
 * walked the signature. Refuse both by name at construction. A null
 * table itself stays legal, as the constructor and accessor already
 * handle it explicitly.
 */
class TypedFunctionFrozenEntryContractTest {

    private static AbstractTypedFunction function(TypedFunction.Parameter[] parameters) {
        return new AbstractTypedFunction(Type.Float, parameters, 3, false) {
            @Override
            public void evaluateTo(Expression[] params, FunctionContext context,
                                   FunctionReturn functionReturn) {
            }
        };
    }

    @Test
    void nullParameterTypeRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new TypedFunction.Parameter(null));
        assertEquals("type", e.getMessage());
        NullPointerException e2 = assertThrows(NullPointerException.class,
                () -> new TypedFunction.Parameter(null, true));
        assertEquals("type", e2.getMessage());
    }

    @Test
    void nullParameterEntryRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> function(new TypedFunction.Parameter[]{
                        new TypedFunction.Parameter(Type.Float), null}));
        assertEquals("parameters[1]", e.getMessage());
    }

    @Test
    void nullTypeArrayEntryRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new AbstractTypedFunction(Type.Boolean, new Type[]{Type.Int, null}) {
                    @Override
                    public void evaluateTo(Expression[] params, FunctionContext context,
                                           FunctionReturn functionReturn) {
                    }
                });
        assertEquals("type", e.getMessage());
    }

    @Test
    void ordinarySignatureUnchanged() {
        AbstractTypedFunction fn = function(new TypedFunction.Parameter[]{
                new TypedFunction.Parameter(Type.Float),
                new TypedFunction.Parameter(Type.Int, true)});
        assertEquals(2, fn.getParameters().length);
        assertEquals(Type.Float, fn.getParameters()[0].type());
        assertEquals(true, fn.getParameters()[1].constant());
        assertNull(function(null).getParameters());
    }
}
