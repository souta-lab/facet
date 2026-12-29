package org.soutalab.facet.vulkan;

import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

/**
 * GLSM stage 3, GAP-ST-3 (census S-20; stage-2 design S2-4 deferred it to stage 3 "with the
 * name ledger"): the owner of the framebuffer attachment maps.
 * <p>
 * Same five records the stub keeps, with the same mirroring rules: per-framebuffer colour
 * texture (slot 0) and its reverse texture -&gt; framebuffer map, the per-slot colour array
 * (MRT ledger, GL_MAX_COLOR_ATTACHMENTS entries), and the depth texture pair. Keeping the
 * forward and reverse maps in one owner is the point: the stub's pair could disagree when a
 * texture was re-attached to a second framebuffer, because two call sites updated them;
 * here {@link #attachColor} is the only writer of both.
 * <p>
 * Primitive maps throughout: the readers ({@link #colorTexture}, {@link #depthTexture},
 * {@link #colorSlot}, {@link #framebufferOfTexture}, the two self-healing resolutions) run
 * on draw-submit and texture-supply paths keyed by GL names, which pass the {@code Integer}
 * cache almost immediately, so the boxed {@code HashMap<Integer, Integer>} probes these
 * replaced allocated a key object per lookup. Absent reads as 0, the GL "no name" value,
 * which is never stored as a texture; where a stored framebuffer can itself be 0 the
 * presence check is explicit ({@code containsKey}) rather than inferred from the value.
 */
public final class FramebufferAttachmentTable {
    /** Colour attachment slots per framebuffer record (GL_MAX_COLOR_ATTACHMENTS). */
    public static final int COLOR_SLOTS = 8;

    private static final FramebufferAttachmentTable CURRENT = new FramebufferAttachmentTable();

    public static FramebufferAttachmentTable current() { return CURRENT; }

    private final Int2IntOpenHashMap colorTextureByFbo = new Int2IntOpenHashMap();
    private final Int2IntOpenHashMap fboByColorTexture = new Int2IntOpenHashMap();
    private final Int2ObjectOpenHashMap<int[]> colorSlotsByFbo = new Int2ObjectOpenHashMap<int[]>();
    private final Int2IntOpenHashMap depthTextureByFbo = new Int2IntOpenHashMap();
    private final Int2IntOpenHashMap fboByDepthTexture = new Int2IntOpenHashMap();
    private long version;
    private final Int2IntOpenHashMap colorLookupCache = new Int2IntOpenHashMap();
    private long colorLookupCacheVersion = -1L;

    private FramebufferAttachmentTable() {
        this.colorTextureByFbo.defaultReturnValue(0);
        this.fboByColorTexture.defaultReturnValue(0);
        this.depthTextureByFbo.defaultReturnValue(0);
        this.fboByDepthTexture.defaultReturnValue(0);
        this.colorLookupCache.defaultReturnValue(-1);
    }

    public void attachColor(int framebuffer, int slot, int texture) {
        // A slot outside the record's COLOR_SLOTS seats names no attachment this
        // table can hold, so the seat is refused whole: storing nothing must not
        // create a blank slot record (which suppresses colorAttachments' slot-0
        // fallback and zeroes a caller's scratch tuple) or bump the version
        // (which invalidates the colour lookup cache for a change that never
        // happened). The capture route already maps only in-range slots here;
        // this keeps the table's own contract exact for any other caller.
        if (slot < 0 || slot >= COLOR_SLOTS) return;
        // GL names are unsigned and only framebuffer 0 (the default framebuffer)
        // is a real zero: a negative framebuffer names nothing this table can
        // hold, and a negative texture is the no-name sentinel other seats
        // hand back for "none", so it detaches exactly as texture 0 does
        // instead of being stored as a live attachment the reverse maps and
        // attachesColor then answer for.
        if (framebuffer < 0) return;
        if (texture < 0) texture = 0;
        int previous = this.colorTextureByFbo.get(framebuffer);
        if (slot == 0) {
            // The stub record's guard: a texture shared with another framebuffer keeps its
            // reverse entry when this framebuffer re-attaches (several FBOs share one depth
            // texture in the measured packs; colour shares the same rule here).
            if (previous != 0 && previous != texture
                    && reverseNames(this.fboByColorTexture, previous, framebuffer)) {
                this.fboByColorTexture.remove(previous);
            }
            if (texture != 0) {
                this.colorTextureByFbo.put(framebuffer, texture);
                this.fboByColorTexture.put(texture, framebuffer);
            } else {
                this.colorTextureByFbo.remove(framebuffer);
            }
        }
        int[] slots = this.colorSlotsByFbo.get(framebuffer);
        if (slots == null) {
            slots = new int[COLOR_SLOTS];
            this.colorSlotsByFbo.put(framebuffer, slots);
        }
        slots[slot] = texture;
        this.version++;
    }

