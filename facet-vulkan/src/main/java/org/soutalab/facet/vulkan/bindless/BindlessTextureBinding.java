package org.soutalab.facet.vulkan.bindless;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import org.soutalab.facet.vulkan.VulkanContext;

import java.util.function.LongSupplier;

import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;

/**
 * The wired form of the bindless texture array (S5-1): one {@link BindlessTextureTable} plus
 * the {@link BindlessDescriptorArray} behind it, fed by the texture registry's lifecycle.
 *
 * <p>The registry calls {@link #onTextureRegistered(int, long, long)} when a mirror is created
 * or its image is replaced, and {@link #onTextureReleased(int)} when the mirror is destroyed.
 * Registration writes the descriptor slot in the same call; release only detaches the name and
 * queues the slot behind the frame currency (see {@link BindlessDeferredReleaseQueue}), because
 * an in-flight frame may still sample it. The frame loop calls {@link #advance(long)} with the
 * completion value to free matured slots.
 *
 * <p>A written slot is never rewritten while it is registered. The array is one update-after-bind
 * set, so a rewrite reaches every draw that names the slot and has not executed yet: the ones
 * recorded earlier this frame and the ones of the frame the GPU is still drawing. The game flips the
 * block atlas between two filters many times a frame, so a texture keeps two slots, one per
 * (view, sampler) pair, and a flip only changes which of them the name resolves to. Any other
 * change of handles takes a fresh slot and retires the old one behind the frame currency.
 *
 * <p>Absence is the fallback: {@link #create(VulkanContext, LongSupplier)} returns {@code null}
 * on a device without descriptor indexing ({@code textureArraySupported() == false}). Callers keep the
 * binding in a nullable field and skip every hook when it is null, which is exactly the
 * per-texture descriptor path the design prescribes for unsupported environments - the batcher
 * side of that fallback is per entry: the capture's array-index lookup answers -1 for every
 * texture while no binding exists, so every group is captured in the per-texture form and no
 * entry ever claims a texture rides in its record. A registration
 * that finds the table full returns {@link BindlessTextureTable#INVALID_HANDLE} and is counted
 * in {@link #overflowRegistrations()}; the draw for that texture takes the same per-texture
 * fallback.
 *
 * <p>Threading: the game thread and the frame worker both come here, through any texture lookup that
 * finds a changed sampler, so the table and its ledgers are used under this object's lock. Nothing
 * done under it waits for another thread: it reads the retire value and writes one descriptor.
 */
public final class BindlessTextureBinding {

    /** Writes one descriptor array slot; the seam that lets the binding be tested headlessly. */
    interface SlotWriter {
        void writeSlot(int slot, long imageView, long sampler);
    }

    private final BindlessTextureTable table;
    private final BindlessDeferredReleaseQueue releases = new BindlessDeferredReleaseQueue();
    private final BindlessDescriptorArray array;
    private final SlotWriter slotWriter;
    private final LongSupplier retireValueSource;
    /** The slot of a name's other (view, sampler) pair: same view, the sampler last flipped away from. */
    private final Int2IntOpenHashMap alternateByGlId = new Int2IntOpenHashMap();
    /** The pair each slot was written for, and the view in it. */
    private final long[] keyBySlot;
    private final long[] viewBySlot;
    private int overflowRegistrations;
    private int deadRegistrations;
    private int invalidRegistrations;

    // ------------------------------------------------------------------
    // Slot-content dump instrument (panel-background array-form defect,
    // OVERHAUL-RERERUN2-FINDINGS-SEPARATION-2026-11-27 section 1.6 point 1).
    // Enabled by -Dfacet.debug.bindlessSlotDump=<dir>; while enabled the
    // binding remembers, per slot, the (image, imageView, sampler) it last
    // wrote and keeps a bounded journal of register/release events, so the
    // registry can compare what a slot references against the owning
    // texture's current mirror. All arrays stay unallocated while disabled.
    // ------------------------------------------------------------------

