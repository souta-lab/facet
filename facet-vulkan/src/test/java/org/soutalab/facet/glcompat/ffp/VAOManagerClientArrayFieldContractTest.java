package org.soutalab.facet.glcompat.ffp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;

/**
 * The client-array lookup contract of {@link VAOManager}: {@code clientArrayField} and
 * {@code pnameToConventional} resolve a conventional pname/cap to its slot (and field)
 * or -1 when the name is not a conventional client array. The three lookup maps answer
 * with a single {@code get} against a -1 default return value instead of a
 * {@code containsKey} probe plus a {@code get} probe, which is only exact because every
 * stored value is >= 0 - including the plain 0 stored for the position size field, the
 * texcoord size field and the vertex-array cap. Those zero rows are pinned here beside
 * their neighbours so a future row cannot silently become indistinguishable from absent.
 */
class VAOManagerClientArrayFieldContractTest {

    @Test
    void storedZeroRowsResolveInsteadOfReadingAsAbsent() {
        assertEquals(VAOManager.CONV_POSITION | VAOManager.FIELD_SIZE,
                VAOManager.clientArrayField(GL11.GL_VERTEX_ARRAY_SIZE, 0),
                "position size is slot 0 | field 0, a stored plain 0");
        assertEquals((VAOManager.CONV_TEX0 + 2) | VAOManager.FIELD_SIZE,
                VAOManager.clientArrayField(GL11.GL_TEXTURE_COORD_ARRAY_SIZE, 2),
                "texcoord size stores field 0 and takes its slot from the client-active unit");
        assertEquals(VAOManager.CONV_POSITION,
                VAOManager.pnameToConventional(GL11.GL_VERTEX_ARRAY, 0),
                "the vertex-array cap is slot 0, a stored plain 0");
    }

    @Test
    void everyConventionalFieldRowResolvesToItsSlotAndField() {
        assertEquals(VAOManager.CONV_POSITION | VAOManager.FIELD_POINTER,
                VAOManager.clientArrayField(GL11.GL_VERTEX_ARRAY_POINTER, 0));
        assertEquals(VAOManager.CONV_NORMAL | VAOManager.FIELD_TYPE,
                VAOManager.clientArrayField(GL11.GL_NORMAL_ARRAY_TYPE, 0));
        assertEquals(VAOManager.CONV_COLOR | VAOManager.FIELD_STRIDE,
                VAOManager.clientArrayField(GL11.GL_COLOR_ARRAY_STRIDE, 0));
        assertEquals(VAOManager.CONV_INDEX | VAOManager.FIELD_BINDING,
                VAOManager.clientArrayField(GL15.GL_INDEX_ARRAY_BUFFER_BINDING, 0));
        assertEquals(VAOManager.CONV_EDGE_FLAG | VAOManager.FIELD_POINTER,
                VAOManager.clientArrayField(GL11.GL_EDGE_FLAG_ARRAY_POINTER, 0));
        assertEquals(VAOManager.CONV_SECONDARY_COLOR | VAOManager.FIELD_SIZE,
                VAOManager.clientArrayField(GL14.GL_SECONDARY_COLOR_ARRAY_SIZE, 0));
        assertEquals(VAOManager.CONV_FOG_COORD | VAOManager.FIELD_TYPE,
                VAOManager.clientArrayField(GL14.GL_FOG_COORDINATE_ARRAY_TYPE, 0));
        assertEquals((VAOManager.CONV_TEX0 + 3) | VAOManager.FIELD_POINTER,
                VAOManager.clientArrayField(GL11.GL_TEXTURE_COORD_ARRAY_POINTER, 3),
                "texcoord rows resolve against the client-active unit, not a fixed slot");
        assertEquals((VAOManager.CONV_TEX0 + 1) | VAOManager.FIELD_BINDING,
                VAOManager.clientArrayField(GL15.GL_TEXTURE_COORD_ARRAY_BUFFER_BINDING, 1));
    }

    @Test
    void everyConventionalCapResolvesToItsSlot() {
        assertEquals(VAOManager.CONV_NORMAL,
                VAOManager.pnameToConventional(GL11.GL_NORMAL_ARRAY, 0));
        assertEquals(VAOManager.CONV_COLOR,
                VAOManager.pnameToConventional(GL11.GL_COLOR_ARRAY, 0));
        assertEquals(VAOManager.CONV_SECONDARY_COLOR,
                VAOManager.pnameToConventional(GL14.GL_SECONDARY_COLOR_ARRAY, 0));
        assertEquals(VAOManager.CONV_FOG_COORD,
                VAOManager.pnameToConventional(GL14.GL_FOG_COORDINATE_ARRAY, 0));
        assertEquals(VAOManager.CONV_INDEX,
                VAOManager.pnameToConventional(GL11.GL_INDEX_ARRAY, 0));
        assertEquals(VAOManager.CONV_EDGE_FLAG,
                VAOManager.pnameToConventional(GL11.GL_EDGE_FLAG_ARRAY, 0));
        assertEquals(VAOManager.CONV_TEX0 + 3,
                VAOManager.pnameToConventional(GL11.GL_TEXTURE_COORD_ARRAY, 3),
                "the texcoord cap takes its slot from the client-active unit");
    }

    @Test
    void nonConventionalNamesReadAsAbsent() {
        assertEquals(-1, VAOManager.clientArrayField(GL11.GL_VERTEX_ARRAY, 0),
                "a cap is not a query field");
        assertEquals(-1, VAOManager.clientArrayField(GL11.GL_TEXTURE_2D, 0));
        assertEquals(-1, VAOManager.clientArrayField(0, 0));
        assertEquals(-1, VAOManager.clientArrayField(-1, 0));
        assertEquals(-1, VAOManager.pnameToConventional(GL11.GL_VERTEX_ARRAY_SIZE, 0),
                "a query field is not a cap");
        assertEquals(-1, VAOManager.pnameToConventional(GL11.GL_LIGHTING, 0));
        assertEquals(-1, VAOManager.pnameToConventional(0, 0));
        assertEquals(-1, VAOManager.pnameToConventional(-1, 0));
    }
}
