package org.soutalab.facet.vulkan;

/**
 * GLSM stage 3, GAP-ST-4 (census S-8, flush trigger F-9): the owner of clear state in its
 * three forms - the current values, the pending latch (a clear that was issued and nobody
 * consumed yet, with the framebuffer it was issued against and whether routing called that
 * framebuffer the main one), and the issue-time snapshot of the last main clear.
 * <p>
 * Field defaults copy the stub's: colour (0,0,0,1), depth 1.0, pendingIsMain true.
 * {@link #consumePending()} is the F-9 trigger point: the backend's consumption of a pending
 * clear reads and clears the latch here instead of the stub's pendingClears counter.
 */
public final class FramebufferClearState {
    private static final FramebufferClearState CURRENT = new FramebufferClearState();
    private static final class ReplayOverrideSlot {
        FramebufferClearState snapshot;
        /** Set while a queued frame replays: what the worker reads between the operations that carry a snapshot. */
        FramebufferClearState packet;
    }

    private static volatile Thread replayThread;
    private static final ReplayOverrideSlot REPLAY_SLOT = new ReplayOverrideSlot();

    public static FramebufferClearState current() {
        if (Thread.currentThread() == replayThread) {
            FramebufferClearState override = REPLAY_SLOT.snapshot;
            if (override != null) {
                return override;
            }
        }
        return CURRENT;
    }

    /** Installs a worker-thread snapshot for replay (Wave 15/18, zero ThreadLocal on client thread). */
    static void installReplayOverride(FramebufferClearState snapshot) {
        if (snapshot != null) {
            REPLAY_SLOT.snapshot = snapshot;
            Thread current = Thread.currentThread();
            if (replayThread != current) {
                replayThread = current;
            }
        }
    }

    /**
     * Clears the replay snapshot on the worker thread (Wave 15/18). Inside a queued frame the worker falls back to the
     * packet's own empty state, never to the live one: the live state already belongs to a later frame.
     */
    static void clearReplayOverride() {
        REPLAY_SLOT.snapshot = REPLAY_SLOT.packet;
    }

    /**
     * Opens the replay of one queued frame on the calling worker thread. Until {@link #endPacketReplay()} this thread
     * never reads the live state. The game thread runs frames ahead, so a clear pending there is the next frame's:
     * taking it here cleared this frame's depth halfway through and left the next frame's picture uncleared.
     */
    static void beginPacketReplay() {
        REPLAY_SLOT.packet = new FramebufferClearState();
        installReplayOverride(REPLAY_SLOT.packet);
    }

    static void endPacketReplay() {
        REPLAY_SLOT.packet = null;
        REPLAY_SLOT.snapshot = null;
    }

    /**
     * Captures a detached snapshot of this clear state on the MC thread and consumes its
     * pending mask so subsequent MC-thread clears on Frame N+1 cannot clobber Frame N's
     * deferred clear replay (Wave 15).
     */
    FramebufferClearState snapshotAndConsumePending() {
        FramebufferClearState snap = new FramebufferClearState();
        snap.red = this.red;
        snap.green = this.green;
        snap.blue = this.blue;
        snap.alpha = this.alpha;
        snap.depth = this.depth;
        snap.stencil = this.stencil;
        snap.pendingStencil = this.pendingStencil;
        snap.lastMainStencil = this.lastMainStencil;
        snap.pendingMask = this.pendingMask;
        snap.pendingDrawFbo = this.pendingDrawFbo;
        snap.pendingIsMain = this.pendingIsMain;
        snap.mainClears = this.mainClears;
        snap.foreignClears = this.foreignClears;
        snap.lastMainRed = this.lastMainRed;
        snap.lastMainGreen = this.lastMainGreen;
        snap.lastMainBlue = this.lastMainBlue;
        snap.lastMainAlpha = this.lastMainAlpha;
        snap.lastForeignRed = this.lastForeignRed;
        snap.lastForeignGreen = this.lastForeignGreen;
        snap.lastForeignBlue = this.lastForeignBlue;
        snap.lastMainDepth = this.lastMainDepth;
        snap.mainValuesKnown = this.mainValuesKnown;
        snap.version = this.version;
        snap.pendingChannelMask = this.pendingChannelMask;
        snap.lastMainChannelMask = this.lastMainChannelMask;
        snap.lastForeignChannelMask = this.lastForeignChannelMask;
        if (this.pendingMask != 0) {
            this.pendingMask = 0;
            this.version++;
        }
        return snap;
    }

