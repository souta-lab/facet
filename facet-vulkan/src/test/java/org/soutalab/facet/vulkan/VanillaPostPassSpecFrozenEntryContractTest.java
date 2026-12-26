package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The collector always supplies the aux tables (empty when a pass has no
 * auxiliary inputs) and the packed uniform block, and the executor
 * dereferences their lengths and writes the push block unconditionally.
 * A null aux/push table therefore never described a legal spec - it only
 * died unnamed inside the constructor's defensive clone. The spec now
 * refuses each one by name where it freezes. A null block layout stays
 * legal (the executor's "missing block layout" refusal) and a null
 * program stays legal (it reads as a foreign, non-bundled chain).
 */
class VanillaPostPassSpecFrozenEntryContractTest {

    private static VanillaPostPassSpec spec(int[] auxFbIds, int[] auxW, int[] auxH, float[] push,
                                            String[] blockNames, int[] blockOffsets) {
        return new VanillaPostPassSpec("invert", 1, 8, 8, 2, 8, 8, true, false,
                auxFbIds, auxW, auxH, push, 88, blockNames, blockOffsets, 0, 0, 0, 0);
    }

    private static VanillaPostPassSpec valid() {
        return spec(new int[0], new int[0], new int[0], new float[22],
                new String[] {"ProjMat", "InSize", "OutSize", "Time"}, new int[] {0, 64, 72, 80});
    }

    @Test
    void nullAuxFbIdsRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> spec(null, new int[0], new int[0], new float[22], null, null));
        assertEquals("auxFbIds", e.getMessage());
    }

    @Test
    void nullAuxWRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> spec(new int[0], null, new int[0], new float[22], null, null));
        assertEquals("auxW", e.getMessage());
    }

    @Test
    void nullAuxHRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> spec(new int[0], new int[0], null, new float[22], null, null));
        assertEquals("auxH", e.getMessage());
    }

    @Test
    void nullPushRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> spec(new int[0], new int[0], new int[0], null, null, null));
        assertEquals("push", e.getMessage());
    }

    @Test
    void nullBlockLayoutStaysLegal() {
        VanillaPostPassSpec spec = spec(new int[0], new int[0], new int[0], new float[22], null, null);
        assertNull(spec.blockNames());
        assertNull(spec.blockOffsets());
        assertNull(spec.blockNamesView());
        assertNull(spec.blockOffsetsView());
    }

    @Test
    void validSpecStillFreezesDefensiveCopies() {
        int[] auxIds = {7};
        float[] push = new float[22];
        VanillaPostPassSpec spec = spec(auxIds, new int[] {8}, new int[] {8}, push,
                new String[] {"ProjMat"}, new int[] {0});
        auxIds[0] = 9;
        push[0] = 1.0f;
        assertArrayEquals(new int[] {7}, spec.auxFbIds());
        assertEquals(0.0f, spec.push()[0]);
        assertEquals(22, spec.uniformWordCount());
        assertNotNull(valid());
    }
}
