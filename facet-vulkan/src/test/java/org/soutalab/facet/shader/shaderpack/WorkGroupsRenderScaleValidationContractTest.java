package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.joml.Vector2f;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.ComputeDispatch;

/**
 * {@code workGroupsRender} scales are fractions of the pass extent. The
 * parser accepted anything {@link Float#parseFloat} accepts, so
 * {@code vec2(Infinity, 0.5)} (or an overflowing literal such as
 * {@code 1e40}) rode through the compiler gate and the plan record -
 * both only checked {@code > 0} - and the executor cast
 * {@code ceil(extent * Infinity)} to {@code Integer.MAX_VALUE}
 * workgroups. Negative, zero and NaN scales were silently dropped to
 * the cover dispatch with no log line. A non-finite or non-positive
 * scale must be refused at parse time, like a malformed directive,
 * and the plan record must not admit one either.
 */
class WorkGroupsRenderScaleValidationContractTest {

    private static ComputeSource parse(String value) {
        ComputeSource source = new ComputeSource("comp", "", null);
        ComputeDirectiveParser.setComputeWorkGroupsRelative(source,
                new ConstDirectiveParser.ConstDirective(
                        ConstDirectiveParser.Type.VEC2, "workGroupsRender", value));
        return source;
    }

    @Test
    void nonFiniteScalesAreRefusedAtParseTime() {
        assertNull(parse("vec2(Infinity, 0.5)").getWorkGroupRelative());
        assertNull(parse("vec2(0.5, Infinity)").getWorkGroupRelative());
        assertNull(parse("vec2(-Infinity, 0.5)").getWorkGroupRelative());
        assertNull(parse("vec2(NaN, 0.5)").getWorkGroupRelative());
        // An overflowing literal parses to Infinity, not an exception.
        assertNull(parse("vec2(1e40, 0.5)").getWorkGroupRelative());
        // Splat form of the same.
        assertNull(parse("vec2(Infinity)").getWorkGroupRelative());
    }

    @Test
    void nonPositiveScalesAreRefusedAtParseTime() {
        assertNull(parse("vec2(-0.5, 0.5)").getWorkGroupRelative());
        assertNull(parse("vec2(0.5, -1.0)").getWorkGroupRelative());
        assertNull(parse("vec2(0.0, 0.5)").getWorkGroupRelative());
        assertNull(parse("vec2(-0.5)").getWorkGroupRelative());
    }

    @Test
    void validScalesStillParse() {
        assertEquals(new Vector2f(0.5f, 0.25f), parse("vec2(0.5, 0.25)").getWorkGroupRelative());
        assertEquals(new Vector2f(1.0f, 1.0f), parse("vec2(1.0, 1.0)").getWorkGroupRelative());
        assertEquals(new Vector2f(2.0f, 0.5f), parse("vec2(2.0, 0.5)").getWorkGroupRelative());
        assertEquals(new Vector2f(0.5f, 0.5f), parse("vec2(0.5)").getWorkGroupRelative());
    }

    @Test
    void planRecordRefusesNonFiniteScales() {
        assertThrows(IllegalArgumentException.class,
                () -> new ComputeDispatch.Relative(Float.POSITIVE_INFINITY, 0.5f));
        assertThrows(IllegalArgumentException.class,
                () -> new ComputeDispatch.Relative(0.5f, Float.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class,
                () -> new ComputeDispatch.Relative(Float.NaN, 0.5f));
        assertThrows(IllegalArgumentException.class,
                () -> new ComputeDispatch.Relative(-0.5f, 0.5f));
        assertEquals(new ComputeDispatch.Relative(0.5f, 0.25f),
                new ComputeDispatch.Relative(0.5f, 0.25f));
    }
}