    /** Whether the slot dump instrument is armed (read once, like every other debug gate). */
    static final boolean SLOT_DUMP_ENABLED =
            System.getProperty("facet.debug.bindlessSlotDump") != null;

    private final long[] writtenImages;
    private final long[] writtenViews;
    private final long[] writtenSamplers;
    private final int[] writtenGlIds;
    private final java.util.ArrayList<String> slotJournal;
    private int slotJournalSeq;

    /**
     * @param array             the descriptor array behind the table, or {@code null} in tests
     * @param slotWriter        where slot writes go (the array in production)
     * @param retireValueSource the frame currency's newest allocated value - the value the most
     *                          recently submitted frame will signal, <em>not</em> the completed
     *                          value; releases are stamped with it so a slot is freed only after
     *                          every frame that could sample it has completed
     */
    BindlessTextureBinding(BindlessDescriptorArray array, SlotWriter slotWriter,
                           LongSupplier retireValueSource) {
        this(array, slotWriter, retireValueSource,
                array == null ? BindlessTextureTable.CAPACITY : array.capacity());
    }

    BindlessTextureBinding(BindlessDescriptorArray array, SlotWriter slotWriter,
                           LongSupplier retireValueSource, int capacity) {
        if (slotWriter == null) {
            throw new NullPointerException("slotWriter");
        }
        if (retireValueSource == null) {
            throw new NullPointerException("retireValueSource");
        }
        this.table = new BindlessTextureTable(capacity);
        this.alternateByGlId.defaultReturnValue(BindlessTextureTable.INVALID_HANDLE);
        this.keyBySlot = new long[capacity];
        this.viewBySlot = new long[capacity];
        this.array = array;
        this.slotWriter = slotWriter;
        this.retireValueSource = retireValueSource;
        if (SLOT_DUMP_ENABLED) {
            this.writtenImages = new long[capacity];
            this.writtenViews = new long[capacity];
            this.writtenSamplers = new long[capacity];
            this.writtenGlIds = new int[capacity];
            java.util.Arrays.fill(this.writtenGlIds, -1);
            this.slotJournal = new java.util.ArrayList<String>();
        } else {
            this.writtenImages = null;
            this.writtenViews = null;
            this.writtenSamplers = null;
            this.writtenGlIds = null;
            this.slotJournal = null;
        }
    }

    public BindlessTextureBinding(BindlessDescriptorArray array, LongSupplier retireValueSource) {
        this(array, array::writeSlot, retireValueSource);
    }

    /**
     * Builds the binding for a device, or returns {@code null} when bindless is unavailable -
     * the caller then runs the per-texture fallback: with no binding the
     * capture's index lookup answers -1 for every texture, so no captured entry claims a
     * texture in its record and fused draws never span textures on the per-texture form.
     */
    public static BindlessTextureBinding create(VulkanContext context,
                                                LongSupplier retireValueSource) {
        if (context == null || !context.textureArraySupported()) {
            return null;
        }
        int capacity = context.bindlessCapabilities().effectiveCapacity();
        if (capacity <= 0) {
            return null;
        }
        return new BindlessTextureBinding(new BindlessDescriptorArray(context, capacity), retireValueSource);
    }

    public int capacity() {
        return this.table.capacity();
    }

    /**
     * Registers a texture's current image, or moves the name to another slot when the image or
     * sampler behind an existing registration was replaced.
     *
     * @return the registration handle, or {@link BindlessTextureTable#INVALID_HANDLE} when the
     *         table is full - the caller then keeps that texture on the per-texture path
     */
    public int onTextureRegistered(int glId, long imageView, long sampler) {
        return onTextureRegistered(glId, imageView, sampler, 0L);
    }

    /** The same registration with the handles themselves as the pair's identity. */
    public int onTextureRegistered(int glId, long imageView, long sampler, long image) {
        return onTextureRegistered(glId, imageView, sampler, image, imageView * 31L ^ sampler);
    }

