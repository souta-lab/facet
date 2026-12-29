package org.soutalab.facet.glcompat.capture;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import static org.lwjgl.system.MemoryUtil.memAddress;

/**
 * GLSM stage 3, census S-23 (superset-proof residual M-2): the single owner of the
 * {@code glGetString} / {@code glGetStringi} intern buffer - the one native buffer every
 * string answer is written into before its address is handed to the guest.
 * <p>
 * The semantics are the stub's, moved unchanged: one shared buffer is enough because the
 * game compares or prints the string, it does not keep the pointer. The buffer is direct,
 * holds the ASCII bytes plus a NUL terminator, and grows only when a string larger than
 * what is already interned arrives; the returned address therefore changes only on a
 * grow, exactly as when the buffer lived in the stub's fields. The answers
 * themselves (which string each pname gets) stay in {@code GlStateQueries}; this class
 * owns only the storage the answers are delivered through, so a string answer and the
 * buffer it was read from can no longer belong to different records.
 * <p>
 * The previous owner was the installed stub instance's {@code getStringBuffer} /
 * {@code getStringAddress} field pair. Only one stub is ever installed as the function
 * provider, so the per-instance buffer and this JVM-singleton buffer are the same single
 * buffer in every run that exists.
 */
public final class GlsmStringState {
    private static final GlsmStringState CURRENT = new GlsmStringState();

    public static GlsmStringState current() { return CURRENT; }

    private ByteBuffer buffer;
    private long address;

    private GlsmStringState() {
    }

    /**
     * Writes {@code ascii} (plus a NUL terminator) into the intern buffer and returns the
     * buffer's native address - the pointer {@code glGetString} hands back.
     */
    public long intern(String ascii) {
        // Refuse an answer that cannot be handed back as written, before
        // the shared buffer is touched: string concatenation turned a null
        // answer into the literal text "null", so the game read that as
        // its vendor/version/extensions string instead of the missing
        // answer failing where it was produced, and an embedded NUL
        // silently truncated the answer at the guest's read. The sole
        // producer (the getString/getStringi dispatch) always answers a
        // real string, "" for an unknown pname, never either shape.
        if (ascii == null) {
            throw new NullPointerException("GlsmStringState.intern needs a string answer, not null");
        }
        if (ascii.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(
                    "GlsmStringState.intern answer must not contain a NUL terminator: " + ascii);
        }
        // One buffer is enough: the game compares/prints, it does not keep the pointer. Grow it only when the
        // string is larger than what is already interned.
        byte[] bytes = (ascii + "\0").getBytes(StandardCharsets.US_ASCII);
        if (this.buffer == null || this.buffer.capacity() < bytes.length) {
            this.buffer = ByteBuffer.allocateDirect(bytes.length);
            this.address = memAddress(this.buffer);
        }
        this.buffer.clear();
        this.buffer.put(bytes);
        return this.address;
    }

    /** The current intern buffer's capacity in bytes, or 0 before the first intern. */
    public int capacity() { return this.buffer == null ? 0 : this.buffer.capacity(); }
}
