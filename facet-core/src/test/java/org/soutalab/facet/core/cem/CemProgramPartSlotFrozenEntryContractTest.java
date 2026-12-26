package org.soutalab.facet.core.cem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * A {@link CemProgram.PartSlot} is one row of the frozen flat part table:
 * a vanilla root, or a custom part filed under an earlier slot. The parser
 * allocates slots in pre-order and finally files the {@link CemPart} built
 * for that same index/parent/id, but the record used to freeze a negative
 * or self/later parent, a vanilla slot carrying custom geometry, or a
 * custom part disagreeing with its slot.
 */
class CemProgramPartSlotFrozenEntryContractTest {

    private static CemPart customPart(int index, int parentIndex, String id) {
        return new CemPart(index, parentIndex, id,
                0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f,
                64, 32, false, false, "", null,
                List.of(), List.of(), List.of());
    }

    @Test
    void negativeIndexIsRefused() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new CemProgram.PartSlot(-1, "head", true, -1, null));
        assertTrue(e.getMessage().contains("index"), e.getMessage());
    }

    @Test
    void parentMustBeAnEarlierSlot() {
        assertThrows(IllegalArgumentException.class,
                () -> new CemProgram.PartSlot(1, "hat", false, 1, null));
        assertThrows(IllegalArgumentException.class,
                () -> new CemProgram.PartSlot(1, "hat", false, 2, null));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new CemProgram.PartSlot(1, "hat", false, -2, null));
        assertTrue(e.getMessage().contains("parentIndex"), e.getMessage());
    }

    @Test
    void vanillaSlotMustBeANamedRootWithoutCustomGeometry() {
        assertThrows(IllegalArgumentException.class,
                () -> new CemProgram.PartSlot(0, null, true, -1, null));
        assertThrows(IllegalArgumentException.class,
                () -> new CemProgram.PartSlot(1, "head", true, 0, null));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new CemProgram.PartSlot(0, "head", true, -1, customPart(0, -1, "head")));
        assertTrue(e.getMessage().contains("vanilla"), e.getMessage());
    }

    @Test
    void customPartMustAgreeWithItsSlot() {
        assertThrows(IllegalArgumentException.class,
                () -> new CemProgram.PartSlot(2, "hat", false, 0, customPart(1, 0, "hat")));
        assertThrows(IllegalArgumentException.class,
                () -> new CemProgram.PartSlot(2, "hat", false, 0, customPart(2, 1, "hat")));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new CemProgram.PartSlot(2, "hat", false, 0, customPart(2, 0, "cap")));
        assertTrue(e.getMessage().contains("customPart"), e.getMessage());
    }

    @Test
    void parserShapesKeepTheirFields() {
        CemProgram.PartSlot vanilla = new CemProgram.PartSlot(0, "head", true, -1, null);
        assertEquals("head", vanilla.id());
        assertNull(vanilla.customPart());

        // The placeholder the parser reserves before recursing, and the
        // finished slot it replaces it with.
        CemProgram.PartSlot placeholder = new CemProgram.PartSlot(1, null, false, 0, null);
        assertNull(placeholder.id());
        CemPart part = customPart(1, 0, null);
        CemProgram.PartSlot finished = new CemProgram.PartSlot(1, null, false, 0, part);
        assertEquals(part, finished.customPart());
        assertEquals(0, finished.parentIndex());
    }
}