    public void attachDepth(int framebuffer, int texture) {
        // Negative names as in attachColor: no negative framebuffer record,
        // and a negative texture detaches like texture 0.
        if (framebuffer < 0) return;
        if (texture < 0) texture = 0;
        int previous = this.depthTextureByFbo.get(framebuffer);
        if (previous != 0 && previous != texture
                && reverseNames(this.fboByDepthTexture, previous, framebuffer)) {
            this.fboByDepthTexture.remove(previous);
        }
        if (texture != 0) {
            this.depthTextureByFbo.put(framebuffer, texture);
            this.fboByDepthTexture.put(texture, framebuffer);
        } else {
            this.depthTextureByFbo.remove(framebuffer);
        }
        this.version++;
    }

    /** A deleted texture stops being any framebuffer's attachment, in both directions. */
    public void textureDeleted(int texture) {
        // The reverse maps name only the last framebuffer a texture was attached to, and a
        // colour texture attached only at slots 1..7 has no reverse entry at all, so clearing
        // just the reverse-named owner left the texture recorded on every other sharing
        // framebuffer (and in those MRT slots) - and the self-healing resolutions then
        // resurrected the reverse entry for a texture that no longer exists. Sweep every
        // forward record instead, as framebuffersWithColorTexture already does for the same
        // delete notify; this runs on texture deletion, not per frame.
        this.fboByColorTexture.remove(texture);
        for (java.util.Iterator<Int2IntMap.Entry> it =
                this.colorTextureByFbo.int2IntEntrySet().iterator(); it.hasNext(); ) {
            if (it.next().getIntValue() == texture) it.remove();
        }
        for (int[] slots : this.colorSlotsByFbo.values()) {
            for (int i = 0; i < slots.length; i++) if (slots[i] == texture) slots[i] = 0;
        }
        this.fboByDepthTexture.remove(texture);
        for (java.util.Iterator<Int2IntMap.Entry> it =
                this.depthTextureByFbo.int2IntEntrySet().iterator(); it.hasNext(); ) {
            if (it.next().getIntValue() == texture) it.remove();
        }
        this.version++;
    }

    public void framebufferDeleted(int framebuffer) {
        // One probe each: the forward maps only ever store a non-zero texture
        // (attach guards texture != 0), so remove answering the 0 default is
        // exactly "no record", where containsKey + remove probed twice on a hit.
        // The reverse entry goes only when it names this framebuffer, as in the
        // attach guards: a texture shared with another framebuffer keeps the
        // reverse entry naming that survivor when this framebuffer is deleted.
        int color = this.colorTextureByFbo.remove(framebuffer);
        if (color != 0 && reverseNames(this.fboByColorTexture, color, framebuffer)) {
            this.fboByColorTexture.remove(color);
        }
        int depth = this.depthTextureByFbo.remove(framebuffer);
        if (depth != 0 && reverseNames(this.fboByDepthTexture, depth, framebuffer)) {
            this.fboByDepthTexture.remove(depth);
        }
        this.colorSlotsByFbo.remove(framebuffer);
        this.version++;
    }

    public int colorTexture(int framebuffer) {
        return this.colorTextureByFbo.get(framebuffer);
    }

    public int colorSlot(int framebuffer, int slot) {
        int[] slots = this.colorSlotsByFbo.get(framebuffer);
        return slots == null || slot < 0 || slot >= COLOR_SLOTS ? 0 : slots[slot];
    }

    public int depthTexture(int framebuffer) {
        return this.depthTextureByFbo.get(framebuffer);
    }

    /** @return the framebuffer a texture is attached to (colour first), or 0. */
    public int framebufferOfTexture(int texture) {
        if (texture <= 0) return 0;
        // One probe on a non-zero colour hit, as in framebufferForColorTexture:
        // absent reads as the 0 default, so only a 0 answer needs containsKey
        // to tell a stored framebuffer 0 (which wins over the depth reverse)
        // from absent (which falls through to it), where containsKey + get
        // probed the colour map twice on every hit.
        int color = this.fboByColorTexture.get(texture);
        if (color != 0 || this.fboByColorTexture.containsKey(texture)) return color;
        return this.fboByDepthTexture.get(texture);
    }

    // ---- rewiring additions (stage-3 routes): the stub readers' self-healing forms ----

    public int colorTextureCount() { return this.colorTextureByFbo.size(); }
    public int depthTextureCount() { return this.depthTextureByFbo.size(); }

    /** Every framebuffer whose slot-0 colour texture is {@code texture} (the delete notify sweep). */
    public java.util.List<Integer> framebuffersWithColorTexture(int texture) {
        java.util.List<Integer> out = new java.util.ArrayList<Integer>();
        for (Int2IntMap.Entry entry : this.colorTextureByFbo.int2IntEntrySet()) {
            if (entry.getIntValue() == texture) out.add(entry.getIntKey());
        }
        return out;
    }

