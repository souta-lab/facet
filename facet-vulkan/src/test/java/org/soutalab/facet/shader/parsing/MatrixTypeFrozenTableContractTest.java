package org.soutalab.facet.shader.parsing;

import org.joml.Matrix3f;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code MAT4} was {@code final} but {@code MAT2}/{@code MAT3} were
 * reassignable, while readers compare these frozen entries by
 * identity ({@code Type.uniformTypeOf} tests
 * {@code type == MatrixType.MAT3}): reassigning an entry would
 * silently desync it from every type already handed out. The
 * constructor also froze a null or blank name, leaving a matrix
 * type no diagnostic could name. The only constructions in the
 * tree are the three table entries themselves.
 */
class MatrixTypeFrozenTableContractTest {

    @Test
    void tableEntriesAreFinalAndKeepTheirNames() throws Exception {
        for (String entry : new String[]{"MAT2", "MAT3", "MAT4"}) {
            Field field = MatrixType.class.getField(entry);
            assertTrue(Modifier.isFinal(field.getModifiers()),
                    entry + " must be final");
        }
        assertEquals("mat2", MatrixType.MAT2.toString());
        assertEquals("mat3", MatrixType.MAT3.toString());
        assertEquals("mat4", MatrixType.MAT4.toString());
        assertSame(MatrixType.MAT3, MatrixType.MAT3);
    }

    @Test
    void refusesNamelessMatrixTypeByName() {
        NullPointerException nullName = assertThrows(
                NullPointerException.class,
                () -> new MatrixType<Matrix3f>(null, Matrix3f::new));
        assertTrue(nullName.getMessage().contains("name"),
                nullName.getMessage());
        for (String blank : new String[]{"", " ", "\t"}) {
            IllegalArgumentException blankName = assertThrows(
                    IllegalArgumentException.class,
                    () -> new MatrixType<Matrix3f>(blank, Matrix3f::new));
            assertTrue(blankName.getMessage().contains("name"),
                    blankName.getMessage());
        }
        assertEquals("mat3",
                new MatrixType<Matrix3f>("mat3", Matrix3f::new).toString());
    }
}
