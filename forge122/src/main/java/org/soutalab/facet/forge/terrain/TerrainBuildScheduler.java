package org.soutalab.facet.forge.terrain;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * The asynchronous build scheduler of the zero-based terrain lane (design section 2.4's thread
 * split): meshing runs on a platform-thread pool sized {@code cores - 2} (minimum 2) - the
 * mesher's SWAR passes and the snapshot fills are CPU work that must never park a virtual
 * thread's carrier - while cache and texture I/O runs on virtual threads, where blocking is
 * free.
 * <p>
 * Each platform worker owns one {@link SectionMesher} (thread-local scratch, no sharing), and
 * {@link MeshBuffers} circulate through a small pool: a build checks one out, the future's
 * consumer copies the geometry out and returns it through {@link #releaseBuffers}. Once the
 * pool is warm a build allocates nothing. The caller fills the snapshot (on whichever thread
 * owns the world read) and hands it over; the caller must not touch the snapshot until the
 * future completes.
 * <p>
 * Snapshots circulate through a pool of their own ({@link #acquireSnapshot} /
 * {@link #releaseSnapshot}): one snapshot is ~87.5 KB of arrays, and the driver used to
 * allocate a fresh one per build on the render thread. The caller returns a snapshot by
 * registering the release on the build future's completion, which fires on success, failure
 * and cancellation alike. The render-light rule also runs here, at the head of each build:
 * it is pure snapshot-array work, so it belongs on the worker, not in the render thread's
 * fill (S2-b-perf CPU-3, discharging D-V040-5).
 */
public final class TerrainBuildScheduler implements AutoCloseable {
    private final ExecutorService meshPool;
    private final ExecutorService ioPool;
    private final ThreadLocal<SectionMesher> meshers = ThreadLocal.withInitial(SectionMesher::new);
    private final java.util.concurrent.ConcurrentLinkedQueue<MeshBuffers> bufferPool =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final java.util.concurrent.ConcurrentLinkedQueue<WorldSectionSnapshot> snapshotPool =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final AtomicInteger pooledBuffers = new AtomicInteger();
    private final AtomicInteger pooledSnapshots = new AtomicInteger();
    private final int maxPooledBuffers;
    private final int maxPooledSnapshots;
    private final java.util.concurrent.ConcurrentLinkedQueue<RawSectionNeighborhood> rawPool =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final ThreadLocal<byte[][]> lightRuleScratch = ThreadLocal.withInitial(() ->
            new byte[][]{new byte[WorldSectionSnapshot.VOLUME], new byte[WorldSectionSnapshot.VOLUME]});
    private final int meshThreads;

    public TerrainBuildScheduler() {
        this(Math.max(2, Runtime.getRuntime().availableProcessors() - 2));
    }

    public TerrainBuildScheduler(int meshThreads) {
        if (meshThreads < 1) {
            throw new IllegalArgumentException("the mesher pool keeps at least 1 thread: " + meshThreads);
        }
        this.meshThreads = meshThreads;
        this.maxPooledBuffers = Math.max(4, meshThreads * 2);
        this.maxPooledSnapshots = Math.max(8, meshThreads * 4);

        this.meshPool = Executors.newFixedThreadPool(meshThreads, platformFactory("facet-terrain-mesh"));
        this.ioPool = Executors.newThreadPerTaskExecutor(virtualFactory("facet-terrain-io"));
    }

    private static ThreadFactory platformFactory(String prefix) {
        AtomicInteger next = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + "-" + next.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    private static ThreadFactory virtualFactory(String prefix) {
        AtomicInteger next = new AtomicInteger();
        return runnable -> Thread.ofVirtual()
                .name(prefix + "-" + next.incrementAndGet())
                .unstarted(runnable);
    }

    public int meshThreads() {
        return meshThreads;
    }

    /**
     * Checks a snapshot out of the pool (allocating only while the pool is cold). The caller
     * fills it and hands it to {@link #build}; see the class doc for how it comes back.
     */
    public WorldSectionSnapshot acquireSnapshot() {
        WorldSectionSnapshot snapshot = snapshotPool.poll();
        if (snapshot != null) {
            pooledSnapshots.decrementAndGet();
            return snapshot;
        }
        return new WorldSectionSnapshot();
    }

    /** Returns a snapshot to the pool, bounded by {@link #maxPooledSnapshots} so bursts cannot pin unbounded heap. */
    public void releaseSnapshot(WorldSectionSnapshot snapshot) {
        if (snapshot != null && pooledSnapshots.incrementAndGet() <= maxPooledSnapshots) {
            snapshotPool.offer(snapshot);
        } else if (snapshot != null) {
            pooledSnapshots.decrementAndGet();
        }
    }

    RawSectionNeighborhood acquireRawNeighborhood() {
        RawSectionNeighborhood raw = rawPool.poll();
        return raw != null ? raw : new RawSectionNeighborhood();
    }

    void releaseRawNeighborhood(RawSectionNeighborhood raw) {
        if (raw != null) {
            rawPool.offer(raw);
        }
    }

    /**
     * Meshes one filled snapshot on the platform pool. The future's {@link MeshBuffers} are
     * checked out of the pool: the consumer copies the geometry out (the store does, on the
     * render thread) and returns them through {@link #releaseBuffers}. The snapshot's
     * render-light rule is applied first, on the worker, over thread-local scratch.
     * <p>
     * The checkout carries the same completion guarantee the snapshot side has always
     * had: on success the buffers travel with the future, on failure they return here,
     * and on cancellation they return at whichever seat refuses them - a build cancelled
     * while queued checks nothing out, and a build cancelled while meshing returns its
     * buffers when its late completion is refused (F-7). No path strands a checked-out
     * {@link MeshBuffers} outside the pool.
     */
    public CompletableFuture<MeshBuffers> build(WorldSectionSnapshot snapshot, BlockFaceData data,
                                                MesherOptions options) {
        return build(snapshot, data, options, null);
    }

    public CompletableFuture<MeshBuffers> build(WorldSectionSnapshot snapshot, BlockFaceData data,
                                                MesherOptions options, Runnable preMesh) {
        CompletableFuture<MeshBuffers> future = new CompletableFuture<>();
        meshPool.execute(() -> {
            if (future.isCancelled()) {
                // Cancelled while queued: nothing is checked out, nothing to return.
                return;
            }
            MeshBuffers out = bufferPool.poll();
            if (out != null) {
                pooledBuffers.decrementAndGet();
            } else {
                out = new MeshBuffers();
            }
            try {
                if (preMesh != null) {
                    preMesh.run();
                }
                byte[][] scratch = lightRuleScratch.get();
                snapshot.applyRenderLightRule(scratch[0], scratch[1]);
                meshers.get().mesh(snapshot, data, options, out);
                out.prepareFaceBuckets();
                out.prepareTranslucentMeta();
            } catch (RuntimeException | Error failure) {
                // A build that throws after the checkout returns its buffers here
                // (BH7-2): the future completes exceptionally and the drain has no
                // handle on them, so without this they leaked out of the pool on
                // every failed build. Reuse is safe: mesh() resets the counts
                // before writing anything, and consumers read only a successful
                // build's counts. Neither callee declares a checked exception, so
                // RuntimeException | Error covers every way this can throw.
                releaseBuffers(out);
                future.completeExceptionally(failure);
                return;
            }
            if (!future.complete(out)) {
                // Cancelled while meshing (F-7): the future refuses the buffers, so
                // they return to the pool here instead of being dropped with the
                // refused completion.
                releaseBuffers(out);
            }
        });
        return future;
    }

    /** Returns buffers to the pool after the consumer has copied the geometry out, bounded by {@link #maxPooledBuffers}. */
    public void releaseBuffers(MeshBuffers buffers) {
        if (buffers != null) {
            buffers.clearTranslucentMeta();
            if (pooledBuffers.incrementAndGet() <= maxPooledBuffers) {
                bufferPool.offer(buffers);
            } else {
                pooledBuffers.decrementAndGet();
            }
        }
    }

    /** Runs cache/texture I/O on the virtual-thread executor (blocking is free there). */
    public <T> CompletableFuture<T> io(Supplier<T> task) {
        return CompletableFuture.supplyAsync(task, ioPool);
    }

    public ExecutorService ioExecutor() {
        return ioPool;
    }

    public ExecutorService meshExecutor() {
        return meshPool;
    }

    @Override
    public void close() {
        meshPool.shutdown();
        ioPool.shutdown();
    }
}
