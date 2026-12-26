package org.soutalab.facet.vulkan.bindless;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;

/**
 * Slot bookkeeping for the one global bindless texture array (new-architecture design
 * section 2.2: a fixed 4096-entry {@code COMBINED_IMAGE_SAMPLER} array that draws index into
 * instead of rebinding). This class owns only the arithmetic - which GL texture name owns which
 * slot, and whether a handle handed out earlier is still the current registration - while
 * {@link BindlessDescriptorArray} owns the Vulkan objects behind the slots.
 *
 * <p>A registration returns a handle packing the slot with a generation counter
 * ({@code generation << 12 | slot}). When a texture is released its slot goes back on the free
 * list and the next registration of that slot bumps the generation, so a stale handle held by a
 * queued draw is detectable instead of silently sampling whatever texture reused the slot.
 *
 * <p>Releases on the render path are deferred (S5-1): a slot whose texture was destroyed may
 * still be sampled by an in-flight frame, so {@link #detachForDeferredRelease(int)} ends the
 * registration (the name stops resolving and can be registered afresh into a different slot)
 * while keeping the slot itself out of the free list until
 * {@link #completeDeferredRelease(int)} runs once the GPU completion value that retires it has
 * passed. {@link BindlessDeferredReleaseQueue} owns the timing; this class owns the state.
 *
 * <p>Threading: render thread only, like the registry it complements.
 */
public final class BindlessTextureTable {

    /** Fixed array length from the design; also the slot field's width in a handle. */
    public static final int CAPACITY = 4096;

    private static final int SLOT_BITS = 12;
    private static final int SLOT_MASK = CAPACITY - 1;

    public static final int INVALID_HANDLE = -1;

    private final int capacity;
    private final Int2IntOpenHashMap slotByGlId = new Int2IntOpenHashMap();
    private final int[] glIdBySlot;
    private final int[] generationBySlot;
    private final boolean[] retiringBySlot;
    private final int[] freeSlots;
    private int freeTop;
    private int size;
    private int retiring;

    public BindlessTextureTable() {
        this(CAPACITY);
    }

    /**
     * Creates a table capped at {@code capacity} slots (between 1 and {@link #CAPACITY}), for
     * devices whose update-after-bind descriptor ceiling sits below 4096 (Tier 1 capped bindless).
     * Handle bit packing keeps the fixed {@link #SLOT_BITS} layout so generation arithmetic is
     * unchanged across tiers.
     */
    public BindlessTextureTable(int capacity) {
        if (capacity <= 0 || capacity > CAPACITY) {
            throw new IllegalArgumentException("capacity " + capacity + " out of [1, " + CAPACITY + "]");
        }
        this.capacity = capacity;
        this.glIdBySlot = new int[capacity];
        this.generationBySlot = new int[capacity];
        this.retiringBySlot = new boolean[capacity];
        this.freeSlots = new int[capacity];
        this.slotByGlId.defaultReturnValue(-1);
        // Fill the free list so slot 0 is handed out first.
        for (int slot = capacity - 1; slot >= 0; slot--) {
            this.freeSlots[this.freeTop++] = slot;
            this.glIdBySlot[slot] = -1;
        }
    }

    public int capacity() {
        return this.capacity;
    }

    /**
     * Registers a GL texture name, returning its handle. Registering the same name twice returns
     * the existing handle. Returns {@link #INVALID_HANDLE} when the table is full, and for a
     * negative name: GL names are unsigned and -1 is this table's free-slot sentinel, so a
     * negative registration could never resolve through {@link #slotOf(int)} and must not
     * consume a slot.
     */
    public int register(int glId) {
        if (glId < 0) {
            return INVALID_HANDLE;
        }
        int existing = this.slotByGlId.get(glId);
        if (existing >= 0) {
            return handle(existing);
        }
        if (this.freeTop == 0) {
            return INVALID_HANDLE;
        }
        int slot = this.freeSlots[--this.freeTop];
        this.glIdBySlot[slot] = glId;
        this.generationBySlot[slot]++;
        this.slotByGlId.put(glId, slot);
        this.size++;
        return handle(slot);
    }

    /** Releases the registration for a GL texture name; unknown names are ignored. */
    public void release(int glId) {
        int slot = this.slotByGlId.remove(glId);
        if (slot < 0) {
            return;
        }
        this.glIdBySlot[slot] = -1;
        this.freeSlots[this.freeTop++] = slot;
        this.size--;
    }

    /**
     * Ends the registration for a GL texture name without freeing its slot: the name stops
     * resolving (and may be registered again, into a different slot), but the slot stays out of
     * the free list - and its descriptor entry untouched - until
     * {@link #completeDeferredRelease(int)} is called with the returned handle. This is the only
     * release the render path may use for a texture whose image is being destroyed, because an
     * in-flight frame may still sample the slot.
     *
     * @return the detached registration's handle, or {@link #INVALID_HANDLE} when the name was
     *         not registered
     */
    public int detachForDeferredRelease(int glId) {
        int slot = this.slotByGlId.remove(glId);
        if (slot < 0) {
            return INVALID_HANDLE;
        }
        this.retiringBySlot[slot] = true;
        this.retiring++;
        this.size--;
        return handle(slot);
    }

