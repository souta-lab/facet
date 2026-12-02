package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class R287CmdTraceTest {
    @BeforeEach void arm() { R287CmdTrace.resetForTest(); R287CmdTrace.setEnabledForTest(true); }
    @AfterEach void disarm() { R287CmdTrace.setEnabledForTest(false); R287CmdTrace.resetForTest(); }

    private static ByteBuffer commands(int[][] cmds) {
        ByteBuffer b = ByteBuffer.allocateDirect(20 * 64).order(ByteOrder.nativeOrder());
        for (int i = 0; i < cmds.length; i++) {
            b.putInt(i * 20, cmds[i][0]);
            b.putInt(i * 20 + 4, cmds[i][1]);
        }
        return b;
    }

    @Test void hashChangesWhenInstanceCountChanges() {
        ByteBuffer a = commands(new int[][]{{36, 1}, {36, 1}});
        ByteBuffer b = commands(new int[][]{{36, 0}, {36, 1}});
        assertNotEquals(R287CmdTrace.commandHash(a, 0), R287CmdTrace.commandHash(b, 0));
        assertEquals(R287CmdTrace.commandHash(a, 0), R287CmdTrace.commandHash(commands(new int[][]{{36, 1}, {36, 1}}), 0));
    }

    @Test void seatsEmitWithinBound() {
        R287CmdTrace.noteDispatch(7, true, 42L, 3, "entry");
        R287CmdTrace.noteMark(7, 4, 118, true, true);
        R287CmdTrace.noteSync(118, true, true, Boolean.TRUE, 1L, 2L);
        R287CmdTrace.noteDecode(10, 8, 5, 99L, 100L);
        R287CmdTrace.noteDrawPair(7, 0, 3, 1, 2, 0, 0, 12, 0, 100, 40);
        assertEquals(5, R287CmdTrace.linesForTest());
    }
}
