package org.soutalab.facet.glcompat.recording;

import org.junit.jupiter.api.Test;
import org.lwjgl.BufferUtils;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/**
 * Behavioral unit tests for {@link CommandBufferExecutor} (R-320 / #452).
 */
class CommandBufferExecutorTest {

    @Test
    void emptyAndStateCommandBuffersReplayCleanly() {
        ByteBuffer empty = BufferUtils.createByteBuffer(0);
        assertDoesNotThrow(() -> CommandBufferExecutor.execute(empty, null, null, null));

        ByteBuffer cmds = BufferUtils.createByteBuffer(16);
        cmds.putInt(GLCommand.CLEAR_STENCIL);
        cmds.putInt(0);
        cmds.putInt(GLCommand.CULL_FACE);
        cmds.putInt(0x0405); // GL_BACK
        cmds.flip();
        assertDoesNotThrow(() -> CommandBufferExecutor.execute(cmds, null, null, null));
    }
}
