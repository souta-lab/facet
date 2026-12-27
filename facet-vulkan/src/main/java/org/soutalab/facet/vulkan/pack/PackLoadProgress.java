package org.soutalab.facet.vulkan.pack;

import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** Window operations stay on the caller. The pack archive must outlive the worker. */
public interface PackLoadProgress {
    void update(String stage);
    void restore();

    interface Load<T> {
        T run() throws IOException;
    }

    static <T> T run(PackLoadProgress window, Supplier<String> stage, Load<T> load) throws IOException {
        if (window == null) return load.run();

        FutureTask<T> task = new FutureTask<>(load::run);
        new Thread(task, "Facet shader pack loader").start();
        boolean interrupted = false;
        boolean displayed = false;
        try {
            while (true) {
                try {
                    return task.get(100, TimeUnit.MILLISECONDS);
                } catch (TimeoutException pending) {
                    displayed = true;
                    window.update(stage.get());
                } catch (InterruptedException retry) {
                    interrupted = true;
                } catch (ExecutionException failed) {
                    Throwable cause = failed.getCause();
                    if (cause instanceof IOException io) throw io;
                    if (cause instanceof RuntimeException runtime) throw runtime;
                    if (cause instanceof Error error) throw error;
                    throw new IllegalStateException(cause);
                }
            }
        } finally {
            // An event callback can throw before compilation finishes.
            while (!task.isDone()) {
                try {
                    task.get();
                } catch (InterruptedException retry) {
                    interrupted = true;
                } catch (ExecutionException finished) {
                    break;
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
            if (displayed) window.restore();
        }
    }
}
