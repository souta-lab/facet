package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * DescriptorVariable already refuses a null name/kind and a negative
 * set/binding where it freezes, but its two interface siblings froze
 * anything: reflect() and inputDetails() only ever build an entry from a
 * Location decoration they read, with the empty string for a missing
 * OpName and a scalar kind they derived themselves, so a null name/kind,
 * a negative location or a foreign kind letter never described a
 * reflected variable - it only died unnamed later (the format assembly
 * switches on scalarKind, the pipeline log reads the detail name). Both
 * records now refuse that shape by name. vectorWidth stays as read: the
 * format assembly clamps it deliberately.
 */
class SpirvReflectionInterfaceFrozenEntryContractTest {

    @Test
    void interfaceVariableWithoutNameLocationOrKindRefusedByName() {
        IllegalArgumentException name = assertThrows(IllegalArgumentException.class,
                () -> new SpirvReflection.InterfaceVariable(
                        null, 0, 4, SpirvReflection.ScalarKind.FLOAT));
        assertTrue(name.getMessage().contains("name"), name.getMessage());

        IllegalArgumentException location = assertThrows(IllegalArgumentException.class,
                () -> new SpirvReflection.InterfaceVariable(
                        "pos", -1, 4, SpirvReflection.ScalarKind.FLOAT));
        assertTrue(location.getMessage().contains("location"), location.getMessage());

        IllegalArgumentException kind = assertThrows(IllegalArgumentException.class,
                () -> new SpirvReflection.InterfaceVariable("pos", 0, 4, null));
        assertTrue(kind.getMessage().contains("scalar kind"), kind.getMessage());
    }

    @Test
    void inputDetailWithoutNameLocationOrKnownKindRefusedByName() {
        IllegalArgumentException name = assertThrows(IllegalArgumentException.class,
                () -> new SpirvReflection.InputDetail(null, 0, 4, 'f', 32, -1));
        assertTrue(name.getMessage().contains("name"), name.getMessage());

        IllegalArgumentException location = assertThrows(IllegalArgumentException.class,
                () -> new SpirvReflection.InputDetail("pos", -1, 4, 'f', 32, -1));
        assertTrue(location.getMessage().contains("location"), location.getMessage());

        IllegalArgumentException kind = assertThrows(IllegalArgumentException.class,
                () -> new SpirvReflection.InputDetail("pos", 0, 4, 'x', 32, -1));
        assertTrue(kind.getMessage().contains("scalar kind"), kind.getMessage());
    }

    @Test
    void reflectedShapesStillFreeze() {
        // Empty name (no OpName), location 0, and every derived kind stay legal.
        SpirvReflection.InterfaceVariable variable = new SpirvReflection.InterfaceVariable(
                "", 0, 4, SpirvReflection.ScalarKind.FLOAT);
        assertTrue(variable.floatingPoint());
        assertEquals(0, variable.location());

        for (char kind : new char[] {'f', 's', 'u', '?'}) {
            SpirvReflection.InputDetail detail =
                    new SpirvReflection.InputDetail("", 6, 1, kind, 32, -1);
            assertEquals(kind, detail.scalarKind());
        }
    }
}
