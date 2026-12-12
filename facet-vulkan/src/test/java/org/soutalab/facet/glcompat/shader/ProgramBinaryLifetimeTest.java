package org.soutalab.facet.glcompat.shader;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProgramBinaryLifetimeTest {
    @Test
    void rejectedAndInterruptedLoadsDeleteOnlyTheirOwnProgram() {
        List<Integer> freed = new ArrayList<>();
        assertEquals(15, ProgramBinaryCache.finishLoad(15, id -> id == 15, freed::add));
        assertTrue(freed.isEmpty());
        assertEquals(0, ProgramBinaryCache.finishLoad(16, id -> false, freed::add));
        var failure = new IllegalStateException("interrupted binary upload");
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> ProgramBinaryCache.finishLoad(17, id -> { throw failure; }, freed::add)));
        assertEquals(List.of(16, 17), freed);
    }
}
