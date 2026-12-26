package org.soutalab.facet.vulkan.bindless;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongArrayList;

import java.util.function.LongSupplier;

import org.soutalab.facet.vulkan.QueuedFrameHolds;

/**
 * The timing half of deferred bindless slot release (S5-1): when a texture is destroyed, its
 * registration is detached from the {@link BindlessTextureTable} immediately - the GL name stops
 * resolving and can be reused - but the slot itself is only freed once the GPU completion value
 * the release was stamped with has passed, because a frame still in flight may sample it.
 *
 * <p>The stamp and the completion value are the renderer's frame currency (in the integrated
 * tree, Stage 2's {@code FrameTimeline}: releases are stamped with the value the current frame
 * will signal and drained against {@code completedValue()}). This class is deliberately
 * currency-agnostic - it compares opaque {@code long} values - so the discipline is testable
 * without a device and the integration only supplies the two numbers.
 *
 * <p>Threading: render thread only, like the table it drains into.
 *
 * <p>The two parallel ledgers are primitive fastutil lists: a defer is on the texture-destroy path
 * and a drain runs against frame completion, so the previous {@code ArrayList<Integer>} /
 * {@code ArrayList<Long>} pair paid two boxes per queued release and unboxed on every drain scan.
 */
public final class BindlessDeferredReleaseQueue {

    private final IntArrayList handles = new IntArrayList();
    private final LongArrayList retireAtValues = new LongArrayList();
    /** The newest frame queued for the worker at the release, or 0; its submission has no value to stamp yet. */
    private final LongArrayList queuedFrames = new LongArrayList();

    /**
     * Detaches {@code glId}'s registration from the table and queues its slot for release once
     * {@code completedValue} reaches {@code retireAtValue}. Unknown names queue nothing.
     *
     * @return whether a release was queued
     */
    public boolean defer(BindlessTextureTable table, int glId, long retireAtValue) {
        int handle = table.detachForDeferredRelease(glId);
        if (handle == BindlessTextureTable.INVALID_HANDLE) {
            return false;
        }
        this.handles.add(handle);
        this.retireAtValues.add(retireAtValue);
        this.queuedFrames.add(QueuedFrameHolds.newestOpen());
        return true;
    }

    /**
     * Queues a parked slot (see {@link BindlessTextureTable#park(int)}) for release on the same
     * terms. A handle the table refuses to detach (not a parked slot) queues nothing, so its
     * stamp can never complete a later legitimate detach of the same handle early.
     */
    void deferParked(BindlessTextureTable table, int parkedHandle, long retireAtValue) {
        if (!table.detachParked(parkedHandle)) {
            return;
        }
        this.handles.add(parkedHandle);
        this.retireAtValues.add(retireAtValue);
        this.queuedFrames.add(QueuedFrameHolds.newestOpen());
    }

    /**
     * Frees every queued slot whose retire value has passed, against the table that detached it.
     * Entries are scanned rather than assumed ordered: stamps are non-decreasing in practice
     * (one currency, issued in frame order), but a scan keeps a late low stamp from stranding
     * behind an early high one if a caller ever stamps out of order.
     *
     * @param newestValue the newest value handed out; stamps a release whose queued frames are recorded now
     * @return how many slots were freed
     */
    public int drain(BindlessTextureTable table, long completedValue, LongSupplier newestValue) {
        int freed = 0;
        for (int i = this.handles.size() - 1; i >= 0; i--) {
            long queuedFrame = this.queuedFrames.getLong(i);
            if (queuedFrame != 0L) {
                if (!QueuedFrameHolds.recorded(queuedFrame)) {
                    continue;
                }
                this.queuedFrames.set(i, 0L);
                this.retireAtValues.set(i, newestValue.getAsLong());
            }
            if (this.retireAtValues.getLong(i) <= completedValue) {
                if (table.completeDeferredRelease(this.handles.getInt(i))) {
                    freed++;
                }
                this.handles.removeInt(i);
                this.retireAtValues.removeLong(i);
                this.queuedFrames.removeLong(i);
            }
        }
        return freed;
    }

    /** Releases still waiting for their completion value. */
    public int pending() {
        return this.handles.size();
    }
}