    /**
     * The same registration, with the image behind the view named as well. The image handle is
     * not used by the binding itself; the slot dump instrument records it so a slot's content can
     * be compared against the owning texture's current image (see the instrument note above).
     * <p>
     * A registration naming a released view or sampler (either handle zero) is refused and
     * counted in {@link #deadRegistrations()}: nothing is written and no name is registered,
     * and a refused rewrite of a standing registration leaves its slot untouched and returns
     * its handle. A negative name is refused the same way and counted in
     * {@link #invalidRegistrations()}: GL names are unsigned, and a negative registration's
     * slot could never resolve (the table's free-slot sentinel is -1), so writing it would
     * reach the descriptor array as {@code writeSlot(-1, ...)}.
     *
     * @param key the pair's identity ({@code VulkanGlTexture.key()}): equal keys name the same live
     *            view and sampler, which equal handles alone do not once a driver reuses one
     */
    public synchronized int onTextureRegistered(int glId, long imageView, long sampler, long image, long key) {
        if (glId < 0) {
            this.invalidRegistrations++;
            return BindlessTextureTable.INVALID_HANDLE;
        }
        int existing = this.table.handleOf(glId);
        if (imageView == VK_NULL_HANDLE || sampler == VK_NULL_HANDLE) {
            // The freed-image guard (audit row X8): a registration whose view or sampler has
            // already been released must not reach the descriptor array - the array would name
            // a destroyed handle, and a draw sampling the slot faults the device (the rc.4
            // RADV GPUVM case). Registrations are refused and counted instead: a new name
            // stays unregistered, so its draws take the per-texture fallback, and a rewrite
            // refusal leaves the slot's standing handles untouched.
            this.deadRegistrations++;
            return existing;
        }
        boolean registered = existing != BindlessTextureTable.INVALID_HANDLE;
        if (registered && this.keyBySlot[this.table.slotOf(existing)] == key) {
            return existing;
        }
        int alternate = this.alternateByGlId.get(glId);
        if (alternate != BindlessTextureTable.INVALID_HANDLE
                && this.keyBySlot[this.table.slotOf(alternate)] == key) {
            int parked = this.table.park(glId);
            this.table.resume(alternate);
            if (parked != BindlessTextureTable.INVALID_HANDLE) {
                this.alternateByGlId.put(glId, parked);
            } else {
                this.alternateByGlId.remove(glId);
            }
            return alternate;
        }
        if (registered) {
            retireAlternate(glId);
            boolean sameView = this.viewBySlot[this.table.slotOf(existing)] == imageView;
            this.alternateByGlId.put(glId, this.table.park(glId));
            if (!sameView) {
                // The image was replaced: nothing flips back to the old view.
                retireAlternate(glId);
            }
        }
        int handle = this.table.register(glId);
        if (handle == BindlessTextureTable.INVALID_HANDLE) {
            this.overflowRegistrations++;
            return handle;
        }
        int slot = this.table.slotOf(handle);
        this.slotWriter.writeSlot(slot, imageView, sampler);
        this.keyBySlot[slot] = key;
        this.viewBySlot[slot] = imageView;
        recordSlotWrite(glId, slot, imageView, sampler, image, registered);
        return handle;
    }

    private void retireAlternate(int glId) {
        int alternate = this.alternateByGlId.remove(glId);
        if (alternate != BindlessTextureTable.INVALID_HANDLE) {
            this.releases.deferParked(this.table, alternate, this.retireValueSource.getAsLong());
        }
    }

    /**
     * {@return the slot holding exactly this (view, sampler) pair of a texture, or -1}. A draw queued
     * before a filter flip asks for the pair it was offered under, not the one now current.
     */
    public synchronized int slotForKey(int glId, long key) {
        int current = this.table.slotOf(this.table.handleOf(glId));
        if (current >= 0 && this.keyBySlot[current] == key) {
            return current;
        }
        int alternate = this.table.slotOf(this.alternateByGlId.get(glId));
        return alternate >= 0 && this.keyBySlot[alternate] == key ? alternate : -1;
    }