    /** @return whether {@code framebuffer}'s recorded colour attachments name {@code texture} at any slot. */
    public boolean attachesColor(int framebuffer, int texture) {
        // 0 is the GL "no name" value and a negative name is never issued;
        // neither is stored as a texture, but an
        // absent record and an empty slot both read as 0, so without this guard
        // every framebuffer - recorded or not - "attaches" texture 0. The two
        // self-healing resolutions already refuse 0 the same way.
        if (texture <= 0) return false;
        if (this.colorTexture(framebuffer) == texture) return true;
        int[] slots = this.colorSlotsByFbo.get(framebuffer);
        if (slots != null) {
            for (int slot = 1; slot < slots.length; slot++) if (slots[slot] == texture) return true;
        }
        return false;
    }

    /**
     * The framebuffer a colour texture belongs to, with the stub record's self-healing:
     * a reverse entry that no longer agrees with the forward record is dropped and the
     * forward maps (slot 0, then the other slots) are scanned and the reverse repaired.
     */
    public int framebufferForColorTexture(int texture) {
        if (texture <= 0) return 0;
        if (this.colorTextureByFbo.isEmpty() && this.colorSlotsByFbo.isEmpty()) return 0;
        if (this.colorLookupCacheVersion == this.version) {
            int hit = this.colorLookupCache.get(texture);
            if (hit >= 0) return hit;
        } else {
            this.colorLookupCache.clear();
            this.colorLookupCacheVersion = this.version;
        }
        int result = 0;
        // Framebuffer 0 is a stored owner, not "not found", so whether an
        // owner was found is tracked apart from the answer: keying the MRT
        // scan below on result == 0 let a texture that is framebuffer 0's
        // slot-0 attachment and another framebuffer's MRT slot resolve to
        // the MRT owner and overwrite the reverse entry with it.
        boolean found = false;
        // One probe on a non-zero hit: absent reads as the 0 default, so only a
        // 0 answer needs containsKey to tell a stored framebuffer 0 from absent.
        // The presence answer is kept instead of re-probing below.
        int cached = this.fboByColorTexture.get(texture);
        boolean present = cached != 0 || this.fboByColorTexture.containsKey(texture);
        if (present) {
            if (this.attachesColor(cached, texture)) {
                result = cached;
                found = true;
            } else {
                this.fboByColorTexture.remove(texture);
                present = false;
            }
        }
        if (!found && !present) {
            for (Int2IntMap.Entry entry : this.colorTextureByFbo.int2IntEntrySet()) {
                if (entry.getIntValue() == texture) {
                    this.fboByColorTexture.put(texture, entry.getIntKey());
                    result = entry.getIntKey();
                    found = true;
                    break;
                }
            }
        }
        if (!found) {
            outer:
            for (Int2ObjectMap.Entry<int[]> entry : this.colorSlotsByFbo.int2ObjectEntrySet()) {
                int[] slots = entry.getValue();
                for (int slot = 1; slot < slots.length; slot++) {
                    if (slots[slot] == texture) {
                        this.fboByColorTexture.put(texture, entry.getIntKey());
                        result = entry.getIntKey();
                        break outer;
                    }
                }
            }
        }
        this.colorLookupCache.put(texture, result);
        return result;
    }

    /** The depth twin of {@link #framebufferForColorTexture(int)}. */
    public int framebufferForDepthTexture(int texture) {
        if (texture <= 0) return 0;
        // One probe on a non-zero hit, as in framebufferForColorTexture; only a
        // 0 answer needs containsKey to tell a stored framebuffer 0 from absent.
        int cached = this.fboByDepthTexture.get(texture);
        if (cached != 0 || this.fboByDepthTexture.containsKey(texture)) {
            if (this.depthTexture(cached) == texture) return cached;
        }
        this.fboByDepthTexture.remove(texture);
        for (Int2IntMap.Entry entry : this.depthTextureByFbo.int2IntEntrySet()) {
            if (entry.getIntValue() == texture) {
                this.fboByDepthTexture.put(texture, entry.getIntKey());
                return entry.getIntKey();
            }
        }
        return 0;
    }

    /**
     * Fills {@code out} (COLOR_SLOTS long) with a framebuffer's colour attachments by slot;
     * with no slot record, slot 0 falls back to the single-texture record, as the stub's did.
     */
    public void colorAttachments(int framebuffer, int[] out) {
        int[] slots = this.colorSlotsByFbo.get(framebuffer);
        if (slots != null) {
            System.arraycopy(slots, 0, out, 0, COLOR_SLOTS);
        } else {
            out[0] = this.colorTexture(framebuffer);
        }
    }

    /**
     * Whether {@code reverse} names {@code framebuffer} for {@code texture}, in one
     * probe where that is exact: absent reads as the 0 default, so a non-zero
     * framebuffer is named exactly when the single {@code get} answers it, and only
     * framebuffer 0 needs the explicit presence check to tell a stored 0 from absent.
     */
    private static boolean reverseNames(Int2IntOpenHashMap reverse, int texture, int framebuffer) {
        return framebuffer != 0
                ? reverse.get(texture) == framebuffer
                : reverse.containsKey(texture) && reverse.get(texture) == 0;
    }

    public long version() { return this.version; }
}
