package org.soutalab.facet.vulkan.pack;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PackLoadProgressTest {
    private final Thread caller = Thread.currentThread();
    private final CountDownLatch updates = new CountDownLatch(2);
    private int restores;
    private final PackLoadProgress window = new PackLoadProgress() {
        public void update(String stage) {
            assertSame(caller, Thread.currentThread());
            assertEquals("Compiling", stage);
            updates.countDown();
        }

        public void restore() {
            assertSame(caller, Thread.currentThread());
            restores++;
        }
    };

    private void waitForUpdates() {
        assertNotSame(caller, Thread.currentThread());
        try {
            assertTrue(updates.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void pumpsUntilCompletionAndRestoresInterrupt() throws IOException {
        caller.interrupt();
        try {
            assertSame(this, PackLoadProgress.run(window, () -> "Compiling", () -> {
                waitForUpdates();
                return this;
            }));
            assertTrue(caller.isInterrupted());
            assertEquals(1, restores);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void restoresTitleAndPropagatesOriginalFailure() {
        IOException failure = new IOException();
        assertSame(failure, assertThrows(IOException.class, () ->
                PackLoadProgress.run(window, () -> "Compiling", () -> {
                    waitForUpdates();
                    throw failure;
                })));
        assertEquals(1, restores);
        IllegalArgumentException invalid = new IllegalArgumentException();
        assertSame(invalid, assertThrows(IllegalArgumentException.class, () ->
                PackLoadProgress.run(window, () -> "Compiling", () -> { throw invalid; })));
    }

    @Test
    void headlessLoadStaysInline() throws IOException {
        assertSame(caller, PackLoadProgress.run(null, null, Thread::currentThread));
    }
}
