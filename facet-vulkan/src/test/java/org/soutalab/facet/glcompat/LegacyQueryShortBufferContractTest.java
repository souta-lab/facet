package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;

/**
 * A legacy vector query into a buffer shorter than the pname's width
 * threw {@code IndexOutOfBoundsException} after partially overwriting
 * the caller's buffer, in cache mode only: the array flavour of the
 * same query and the bypass tracker's vector answers already cap the
 * write at the elements remaining. The buffer forms now cap the same
 * way, so a short buffer takes the prefix that fits, an empty buffer
 * takes nothing, elements past the remaining count keep their values,
 * and no GL error is recorded. Exact and wider buffers answer the
 * whole vector, and a getter stays immediate inside GL_COMPILE.
 */
final class LegacyQueryShortBufferContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int SENTINEL = 0x5EED1234;
    // Id no other test in this module compiles, so the shared static cache cannot collide.
    private static final int LIST_ID = 780914;

    private Thread savedHolder;
    private boolean savedBypass;
    private boolean savedSplash;
    private boolean hadColorFeature;
    private boolean hadMatrixFeature;

    @BeforeEach
    void pinSeat() throws Exception {
        savedHolder = GLStateManager.getDrawableGLHolder();
        savedBypass = GLStateManager.BYPASS_CACHE;
        Field splash = GLStateManager.class.getDeclaredField("splashComplete");
        splash.setAccessible(true);
        savedSplash = splash.getBoolean(null);
        splash.setBoolean(null, true);
        hadColorFeature = GLStateManager.HAS_MULTIPLE_SET.contains(GL11.GL_CURRENT_COLOR);
        hadMatrixFeature = GLStateManager.HAS_MULTIPLE_SET.contains(GL11.GL_MODELVIEW_MATRIX);
        GLStateManager.HAS_MULTIPLE_SET.addFeature(GL11.GL_CURRENT_COLOR);
        GLStateManager.HAS_MULTIPLE_SET.addFeature(GL11.GL_MODELVIEW_MATRIX);
        GLStateManager.setDrawableGLHolder(Thread.currentThread());
        GLStateManager.BYPASS_CACHE = false;
        DirectGlExecutor.EXECUTOR.getError();
    }

    @AfterEach
    void cleanup() throws Exception {
        DisplayListManager.glDeleteLists(LIST_ID, 1);
        DisplayListManager.abortIfLeaked();
        if (!hadColorFeature) {
            GLStateManager.HAS_MULTIPLE_SET.remove(GL11.GL_CURRENT_COLOR);
        }
        if (!hadMatrixFeature) {
            GLStateManager.HAS_MULTIPLE_SET.remove(GL11.GL_MODELVIEW_MATRIX);
        }
        Field splash = GLStateManager.class.getDeclaredField("splashComplete");
        splash.setAccessible(true);
        splash.setBoolean(null, savedSplash);
        GLStateManager.BYPASS_CACHE = savedBypass;
        GLStateManager.setDrawableGLHolder(savedHolder);
        DirectGlExecutor.EXECUTOR.getError();
    }

    /** A buffer of {@code capacity} sentinels with only {@code remaining} elements exposed. */
    private static IntBuffer shortInts(int capacity, int remaining) {
        IntBuffer buffer = BufferUtils.createIntBuffer(capacity);
        for (int i = 0; i < capacity; i++) {
            buffer.put(i, SENTINEL);
        }
        buffer.position(0);
        buffer.limit(remaining);
        return buffer;
    }

    private static ByteBuffer shortBytes(int capacity, int remaining) {
        ByteBuffer buffer = BufferUtils.createByteBuffer(capacity);
        for (int i = 0; i < capacity; i++) {
            buffer.put(i, (byte) 0x5E);
        }
        buffer.position(0);
        buffer.limit(remaining);
        return buffer;
    }

    @Test
    void shortIntBufferTakesThePrefixThatFits() {
        IntBuffer exact = shortInts(4, 4);
        GLSMQueries.glGetInteger(GL11.GL_CURRENT_COLOR, exact);
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "exact-width colour query records no error");

        for (int remaining = 0; remaining < 4; remaining++) {
            IntBuffer shortBuffer = shortInts(6, remaining);
            GLSMQueries.glGetInteger(GL11.GL_CURRENT_COLOR, shortBuffer);
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "short colour query records no error, remaining=" + remaining);
            assertEquals(0, shortBuffer.position(),
                    "position does not move, remaining=" + remaining);
            for (int i = 0; i < remaining; i++) {
                assertEquals(exact.get(i), shortBuffer.get(i),
                        "prefix element " + i + " answers, remaining=" + remaining);
            }
            shortBuffer.limit(6);
            for (int i = remaining; i < 6; i++) {
                assertEquals(SENTINEL, shortBuffer.get(i),
                        "element past the remaining count is untouched, remaining=" + remaining);
            }
        }

        // A wider buffer answers the whole vector and leaves the tail alone.
        IntBuffer wide = shortInts(6, 6);
        GLSMQueries.glGetInteger(GL11.GL_CURRENT_COLOR, wide);
        for (int i = 0; i < 4; i++) {
            assertEquals(exact.get(i), wide.get(i), "wide element " + i + " answers");
        }
        assertEquals(SENTINEL, wide.get(4), "wide tail is untouched");
        assertEquals(SENTINEL, wide.get(5), "wide tail is untouched");
    }

    @Test
    void shortMatrixAndScalarBuffersCapTheSameWay() {
        IntBuffer exact = shortInts(16, 16);
        GLSMQueries.glGetInteger(GL11.GL_MODELVIEW_MATRIX, exact);
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "exact-width matrix query records no error");

        IntBuffer shortMatrix = shortInts(18, 3);
        GLSMQueries.glGetInteger(GL11.GL_MODELVIEW_MATRIX, shortMatrix);
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "short matrix query records no error");
        for (int i = 0; i < 3; i++) {
            assertEquals(exact.get(i), shortMatrix.get(i), "matrix prefix element " + i);
        }
        shortMatrix.limit(18);
        assertEquals(SENTINEL, shortMatrix.get(3), "matrix element past remaining is untouched");

        // A scalar legacy pname into an empty buffer writes nothing.
        IntBuffer empty = shortInts(2, 0);
        GLSMQueries.glGetInteger(GL11.GL_FOG_MODE, empty);
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "scalar query into an empty buffer records no error");
        empty.limit(2);
        assertEquals(SENTINEL, empty.get(0), "empty scalar buffer is untouched");
        assertEquals(SENTINEL, empty.get(1), "empty scalar buffer is untouched");
    }

    @Test
    void shortBooleanBufferTakesThePrefixThatFits() {
        ByteBuffer exact = shortBytes(4, 4);
        GLSMQueries.glGetBoolean(GL11.GL_CURRENT_COLOR, exact);
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "exact-width boolean colour query records no error");

        for (int remaining = 0; remaining < 4; remaining++) {
            ByteBuffer shortBuffer = shortBytes(6, remaining);
            GLSMQueries.glGetBoolean(GL11.GL_CURRENT_COLOR, shortBuffer);
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "short boolean query records no error, remaining=" + remaining);
            for (int i = 0; i < remaining; i++) {
                assertEquals(exact.get(i), shortBuffer.get(i),
                        "boolean prefix element " + i + ", remaining=" + remaining);
            }
            shortBuffer.limit(6);
            for (int i = remaining; i < 6; i++) {
                assertEquals((byte) 0x5E, shortBuffer.get(i),
                        "boolean element past remaining is untouched, remaining=" + remaining);
            }
        }
    }

    @Test
    void bypassAndCompileRoutesCapWithoutThrowing() {
        // The bypass tracker already capped; pin that it still does, so
        // the two cache modes agree that a short buffer cannot throw.
        GLStateManager.BYPASS_CACHE = true;
        IntBuffer bypassShort = shortInts(6, 2);
        GLSMQueries.glGetInteger(GL11.GL_CURRENT_COLOR, bypassShort);
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "bypass short query records no error");
        bypassShort.limit(6);
        assertEquals(SENTINEL, bypassShort.get(2), "bypass element past remaining is untouched");

        // A getter is an immediate query: inside GL_COMPILE the short
        // buffer still takes its prefix at once and records no error.
        GLStateManager.BYPASS_CACHE = false;
        DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
        IntBuffer compileShort = shortInts(6, 1);
        GLSMQueries.glGetInteger(GL11.GL_CURRENT_COLOR, compileShort);
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "short query inside compile records no error");
        compileShort.limit(6);
        assertEquals(SENTINEL, compileShort.get(1),
                "compile element past remaining is untouched");
        DisplayListManager.glEndList();
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "ending the list records no further error");
    }
}
