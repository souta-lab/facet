package org.soutalab.facet.glcompat.recording;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

import org.junit.jupiter.api.Test;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL30;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;

/**
 * Contract for the fixed-size DRAW_BUFFERS command: the record holds eight
 * slots, so an oversized or negative count must never overflow recording,
 * processing, or replay or read into the next command -- but the true count
 * is preserved in the record, so replay refuses the list on count alone
 * (GL_INVALID_VALUE) instead of applying a clamped eight-entry prefix.
 */
class DrawBuffersReplayBoundsContractTest {

    private static final int GL_COLOR_ATTACHMENT0 = 0x8CE0;
    private static final int GL_INVALID_VALUE = 0x0501;

    @Test
    void oversizedRecordedDrawBuffersKeepsTrueCountThroughProcessor() {
        int[] source = new int[12];
        for (int i = 0; i < source.length; i++) {
            source[i] = GL_COLOR_ATTACHMENT0 + i;
        }
        CommandBuffer raw = new CommandBuffer();
        raw.writeDrawBuffers(source.length, IntBuffer.wrap(source));
        assertEquals(40, raw.size(), "the command stays one fixed-size record");

        raw.resetRead();
        CommandBuffer copied = new CommandBuffer();
        assertDoesNotThrow(() -> CommandBufferProcessor.copyCommand(raw, copied));
        assertEquals(40, copied.size());

        copied.resetRead();
        assertEquals(GLCommand.DRAW_BUFFERS, copied.readInt());
        assertEquals(12, copied.readInt(), "the recorded count is the true count, past the eight slots");
        for (int i = 0; i < 8; i++) {
            assertEquals(GL_COLOR_ATTACHMENT0 + i, copied.readInt());
        }
        assertEquals(false, copied.hasRemaining());
    }

    @Test
    void negativeRecordedDrawBuffersKeepsTrueCountWithoutOverflow() {
        CommandBuffer raw = new CommandBuffer();
        assertDoesNotThrow(() -> raw.writeDrawBuffers(-3, IntBuffer.wrap(new int[] {GL_COLOR_ATTACHMENT0})));
        assertEquals(40, raw.size());

        raw.resetRead();
        assertEquals(GLCommand.DRAW_BUFFERS, raw.readInt());
        assertEquals(-3, raw.readInt(), "the recorded count is the true negative count");
        for (int i = 0; i < 8; i++) {
            assertEquals(0, raw.readInt());
        }
    }

    @Test
    void replayRefusesAnOversizedCountInsteadOfOverflowingTheReplayBuffer() {
        ByteBuffer commands = BufferUtils.createByteBuffer(40);
        commands.putInt(GLCommand.DRAW_BUFFERS);
        commands.putInt(12);
        for (int i = 0; i < 8; i++) {
            commands.putInt(GL_COLOR_ATTACHMENT0 + i);
        }
        commands.flip();
        DirectGlExecutor.EXECUTOR.getError();
        assertDoesNotThrow(() -> CommandBufferExecutor.execute(commands, null, null, null));
        assertEquals(GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                "replaying an over-long list records GL_INVALID_VALUE");
    }
}
