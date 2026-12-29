package org.soutalab.facet.glcompat.debug;

import java.util.Objects;

import org.lwjgl.opengl.GL32;
import org.soutalab.facet.glcompat.GlCapabilities;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.glcompat.hooks.GpuCheckpointType;
import org.soutalab.facet.glcompat.hooks.GpuCommandRecorder;

import static org.soutalab.facet.glcompat.hooks.GpuCheckpointType.*;

/** Tracks asynchronous completion of selected GL commands using bounded, thread-owned storage. */
public final class GpuCheckpointTracker {
    static final int CHECKPOINT_CAPACITY = 64;
    static final int CONTEXT_CAPACITY = 4;
    static final long OVERFLOW_CHECKPOINT_ID = -1L;
    private static final ThreadLocal<State> LOCAL = ThreadLocal.withInitial(State::new);

    private GpuCheckpointTracker() {}

    /** Retires ready checkpoints in order, then queues a fence for the current command if space allows. */
    public static void checkpoint(GpuCommandRecorder recorder, int commandCode) {
        LOCAL.get().checkpoint(recorder, commandCode, GlCapabilities.EMULATED_GL33, NativeSync.INSTANCE);
    }

    static final class State {
        private final FenceQueue[] queues = new FenceQueue[CONTEXT_CAPACITY];
        private long nextId;
        private boolean contextOverflow;

        State() {
            for (int i = 0; i < queues.length; i++) {
                queues[i] = new FenceQueue();
            }
        }

        void checkpoint(GpuCommandRecorder recorder, int commandCode, Object context, GpuSyncOperations sync) {
            Objects.requireNonNull(recorder, "recorder");
            boolean emit = recorder != GpuCommandRecorder.NO_OP;
            FenceQueue queue = queueFor(context);
            if (queue == null) {
                if (!contextOverflow) {
                    contextOverflow = true;
                    if (emit) recorder.checkpoint(OVERFLOW, OVERFLOW_CHECKPOINT_ID, commandCode);
                }
                return;
            }

            queue.retire(sync, recorder, emit);
            if (queue.size == CHECKPOINT_CAPACITY) {
                if (!queue.overflow) {
                    queue.overflow = true;
                    if (emit) recorder.checkpoint(OVERFLOW, OVERFLOW_CHECKPOINT_ID, commandCode);
                }
                return;
            }

            long id = nextId++;
            if (emit) recorder.checkpoint(FENCE_CALL_BEGIN, id, commandCode);
            long handle = sync.fence();
            if (emit) recorder.checkpoint(FENCE_CALL_RETURNED, id, commandCode);
            if (handle == 0L) {
                if (emit) recorder.checkpoint(FAILED, id, commandCode);
                return;
            }
            queue.append(handle, id, commandCode);
            if (emit) recorder.checkpoint(ISSUED, id, commandCode);
        }

        private FenceQueue queueFor(Object context) {
            FenceQueue reusable = null;
            for (FenceQueue queue : queues) {
                if (queue.owner == context) {
                    return queue;
                }
                if (reusable == null && (queue.owner == null || queue.size == 0)) {
                    reusable = queue;
                }
            }
            if (reusable != null) {
                reusable.owner = context;
                reusable.head = 0;
                reusable.overflow = false;
                contextOverflow = false;
            }
            return reusable;
        }
    }

    private static final class FenceQueue {
        private final long[] handles = new long[CHECKPOINT_CAPACITY];
        private final long[] ids = new long[CHECKPOINT_CAPACITY];
        private final int[] commands = new int[CHECKPOINT_CAPACITY];
        private Object owner;
        private int head;
        private int size;
        private boolean overflow;

        private void append(long handle, long id, int command) {
            int tail = (head + size) % CHECKPOINT_CAPACITY;
            handles[tail] = handle;
            ids[tail] = id;
            commands[tail] = command;
            size++;
        }

        private void retire(GpuSyncOperations sync, GpuCommandRecorder recorder, boolean emit) {
            int slot = head;
            int remaining = size;
            while (remaining != 0) {
                long handle = handles[slot];
                long id = ids[slot];
                int command = commands[slot];
                if (emit) recorder.checkpoint(WAIT_CALL_BEGIN, id, command);
                GpuSyncStatus status = sync.poll(handle);
                if (emit) recorder.checkpoint(status.waitEvent, id, command);
                if (status == GpuSyncStatus.PENDING) {
                    break;
                }

                if (emit) recorder.checkpoint(DELETE_CALL_BEGIN, id, command);
                sync.delete(handle);
                if (emit) {
                    recorder.checkpoint(DELETE_CALL_RETURNED, id, command);
                    recorder.checkpoint(status == GpuSyncStatus.COMPLETED ? COMPLETED : FAILED, id, command);
                }
                slot = (slot + 1) % CHECKPOINT_CAPACITY;
                remaining--;
            }
            head = slot;
            size = remaining;
            if (size < CHECKPOINT_CAPACITY) {
                overflow = false;
            }
        }
    }

    /** Adapter for the three fence operations used by the queue. */
    interface GpuSyncOperations {
        long fence();
        GpuSyncStatus poll(long sync);
        void delete(long sync);
    }

    enum GpuSyncStatus {
        PENDING(WAIT_CALL_PENDING),
        COMPLETED(WAIT_CALL_COMPLETED),
        FAILED(WAIT_CALL_FAILED);

        private final GpuCheckpointType waitEvent;

        GpuSyncStatus(GpuCheckpointType waitEvent) {
            this.waitEvent = waitEvent;
        }
    }

    private enum NativeSync implements GpuSyncOperations {
        INSTANCE;

        @Override
        public long fence() {
            return DirectGlExecutor.EXECUTOR.fenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        }

        @Override
        public GpuSyncStatus poll(long sync) {
            int result = DirectGlExecutor.EXECUTOR.clientWaitSync(sync, 0, 0L);
            return switch (result) {
                case GL32.GL_ALREADY_SIGNALED, GL32.GL_CONDITION_SATISFIED -> GpuSyncStatus.COMPLETED;
                case GL32.GL_TIMEOUT_EXPIRED -> GpuSyncStatus.PENDING;
                case GL32.GL_WAIT_FAILED -> GpuSyncStatus.FAILED;
                default -> throw new IllegalStateException("Unexpected glClientWaitSync result: " + result);
            };
        }

        @Override
        public void delete(long sync) {
            DirectGlExecutor.EXECUTOR.deleteSync(sync);
        }
    }
}
