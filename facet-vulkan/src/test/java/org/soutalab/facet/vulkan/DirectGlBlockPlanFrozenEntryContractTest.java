package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.BlockDesc;
import org.soutalab.facet.vulkan.DirectGlBlockPlan.Binding;
import org.soutalab.facet.vulkan.DirectGlBlockPlan.Plan;

/**
 * A frozen block plan's fields are one verdict: the reason says whether the
 * plan can be served, the bindings are the sorted table the layout declares,
 * and the signature is the shape two programs share a layout by. A plan
 * whose fields disagree - unsupported yet carrying bindings, signing a
 * shape its bindings do not declare, unsorted or duplicated - must be
 * refused where it is frozen, not served piecemeal by whichever consumer
 * reads the field it trusts. Which seat a binding carries stays unjudged.
 */
class DirectGlBlockPlanFrozenEntryContractTest {

    @Test
    void producedPlansFreezeVerbatim() {
        Plan empty = DirectGlBlockPlan.plan(new BlockDesc[0]);
        assertTrue(empty.supported());
        assertFalse(empty.hasBlocks());
        assertEquals("", empty.signature());

        Plan plan = DirectGlBlockPlan.plan(new BlockDesc[] {
                new BlockDesc("weights", true, 0, 5),
                new BlockDesc("lightBuffer", false, 0, 1)});
        assertTrue(plan.supported());
        assertEquals("1U,5S", plan.signature());
        assertEquals(List.of(new Binding(1, false), new Binding(5, true)), plan.bindings());

        Plan unsupported = DirectGlBlockPlan.plan(new BlockDesc[] {
                new BlockDesc("far", false, 2, 0)});
        assertFalse(unsupported.supported());
        assertFalse(unsupported.hasBlocks());
        assertEquals("", unsupported.signature());
        assertTrue(unsupported.unsupportedReason().contains("far"));
    }

    @Test
    void seatValuesStayUnjudged() {
        Plan plan = new Plan("0U,2S", List.of(new Binding(0, false), new Binding(2, true)), null);
        assertTrue(plan.supported());
        assertTrue(plan.hasBlocks());
    }

    @Test
    void unsupportedPlanCarryingBindingsOrSignatureIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new Plan("1U", List.of(new Binding(1, false)), "seated outside set 0"));
        assertTrue(e.getMessage().contains("unsupported block plan"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> new Plan("", List.of(), " "));
    }

    @Test
    void signatureThatDoesNotSignItsBindingsIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new Plan("1U,5U", List.of(new Binding(1, false), new Binding(5, true)), null));
        assertTrue(e.getMessage().contains("does not sign its bindings"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> new Plan("", List.of(new Binding(1, false)), null));
        assertThrows(IllegalArgumentException.class,
                () -> new Plan("1U", List.of(), null));
    }

    @Test
    void unsortedOrDuplicateBindingsAreRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new Plan("5S,1U", List.of(new Binding(5, true), new Binding(1, false)), null));
        assertTrue(e.getMessage().contains("sorted without duplicates"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> new Plan("3U,3S", List.of(new Binding(3, false), new Binding(3, true)), null));
    }

    @Test
    void nullFieldsAndEntriesAreRefusedByName() {
        assertThrows(IllegalArgumentException.class, () -> new Plan(null, List.of(), null));
        assertThrows(IllegalArgumentException.class, () -> new Plan("", null, null));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new Plan("1U", Arrays.asList(new Binding(1, false), null), null));
        assertTrue(e.getMessage().contains("must not contain null"), e.getMessage());
    }

    @Test
    void bindingsAreFrozenAgainstTheProducersList() {
        List<Binding> mutable = new ArrayList<>(List.of(new Binding(1, false)));
        Plan plan = new Plan("1U", mutable, null);
        mutable.add(new Binding(2, true));
        assertEquals(List.of(new Binding(1, false)), plan.bindings());
        assertThrows(UnsupportedOperationException.class,
                () -> plan.bindings().add(new Binding(2, true)));
    }
}