    /** Ends a texture's registration; the slot itself is freed by {@link #advance(long)}. */
    public synchronized void onTextureReleased(int glId) {
        if (SLOT_DUMP_ENABLED) {
            journal("release gl=" + glId + " handle=" + this.table.handleOf(glId));
        }
        this.releases.defer(this.table, glId, this.retireValueSource.getAsLong());
        retireAlternate(glId);
    }

    private void recordSlotWrite(int glId, int slot, long imageView, long sampler, long image,
                                 boolean rewrite) {
        if (!SLOT_DUMP_ENABLED || slot < 0) {
            return;
        }
        this.writtenImages[slot] = image;
        this.writtenViews[slot] = imageView;
        this.writtenSamplers[slot] = sampler;
        this.writtenGlIds[slot] = glId;
        journal((rewrite ? "rewrite" : "register") + " gl=" + glId + " slot=" + slot
                + " view=" + imageView + " image=" + image + " sampler=" + sampler);
    }

    private void journal(String event) {
        if (this.slotJournal == null) {
            return;
        }
        if (this.slotJournal.size() >= 8192) {
            this.slotJournal.remove(0);
        }
        this.slotJournal.add("#" + (this.slotJournalSeq++) + " " + event);
    }

    /** The image handle last written into a slot (slot dump instrument; 0 while disabled). */
    public long writtenImageAt(int slot) {
        return this.writtenImages == null ? 0L : this.writtenImages[slot];
    }

    /** The image view last written into a slot (slot dump instrument; 0 while disabled). */
    public long writtenViewAt(int slot) {
        return this.writtenViews == null ? 0L : this.writtenViews[slot];
    }

    /** The sampler last written into a slot (slot dump instrument; 0 while disabled). */
    public long writtenSamplerAt(int slot) {
        return this.writtenSamplers == null ? 0L : this.writtenSamplers[slot];
    }

    /** The GL name the slot was last written for (slot dump instrument; -1 while disabled). */
    public int writtenGlIdAt(int slot) {
        return this.writtenGlIds == null ? -1 : this.writtenGlIds[slot];
    }

    /** A snapshot of the register/release journal (slot dump instrument; empty while disabled). */
    public synchronized java.util.List<String> slotJournal() {
        return this.slotJournal == null
                ? java.util.Collections.<String>emptyList()
                : new java.util.ArrayList<String>(this.slotJournal);
    }

    /**
     * Frees the queued slots whose retire value has passed.
     *
     * @return how many slots were freed
     */
    public synchronized int advance(long completedValue) {
        return this.releases.drain(this.table, completedValue);
    }

    /** The current handle for a GL texture name, or {@link BindlessTextureTable#INVALID_HANDLE}. */
    public synchronized int handleOf(int glId) {
        return this.table.handleOf(glId);
    }

    /** The slot a handle refers to, or -1 when the handle is stale, invalid or detached. */
    public synchronized int slotOf(int handle) {
        return this.table.slotOf(handle);
    }

    /** Live registrations (detached slots awaiting completion are not counted). */
    public synchronized int registeredCount() {
        return this.table.size();
    }

    /** Slots detached but not yet freed, waiting on the completion value. */
    public synchronized int pendingReleases() {
        return this.releases.pending();
    }

    /** Registrations refused because the 4096-slot table was full. */
    public synchronized int overflowRegistrations() {
        return this.overflowRegistrations;
    }

    /** Registrations refused because the view or sampler was already released (row X8). */
    public synchronized int deadRegistrations() {
        return this.deadRegistrations;
    }

    /** Registrations refused because the GL texture name was negative. */
    public synchronized int invalidRegistrations() {
        return this.invalidRegistrations;
    }

    public long descriptorSet() {
        return this.array == null ? VK_NULL_HANDLE : this.array.descriptorSet();
    }

    public long descriptorSetLayout() {
        return this.array == null ? VK_NULL_HANDLE : this.array.descriptorSetLayout();
    }

    public void delete() {
        if (this.array != null) {
            this.array.delete();
        }
    }
}
