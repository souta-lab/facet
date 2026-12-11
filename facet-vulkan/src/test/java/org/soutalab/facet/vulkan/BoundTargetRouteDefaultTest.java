package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bound-target terrain route's default: on, with {@code -Dfacet.vulkan.terrainToBoundTarget=false} as the
 * only opt-out (item 644).
 * <p>
 * Item 384's bloom-halo verdict was routing/timing, in two layers. Inside the route, the deferred pair clear
 * landed after the terrain pass and erased the mask the pass had drawn; that is fixed (30854465a consumes the
 * owed clear before the pass for both shapes of pair depth, abf094ae2 acquires the pair whole - neither was in
 * the verdict leg's build). The second layer is this one: the route itself was opt-in
 * ({@code Boolean.getBoolean}, default false), so in the default build the bloom layer's terrain still drew into
 * the game's framebuffer and the mod's bloom framebuffer stayed empty - item 343's R3 named the two gates
 * explicitly. The chain's own switch had already graduated to the mod-programs rule (on unless the value reads
 * "false"); this pins the terrain route to the same rule, in the value table and in the field's wiring.
 * <p>
 * What this proves: the parse rule and the field's wiring, both executed (issue #451 conversion:
 * the wiring was a source-string pin; it now reads the field the route consults). It does not prove a frame's mask reaches the
 * chain's sample; that is the acceptance leg's presented-image measurement, run with no switch set.
 */
class BoundTargetRouteDefaultTest {

    /** Absent or affirmative values leave the route on: the default build routes. */
    @Test
    void theRouteIsOnUnlessTheValueReadsFalse() {
        assertTrue(Lane2ImmediateRecorder.facet$terrainToBoundTargetEnabled(null), "absent");
        assertTrue(Lane2ImmediateRecorder.facet$terrainToBoundTargetEnabled("true"), "explicit on");
        assertTrue(Lane2ImmediateRecorder.facet$terrainToBoundTargetEnabled(""), "empty");
        assertTrue(Lane2ImmediateRecorder.facet$terrainToBoundTargetEnabled("0"),
                "only the literal \"false\" opts out, the mod-programs rule");
        assertTrue(Lane2ImmediateRecorder.facet$terrainToBoundTargetEnabled("off"),
                "only the literal \"false\" opts out, the mod-programs rule");
    }

    /** The opt-out is the literal value, case-insensitively. */
    @Test
    void theOptOutIsTheLiteralFalse() {
        assertFalse(Lane2ImmediateRecorder.facet$terrainToBoundTargetEnabled("false"));
        assertFalse(Lane2ImmediateRecorder.facet$terrainToBoundTargetEnabled("FALSE"));
        assertFalse(Lane2ImmediateRecorder.facet$terrainToBoundTargetEnabled("False"));
    }

    /**
     * The wiring, executed: the field the route actually consults holds the pure rule applied to
     * the live property with "true" as the absent value. If the field went back to an opt-in read
     * (Boolean.getBoolean, default false), the absent-property case would read false here while the
     * rule says true, and this fails - the gate item 644 removes cannot return silently.
     */
    @Test
    void theFieldHoldsTheRuleAppliedToTheLiveProperty() {
        boolean expected = Lane2ImmediateRecorder.facet$terrainToBoundTargetEnabled(
                System.getProperty("facet.vulkan.terrainToBoundTarget", "true"));
        assertEquals(expected, Lane2ImmediateRecorder.TERRAIN_TO_BOUND_TARGET,
                "the field is initialised through the pure rule with the default on");
    }

}