    private float red, green, blue = 0.0f, alpha = 1.0f;
    private double depth = 1.0;
    private int stencil;
    private int pendingStencil;
    private int lastMainStencil;
    private int pendingMask;
    private int pendingDrawFbo;
    private boolean pendingIsMain = true;
    private int mainClears, foreignClears;
    private float lastMainRed, lastMainGreen, lastMainBlue, lastMainAlpha;
    private float lastForeignRed, lastForeignGreen, lastForeignBlue;
    private double lastMainDepth = 1.0;
    private boolean mainValuesKnown;
    private long version;
    // The glColorMask channel mask (NativeRasterState bits R=1, G=2, B=4, A=8) the pending
    // colour clear was issued under, snapshotted at issue time under the same per-buffer
    // rule as the colour values: it moves only when an issue names the colour buffer. The
    // buffer mask cannot carry it (a partial mask still names the colour buffer), and the
    // application seats read it to choose between the native clear and the masked form -
    // reading the live mask at application time would be the mainClearValues lesson again
    // (the mask in force then belongs to a later draw).
    private int pendingChannelMask = 0xF;
    private int lastMainChannelMask = 0xF;
    private int lastForeignChannelMask = 0xF;

    private FramebufferClearState() {
    }

    public void clearColor(float red, float green, float blue, float alpha) {
        this.red = red; this.green = green; this.blue = blue; this.alpha = alpha;
        this.version++;
    }

    public void clearDepth(double depth) { this.depth = depth; this.version++; }

    /** Live {@code glClearStencil} value. Seats clear stencil to the issued value, never a hardcoded 0 (q-facet-v040-0646: FP2 clears stencil to 127). */
    public void clearStencil(int stencil) { this.stencil = stencil; this.version++; }

    public float red() { return this.red; }
    public float green() { return this.green; }
    public float blue() { return this.blue; }
    public float alpha() { return this.alpha; }
    public double depth() { return this.depth; }
    public int stencil() { return this.stencil; }
    /** Stencil value the pending clear was issued with (per-buffer snapshot, mask 0x0400). */
    public int pendingStencil() { return this.pendingStencil; }
    public int lastMainStencil() { return this.lastMainStencil; }

    /**
     * Latches a clear: ORs the mask into the pending set and snapshots the issue context.
     * The snapshot follows the stub record's per-buffer rule: colour values are snapshotted
     * only when the mask names colour (0x4000), depth only when it names depth (0x0100), so a
     * later depth-only clear cannot replace the colour an earlier colour clear was issued with.
     */
    public void issue(int mask, int drawFbo, boolean isMain) {
        this.pendingMask |= mask;
        this.pendingDrawFbo = drawFbo;
        this.pendingIsMain = isMain;
        if ((mask & 0x4000) != 0) {
            int channels = NativeRasterState.current().colorMask();
            this.pendingChannelMask = channels;
            if (isMain) {
                this.lastMainChannelMask = channels;
            } else {
                this.lastForeignChannelMask = channels;
            }
        }
        if ((mask & 0x0400) != 0) {
            this.pendingStencil = this.stencil;
            if (isMain) {
                this.lastMainStencil = this.stencil;
            }
        }
        if (isMain) {
            this.mainClears++;
            if ((mask & 0x4000) != 0) {
                this.lastMainRed = this.red; this.lastMainGreen = this.green;
                this.lastMainBlue = this.blue; this.lastMainAlpha = this.alpha;
                this.mainValuesKnown = true;
            }
            if ((mask & 0x0100) != 0) {
                this.lastMainDepth = this.depth;
            }
        } else {
            this.foreignClears++;
            this.lastForeignRed = this.red; this.lastForeignGreen = this.green;
            this.lastForeignBlue = this.blue;
        }
        this.version++;
    }

    public float lastMainRed() { return this.lastMainRed; }
    public float lastMainGreen() { return this.lastMainGreen; }
    public float lastMainBlue() { return this.lastMainBlue; }
    public float lastForeignRed() { return this.lastForeignRed; }
    public float lastForeignGreen() { return this.lastForeignGreen; }
    public float lastForeignBlue() { return this.lastForeignBlue; }

    public boolean hasPending() { return this.pendingMask != 0; }
    public int pendingMask() { return this.pendingMask; }
    public int pendingDrawFbo() { return this.hasPending() ? this.pendingDrawFbo : -1; }
    public boolean pendingIsMain() { return this.pendingIsMain; }

    /** {@return whether the pending clear belongs to the main render target}, false when no clear is pending. */
    public boolean pendingBelongsToMain() { return this.hasPending() && this.pendingIsMain; }

    /**
     * {@return the channel mask the pending colour clear was issued under} (NativeRasterState
     * bits R=1, G=2, B=4, A=8), snapshotted at issue time; 0xF when the last colour-naming
     * issue carried the full mask or none has been issued.
     */
    public int pendingChannelMask() { return this.pendingChannelMask; }

    /** {@return the channel mask the last main-framebuffer colour clear was issued under}, snapshotted with the values {@link #mainClearValues} answers. */
    public int lastMainChannelMask() { return this.lastMainChannelMask; }