    /**
     * Ends the name's resolution to its slot while keeping the slot registered: the returned handle
     * stays valid and the descriptor entry untouched, so {@link #resume(int)} can make it the name's
     * slot again without a write. A name has at most one resolving slot; the caller owns the parked
     * handle and ends it with {@link #detachParked(int)}.
     *
     * @return the parked handle, or {@link #INVALID_HANDLE} when the name was not registered
     */
    int park(int glId) {
        int slot = this.slotByGlId.remove(glId);
        if (slot < 0) {
            return INVALID_HANDLE;
        }
        this.size--;
        return handle(slot);
    }

    /**
     * Makes a parked slot the one its name resolves to. A handle that does not name a parked
     * slot (invalid, stale, retiring, or still resolving), or whose name already resolves to
     * another slot, is refused and changes nothing: resuming over a resolving name would orphan
     * that slot's registration, and resuming a resolving handle would count it twice.
     *
     * @return whether the parked slot became the name's resolving slot
     */
    boolean resume(int parkedHandle) {
        int slot = parkedSlot(parkedHandle);
        if (slot < 0 || this.slotByGlId.get(this.glIdBySlot[slot]) >= 0) {
            return false;
        }
        this.slotByGlId.put(this.glIdBySlot[slot], slot);
        this.size++;
        return true;
    }

    /**
     * Detaches a parked slot for deferred release, as {@link #detachForDeferredRelease(int)}
     * does a name's. A handle that does not name a parked slot is refused and changes nothing:
     * detaching a still-resolving handle would leave its name mapped to a retiring slot that
     * {@link #slotOf(int)} no longer resolves and {@link #register(int)} would keep handing
     * back, and detaching twice would count one retiring slot twice.
     *
     * @return whether the parked slot was detached
     */
    boolean detachParked(int parkedHandle) {
        int slot = parkedSlot(parkedHandle);
        if (slot < 0) {
            return false;
        }
        this.retiringBySlot[slot] = true;
        this.retiring++;
        return true;
    }

    /** The slot a parked handle names, or -1 when it names no parked slot. */
    private int parkedSlot(int parkedHandle) {
        int slot = slotOf(parkedHandle);
        if (slot < 0 || this.slotByGlId.get(this.glIdBySlot[slot]) == slot) {
            return -1;
        }
        return slot;
    }

    /**
     * Frees a slot detached by {@link #detachForDeferredRelease(int)} once the caller knows the
     * GPU is done with it. A handle whose generation no longer matches (the slot was already
     * completed and reused) or that names a live registration completes nothing.
     *
     * @return whether a slot was freed
     */
    public boolean completeDeferredRelease(int handle) {
        if (handle < 0) {
            return false;
        }
        int slot = handle & SLOT_MASK;
        if (slot >= this.capacity
                || !this.retiringBySlot[slot]
                || this.generationBySlot[slot] != (handle >>> SLOT_BITS)) {
            return false;
        }
        this.retiringBySlot[slot] = false;
        this.retiring--;
        this.glIdBySlot[slot] = -1;
        this.freeSlots[this.freeTop++] = slot;
        return true;
    }

    /** Slots detached for deferred release whose completion has not been applied yet. */
    public int retiringCount() {
        return this.retiring;
    }

    /** The slot a handle refers to, or -1 when the handle is stale or invalid. */
    public int slotOf(int handle) {
        if (handle < 0) {
            return -1;
        }
        int slot = handle & SLOT_MASK;
        boolean current = slot < this.capacity
                && this.glIdBySlot[slot] >= 0
                && !this.retiringBySlot[slot]
                && this.generationBySlot[slot] == (handle >>> SLOT_BITS);
        return current ? slot : -1;
    }

    /** The current handle for a GL texture name, or {@link #INVALID_HANDLE}. */
    public int handleOf(int glId) {
        if (glId < 0) {
            return INVALID_HANDLE;
        }
        int slot = this.slotByGlId.get(glId);
        return slot < 0 ? INVALID_HANDLE : handle(slot);
    }

    /**
     * The GL texture name owning a slot, or -1 when the slot is free or outside
     * {@code [0, capacity)}: like {@link #slotOf(int)} and {@link #handleOf(int)}, an
     * out-of-table slot resolves to nothing instead of dying as an unnamed array-index
     * error (a capped Tier 1 table makes slots between its capacity and
     * {@link #CAPACITY} exactly that case).
     */
    public int glIdAt(int slot) {
        return slot < 0 || slot >= this.capacity ? -1 : this.glIdBySlot[slot];
    }

    public int size() {
        return this.size;
    }

    private int handle(int slot) {
        return (this.generationBySlot[slot] << SLOT_BITS) | slot;
    }
}
