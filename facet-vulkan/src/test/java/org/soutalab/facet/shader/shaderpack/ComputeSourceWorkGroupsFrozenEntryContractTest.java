package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.joml.Vector2f;
import org.joml.Vector3i;
import org.junit.jupiter.api.Test;

/**
 * The workGroups / workGroupsRender directive parser only ever stores
 * positive counts and finite positive scales, refusing anything else
 * log-and-drop, but the Lombok setters froze any shape a direct caller
 * handed them: a zero or negative axis, a NaN or infinite scale, or a
 * null clearing the shape. The compiler's dispatch-shape read then
 * silently dropped the stored shape to the relative or cover form, so
 * the entry named one dispatch and ran another. Refuse those shapes
 * by name at the setter, copy the vector in so later caller mutation
 * cannot desync it, and keep unset (null) as the no-directive
 * spelling the fields start in.
 */
class ComputeSourceWorkGroupsFrozenEntryContractTest {

    private static ComputeSource source() {
        return new ComputeSource("composite", "void main() {}", null);
    }

    @Test
    void refusesANullWorkGroupsByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> source().setWorkGroups(null));
        assertEquals("workGroups", e.getMessage());
    }

    @Test
    void refusesANullWorkGroupRelativeByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> source().setWorkGroupRelative(null));
        assertEquals("workGroupRelative", e.getMessage());
    }

    @Test
    void refusesANonPositiveWorkGroupAxisByName() {
        for (Vector3i shape : new Vector3i[]{
                new Vector3i(0, 4, 2), new Vector3i(8, 0, 2), new Vector3i(8, 4, 0),
                new Vector3i(-1, 4, 2), new Vector3i(8, -4, 2), new Vector3i(8, 4, -2)}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> source().setWorkGroups(shape));
            assertEquals("workGroups counts must be positive: "
                    + shape.x + ", " + shape.y + ", " + shape.z, e.getMessage());
        }
    }

    @Test
    void refusesANonFiniteOrNonPositiveRelativeScaleByName() {
        for (Vector2f shape : new Vector2f[]{
                new Vector2f(0.0f, 0.5f), new Vector2f(0.5f, 0.0f),
                new Vector2f(-0.5f, 0.5f), new Vector2f(0.5f, -1.0f),
                new Vector2f(Float.NaN, 0.5f), new Vector2f(0.5f, Float.NaN),
                new Vector2f(Float.POSITIVE_INFINITY, 0.5f),
                new Vector2f(0.5f, Float.NEGATIVE_INFINITY)}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> source().setWorkGroupRelative(shape));
            assertEquals("workGroupRelative scales must be finite and positive: "
                    + shape.x + ", " + shape.y, e.getMessage());
        }
    }

    @Test
    void validShapesAreExactAndCopiedIn() {
        ComputeSource source = source();
        assertNull(source.getWorkGroups());
        assertNull(source.getWorkGroupRelative());

        Vector3i groups = new Vector3i(8, 4, 2);
        source.setWorkGroups(groups);
        groups.set(0, 0, 0);
        assertEquals(new Vector3i(8, 4, 2), source.getWorkGroups());

        Vector2f relative = new Vector2f(0.5f, 0.25f);
        source.setWorkGroupRelative(relative);
        relative.set(Float.NaN, Float.NaN);
        assertEquals(new Vector2f(0.5f, 0.25f), source.getWorkGroupRelative());
    }
}