    /** {@return the channel mask the last non-main colour clear was issued under}. */
    public int lastForeignChannelMask() { return this.lastForeignChannelMask; }

    /** F-9 consumption: returns the latched mask and clears the latch. */
    public int consumePending() {
        int mask = this.pendingMask;
        this.pendingMask = 0;
        if (mask != 0) this.version++;
        return mask;
    }

    /** Takes only the buffers {@code mask} names: an earlier clear of another buffer is still owed. */
    public void consumePending(int mask) {
        if ((this.pendingMask & mask) != 0) {
            this.pendingMask &= ~mask;
            this.version++;
        }
    }

    public int mainClears() { return this.mainClears; }
    public int foreignClears() { return this.foreignClears; }
    public boolean mainValuesKnown() { return this.mainValuesKnown; }

    /** Fills {@code out[0..3]} with the last main clear colour when known. */
    public boolean mainValues(float[] out) {
        if (!this.mainValuesKnown) return false;
        out[0] = this.lastMainRed; out[1] = this.lastMainGreen;
        out[2] = this.lastMainBlue; out[3] = this.lastMainAlpha;
        return true;
    }

    public double lastMainDepth() { return this.lastMainDepth; }
    public long version() { return this.version; }

    /** The colour the game last asked {@code glClear} to use, into {@code out} as {r,g,b,a}. */
    public void clearColor(float[] out) {
        out[0] = this.red;
        out[1] = this.green;
        out[2] = this.blue;
        out[3] = this.alpha;
    }

    /**
     * The colour and depth of the last {@code glClear} of the main framebuffer, as set when that
     * clear was issued - into {@code out} as {r,g,b,a}; {@return the depth}, or NaN when no main
     * clear has been seen (use the live values).
     * <p>
     * The main clear is carried to the frame later (the latch at the next bind, or the acquire),
     * and reading the live {@code glClearColor} then gave whatever was set in between: a
     * {@code Framebuffer.framebufferClear} sets its own colour (black) before clearing another
     * target, so the world frame was cleared black instead of with the fog colour vanilla's clear
     * used - the E2E pack's black area below the horizon beyond the loaded chunks.
     */
    public double mainClearValues(float[] out) {
        if (!this.mainValuesKnown) {
            this.clearColor(out);
            return Double.NaN;
        }
        this.mainValues(out);
        return this.lastMainDepth;
    }

    /**
     * The mask a {@code glClear} actually erases, after the two write-mask rules GL applies to it.
     * <p>
     * GL's clear obeys the colour write mask: a pass that clears depth with every colour channel
     * masked off - the fancy-cloud depth-only pass does exactly that through
     * {@code GlStateManager.colorMask} - must not erase the image's colour. The latch, the pending
     * mask and every replay read this value, so the masking belongs at this one choke point. A
     * partial channel mask keeps the colour bit here - the mask itself is snapshotted at issue
     * time (see {@link #pendingChannelMask}) and the application seats honor it with the masked
     * clear form, because no native clear carries a per-channel mask.
     * <p>
     * The depth half is the same rule: {@code glClear} honours {@code glDepthMask}, and the game's
     * depth writes are mirrored on the backend (a {@code GlStateManager.depthMask} hook), not here,
     * so the answer comes from there at the moment the clear is issued. A pass that disabled depth
     * writes and then cleared must not have the frame image's depth erased.
     * <p>
     * Two callers have to agree on it: the capture entrance applies it when a clear is recorded,
     * and the backend's {@code flushBeforeClear} asks it before it decides whether the queue can
     * carry the clear - a reservation made with the raw mask would not match the mask the clear is
     * recorded with, and the clear would then be applied twice.
     */
    public static int effectiveClearMask(int mask) {
        if (NativeRasterState.current().colorMask() == 0) {
            mask &= ~0x4000;
        }
        if (!depthWritesEnabled()) {
            mask &= ~0x0100;
        }
        // Stencil half (q-1167): Lane 2 has no masked stencil form - its native clears
        // erase every stencil bit - so a write mask that does not name the whole 8-bit
        // plane strips the stencil bit here rather than erasing the masked-off bits.
        // The clear itself is not lost: the capture entrance diverts the stencil bit to
        // Lane 3's controller, whose masked form (q-1153) honours the partial mask.
        // A full mask (low 8 bits all set, e.g. the GL default 0xFFFFFFFF) keeps the bit.
        if ((NativeRasterState.current().stencilWriteMask() & 0xFF) != 0xFF) {
            mask &= ~0x0400;
        }
        return mask;
    }

    /** {@return the game's current depth-write state}; assumed true when no backend is installed. */
    private static boolean depthWritesEnabled() {
        try {
            Object backend = FacetBackends.current();
            return !(backend instanceof VulkanBackendAdapter vulkan)
                    || vulkan.facet$depthWritesLive();
        } catch (RuntimeException | LinkageError error) {
            return true;
        }
    }
}
